import io
import easyocr
from PIL import Image

_reader = None

def get_reader():
    global _reader
    if _reader is None:
        _reader = easyocr.Reader(['en'])
    return _reader


def extract_text_from_image(image_bytes: bytes) -> str | None:
    if not image_bytes:
        return None

    try:
        # Load and resize image to max 1024px on longest edge
        image = Image.open(io.BytesIO(image_bytes))
        image.thumbnail((1024, 1024))
        
        # Convert to RGB (drops alpha channels which can confuse OCR)
        if image.mode != 'RGB':
            image = image.convert('RGB')
        
        # EasyOCR works directly with PIL images converted to numpy arrays
        import numpy as np
        img_array = np.array(image)

        # Read text
        results = get_reader().readtext(img_array)

        # Filter by confidence >= 0.4 and join
        valid_texts = [text for (bbox, text, prob) in results if prob >= 0.4]
        
        if not valid_texts:
            return None
            
        return " ".join(valid_texts)
        
    except Exception as e:
        print(f"OCR Error: {e}")
        return None