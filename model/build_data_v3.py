from __future__ import annotations

import hashlib
import io
import random
from collections import defaultdict
from pathlib import Path

from PIL import Image, ImageOps, UnidentifiedImageError
from datasets import load_dataset


MODEL = Path(__file__).resolve().parent
ROOT = MODEL / "image_model" / "image_moderation_starter"
OUT = ROOT / "data_v3"
WEB = MODEL / "datasets" / "new_phishing" / "extracted" / "Phishing dataset" / "image"
SEED = 20261030
SPLITS = ("train", "val", "test")
TARGETS = {"train": 250, "val": 30, "test": 30}
FORMATS = (".jpg", ".jpeg", ".png", ".webp")


def folder(split: str, category: str) -> Path:
    path = OUT / split / category
    path.mkdir(parents=True, exist_ok=True)
    return path


def normalize_image(image) -> bytes:
    if isinstance(image, dict):
        if image.get("bytes") is not None:
            image = Image.open(io.BytesIO(image["bytes"]))
        elif image.get("path"):
            image = Image.open(image["path"])
        else:
            raise ValueError("Unrecognized image representation")
    elif isinstance(image, bytes):
        image = Image.open(io.BytesIO(image))
    if not isinstance(image, Image.Image):
        raise TypeError(f"Not an image: {type(image)}")
    image = ImageOps.exif_transpose(image).convert("RGB")
    if min(image.size) < 32:
        raise ValueError("Image is too small")
    buf = io.BytesIO()
    image.save(buf, format="JPEG", quality=92)
    return buf.getvalue()


class Collector:
    def __init__(self):
        self.hashes = set()
        self.counts = defaultdict(int)
        self.prefix_counts = defaultdict(int)
        for split in SPLITS:
            for category in ("meme", "promo_flyer", "phishing_ui", "other_clean"):
                path = folder(split, category)
                for f in sorted(path.glob("*.jpg")):
                    self.counts[(split, category)] += 1
                    self.prefix_counts[(split, category, f.name.split("_")[0])] += 1
                    self.hashes.add(hashlib.sha256(f.read_bytes()).digest())

    def add(self, image, split: str, category: str, prefix: str) -> bool:
        try:
            content = normalize_image(image)
        except (ValueError, TypeError, OSError, UnidentifiedImageError):
            return False
        digest = hashlib.sha256(content).digest()
        if digest in self.hashes:
            return False
        number = self.counts[(split, category)]
        if number >= TARGETS[split]:
            return False
        dest = folder(split, category) / f"{prefix}_{number:04}.jpg"
        dest.write_bytes(content)
        self.hashes.add(digest)
        self.counts[(split, category)] += 1
        self.prefix_counts[(split, category, prefix)] += 1
        return True

    def full(self, split, cat, size=None):
        if size is None:
            size = TARGETS[split]
        return self.counts[(split, cat)] >= size

    def add_local(self, source_dir: Path, split: str, cat: str, n: int, prefix: str):
        if not source_dir.is_dir():
            raise FileNotFoundError(f"Missing {source_dir}")
        paths = [p for p in source_dir.iterdir() if p.suffix.lower() in FORMATS]
        random.Random(SEED + sum(map(ord, str(source_dir)))).shuffle(paths)
        target = n
        for path in paths:
            if self.prefix_counts[(split, cat, prefix)] >= target:
                break
            try:
                with Image.open(path) as im:
                    self.add(im, split, cat, prefix)
            except (OSError, ValueError, UnidentifiedImageError):
                pass
        if self.prefix_counts[(split, cat, prefix)] < target:
            raise RuntimeError(f"Not enough distinct images in {source_dir}")

    def add_hf(self, repo, name, cat, counts_by_split, prefix, filter_fn=None, source_split="train"):
        total = sum(counts_by_split.values())
        print(f"Downloading {total} {cat} images from {repo} ...", flush=True)
        stream = load_dataset(repo, name=name, split=source_split, streaming=True)
        stream = stream.shuffle(seed=SEED, buffer_size=400)
        targets = dict(counts_by_split)
        if all(self.prefix_counts[(s, cat, prefix)] >= n for s, n in targets.items()):
            print(f"Already complete: {cat} {prefix}", flush=True)
            return
        split_order = tuple(s for s in SPLITS if s in targets)
        for row in stream:
            if filter_fn is not None and not filter_fn(row):
                continue
            active = next((s for s in split_order if self.prefix_counts[(s, cat, prefix)] < targets[s]), None)
            if active is None:
                break
            try:
                self.add(row["image"], active, cat, prefix)
            except (OSError, ValueError, TypeError, KeyError):
                continue
        for split, needed in targets.items():
            if self.prefix_counts[(split, cat, prefix)] < needed:
                raise RuntimeError(f"Could only get {self.prefix_counts[(split, cat, prefix)]}/{needed} {cat} {split}")
        print(f"Finished {cat}.", flush=True)


def main():
    if not WEB.exists():
        raise FileNotFoundError(f"Extracted phishing dataset not found: {WEB}")
    c = Collector()
    print(f"Preparing {OUT}", flush=True)

    for split in SPLITS:
        c.add_local(WEB / split / "phishing", split, "phishing_ui", TARGETS[split], "phishing")

    for split, website, beans in (
        ("train", 175, 75),
        ("val", 21, 9),
        ("test", 21, 9),
    ):
        c.add_local(WEB / split / "legitimate", split, "other_clean", website, "legitimate")

    c.add_hf(
        "AI-Lab-Makerere/beans", None, "other_clean",
        {"train": 75}, "beans",
        source_split="train",
    )
    c.add_hf(
        "AI-Lab-Makerere/beans", None, "other_clean",
        {"val": 9}, "beans", source_split="validation",
    )
    c.add_hf(
        "AI-Lab-Makerere/beans", None, "other_clean",
        {"test": 9}, "beans", source_split="test",
    )
    c.add_hf(
        "Ahren09/MMSoc_Memotion", None, "meme",
        TARGETS, "memotion",
        filter_fn=lambda row: row.get("offensive") in ("not_offensive", "slight"),
    )
    c.add_hf(
        "creative-graphic-design/PittImageVideoAdsDataset", "image_ads",
        "promo_flyer", TARGETS, "pittads"
    )

    print("\nFinal image counts")
    print("split       meme   other_clean  phishing_ui  promo_flyer")
    for split in SPLITS:
        print(f"{split:8s}   " + "  ".join(f"{c.counts[(split, category)]:11d}" for category in ("meme", "other_clean", "phishing_ui", "promo_flyer")))
    print("\nSaved:", OUT)
    print("Original checkpoints and data/ were not changed.")


if __name__ == "__main__":
    main()
