import csv
import json
import sys
from pathlib import Path

MODEL_DIR = Path(__file__).resolve().parent.parent
if str(MODEL_DIR) not in sys.path:
    sys.path.insert(0, str(MODEL_DIR))

from app.pipeline import moderate

CATEGORIES = ("meme", "promo_flyer", "phishing_ui", "other_clean")
EXTENSIONS = {".jpg", ".jpeg", ".png"}
SAMPLES_PER_CLASS = 3
DATASET = MODEL_DIR / "image_model" / "data_v3" / "test"
OUTPUT = Path(__file__).resolve().parent / "fusion_comparison.csv"


def evaluate():
    rows = []

    for category in CATEGORIES:
        folder = DATASET / category
        if not folder.is_dir():
            print(f"Missing folder: {folder}")
            continue

        images = sorted(
            p for p in folder.iterdir()
            if p.is_file() and p.suffix.lower() in EXTENSIONS
        )[:SAMPLES_PER_CLASS]

        for path in images:
            print(f"Testing {category}/{path.name} ...", flush=True)
            row = {
                "true_image_category": category,
                "filename": path.name,
                "predicted_image_category": "",
                "image_confidence": "",
                "image_category_matches_folder": "",
                "ocr_text": "",
                "ocr_confidence": "",
                "text_only_decision": "",
                "image_text_decision": "",
                "decision_changed": "",
                "text_only_flags": "",
                "image_text_flags": "",
                "layout_evidence": "",
                "image_text_latency_ms": "",
                "error": "",
            }

            try:
                result = moderate("[Image Uploaded]", path.read_bytes())
                text = result.get("ocr_text") or ""
                predicted = result.get("image_class")
                row["predicted_image_category"] = predicted or ""
                row["image_confidence"] = result.get("image_confidence")
                row["image_category_matches_folder"] = (
                    predicted == category if predicted else ""
                )
                row["ocr_text"] = text
                row["ocr_confidence"] = result.get("ocr_confidence")
                row["image_text_decision"] = result.get("decision", "")
                row["image_text_flags"] = json.dumps(result.get("flags", []))
                row["layout_evidence"] = json.dumps(
                    result.get("layout_evidence"), default=str
                )
                row["image_text_latency_ms"] = sum(
                    v for v in result.get("latency_ms", {}).values()
                    if isinstance(v, (int, float))
                )

                if text.strip():
                    text_result = moderate(text)
                    text_decision = text_result.get("decision", "")
                    row["text_only_decision"] = text_decision
                    row["text_only_flags"] = json.dumps(
                        text_result.get("flags", [])
                    )
                    row["decision_changed"] = (
                        text_decision != row["image_text_decision"]
                    )
                else:
                    row["text_only_decision"] = "no_ocr_text"
            except Exception as exc:
                row["error"] = f"{type(exc).__name__}: {exc}"
                print(f"  Error: {row['error']}")

            rows.append(row)

    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    if rows:
        with OUTPUT.open("w", newline="", encoding="utf-8") as stream:
            writer = csv.DictWriter(stream, fieldnames=list(rows[0]))
            writer.writeheader()
            writer.writerows(rows)

    changes = sum(row["decision_changed"] is True for row in rows)
    errors = sum(bool(row["error"]) for row in rows)
    compared = sum(isinstance(row["decision_changed"], bool) for row in rows)
    print(f"\nEvaluated {len(rows)} images")
    print(f"Compared text-only vs image+text on {compared} images")
    print(f"Decisions changed: {changes}")
    print(f"Errors: {errors}")
    print(f"Saved CSV: {OUTPUT}")
    print("Note: Folder labels assess image type, not moderation correctness.")


if __name__ == "__main__":
    evaluate()
