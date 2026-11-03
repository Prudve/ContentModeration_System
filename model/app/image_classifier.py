"""
Legacy image classifier stub.
Deprecated: All image moderation is handled via EasyOCR text extraction and multi-tier neural text classification.
"""

def get_image_model():
    return None, []


def classify_image_bytes(image_bytes: bytes) -> dict:
    return {}
