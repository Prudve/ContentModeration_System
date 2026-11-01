import argparse
import csv
import sys
import time
from pathlib import Path

MODEL_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(MODEL_DIR))

CATEGORIES = ("meme", "promo_flyer", "phishing_ui", "other_clean")
EXTENSIONS = {".jpg", ".jpeg", ".png"}


def evaluate_image(path, category, basic_ocr, enhanced_ocr):
    image_bytes = path.read_bytes()
    basic_text = ""
    basic_error = ""
    enhanced = {}
    enhanced_error = ""

    start = time.perf_counter()
    try:
        basic_text = basic_ocr(image_bytes) or ""
    except Exception as exc:
        basic_error = f"{type(exc).__name__}: {exc}"
    basic_ms = round((time.perf_counter() - start) * 1000)

    start = time.perf_counter()
    try:
        enhanced = enhanced_ocr(image_bytes)
    except Exception as exc:
        enhanced_error = f"{type(exc).__name__}: {exc}"
    enhanced_ms = round((time.perf_counter() - start) * 1000)

    return {
        "category": category,
        "filename": path.name,
        "basic_text": basic_text,
        "enhanced_text": enhanced.get("text", ""),
        "enhanced_confidence": enhanced.get("confidence", ""),
        "best_variant": enhanced.get("variant", ""),
        "bounding_boxes": len(enhanced.get("boxes", [])),
        "basic_ms": basic_ms,
        "enhanced_ms": enhanced_ms,
        "basic_error": basic_error,
        "enhanced_error": enhanced_error,
    }


def main():
    parser = argparse.ArgumentParser(description="Compare basic and enhanced OCR")
    parser.add_argument("--per-class", type=int, default=3)
    parser.add_argument("--output", default="eval/ocr_comparison.csv")
    args = parser.parse_args()
    if args.per_class < 1:
        parser.error("--per-class must be at least 1")

    from app.ocr import extract_text_from_image
    from app.ocr_enhanced import extract_ocr_details

    dataset = MODEL_DIR / "image_model/image_moderation_starter/data/test"
    output = Path(args.output)
    if not output.is_absolute():
        output = MODEL_DIR / output
    output.parent.mkdir(parents=True, exist_ok=True)

    rows = []
    for category in CATEGORIES:
        folder = dataset / category
        if not folder.is_dir():
            print(f"Missing folder: {folder}")
            continue

        images = sorted(
            p for p in folder.iterdir()
            if p.is_file() and p.suffix.lower() in EXTENSIONS
        )[:args.per_class]

        for path in images:
            print(f"Testing {category}: {path.name}", flush=True)
            rows.append(evaluate_image(
                path, category, extract_text_from_image, extract_ocr_details
            ))

    if not rows:
        raise SystemExit("No test images found. Check the dataset path.")

    with output.open("w", newline="", encoding="utf-8") as file:
        writer = csv.DictWriter(file, fieldnames=list(rows[0].keys()))
        writer.writeheader()
        writer.writerows(rows)

    print(f"\nEvaluated {len(rows)} images")
    print(f"Saved CSV: {output}")
    print("OCR accuracy requires comparison with verified image text.")


if __name__ == "__main__":
    main()
