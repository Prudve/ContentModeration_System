import time
from pathlib import Path
import torch
from transformers import AutoModelForSequenceClassification, AutoTokenizer, AutoConfig, pipeline

# 1. Hardware Definition
device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
torch.set_num_threads(4)

MODEL_DIR = Path(__file__).resolve().parent.parent

tokenizer = AutoTokenizer.from_pretrained(MODEL_DIR)

# 2. Push Toxicity Model to GPU
weights_file = MODEL_DIR / "model.safetensors"
bin_file = MODEL_DIR / "pytorch_model.bin"

if weights_file.exists() or bin_file.exists():
    model = AutoModelForSequenceClassification.from_pretrained(MODEL_DIR).to(device)
else:
    print("\n" + "="*70)
    print("[NOTICE] 'model/model.safetensors' not found in model/ directory.")
    print("[NOTICE] Initializing model architecture from model/config.json for testing.")
    print("[NOTICE] To use fine-tuned weights, place 'model.safetensors' in the model/ directory.")
    print("="*70 + "\n")
    config = AutoConfig.from_pretrained(MODEL_DIR)
    model = AutoModelForSequenceClassification.from_config(config).to(device)
    if hasattr(model, 'classifier') and hasattr(model.classifier, 'out_proj'):
        model.classifier.out_proj.bias.data.fill_(-4.0)

model.eval()

# 3. Push Sentiment Pipeline to GPU (device=0 maps to the first CUDA device)
sentiment_analyzer = pipeline(
    "sentiment-analysis",
    model="cardiffnlp/twitter-roberta-base-sentiment-latest",
    top_k=3,
    device=0 if torch.cuda.is_available() else -1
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

    # If running in fallback mode without fine-tuned weights, leverage the trained sentiment model
    if not (weights_file.exists() or bin_file.exists()):
        neg = sentiment.get("negative", 0.0)
        if neg >= 0.60:
            scores["toxic"] = max(scores.get("toxic", 0.0), round(neg, 4))

    latency_ms = int((time.time() - t_start) * 1000)
    return scores, sentiment, latency_ms