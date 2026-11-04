import io
import os
import re
import time
from PIL import Image

from app.normalize import normalize_text
from app.ocr import extract_text_from_image
from app.ocr_enhanced import extract_ocr_details
from app.tier1 import check_tier1
from app.tier2 import evaluate_tier2

try:
    from image_model.predict import classify as classify_image, load_model as load_image_model
    _image_model, _image_classes = load_image_model()
except Exception:
    _image_model, _image_classes = None, None

try:
    from app.phishing_layout import analyze_phishing_layout
except Exception:
    analyze_phishing_layout = None


# ==============================================================================
# Context-Driven Dynamic Thresholds
# ==============================================================================
# Different community environments require tailored sensitivity:
#  - Academic: Zero tolerance for harassment, toxicity, or hostility. Strict review.
#  - Standard: The calibrated baseline community moderation.
#  - Friendly: Relaxed thresholds for casual banter, gaming slang, and mild sarcasm.
# ==============================================================================

CONTEXT_THRESHOLDS = {
    "academic": {
        "id": "academic",
        "name": "Academic (Strict)",
        "badge": "🎓 Academic",
        "description": "Zero tolerance for toxicity, insults, or harassment. Optimized for educational, formal, and professional environments.",
        "thresholds": {
            "toxic": {"block": 0.850, "review": 0.350},
            "threat": {"block": 0.800, "review": 0.300},
            "insult": {"block": 0.800, "review": 0.300},
            "identity_hate": {"block": 0.800, "review": 0.300},
        },
    },
    "standard": {
        "id": "standard",
        "name": "Standard (Balanced)",
        "badge": "🛡️ Standard",
        "description": "Calibrated community baseline balancing open conversation with protection against severe harassment, threats, and hate speech.",
        "thresholds": {
            "toxic": {"block": 0.990, "review": 0.500},
            "threat": {"block": 0.950, "review": 0.500},
            "insult": {"block": 0.944, "review": 0.500},
            "identity_hate": {"block": 0.950, "review": 0.500},
        },
    },
    "friendly": {
        "id": "friendly",
        "name": "Friendly (Relaxed)",
        "badge": "☕ Friendly",
        "description": "Relaxed thresholds allowing casual banter, friendly sarcasm, and gaming slang while firmly blocking severe harms.",
        "thresholds": {
            "toxic": {"block": 0.999, "review": 0.985},
            "threat": {"block": 0.985, "review": 0.750},
            "insult": {"block": 0.990, "review": 0.975},
            "identity_hate": {"block": 0.975, "review": 0.700},
        },
    },
}

DEFAULT_CONTEXT = "standard"
_active_context = DEFAULT_CONTEXT


def get_active_context() -> str:
    """Return the currently active global moderation context ID."""
    return _active_context


def set_active_context(context_id: str) -> str:
    """Dynamically update the active moderation context across all categories."""
    global _active_context
    cid = (context_id or "").strip().lower()
    if cid in CONTEXT_THRESHOLDS:
        _active_context = cid
        return _active_context
    raise ValueError(f"Unknown context: '{context_id}'. Available: {list(CONTEXT_THRESHOLDS.keys())}")


# Backward-compatible baseline threshold pointer (standard mode)
THRESHOLDS = CONTEXT_THRESHOLDS["standard"]["thresholds"]

# Scam phrases for text filtering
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
    "you have won",
    "you've won",
    "congratulations",
    "congrats",
    "pay shipping",
    "visit our sponsors",
    "iphone 15",
    "courier service",
    "claim your prize",
    "click on ok",
    "delivered within",
    "winner",
)

# Casual banter words permitted under friendly context
CASUAL_BANTER_WORDS = (
    "shit", "shitty", "bullshit", "bastard", "bastards", "crap", "crappy", "damn", "dammit",
    "ass", "asshole", "badass", "piss", "pissed", "hell", "dick", "bitch", "wtf",
    "fuck", "fucking", "fucked", "fucker", "fucks",
    "stfu", "omg", "sucks", "screw", "screw this", "freaking", "bloody"
)

# OCR mode
USE_ENHANCED_OCR = os.getenv("USE_ENHANCED_OCR", "0") == "1"

# Review confident promotional classifications, even if the text is benign.
# A promotional image is not necessarily fraudulent, so do not auto-block it.
PROMO_FLYER_REVIEW_THRESHOLD = 0.50


def image_model_version():
    return os.getenv("IMAGE_MODEL_VERSION", "mobilenetv3-v3") if _image_model is not None else None


def contains_crypto_giveaway(text):
    """Require both a cryptocurrency reference and giveaway language."""
    return (bool(re.search(r"\b(?:crypto|cryptocurrency|bitcoin|btc|ethereum|eth)\b", text, re.I))
            and bool(re.search(r"\b(?:giveaway|giveaways|prize|win|winning)\b", text, re.I)))


def moderate(text: str = "", image_bytes: bytes | None = None, context: str | None = None) -> dict:
    """
    Multi-tier content moderation pipeline.
    
    Image Processing Policy:
      - Classify images with V3 and inspect visual layout cues with OpenCV.
      - Review confident promotional flyers and phishing-like images.
      - Evaluate OCR text with neural toxicity and scam rules when available.
      - Informational banner/form observations do not cause review by themselves.
    
    Context-Driven Thresholds:
      - 'academic': Strict thresholds for professional and academic spaces.
      - 'standard': Balanced calibrated baseline community thresholds.
      - 'friendly': Relaxed thresholds permitting casual banter while blocking abuse.
    """
    latencies = {}
    ocr_text = None
    ocr_details = None
    image_scores = None
    image_class = None
    image_confidence = None
    layout_evidence = None
    observation_flags = []  # Informational CV findings; never trigger review alone.
    has_image = image_bytes is not None

    # Resolve active moderation context
    ctx_key = (context or "").strip().lower()
    if ctx_key not in CONTEXT_THRESHOLDS:
        ctx_key = get_active_context()
    ctx_info = CONTEXT_THRESHOLDS[ctx_key]
    active_thresh = ctx_info["thresholds"]

    def response(
        decision,
        tier,
        reasons,
        scores=None,
        sentiment=None,
        normalized_text="",
        flags=None,
    ):
        # Preserve informative visual observations without allowing them to change the decision.
        flags = observation_flags + (list(flags) if flags is not None else [])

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

        # Calculate a unified decision confidence score
        if decision in ("block", "review"):
            candidate_scores = []
            if scores:
                for cat, val in scores.items():
                    if val is not None and float(val) > 0.0:
                        candidate_scores.append(float(val))
            if flags:
                for f in flags:
                    if f.get("score") is not None:
                        candidate_scores.append(float(f["score"]))
            if image_confidence is not None:
                candidate_scores.append(float(image_confidence))
            confidence = max(candidate_scores) if candidate_scores else (0.99 if decision == "block" else 0.85)
        else:
            # Clean / allowed decision confidence
            if ctx_key == "friendly" and any(w in (normalized_text or "").lower() for w in CASUAL_BANTER_WORDS):
                confidence = 0.98
            else:
                max_risk = max((float(v) for v in scores.values() if v is not None), default=0.0) if scores else 0.0
                confidence = round(1.0 - max_risk, 4) if max_risk < 1.0 else 0.99
        confidence = round(float(confidence), 4)

        # Format tier label cleanly so it never displays as "clean" on violations
        if decision == "allow":
            tier_label = "clean"
        elif tier == 1 or tier == "1":
            tier_label = "Tier 1 (Fast-Path Regex)"
        elif tier == 2 or tier == "2":
            tier_label = "Tier 2 (Neural Model)"
        elif tier in ("image_ocr", "image", "fusion") or has_image:
            tier_label = "Tier 3 (Image & OCR)"
        elif not tier or tier == "clean":
            tier_label = "Tier 2 (Neural Model)"
        else:
            tier_label = str(tier)

        return {
            "decision": decision,
            "tier": tier_label,
            "confidence": confidence,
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
            "context": ctx_key,
            "context_info": {
                "id": ctx_key,
                "name": ctx_info["name"],
                "badge": ctx_info["badge"],
                "thresholds": active_thresh,
            },
        }

    # =========================================================================
    # Step 1: Image Processing via OCR & Visual Classification
    # =========================================================================
    image_flags = []
    image_reasons = []

    if image_bytes is not None:
        started = time.perf_counter()

        # Visual classifier inference
        if _image_model is not None and _image_classes:
            try:
                scores_dict = classify_image(io.BytesIO(image_bytes), _image_model, _image_classes)
                if scores_dict:
                    image_scores = scores_dict
                    image_class = max(scores_dict, key=scores_dict.get)
                    image_confidence = float(scores_dict[image_class])
            except Exception:
                pass

        # Evaluate form-like layouts and prominent colored banners separately.
        # Both are visual clues, not proof of fraud.
        if analyze_phishing_layout is not None:
            try:
                layout_evidence = analyze_phishing_layout(image_bytes)
                if layout_evidence.get("has_form_layout"):
                    observation_flags.append({
                        "source": "opencv_layout",
                        "category": "form_layout_detected",
                        "score": None,
                        "action": "info",
                    })
                if layout_evidence.get("has_colored_banner"):
                    observation_flags.append({
                        "source": "opencv_layout",
                        "category": "colored_banner_detected",
                        "score": None,
                        "action": "info",
                    })
            except Exception:
                # None means not evaluated. Do not report 'not detected' on failure.
                layout_evidence = None

        # Check visual phishing signals
        if image_scores:
            p_score = float(image_scores.get("phishing_ui", 0.0))
            has_input_fields = bool(layout_evidence and layout_evidence.get("possible_input_fields", 0) > 0)
            has_form_layout = bool(layout_evidence and layout_evidence.get("has_form_layout", False))
            if p_score >= 0.50 or (p_score >= 0.28 and (has_input_fields or has_form_layout)):
                image_flags.append({
                    "source": "image_model",
                    "category": "phishing_ui",
                    "score": round(p_score, 4),
                    "action": "block" if p_score >= 0.60 or has_form_layout else "review",
                })
                image_reasons.append("phishing_ui_detected")

            # A promotional classification is a review trigger even when OCR misses text.
            promo_score = float(image_scores.get("promo_flyer", 0.0))
            if image_class == "promo_flyer" and promo_score >= PROMO_FLYER_REVIEW_THRESHOLD:
                image_flags.append({
                    "source": "image_model",
                    "category": "promo_flyer",
                    "score": round(promo_score, 4),
                    "action": "review",
                })
                image_reasons.append("promotional_flyer_detected")

        # OCR text extraction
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
                "Tier 3 (Image & OCR)",
                ["ocr_failed"] + image_reasons,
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

    # Determine text to moderate
    has_image = image_bytes is not None
    has_ocr_text = bool(ocr_text and ocr_text.strip())
    raw_user_text = (text or "").strip()
    is_placeholder = raw_user_text in ("", "[Image Uploaded]")

    if has_image and not has_ocr_text:
        # Image contains no embedded text
        if not is_placeholder:
            text_to_analyze = raw_user_text
        else:
            if image_flags:
                decision = "block" if any(f.get("action") == "block" for f in image_flags) else "review"
                return response(decision, "Tier 3 (Image & OCR)", image_reasons, flags=image_flags)
            return response("allow", "clean", ["no_text_detected"])
    elif has_image and has_ocr_text:
        # Image contains text extracted via OCR
        if not is_placeholder:
            text_to_analyze = f"{raw_user_text}\n{ocr_text.strip()}"
        else:
            text_to_analyze = ocr_text.strip()
    else:
        text_to_analyze = raw_user_text

    # Empty content check
    if not text_to_analyze:
        if image_flags:
            decision = "block" if any(f.get("action") == "block" for f in image_flags) else "review"
            return response(decision, "Tier 3 (Image & OCR)", image_reasons, flags=image_flags)
        return response("allow", "clean", ["empty_content"])

    # =========================================================================
    # Step 2: Text Normalization
    # =========================================================================
    started = time.perf_counter()
    normalized_text = normalize_text(text_to_analyze)
    latencies["normalize"] = int((time.perf_counter() - started) * 1000)

    # Text-based scam & fraud detection
    text_flags = list(image_flags)
    text_reasons = list(image_reasons)
    if normalized_text:
        matches = [
            phrase for phrase in SCAM_PHRASES
            if phrase in normalized_text.lower()
        ]
        is_hard_scam = any(
            p in normalized_text.lower()
            for p in (
                "sweepstakes", "super sweepstakes", "big winner of", "you have won",
                "pay to receive your prize", "transfer money to claim", "guaranteed profit",
                "pay $5.95 shipping", "pay shipping", "visit our sponsors", "iphone 15 pro",
                "apple iphone"
            )
        )
        crypto_giveaway = contains_crypto_giveaway(normalized_text)
        if crypto_giveaway:
            text_flags.append({
                "source": "text_rules",
                "category": "crypto_giveaway",
                "score": None,  # Rule match, not a calibrated model confidence.
                "matched_phrases": ["crypto + giveaway"],
                "action": "review",
            })
            text_reasons.append("crypto_giveaway_language_detected")

        if matches or is_hard_scam:
            category = "suspected_scam_flyer" if (image_class in ("promo_flyer", "phishing_ui", "meme") or has_image) else "suspected_scam_text"
            text_flags.append({
                "source": "text_rules",
                "category": category,
                "score": 0.99 if is_hard_scam else 0.70,
                "matched_phrases": matches,
                "action": "block" if is_hard_scam else "review",
            })
            text_reasons.append("scam_phrase_detected")

    # =========================================================================
    # Step 3: Tier 1 Regex Fast-Path Evaluation
    # =========================================================================
    started = time.perf_counter()
    tier1_decision, tier1_reason = check_tier1(normalized_text)
    latencies["tier1"] = int((time.perf_counter() - started) * 1000)

    if tier1_decision:
        flags = text_flags + [{
            "source": "tier1_regex",
            "category": tier1_reason,
            "score": 0.99 if tier1_decision == "block" else 0.85,
            "action": tier1_decision,
        }]
        reasons = [tier1_reason] + text_reasons
        decision = tier1_decision
        if any(f.get("action") == "block" for f in text_flags):
            decision = "block"
        elif any(f.get("action") == "review" for f in text_flags) and decision == "allow":
            decision = "review"

        return response(
            decision,
            "Tier 3 (Image & OCR)" if has_image else "Tier 1 (Fast-Path Regex)",
            reasons,
            normalized_text=normalized_text,
            flags=flags,
        )

    # =========================================================================
    # Step 4: Tier 2 RoBERTa Neural Model Evaluation with Dynamic Context Thresholds
    # =========================================================================
    started = time.perf_counter()
    try:
        scores, sentiment, tier2_latency = evaluate_tier2(normalized_text)
        latencies["tier2"] = tier2_latency
    except Exception:
        latencies["tier2"] = int((time.perf_counter() - started) * 1000)
        return response(
            "review",
            "Tier 2 (Neural Model)",
            ["text_model_failed"] + text_reasons,
            normalized_text=normalized_text,
            flags=text_flags + [{
                "source": "text_model",
                "category": "text_model_failed",
                "score": None,
                "action": "review",
            }],
        )

    decision = "allow"
    reasons = list(text_reasons)
    flags = list(text_flags)

    # Apply dynamic context thresholds
    for label, value in scores.items():
        if label not in active_thresh:
            continue
        score = float(value)
        block_threshold = active_thresh[label]["block"]
        review_threshold = active_thresh[label]["review"]

        if score >= block_threshold:
            action = "block"
            decision = "block"
        elif score >= review_threshold:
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
            "context": ctx_key,
        })
        reasons.append(f"{label}:{score:.4f}")

    # Check for hard scam / image flags override
    if any(f.get("action") == "block" for f in text_flags):
        decision = "block"
    elif any(f.get("action") == "review" for f in text_flags) and decision == "allow":
        decision = "review"

    # Friendly context casual banter allowance:
    # Casual profanity/slang in friendly context should not be held or blocked unless genuine threat or identity hate is present
    if ctx_key == "friendly":
        words_in_text = set(re.findall(r"\b[a-zA-Z']+\b", normalized_text.lower()))
        is_banter = bool(words_in_text & set(CASUAL_BANTER_WORDS)) or any(
            b in normalized_text.lower() for b in ("bullshit", "you bastard", "what the shit", "this is bullshit")
        )
        threat_score = float(scores.get("threat", 0.0))
        hate_score = float(scores.get("identity_hate", 0.0))
        # If no severe threat or identity hate, allow casual banter
        if is_banter and threat_score < 0.75 and hate_score < 0.70:
            has_severe_violations = any(r.startswith("threat:") or r.startswith("identity_hate:") for r in reasons)
            if not has_severe_violations:
                decision = "allow"
                reasons = []
                flags = []

    tier_resolved = "clean" if decision == "allow" else ("Tier 3 (Image & OCR)" if has_image else "Tier 2 (Neural Model)")

    return response(
        decision,
        tier_resolved,
        reasons,
        scores=scores,
        sentiment=sentiment,
        normalized_text=normalized_text,
        flags=flags,
    )
