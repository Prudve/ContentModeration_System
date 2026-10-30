
from io import BytesIO
from functools import lru_cache

from image_model.image_moderation_starter.predict import (
    classify,
    load_model
)


@lru_cache(maxsize=1)
def get_image_model():
    return load_model()


def classify_image_bytes(image_bytes: bytes) -> dict:
    model, classes = get_image_model()

    predictions = classify(
        BytesIO(image_bytes),
        model=model,
        classes=classes
    )

    return predictions
