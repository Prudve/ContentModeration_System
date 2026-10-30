"""Enhanced OCR with fast and full-scan modes."""

import io
import os
import time

import cv2
import numpy as np
from PIL import Image

from app.ocr import reader

MAX_IMAGE_BYTES = 5 * 1024 * 1024
MAX_PIXELS = 20_000_000
MAX_SIDE = 1200
FAST_MIN_CHARS = 40
FAST_MIN_CONFIDENCE = 0.80


def _get_boxes(detected, scale):
    boxes = []
    for points, text, confidence in detected:
        text = str(text).strip()
        confidence = float(confidence)
        if not text or confidence < 0.40:
            continue
        boxes.append({
            "text": text,
            "confidence": round(confidence, 4),
            "bbox": [
                [round(float(x) / scale, 1), round(float(y) / scale, 1)]
                for x, y in points
            ],
        })
    return boxes


def _summarize(boxes):
    count = sum(len(box["text"]) for box in boxes)
    confidence = (
        sum(box["confidence"] * len(box["text"]) for box in boxes) / count
        if count else 0.0
    )
    return {
        "text": " ".join(box["text"] for box in boxes),
        "confidence": round(confidence, 4),
        "char_count": count,
        "quality": confidence * min(1.0, count / 35.0),
        "boxes": boxes,
    }


def extract_ocr_details(image_bytes: bytes) -> dict:
    """Return OCR text, confidence, original-coordinate boxes and timing.

    Fast mode runs one OCR pass, adding a thresholded pass only if needed.
    Set OCR_FULL_SCAN=1 to evaluate all six original preprocessing variants.
    """
    if not image_bytes or len(image_bytes) > MAX_IMAGE_BYTES:
        raise ValueError("Image must contain bytes and be no larger than 5 MB")

    started = time.perf_counter()
    try:
        with Image.open(io.BytesIO(image_bytes)) as image:
            if image.format not in ("JPEG", "PNG"):
                raise ValueError("Only JPEG and PNG images are supported")
            width, height = image.size
            if width * height > MAX_PIXELS:
                raise ValueError("Image dimensions are too large")
            rgb = np.asarray(image.convert("RGB"))
    except (OSError, ValueError) as exc:
        raise ValueError(f"Invalid image: {exc}") from exc

    downscale = min(1.0, MAX_SIDE / max(height, width))
    if downscale < 1.0:
        rgb = cv2.resize(
            rgb, None, fx=downscale, fy=downscale,
            interpolation=cv2.INTER_AREA,
        )

    full_scan = os.getenv("OCR_FULL_SCAN", "0") == "1"
    errors = []
    variant_results = []
    best = None
    attempted = 0

    def scan(name, pixels, scale):
        nonlocal best, attempted
        attempted += 1
        try:
            detected = reader.readtext(pixels, detail=1, paragraph=False)
        except Exception as exc:
            errors.append({"variant": name, "error": str(exc)})
            return None

        summary = _summarize(_get_boxes(detected, scale))
        variant_results.append({
            "variant": name,
            "confidence": summary["confidence"],
            "text": summary["text"],
        })
        if best is None or summary["quality"] > best["quality"]:
            best = {**summary, "variant": name}
        return summary

    original = scan("original", rgb, downscale)

    # Skip extra OCR when text is already readable.
    good_enough = (
        original is not None
        and original["char_count"] >= FAST_MIN_CHARS
        and original["confidence"] >= FAST_MIN_CONFIDENCE
    )

    if full_scan:
        gray = cv2.cvtColor(rgb, cv2.COLOR_RGB2GRAY)
        up = 1.5
        enlarged = cv2.resize(
            gray, None, fx=up, fy=up, interpolation=cv2.INTER_CUBIC
        )
        clahe = cv2.createCLAHE(clipLimit=2.0, tileGridSize=(8, 8))
        contrast = clahe.apply(enlarged)
        _, threshold = cv2.threshold(
            contrast, 0, 255, cv2.THRESH_BINARY + cv2.THRESH_OTSU
        )
        variants = [
            ("grayscale", gray, downscale),
            ("enlarged", enlarged, downscale * up),
            ("contrast", contrast, downscale * up),
            ("threshold", threshold, downscale * up),
            ("inverted", cv2.bitwise_not(threshold), downscale * up),
        ]
        for name, pixels, scale in variants:
            scan(name, pixels, scale)
    elif not good_enough:
        # One inexpensive fallback instead of five additional OCR passes.
        gray = cv2.cvtColor(rgb, cv2.COLOR_RGB2GRAY)
        clahe = cv2.createCLAHE(clipLimit=2.0, tileGridSize=(8, 8))
        contrast = clahe.apply(gray)
        _, threshold = cv2.threshold(
            contrast, 0, 255, cv2.THRESH_BINARY + cv2.THRESH_OTSU
        )
        scan("threshold", threshold, downscale)

    if best is None:
        best = {
            "text": "", "confidence": 0.0, "variant": None,
            "boxes": [],
        }

    return {
        "text": best["text"],
        "confidence": best["confidence"],
        "variant": best["variant"],
        "boxes": best["boxes"],
        "variant_results": variant_results,
        "errors": errors,
        "ocr_failed": len(errors) == attempted,
        "latency_ms": round((time.perf_counter() - started) * 1000),
    }
