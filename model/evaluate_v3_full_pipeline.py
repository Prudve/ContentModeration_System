from collections import Counter, defaultdict
from pathlib import Path
import csv
import hashlib
import sys
import time

from app.pipeline import moderate

ROOT = Path(__file__).resolve().parent
DATA = ROOT / 'image_model/image_moderation_starter/data_v3/test'
ACTIVE = ROOT / 'image_model/image_moderation_starter/checkpoints/image_model.pt'
V3 = ROOT / 'image_model/image_moderation_starter_v3/checkpoints/image_model.pt'
OUTPUT = ROOT / 'eval/v3_full_pipeline_evaluation.csv'
CLASSES = ('meme', 'other_clean', 'phishing_ui', 'promo_flyer')
THRESHOLD = 0.50
SUFFIXES = {'.jpg', '.jpeg', '.png'}


def sha256(path):
    h = hashlib.sha256()
    with path.open('rb') as f:
        for block in iter(lambda: f.read(1024 * 1024), b''):
            h.update(block)
    return h.hexdigest()


def metric(tp, fp, fn, tn):
    total = tp + fp + fn + tn
    return {
        'accuracy': (tp + tn) / total if total else 0,
        'precision': tp / (tp + fp) if tp + fp else 0,
        'recall': tp / (tp + fn) if tp + fn else 0,
        'tp': tp,
        'fp': fp,
        'fn': fn,
        'tn': tn,
    }


def summarize(rows, field):
    tp = fp = fn = tn = 0
    for row in rows:
        if row['error']:
            continue
        positive = row['dataset_category'] == 'phishing_ui'
        flagged = row[field] == 'yes'
        if positive and flagged:
            tp += 1
        elif not positive and flagged:
            fp += 1
        elif positive and not flagged:
            fn += 1
        else:
            tn += 1
    return metric(tp, fp, fn, tn)


def main():
    if not DATA.is_dir():
        sys.exit(f'Missing dataset: {DATA}')
    if not ACTIVE.is_file() or not V3.is_file():
        sys.exit('Missing V3 or active checkpoint. Check the model paths.')
    if sha256(ACTIVE) != sha256(V3):
        sys.exit('Active checkpoint is NOT V3. No evaluation run. Restore V3 first.')

    paths = []
    for category in CLASSES:
        folder = DATA / category
        if not folder.is_dir():
            sys.exit(f'Missing class folder: {folder}')
        paths.extend((category, p) for p in sorted(folder.iterdir()) if p.suffix.lower() in SUFFIXES)

    print(f'V3 checkpoint confirmed. Evaluating {len(paths)} images with enhanced OCR enabled.')
    print('This uses dataset folder names as PROXY labels: phishing_ui=review, others=allow.')
    rows = []
    started = time.perf_counter()

    for i, (category, path) in enumerate(paths, start=1):
        row = {
            'filename': path.name,
            'dataset_category': category,
            'predicted_image_category': '',
            'image_confidence': '',
            'phishing_score': '',
            'ocr_confidence': '',
            'ocr_text': '',
            'image_only_flag': '',
            'full_pipeline_decision': '',
            'full_pipeline_flag': '',
            'flags': '',
            'reasons': '',
            'latency_ms': '',
            'error': '',
        }
        try:
            result = moderate('[Image Uploaded]', path.read_bytes())
            scores = result.get('image_scores') or {}
            phishing_score = float(scores.get('phishing_ui', 0.0))
            row.update({
                'predicted_image_category': result.get('image_class') or '',
                'image_confidence': result.get('image_confidence'),
                'phishing_score': phishing_score,
                'ocr_confidence': result.get('ocr_confidence'),
                'ocr_text': result.get('ocr_text') or '',
                'image_only_flag': 'yes' if phishing_score >= THRESHOLD else 'no',
                'full_pipeline_decision': result.get('decision') or '',
                'full_pipeline_flag': 'yes' if result.get('decision') in ('review', 'block') else 'no',
                'flags': repr(result.get('flags', [])),
                'reasons': repr(result.get('reasons', [])),
                'latency_ms': repr(result.get('latency_ms', {})),
            })
            if not scores:
                row['error'] = 'image_scores_missing'
            if result.get('decision') not in ('allow', 'review', 'block'):
                row['error'] = 'invalid_decision'
        except Exception as e:
            row['error'] = f'{type(e).__name__}: {e}'
        rows.append(row)
        if i % 10 == 0 or i == len(paths):
            print(f'Processed {i}/{len(paths)} images', flush=True)

    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    with OUTPUT.open('w', newline='', encoding='utf-8') as f:
        writer = csv.DictWriter(f, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)

    valid = [r for r in rows if not r['error']]
    changed = [r for r in valid if r['image_only_flag'] != r['full_pipeline_flag']]
    print('\nRESULTS')
    print('Images evaluated:', len(rows))
    print('Errors:', len(rows) - len(valid))
    print('New flags from OCR/text/fusion:', sum(r['image_only_flag'] == 'no' and r['full_pipeline_flag'] == 'yes' for r in changed))
    print('Flags removed by pipeline:', sum(r['image_only_flag'] == 'yes' and r['full_pipeline_flag'] == 'no' for r in changed))
    print('Decision counts:', dict(Counter(r['full_pipeline_decision'] for r in valid)))
    print('\nPROXY PHISHING-FLAG EVALUATION (not verified moderation ground truth)')
    for label, field in (('V3 image-only', 'image_only_flag'), ('V3 + OCR + text + fusion', 'full_pipeline_flag')):
        m = summarize(valid, field)
        print(f'{label}: accuracy={m["accuracy"]:.1%}, precision={m["precision"]:.1%}, recall={m["recall"]:.1%}, TP={m["tp"]}, FP={m["fp"]}, FN={m["fn"]}, TN={m["tn"]}')
    print('\nBY DATASET CATEGORY (full pipeline)')
    for category in CLASSES:
        group = [r for r in valid if r['dataset_category'] == category]
        counts = Counter(r['full_pipeline_decision'] for r in group)
        print(f'{category}: allow={counts["allow"]}, review={counts["review"]}, block={counts["block"]}, total={len(group)}')
    if changed:
        print('\nCHANGED FLAG STATUS')
        for row in changed[:20]:
            print(f'{row["filename"]}: image_only={row["image_only_flag"]} full={row["full_pipeline_decision"]}')
    print('\nElapsed seconds:', round(time.perf_counter() - started, 1))
    print('Saved CSV:', OUTPUT.relative_to(ROOT))


if __name__ == '__main__':
    main()
