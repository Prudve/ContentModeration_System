import asyncio
import concurrent.futures
import io
import json
import logging
import os
import re
import sys
import time
import uuid
from pathlib import Path
from typing import List

from fastapi import FastAPI, File, HTTPException, Request, UploadFile, WebSocket, WebSocketDisconnect
from fastapi.exceptions import RequestValidationError
from fastapi.responses import HTMLResponse, JSONResponse
from fastapi.staticfiles import StaticFiles
from PIL import Image, UnidentifiedImageError
from pydantic import BaseModel, Field
from starlette.exceptions import HTTPException as StarletteHTTPException

MODEL_DIR = Path(__file__).resolve().parent.parent
if str(MODEL_DIR) not in sys.path:
    sys.path.insert(0, str(MODEL_DIR))

from app.pipeline import (
    CONTEXT_THRESHOLDS,
    get_active_context,
    image_model_version,
    moderate,
    set_active_context,
)

app = FastAPI(title="Moderation Chat Shell")
logger = logging.getLogger(__name__)
FRONTEND_DIR = MODEL_DIR.parent / "frontend"
app.mount("/static", StaticFiles(directory=FRONTEND_DIR), name="static")

# API metadata
SCHEMA_VERSION = "1.0"
SERVICE_VERSION = "1.2.0"
TRACE_PATTERN = re.compile(r"^[A-Za-z0-9._:-]{1,128}$")

# Upload limits
MAX_IMAGE_BYTES = 5 * 1024 * 1024
MAX_IMAGE_PIXELS = 20_000_000


def model_versions() -> dict:
    return {
        "image_classifier": image_model_version(),
        "ocr": "easyocr-enhanced" if os.getenv("USE_ENHANCED_OCR", "0") == "1" else "easyocr-basic",
        "text_classifier": os.getenv("TEXT_MODEL_VERSION", "unversioned"),
    }


def trace_id_for(request: Request) -> str:
    return getattr(request.state, "trace_id", str(uuid.uuid4()))


def error_response(status_code: int, code: str, message: str, trace_id: str) -> JSONResponse:
    return JSONResponse(
        status_code=status_code,
        content={
            "schema_version": SCHEMA_VERSION,
            "trace_id": trace_id,
            "service_version": SERVICE_VERSION,
            "error": {"code": code, "message": message, "status": status_code},
            "fallback_decision": "review" if status_code >= 500 else None,
        },
        headers={"X-Trace-ID": trace_id},
    )


@app.middleware("http")
async def add_trace_id(request: Request, call_next):
    provided = request.headers.get("X-Trace-ID", "")
    request.state.trace_id = provided if TRACE_PATTERN.fullmatch(provided) else str(uuid.uuid4())
    response = await call_next(request)
    response.headers["X-Trace-ID"] = request.state.trace_id
    return response


@app.exception_handler(StarletteHTTPException)
async def handle_http_error(request: Request, exc: StarletteHTTPException):
    if isinstance(exc.detail, dict):
        code = str(exc.detail.get("code", "invalid_request"))
        message = str(exc.detail.get("message", "Invalid request"))
    else:
        code = "http_error"
        message = str(exc.detail)
    return error_response(exc.status_code, code, message, trace_id_for(request))


@app.exception_handler(RequestValidationError)
async def handle_validation_error(request: Request, exc: RequestValidationError):
    return error_response(422, "invalid_request", "Invalid request body or parameters", trace_id_for(request))


@app.exception_handler(Exception)
async def handle_service_error(request: Request, exc: Exception):
    logger.exception("Inference service error: trace_id=%s", trace_id_for(request))
    return error_response(500, "inference_service_failed", "Inference service failed", trace_id_for(request))


def reject(status_code: int, code: str, message: str) -> None:
    raise HTTPException(status_code=status_code, detail={"code": code, "message": message})


def validate_image(image_bytes: bytes, filename: str | None, content_type: str | None) -> None:
    if not image_bytes:
        reject(400, "empty_image", "Empty image")
    if len(image_bytes) > MAX_IMAGE_BYTES:
        reject(413, "image_too_large", "Image exceeds 5 MB")

    extension = Path(filename or "").suffix.lower()
    if extension not in {".jpg", ".jpeg", ".png"}:
        reject(415, "unsupported_image_type", "Only PNG and JPG images are supported")

    # File signature
    if image_bytes.startswith(b"\xff\xd8\xff"):
        expected_format = "JPEG"
    elif image_bytes.startswith(b"\x89PNG\r\n\x1a\n"):
        expected_format = "PNG"
    else:
        reject(400, "invalid_image_signature", "Invalid image signature")

    if (expected_format == "JPEG" and extension not in {".jpg", ".jpeg"}) or (
        expected_format == "PNG" and extension != ".png"
    ):
        reject(415, "image_format_mismatch", "Image extension does not match its format")

    declared_type = (content_type or "").split(";", 1)[0].strip().lower()
    allowed_types = {"JPEG": {"image/jpeg", "image/jpg"}, "PNG": {"image/png"}}
    if declared_type and declared_type not in allowed_types[expected_format]:
        reject(415, "image_content_type_mismatch", "Image content type does not match its format")

    # Decode validation
    try:
        with Image.open(io.BytesIO(image_bytes)) as image:
            if image.format != expected_format:
                reject(400, "invalid_image_format", "Invalid image format")
            width, height = image.size
            if width <= 0 or height <= 0:
                reject(400, "invalid_image_dimensions", "Invalid image dimensions")
            if width * height > MAX_IMAGE_PIXELS:
                reject(413, "image_dimensions_too_large", "Image dimensions too large")
            image.verify()

        with Image.open(io.BytesIO(image_bytes)) as image:
            image.load()

    except (UnidentifiedImageError, OSError, ValueError, SyntaxError, Image.DecompressionBombError):
        reject(400, "corrupted_image", "Corrupted image")


def attach_metadata(result: dict, trace_id: str, elapsed_ms: int | None = None) -> dict:
    enriched = dict(result)
    enriched["trace_id"] = trace_id
    enriched["schema_version"] = SCHEMA_VERSION
    enriched["service_version"] = SERVICE_VERSION
    enriched["model_versions"] = model_versions()

    # Typed failures
    failure_stages = {
        "ocr_failed": "ocr",
        "text_model_failed": "text_model",
    }
    failures = [
        {"code": reason, "stage": failure_stages[reason]}
        for reason in result.get("reasons", [])
        if reason in failure_stages
    ]
    enriched["failures"] = failures
    enriched["processing_mode"] = "safe_review" if failures else "normal"
    if elapsed_ms is not None:
        enriched["latency_ms"] = dict(result.get("latency_ms", {}))
        enriched["latency_ms"]["api_total"] = elapsed_ms
    return enriched


async def run_moderation(
    text: str,
    image_bytes: bytes | None,
    trace_id: str,
    context: str | None = None,
) -> dict:
    started = time.perf_counter()
    loop = asyncio.get_running_loop()
    result = await loop.run_in_executor(executor, moderate, text, image_bytes, context)
    return attach_metadata(result, trace_id, int((time.perf_counter() - started) * 1000))


async def analyze_upload(
    file: UploadFile,
    request: Request,
    context: str | None = None,
) -> dict:
    try:
        image_bytes = await file.read(MAX_IMAGE_BYTES + 1)
    finally:
        await file.close()
    validate_image(image_bytes, file.filename, file.content_type)
    return await run_moderation(
        "[Image Uploaded]",
        image_bytes,
        trace_id_for(request),
        context=context,
    )


class ConnectionManager:
    def __init__(self):
        self.active_connections: List[WebSocket] = []

    async def connect(self, websocket: WebSocket):
        await websocket.accept()
        self.active_connections.append(websocket)

    def disconnect(self, websocket: WebSocket):
        if websocket in self.active_connections:
            self.active_connections.remove(websocket)

    async def send_personal_message(self, message: str, websocket: WebSocket):
        await websocket.send_text(message)

    async def broadcast(self, message: str):
        for connection in self.active_connections:
            await connection.send_text(message)


manager = ConnectionManager()
executor = concurrent.futures.ThreadPoolExecutor(max_workers=4)
review_queue = []


@app.get("/")
async def get():
    with open(FRONTEND_DIR / "chat.html", "r", encoding="utf-8") as f:
        return HTMLResponse(f.read())


@app.get("/health")
async def health():
    return {
        "status": "ok",
        "check": "liveness",
        "schema_version": SCHEMA_VERSION,
        "service_version": SERVICE_VERSION,
        "active_context": get_active_context(),
        "model_versions": model_versions(),
    }


@app.get("/api/v1/health")
async def health_v1():
    return await health()


class ContextPayload(BaseModel):
    context: str


@app.get("/api/context")
@app.get("/api/v1/context")
async def get_context_route():
    active = get_active_context()
    return {
        "active_context": active,
        "contexts": CONTEXT_THRESHOLDS,
    }


@app.post("/api/context")
@app.post("/api/v1/context")
async def set_context_route(payload: ContextPayload):
    try:
        active = set_active_context(payload.context)
        return {
            "status": "success",
            "active_context": active,
            "context_info": CONTEXT_THRESHOLDS[active],
        }
    except ValueError as e:
        raise HTTPException(
            status_code=400,
            detail={"code": "invalid_context", "message": str(e)},
        )


@app.post("/upload")
async def upload_image(request: Request, file: UploadFile = File(...)):
    ctx = request.headers.get("X-Moderation-Context") or request.query_params.get("context")
    result = await analyze_upload(file, request, context=ctx)
    return {"filename": file.filename, "moderation_result": result}


class TextModerationInput(BaseModel):
    text: str = Field(min_length=1, max_length=2000)
    context: str | None = None


@app.post("/api/moderate/text")
@app.post("/api/v1/moderate/text")
async def moderate_text(request: Request, payload: TextModerationInput):
    ctx = (
        payload.context
        or request.headers.get("X-Moderation-Context")
        or request.query_params.get("context")
    )
    return await run_moderation(payload.text, None, trace_id_for(request), context=ctx)


@app.post("/api/moderate/image")
@app.post("/api/v1/moderate/image")
async def moderate_image(request: Request, file: UploadFile = File(...)):
    ctx = request.headers.get("X-Moderation-Context") or request.query_params.get("context")
    return await analyze_upload(file, request, context=ctx)


@app.websocket("/ws")
async def websocket_endpoint(websocket: WebSocket):
    await manager.connect(websocket)
    try:
        while True:
            data = await websocket.receive_text()
            ctx = None
            text_to_mod = data
            try:
                parsed = json.loads(data)
                if isinstance(parsed, dict) and "text" in parsed:
                    text_to_mod = parsed["text"]
                    ctx = parsed.get("context")
            except Exception:
                pass

            mod_result = await run_moderation(text_to_mod, None, str(uuid.uuid4()), context=ctx)
            await websocket.send_text(json.dumps(mod_result))

            decision = mod_result["decision"]
            if decision == "allow":
                await manager.broadcast(f"User: {text_to_mod}")
            elif decision == "block":
                await manager.send_personal_message(
                    "System 🛑: Your message violated our policies and was removed.", websocket
                )
            elif decision == "review":
                await manager.send_personal_message(
                    "System ⏳: Your message is pending manual review.", websocket
                )
                review_queue.append({
                    "id": str(uuid.uuid4()),
                    "text": text_to_mod,
                    "result": mod_result,
                })
    except WebSocketDisconnect:
        manager.disconnect(websocket)


class ReviewAction(BaseModel):
    action: str


@app.get("/api/queue")
async def get_queue():
    return {"queue": review_queue}


@app.post("/api/review/{msg_id}")
async def submit_review(msg_id: str, payload: ReviewAction):
    global review_queue
    item = next((x for x in review_queue if x["id"] == msg_id), None)
    if not item:
        return {"status": "error", "message": "Message not found"}

    review_queue = [x for x in review_queue if x["id"] != msg_id]
    if payload.action == "approve":
        await manager.broadcast(f"User: {item['text']}")
    return {"status": "success", "action": payload.action, "id": msg_id}


@app.get("/dashboard", response_class=HTMLResponse)
async def get_dashboard():
    with open(FRONTEND_DIR / "dashboard.html", "r", encoding="utf-8") as f:
        return f.read()
