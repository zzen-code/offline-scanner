#!/usr/bin/env python3
"""Stage 3 local validation (optional, not part of the Android APK).

Checks the real bundled weights on the build host:
  1. PP-OCRv4 detection + recognition using the same thresholds, resize rules,
     unclip approximation and CTC decoder parameters as OcrEngine.kt.
  2. U2-Netp 320x320 segmentation + 960px work-mask post-processing used by
     OnnxDocumentSegmenter.kt against the three synthetic desk scenes from
     tools/stage25_validation.py.

This is independent Python/ONNX Runtime validation. It does not execute the
Kotlin/JNI code and does not replace a real-device acceptance test.
"""
import os
import sys
import time

import cv2
import numpy as np
import onnxruntime as ort
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets")
OUT = "/tmp/stage3-validation"
DET_MODEL = os.path.join(ASSETS, "models/ocr/ch_PP-OCRv4_det_mobile.onnx")
REC_MODEL = os.path.join(ASSETS, "models/ocr/ch_PP-OCRv4_rec_mobile.onnx")
DICT_PATH = os.path.join(ASSETS, "models/ocr/ppocr_keys_v1.txt")
U2NET_MODEL = os.path.join(ASSETS, "models/edge/u2netp.onnx")
FONT_PATH = os.path.join(ASSETS, "fonts/DroidSansFallbackFull.ttf")

DET_LIMIT_MAX = 1600
DET_LIMIT_MIN = 736
DET_THRESHOLD = 0.3
DET_BOX_THRESHOLD = 0.5
DET_UNCLIP_RATIO = 1.6
DET_MAX_CANDIDATES = 500
REC_HEIGHT = 48
REC_MIN_WIDTH = 320
REC_MAX_WIDTH = 1280
MIN_CONFIDENCE = 0.5


def order_corners(points):
    pts = [(float(p[0]), float(p[1])) for p in points]
    if len(pts) != 4:
        return pts
    cx = sum(p[0] for p in pts) / 4.0
    cy = sum(p[1] for p in pts) / 4.0
    pts.sort(key=lambda p: (np.arctan2(p[1] - cy, p[0] - cx), p[1], p[0]))
    start = min(range(4), key=lambda i: (pts[i][0] + pts[i][1], pts[i][1], pts[i][0]))
    return [pts[(start + i) % 4] for i in range(4)]


def quad_area(points):
    s = 0.0
    for i in range(4):
        x1, y1 = points[i]
        x2, y2 = points[(i + 1) % 4]
        s += x1 * y2 - x2 * y1
    return abs(s) / 2.0


def detection_scale(width, height):
    max_side = max(width, height)
    min_side = min(width, height)
    scale = 1.0
    if max_side > DET_LIMIT_MAX:
        scale = DET_LIMIT_MAX / max_side
    if min_side * scale < DET_LIMIT_MIN:
        scale = DET_LIMIT_MIN / min_side
    if max_side * scale > DET_LIMIT_MAX:
        scale = DET_LIMIT_MAX / max_side
    return scale


def make_ocr_sample():
    os.makedirs(OUT, exist_ok=True)
    path = os.path.join(OUT, "ocr-sample.png")
    width, height = 1240, 1754
    img = Image.new("RGB", (width, height), "white")
    draw = ImageDraw.Draw(img)
    title = ImageFont.truetype(FONT_PATH, 54)
    body = ImageFont.truetype(FONT_PATH, 38)
    small = ImageFont.truetype(FONT_PATH, 28)
    draw.text((120, 120), "离线扫描测试文档", font=title, fill="black")
    draw.text((120, 240), "第一行：中文识别测试 2026-12-23", font=body, fill="black")
    draw.text((120, 320), "第二行：发票金额 128.50 元，数量 3 件", font=body, fill="black")
    draw.text((120, 400), "第三行：联系电话 13800001234，地址：江苏省南京市", font=body, fill="black")
    draw.text((120, 480), "Mixed English: Offline OCR Test 100%", font=body, fill="black")
    draw.text((120, 560), "第四行：北京市朝阳区建国路 88 号院", font=body, fill="black")
    draw.text((120, 640), "第五行：合计人民币壹仟贰佰捌拾元伍角整", font=body, fill="black")
    draw.text((120, 760), "备注：本页用于离线中文 OCR 与可搜索 PDF 验证。", font=small, fill="black")
    img.save(path)
    return path


def db_rect_points(rect):
    (cx, cy), (w, h), angle = rect
    pts = cv2.boxPoints(((cx, cy), (w, h), angle))
    return pts.astype(np.float32)


def box_score(prob, points):
    h, w = prob.shape
    xmin = int(np.clip(np.floor(points[:, 0].min()), 0, w - 1))
    xmax = int(np.clip(np.ceil(points[:, 0].max()), 0, w - 1))
    ymin = int(np.clip(np.floor(points[:, 1].min()), 0, h - 1))
    ymax = int(np.clip(np.ceil(points[:, 1].max()), 0, h - 1))
    rw, rh = xmax - xmin + 1, ymax - ymin + 1
    mask = np.zeros((rh, rw), np.uint8)
    local = np.round(points - np.array([xmin, ymin], np.float32)).astype(np.int32)
    cv2.fillPoly(mask, [local], 1)
    return float(cv2.mean(prob[ymin:ymax + 1, xmin:xmax + 1], mask)[0])


def detect_text_boxes(det_sess, bgr):
    h, w = bgr.shape[:2]
    scale = detection_scale(w, h)
    tw = max(32, int(round(w * scale / 32.0)) * 32)
    th = max(32, int(round(h * scale / 32.0)) * 32)
    resized = cv2.resize(bgr, (tw, th), interpolation=cv2.INTER_AREA if scale < 1.0 else cv2.INTER_LINEAR)
    x = resized.astype(np.float32) / 127.5 - 1.0
    x = x.transpose(2, 0, 1)[None, ...]
    t0 = time.time()
    pred = det_sess.run(None, {det_sess.get_inputs()[0].name: x})[0][0, 0]
    det_ms = (time.time() - t0) * 1000
    bitmap = (pred >= DET_THRESHOLD).astype(np.uint8) * 255
    bitmap = cv2.dilate(bitmap, np.ones((2, 2), np.uint8))
    contours, _ = cv2.findContours(bitmap, cv2.RETR_LIST, cv2.CHAIN_APPROX_SIMPLE)
    contours = sorted(contours, key=cv2.contourArea, reverse=True)
    out = []
    for contour in contours[:DET_MAX_CANDIDATES]:
        if cv2.contourArea(contour) < 4:
            continue
        if len(contour) < 4:
            continue
        rect = cv2.minAreaRect(contour)
        (cx, cy), (rw, rh), angle = rect
        if min(rw, rh) < 3.0:
            continue
        pts = db_rect_points(rect)
        score = box_score(pred, pts)
        if score < DET_BOX_THRESHOLD:
            continue
        area = abs(cv2.contourArea(pts.astype(np.float32)))
        perimeter = cv2.arcLength(pts.reshape(-1, 1, 2), True)
        if area <= 0 or perimeter <= 0:
            continue
        distance = area * DET_UNCLIP_RATIO / perimeter
        expanded = db_rect_points(((cx, cy), (rw + 2 * distance, rh + 2 * distance), angle))
        if min(rw + 2 * distance, rh + 2 * distance) < 5.0:
            continue
        normalized = [(float(p[0]) / pred.shape[1], float(p[1]) / pred.shape[0]) for p in expanded]
        normalized = order_corners(normalized)
        xs = [p[0] for p in normalized]
        ys = [p[1] for p in normalized]
        if (max(xs) - min(xs)) * w < 4 or (max(ys) - min(ys)) * h < 4:
            continue
        out.append((normalized, score))
    return out, det_ms


def ctc_decode(probs, alphabet):
    idx = probs.argmax(axis=-1)[0]
    scores = probs.max(axis=-1)[0]
    text = []
    confs = []
    prev = -1
    for i, token in enumerate(idx):
        token = int(token)
        if token == prev:
            continue
        prev = token
        if token == 0:
            continue
        ch = alphabet[token]
        if ch:
            text.append(ch)
            confs.append(float(scores[i]))
    return "".join(text), (float(np.mean(confs)) if confs else 0.0)


def rotate_if_tall(crop):
    if crop.shape[0] / max(crop.shape[1], 1) >= 1.5:
        return cv2.rotate(crop, cv2.ROTATE_90_COUNTERCLOCKWISE)
    return crop


def rec_crop(rec_sess, crop, alphabet):
    crop = rotate_if_tall(crop)
    aspect = crop.shape[1] / float(max(crop.shape[0], 1))
    natural_width = max(1, int(np.ceil(REC_HEIGHT * aspect)))
    resized_width = max(1, min(natural_width, REC_MAX_WIDTH))
    input_width = max(REC_MIN_WIDTH, resized_width)
    resized = cv2.resize(crop, (resized_width, REC_HEIGHT), interpolation=cv2.INTER_LINEAR)
    x = resized.astype(np.float32) / 127.5 - 1.0
    x = x.transpose(2, 0, 1)
    padded = np.zeros((3, REC_HEIGHT, input_width), np.float32)
    padded[:, :, :resized_width] = x
    out = rec_sess.run(None, {rec_sess.get_inputs()[0].name: padded[None, ...]})[0]
    return ctc_decode(out, alphabet)


def readable_order(lines):
    if len(lines) <= 1:
        return lines
    by_y = sorted(lines, key=lambda item: (item["cy"], item["left"]))
    rows = []
    for line in by_y:
        if rows:
            row = rows[-1]
            tol = max(0.004, min(line["h"], row["mean_h"]) * 0.55)
            if abs(line["cy"] - row["mean_cy"]) <= tol:
                row["items"].append(line)
                row["sum_cy"] += line["cy"]
                row["sum_h"] += line["h"]
                row["mean_cy"] = row["sum_cy"] / len(row["items"])
                row["mean_h"] = row["sum_h"] / len(row["items"])
                continue
        rows.append({"items": [line], "sum_cy": line["cy"], "sum_h": line["h"],
                     "mean_cy": line["cy"], "mean_h": line["h"]})
    return [line for row in rows for line in sorted(row["items"], key=lambda l: (l["left"], l["top"], l["text"]))]


def run_ocr_pipeline():
    det_sess = ort.InferenceSession(DET_MODEL, providers=["CPUExecutionProvider"])
    rec_sess = ort.InferenceSession(REC_MODEL, providers=["CPUExecutionProvider"])
    with open(DICT_PATH, "r", encoding="utf-8") as f:
        dictionary = [line.rstrip("\r\n") for line in f]
    alphabet = [""] + dictionary + [" "]
    sample_path = make_ocr_sample()
    bgr = cv2.imread(sample_path)
    boxes, det_ms = detect_text_boxes(det_sess, bgr)
    t0 = time.time()
    lines = []
    h, w = bgr.shape[:2]
    for points, score in boxes:
        pts = np.array([[p[0] * w, p[1] * h] for p in points], np.float32)
        top = max(np.linalg.norm(pts[0] - pts[1]), np.linalg.norm(pts[3] - pts[2]))
        side = max(np.linalg.norm(pts[0] - pts[3]), np.linalg.norm(pts[1] - pts[2]))
        cw, ch = max(1, int(round(top))), max(1, int(round(side)))
        if cw < 2 or ch < 2:
            continue
        dst = np.array([[0, 0], [cw - 1, 0], [cw - 1, ch - 1], [0, ch - 1]], np.float32)
        matrix = cv2.getPerspectiveTransform(pts, dst)
        crop = cv2.warpPerspective(bgr, matrix, (cw, ch), flags=cv2.INTER_CUBIC, borderMode=cv2.BORDER_REPLICATE)
        text, confidence = rec_crop(rec_sess, crop, alphabet)
        if not text.strip() or confidence < MIN_CONFIDENCE:
            continue
        xs = [p[0] for p in points]
        ys = [p[1] for p in points]
        lines.append({
            "text": text,
            "confidence": confidence,
            "left": min(xs), "top": min(ys), "right": max(xs), "bottom": max(ys),
            "cy": (min(ys) + max(ys)) / 2.0,
            "h": max(0.004, max(ys) - min(ys)),
            "w": max(0.004, max(xs) - min(xs)),
        })
    rec_ms = (time.time() - t0) * 1000
    ordered = readable_order(lines)
    print(f"== PP-OCRv4 custom pipeline (sample {w}x{h}) ==")
    print(f"detected_boxes={len(boxes)} recognized_lines={len(ordered)} det_ms={det_ms:.0f} rec_ms={rec_ms:.0f}")
    for line in ordered:
        print(f"  {line['confidence']:.3f} [{line['left']:.3f},{line['top']:.3f},{line['right']:.3f},{line['bottom']:.3f}] {line['text']}")
    expected = ["离线扫描测试文档", "第一行：中文识别测试2026-12-23", "Mixed English: Offline OCR Test 100%"]
    full = "\n".join(line["text"] for line in ordered)
    print("contains_title=" + str(expected[0] in full))
    print("contains_mixed=" + str(expected[2] in full))
    return ordered


def run_u2net_checks():
    sys.path.insert(0, os.path.join(ROOT, "tools"))
    import stage25_validation as sv
    sess = ort.InferenceSession(U2NET_MODEL, providers=["CPUExecutionProvider"])
    input_name = sess.get_inputs()[0].name
    print("\n== U2-Netp AI edge segmentation ==")
    for name, kind, shadow in [("dark_desk", "dark", 0.55), ("light_desk", "light", 0.35), ("noisy_shadow", "dark", 0.80)]:
        rng = np.random.default_rng(1234)
        scene, gt = sv.make_scene(rng, kind, shadow)
        height, width = scene.shape[:2]
        rgb = cv2.cvtColor(scene, cv2.COLOR_BGR2RGB)
        resized = cv2.resize(rgb, (320, 320), interpolation=cv2.INTER_AREA)
        x = resized.astype(np.float32) / 255.0
        x = (x - np.array([0.485, 0.456, 0.406], np.float32)) / np.array([0.229, 0.224, 0.225], np.float32)
        x = x.transpose(2, 0, 1)[None, ...]
        t0 = time.time()
        raw = sess.run(None, {input_name: x})[0][0, 0]
        ms = (time.time() - t0) * 1000
        mn, mx = float(raw.min()), float(raw.max())
        mask = (raw - mn) / (mx - mn + 1e-8)
        work_w = max(32, int(round(width / max(width, height) * 960)))
        work_h = max(32, int(round(height / max(width, height) * 960)))
        mask = cv2.resize(mask, (work_w, work_h), interpolation=cv2.INTER_LINEAR)
        binary = (mask >= 0.5).astype(np.uint8) * 255
        binary = cv2.morphologyEx(binary, cv2.MORPH_CLOSE, np.ones((9, 9), np.uint8))
        binary = cv2.morphologyEx(binary, cv2.MORPH_OPEN, np.ones((5, 5), np.uint8))
        contours, _ = cv2.findContours(binary, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
        if not contours:
            print(f"{name}: NO CONTOUR")
            continue
        contour = max(contours, key=cv2.contourArea)
        hull = cv2.convexHull(contour)
        perimeter = cv2.arcLength(hull, True)
        quad = None
        for eps in [0.01, 0.015, 0.022, 0.03, 0.04, 0.055, 0.075, 0.1]:
            approx = cv2.approxPolyDP(hull, eps * perimeter, True).reshape(-1, 2)
            if len(approx) != 4:
                continue
            norm = order_corners([(float(p[0]) / work_w, float(p[1]) / work_h) for p in approx])
            area = quad_area(norm)
            if 0.08 <= area <= 0.95:
                quad = norm
                break
        if quad is None:
            print(f"{name}: no valid quad, inference_ms={ms:.0f}")
            continue
        gt_norm = order_corners([(float(p[0]) / width, float(p[1]) / height) for p in gt])
        errors = [np.hypot((qt[0] - gt_norm[i][0]) * width, (qt[1] - gt_norm[i][1]) * height)
                  for i, qt in enumerate(quad)]
        mean_err = float(np.mean(errors))
        print(f"{name}: HIT ai-u2netp, area={quad_area(quad):.3f}, mean_corner_err={mean_err:.1f}px, inference_ms={ms:.0f}")


def main():
    os.makedirs(OUT, exist_ok=True)
    run_ocr_pipeline()
    run_u2net_checks()


if __name__ == "__main__":
    main()
