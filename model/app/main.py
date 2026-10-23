from fastapi import FastAPI, WebSocket, WebSocketDisconnect, UploadFile, File
from fastapi.staticfiles import StaticFiles
from fastapi.responses import HTMLResponse
import sys
from pathlib import Path
import asyncio
import concurrent.futures
from typing import List
import json
import uuid
from fastapi import Request
from pydantic import BaseModel

# Ensure model directory is in sys.path so app packages are discoverable
MODEL_DIR = Path(__file__).resolve().parent.parent
if str(MODEL_DIR) not in sys.path:
    sys.path.insert(0, str(MODEL_DIR))

from app.pipeline import moderate

app = FastAPI(title="Moderation Chat Shell")

FRONTEND_DIR = MODEL_DIR.parent / "frontend"

# Serve the static HTML/JS from frontend directory
app.mount("/static", StaticFiles(directory=FRONTEND_DIR), name="static")

class ConnectionManager:
    def __init__(self):
        self.active_connections: List[WebSocket] = []

    async def connect(self, websocket: WebSocket):
        await websocket.accept()
        self.active_connections.append(websocket)

    def disconnect(self, websocket: WebSocket):
        self.active_connections.remove(websocket)

    async def send_personal_message(self, message: str, websocket: WebSocket):
        await websocket.send_text(message)

    async def broadcast(self, message: str):
        for connection in self.active_connections:
            await connection.send_text(message)

manager = ConnectionManager()
# Executor pool for blocking ML/OCR tasks
executor = concurrent.futures.ThreadPoolExecutor(max_workers=4)

# In-memory queue for pending messages (We'll move this to SQLite in Step 6)
review_queue = []

@app.get("/")
async def get():
    with open(FRONTEND_DIR / "chat.html", "r", encoding="utf-8") as f:
        return HTMLResponse(f.read())

@app.post("/upload")
async def upload_image(file: UploadFile = File(...)):
    image_bytes = await file.read()
    loop = asyncio.get_running_loop()
    
    # Run the heavy moderation task in a background thread
    result = await loop.run_in_executor(executor, moderate, "[Image Uploaded]", image_bytes)
    
    return {"filename": file.filename, "moderation_result": result}

@app.websocket("/ws")
async def websocket_endpoint(websocket: WebSocket):
    await manager.connect(websocket)
    try:
        while True:
            data = await websocket.receive_text()
            loop = asyncio.get_running_loop()
            
            # Offload to pipeline
            mod_result = await loop.run_in_executor(executor, moderate, data, None)
            
            # ---> ADD THIS LINE <---
            # Send the JSON dictionary directly back to the sender
            await websocket.send_text(json.dumps(mod_result))
            
            decision = mod_result["decision"]
            
            if decision == "allow":
                await manager.broadcast(f"User: {data}")
            elif decision == "block":
                await manager.send_personal_message("System 🛑: Your message violated our policies and was removed.", websocket)
            elif decision == "review":
                await manager.send_personal_message("System ⏳: Your message is pending manual review.", websocket)
                review_queue.append({
                    "id": str(uuid.uuid4()), 
                    "text": data, 
                    "result": mod_result
                })

    except WebSocketDisconnect:
        manager.disconnect(websocket)

# Add an ID when appending to the queue inside your websocket_endpoint:
# review_queue.append({
#     "id": str(uuid.uuid4()), 
#     "text": data, 
#     "result": mod_result
# })

class ReviewAction(BaseModel):
    action: str  # "approve" or "remove"

@app.get("/api/queue")
async def get_queue():
    return {"queue": review_queue}

@app.post("/api/review/{msg_id}")
async def submit_review(msg_id: str, payload: ReviewAction):
    global review_queue
    # Find the item in the queue
    item = next((x for x in review_queue if x["id"] == msg_id), None)
    
    if not item:
        return {"status": "error", "message": "Message not found"}
        
    # Remove from queue
    review_queue = [x for x in review_queue if x["id"] != msg_id]
    
    if payload.action == "approve":
        # Broadcast the approved message to the chat
        await manager.broadcast(f"User: {item['text']}")
        
    return {"status": "success", "action": payload.action, "id": msg_id}

@app.get("/dashboard", response_class=HTMLResponse)
async def get_dashboard():
    with open(FRONTEND_DIR / "dashboard.html", "r", encoding="utf-8") as f:
        return f.read()