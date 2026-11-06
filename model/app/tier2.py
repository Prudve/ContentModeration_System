import os
import time
from pathlib import Path
import torch
from transformers import AutoModelForSequenceClassification, AutoTokenizer, pipeline

# 1. Hardware Definition: CUDA -> Apple MPS -> CPU
def get_optimal_device() -> torch.device:
    if torch.cuda.is_available():
        return torch.device("cuda")
    if hasattr(torch.backends, "mps") and torch.backends.mps.is_available():
        return torch.device("mps")
    return torch.device("cpu")

device = get_optimal_device()
torch.set_num_threads(4)

MODEL_DIR = Path(__file__).resolve().parent.parent

# Check for model weights; if missing in cloud deployment, auto-download from URL if configured
safetensors_file = MODEL_DIR / "model.safetensors"
if not safetensors_file.exists():
    weights_url = os.getenv("MODEL_WEIGHTS_URL")
    if weights_url:
        import urllib.request
        print(f"[Tier2] Downloading model weights from {weights_url} ...")
        urllib.request.urlretrieve(weights_url, str(safetensors_file))
        print("[Tier2] Download complete!")

tokenizer = AutoTokenizer.from_pretrained(MODEL_DIR)

# 2. Push Toxicity Model to optimal device
model = AutoModelForSequenceClassification.from_pretrained(MODEL_DIR).to(device)
model.eval()

# 3. Push Sentiment Pipeline to optimal device
sentiment_device = 0 if device.type == "cuda" else ("mps" if device.type == "mps" else -1)
sentiment_analyzer = pipeline(
    "sentiment-analysis",
    model="cardiffnlp/twitter-roberta-base-sentiment-latest",
    top_k=3,
    device=sentiment_device
)

LABEL_ORDER = ['toxic', 'severe_toxic', 'obscene', 'threat', 'insult', 'identity_hate']

def evaluate_tier2(text: str) -> tuple[dict, dict, int]:
    t_start = time.time()

    # 4. Push Input Tensors to GPU
    inputs = tokenizer(text, return_tensors="pt", truncation=True, max_length=128).to(device)
    
    with torch.no_grad():
        logits = model(**inputs).logits
        probs = torch.sigmoid(logits).squeeze().tolist()

    if not isinstance(probs, list):
        probs = [probs]

    all_scores = {label: round(float(prob), 4) for label, prob in zip(LABEL_ORDER, probs)}
    
    scores = {
        label: all_scores[label]
        for label in ['toxic', 'threat', 'insult', 'identity_hate']
    }

    raw_sentiment = sentiment_analyzer(text)[0]
    sentiment = {
        item['label'].lower(): round(float(item['score']), 4)
        for item in raw_sentiment
    }

    latency_ms = int((time.time() - t_start) * 1000)
    return scores, sentiment, latency_ms