import time
from app.normalize import normalize_text
from app.ocr import extract_text_from_image
from app.tier1 import check_tier1
from app.tier2 import evaluate_tier2

# Thresholds: aligned with ConMod policy matrix (Toxic reject >= 0.99, review >= 0.50)
THRESHOLDS = {
    "toxic": {"block": 0.99, "review": 0.50},
    "threat": {"block": 0.950, "review": 0.50},
    "insult": {"block": 0.944, "review": 0.50},
    "identity_hate": {"block": 0.950, "review": 0.50},
}


def moderate(text: str, image_bytes: bytes | None = None) -> dict:
    latencies = {}

    # 1. OCR Processing
    ocr_text = None
    t0 = time.time()
    if image_bytes:
        ocr_text = extract_text_from_image(image_bytes)
    latencies["ocr"] = int((time.time() - t0) * 1000) if image_bytes else 0

    # 2. Text Normalization
    t1 = time.time()
    text_to_analyze = text
    if ocr_text:
        text_to_analyze = f"{text} {ocr_text}".strip()

    normalized_text = normalize_text(text_to_analyze)
    latencies["normalize"] = int((time.time() - t1) * 1000)

    # 3. Tier 1 Fast Path
    t2 = time.time()
    tier1_decision, tier1_reason = check_tier1(normalized_text)
    latencies["tier1"] = int((time.time() - t2) * 1000)

    # Exit early if Tier 1 catches a hard violation
    if tier1_decision:
        return {
            "decision": tier1_decision,
            "tier": 1,
            "reasons": [tier1_reason],
            "scores": {},
            "sentiment": {},
            "original_text": text,
            "normalized_text": normalized_text,
            "ocr_text": ocr_text,
            "latency_ms": latencies,
        }

    # 4. Tier 2 Semantic Path
    scores, sentiment, t2_latency = evaluate_tier2(normalized_text)
    latencies["tier2"] = t2_latency

    decision = "allow"
    reasons = []

    for label, score in scores.items():
        if score >= THRESHOLDS[label]["block"]:
            decision = "block"
            reasons.append(f"{label}:{score}")
        elif score >= THRESHOLDS[label]["review"] and decision != "block":
            decision = "review"
            reasons.append(f"{label}:{score}")

    return {
        "decision": decision,
        "tier": 2 if reasons else None,
        "reasons": reasons,
        "scores": scores,
        "sentiment": sentiment,
        "original_text": text,
        "normalized_text": normalized_text,
        "ocr_text": ocr_text,
        "latency_ms": latencies,
    }