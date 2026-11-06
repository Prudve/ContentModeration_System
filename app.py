import sys
from pathlib import Path

# Add model directory to sys.path so app.pipeline and app.main can import properly
BASE_DIR = Path(__file__).resolve().parent
MODEL_DIR = BASE_DIR / "model"
if str(MODEL_DIR) not in sys.path:
    sys.path.insert(0, str(MODEL_DIR))

import gradio as gr
from app.main import app as fastapi_app
import uvicorn

# Build a simple status UI for the Space frontend
demo = gr.Interface(
    fn=lambda text: f"ConMod Neural Engine is active! REST endpoints are live at /api/moderate/text and /api/moderate/image. (Input received: {len(text)} chars)",
    inputs=gr.Textbox(label="Test Input", placeholder="Type a message to test API readiness...", lines=2),
    outputs=gr.Textbox(label="System Status"),
    title="🛡️ ConMod Content Moderation AI Service",
    description="High-performance multi-tier toxicity and image moderation microservice powered by PyTorch and FastAPI."
)

# Mount the FastAPI app onto Gradio
app = gr.mount_gradio_app(fastapi_app, demo, path="/")

if __name__ == "__main__":
    uvicorn.run(app, host="0.0.0.0", port=7860)

