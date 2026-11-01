
import os
import time

from app.normalize import normalize_text
from app.ocr import extract_text_from_image
from app.ocr_enhanced import extract_ocr_details
from app.tier1 import check_tier1
from app.tier2 import evaluate_tier2
from app.image_classifier import classify_image_bytes
from app.phishing_layout import analyze_phishing_layout


# Thresholds
THRESHOLDS = {
    "toxic": {"block": 0.99, "review": 0.50},
    "threat": {"block": 0.950, "review": 0.50},
    "insult": {"block": 0.944, "review": 0.50},
    "identity_hate": {"block": 0.950, "review": 0.50},
}

# Image rules
PHISHING_REVIEW_THRESHOLD = 0.50
LOW_OCR_CONFIDENCE_THRESHOLD = 0.50
SCAM_PHRASES = (
    "guaranteed profit",
    "guaranteed returns",
    "send your otp",
    "share your password",
    "pay verification fee",
    "transfer money to claim",
    "pay to receive your prize",
    "sweepstakes",
    "super sweepstakes",
    "winner of",
    "chance to win",
    "supermarket of your choice",
    "enter your email",
)

# OCR mode
USE_ENHANCED_OCR = os.getenv("USE_ENHANCED_OCR", "0") == "1"


def moderate(text: str, image_bytes: bytes | None = None) -> dict:
    latencies = {}
    image_scores = None
    image_class = None
    image_confidence = None
    ocr_text = None
    ocr_details = None
    layout_evidence = None

    def response(
        decision,
        tier,
        reasons,
        scores=None,
        sentiment=None,
        normalized_text="",
        flags=None,
    ):
        # Extract up to 3 most influential text tokens/triggers to aid human moderation
        tokens = []
        if flags:
            for f in flags:
                if "matched_phrases" in f:
                    tokens.extend(f["matched_phrases"])
                elif "category" in f and ":" in str(f.get("category", "")):
                    tokens.append(str(f["category"]).split(":", 1)[1])
        if not tokens and reasons:
            for r in reasons:
                if ":" in r:
                    tokens.append(r.split(":", 1)[0])
                else:
                    tokens.append(r)
        if not tokens and normalized_text:
            words = [w for w in normalized_text.split() if len(w) > 3]
            tokens.extend(words[:3])
        seen = set()
        explanatory_indicators = [t for t in tokens if not (t in seen or seen.add(t))][:3]

        return {
            "decision": decision,
            "tier": tier,
            "reasons": reasons,
            "explanatory_indicators": explanatory_indicators,
            "scores": scores if scores is not None else {},
            "sentiment": sentiment if sentiment is not None else {},
            "original_text": text,
            "normalized_text": normalized_text,
            "ocr_text": ocr_text,
            "ocr_confidence": ocr_details.get("confidence") if ocr_details else None,
            "ocr_variant": ocr_details.get("variant") if ocr_details else None,
            "ocr_boxes": ocr_details.get("boxes", []) if ocr_details else [],
            "ocr_errors": ocr_details.get("errors", []) if ocr_details else [],
            "image_scores": image_scores,
            "image_class": image_class,
            "image_confidence": image_confidence,
            "layout_evidence": layout_evidence,
            "flags": flags if flags is not None else [],
            "latency_ms": latencies,
        }

    # Image analysis
    if image_bytes is not None:
        started = time.perf_counter()
        try:
            layout_evidence = analyze_phishing_layout(image_bytes)
        except Exception:
            layout_evidence = {"error": "layout_analysis_failed"}
        latencies["phishing_layout"] = int(
            (time.perf_counter() - started) * 1000
        )

        started = time.perf_counter()
        try:
            image_scores = classify_image_bytes(image_bytes)
            if not image_scores:
                raise ValueError("Image classifier returned no scores")
            image_class = max(image_scores, key=image_scores.get)
            image_confidence = float(image_scores[image_class])
        except Exception:
            latencies["image_classifier"] = int(
                (time.perf_counter() - started) * 1000
            )
            return response(
                "review",
                "image",
                ["image_classifier_failed"],
                flags=[{
                    "source": "image_model",
                    "category": "classifier_failed",
                    "score": None,
                    "action": "review",
                }],
            )
        latencies["image_classifier"] = int(
            (time.perf_counter() - started) * 1000
        )

    # Phishing detection
    image_flags = []
    if image_scores is not None:
        phishing_score = float(image_scores.get("phishing_ui", 0.0))
        has_input_fields = bool(layout_evidence and layout_evidence.get("possible_input_fields", 0) > 0)
        if phishing_score >= PHISHING_REVIEW_THRESHOLD or (
            phishing_score >= 0.30 and has_input_fields and image_class == "phishing_ui"
        ):
            image_flags.append({
                "source": "image_model",
                "category": "phishing_ui",
                "score": round(phishing_score, 4),
                "action": "review",
            })

    # OCR processing
    if image_bytes is not None:
        started = time.perf_counter()
        try:
            if USE_ENHANCED_OCR:
                ocr_details = extract_ocr_details(image_bytes)
                if ocr_details.get("ocr_failed", False):
                    raise RuntimeError("All OCR variants failed")
                ocr_text = ocr_details.get("text") or None
            else:
                ocr_text = extract_text_from_image(image_bytes)
        except Exception:
            latencies["ocr"] = int((time.perf_counter() - started) * 1000)
            return response(
                "review",
                "image",
                ["ocr_failed"],
                flags=image_flags + [{
                    "source": "ocr",
                    "category": "ocr_failed",
                    "score": None,
                    "action": "review",
                }],
            )
        latencies["ocr"] = int((time.perf_counter() - started) * 1000)
    else:
        latencies["ocr"] = 0

    # Image fallback
    if image_bytes is not None and not ocr_text:
        if image_class == "other_clean" and image_confidence >= 0.90:
            return response("allow", "image_only", ["no_readable_text"])

        flags = image_flags or [{
            "source": "image_model",
            "category": image_class,
            "score": round(image_confidence, 4),
            "action": "review",
        }]
        return response(
            "review",
            "image_only",
            ["no_readable_text", f"visual_class:{image_class}"],
            flags=flags,
        )

    # Text normalization
    started = time.perf_counter()
    text_to_analyze = ocr_text if image_bytes is not None else text
    normalized_text = normalize_text(text_to_analyze)
    latencies["normalize"] = int((time.perf_counter() - started) * 1000)

    # Fusion checks
    fusion_flags = []
    fusion_reasons = []

    if image_bytes is not None:
        # Scam detection
        if normalized_text:
            matches = [
                phrase for phrase in SCAM_PHRASES
                if phrase in normalized_text.lower()
            ]
            if matches:
                category = "suspected_scam_flyer" if image_class == "promo_flyer" else "suspected_scam_image"
                reason = "promo_flyer_with_scam_text" if image_class == "promo_flyer" else "image_with_scam_text"
                is_hard_scam = any(
                    p in normalized_text.lower()
                    for p in (
                        "sweepstakes", "super sweepstakes", "big winner of",
                        "pay to receive your prize", "transfer money to claim", "guaranteed profit"
                    )
                )
                fusion_flags.append({
                    "source": "fusion",
                    "category": category,
                    "score": round(image_confidence, 4) if image_confidence is not None else 0.0,
                    "matched_phrases": matches,
                    "action": "block" if is_hard_scam else "review",
                })
                fusion_reasons.append(reason)

        # OCR confidence
        if ocr_text and ocr_details:
            confidence = ocr_details.get("confidence")
            if (
                confidence is not None
                and float(confidence) < LOW_OCR_CONFIDENCE_THRESHOLD
                and image_class != "other_clean"
            ):
                fusion_flags.append({
                    "source": "fusion",
                    "category": "low_ocr_confidence",
                    "score": round(float(confidence), 4),
                    "image_category": image_class,
                    "image_score": round(image_confidence, 4),
                    "action": "review",
                })
                fusion_reasons.append("ocr_text_uncertain")

    combined_image_flags = image_flags + fusion_flags
    image_reasons = (
        ["suspicious_phishing_image"] if image_flags else []
    ) + fusion_reasons

    # Tier 1
    started = time.perf_counter()
    tier1_decision, tier1_reason = check_tier1(normalized_text)
    latencies["tier1"] = int((time.perf_counter() - started) * 1000)

    if tier1_decision:
        flags = [{
            "source": "tier1_regex",
            "category": tier1_reason,
            "score": None,
            "action": tier1_decision,
        }] + combined_image_flags
        reasons = [tier1_reason] + image_reasons
        decision = tier1_decision
        if decision == "allow" and combined_image_flags:
            decision = "review"
        return response(
            decision,
            "fusion" if combined_image_flags else 1,
            reasons,
            normalized_text=normalized_text,
            flags=flags,
        )

    # Tier 2
    started = time.perf_counter()
    try:
        scores, sentiment, tier2_latency = evaluate_tier2(normalized_text)
        latencies["tier2"] = tier2_latency
    except Exception:
        latencies["tier2"] = int((time.perf_counter() - started) * 1000)
        return response(
            "review",
            "text_model",
            ["text_model_failed"] + image_reasons,
            normalized_text=normalized_text,
            flags=combined_image_flags + [{
                "source": "text_model",
                "category": "text_model_failed",
                "score": None,
                "action": "review",
            }],
        )

    decision = "allow"
    reasons = []
    flags = []

    for label, value in scores.items():
        if label not in THRESHOLDS:
            continue
        score = float(value)
        if score >= THRESHOLDS[label]["block"]:
            action = "block"
            decision = "block"
        elif score >= THRESHOLDS[label]["review"]:
            action = "review"
            if decision != "block":
                decision = "review"
        else:
            continue

        flags.append({
            "source": "text_model",
            "category": label,
            "score": round(score, 4),
            "action": action,
        })
        reasons.append(f"{label}:{score:.4f}")

    # Meme fusion
    if image_bytes is not None and image_class == "meme":
        flagged_text = [
            (label, float(value))
            for label, value in scores.items()
            if label in THRESHOLDS
            and float(value) >= THRESHOLDS[label]["review"]
        ]
        if flagged_text:
            top_label, top_score = max(flagged_text, key=lambda item: item[1])
            meme_action = (
                "block" if top_score >= THRESHOLDS[top_label]["block"]
                else "review"
            )
            flags.append({
                "source": "fusion",
                "category": "meme_with_harmful_text",
                "score": round(top_score, 4),
                "text_category": top_label,
                "image_score": round(image_confidence, 4),
                "ocr_confidence": (
                    round(float(ocr_details["confidence"]), 4)
                    if ocr_details and ocr_details.get("confidence") is not None
                    else None
                ),
                "action": meme_action,
            })
            reasons.append("meme_with_flagged_ocr_text")

    # Final fusion
    flags.extend(combined_image_flags)
    reasons.extend(image_reasons)
    if any(f.get("action") == "block" for f in combined_image_flags):
        decision = "block"
    elif combined_image_flags and decision == "allow":
        decision = "review"

    return response(
        decision,
        "fusion" if combined_image_flags else (2 if flags else None),
        reasons,
        scores=scores,
        sentiment=sentiment,
        normalized_text=normalized_text,
        flags=flags,
    )
