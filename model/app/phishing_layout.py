
import cv2
import numpy as np


def detect_phishing_layout(image_bytes):
    data = np.frombuffer(image_bytes, dtype=np.uint8)
    image = cv2.imdecode(data, cv2.IMREAD_COLOR)

    if image is None:
        raise ValueError("Invalid image")

    height, width = image.shape[:2]

    gray = cv2.cvtColor(image, cv2.COLOR_BGR2GRAY)
    edges = cv2.Canny(gray, 50, 150)

    contours, _ = cv2.findContours(
        edges, cv2.RETR_LIST, cv2.CHAIN_APPROX_SIMPLE
    )

    fields = []

    for contour in contours:
        perimeter = cv2.arcLength(contour, True)
        approx = cv2.approxPolyDP(contour, 0.02 * perimeter, True)

        if len(approx) != 4:
            continue

        x, y, w, h = cv2.boundingRect(approx)

        if (
            0.25 <= w / width <= 0.95
            and 0.015 <= h / height <= 0.10
            and 3 <= w / max(h, 1) <= 35
            and y > height * 0.08
        ):
            # Avoid counting the same rectangle twice
            duplicate = any(
                abs(x - old["x"]) < 10
                and abs(y - old["y"]) < 10
                for old in fields
            )

            if not duplicate:
                fields.append({
                    "x": x,
                    "y": y,
                    "width": w,
                    "height": h
                })

    return {
        "possible_input_fields": len(fields),
        "field_boxes": fields,
        "has_form_layout": len(fields) >= 2
    }

def detect_colored_banners(image_bytes):
    data = np.frombuffer(image_bytes, dtype=np.uint8)
    image = cv2.imdecode(data, cv2.IMREAD_COLOR)

    if image is None:
        raise ValueError("Invalid image")

    height, width = image.shape[:2]

    # Inspect the upper 40% of the screenshot
    top = image[:int(height * 0.4)]

    hsv = cv2.cvtColor(top, cv2.COLOR_BGR2HSV)

    # Look for prominent red, orange, and yellow regions
    lower_red = cv2.inRange(hsv, (0, 100, 80), (10, 255, 255))
    upper_red = cv2.inRange(hsv, (170, 100, 80), (179, 255, 255))
    yellow = cv2.inRange(hsv, (11, 100, 80), (35, 255, 255))

    mask = lower_red | upper_red | yellow

    # Identify rows where most of the width is colored
    row_coverage = np.mean(mask > 0, axis=1)
    qualifying_rows = np.where(row_coverage >= 0.55)[0]

    # Group consecutive rows into candidate banners
    bands = []

    for y in qualifying_rows:
        if bands and y == bands[-1][-1] + 1:
            bands[-1].append(int(y))
        else:
            bands.append([int(y)])

    boxes = [
        {
            "x": 0,
            "y": band[0],
            "width": width,
            "height": len(band)
        }
        for band in bands
        if len(band) >= 8
    ]

    return {
        "colored_banner_candidates": len(boxes),
        "banner_boxes": boxes,
        "has_colored_banner": len(boxes) > 0
    }

def analyze_phishing_layout(image_bytes):
    form_result = detect_phishing_layout(image_bytes)
    banner_result = detect_colored_banners(image_bytes)

    return {
        "possible_input_fields": form_result["possible_input_fields"],
        "has_form_layout": form_result["has_form_layout"],
        "field_boxes": form_result["field_boxes"],

        "colored_banner_candidates": banner_result["colored_banner_candidates"],
        "has_colored_banner": banner_result["has_colored_banner"],
        "banner_boxes": banner_result["banner_boxes"]
    }
