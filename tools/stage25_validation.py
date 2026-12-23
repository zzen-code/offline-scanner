#!/usr/bin/env python3
"""Stage 2.5 local synthetic validation (not part of the Android APK).

This mirrors the Kotlin detector/filter parameters closely enough to sanity-check
recall and noise/gain settings against synthetic desk scenes. It is validation
tooling only; the real app still uses OpenCV Android native code.
"""
import math
import os
import sys

import cv2
import numpy as np

OUT = "/tmp/stage25-validation"
EPSILONS = [0.012, 0.018, 0.025, 0.035, 0.05, 0.07, 0.09]
MIN_AREA = 0.08
MAX_AREA = 0.95
MAX_ASPECT = 4.0
NORMALIZE_TARGET = 248.0
MAX_SHADOW_GAIN = 4.5


def order_corners(points):
    pts = list(points)
    if len(pts) != 4:
        return pts
    cx = sum(p[0] for p in pts) / 4.0
    cy = sum(p[1] for p in pts) / 4.0
    pts.sort(key=lambda p: (math.atan2(p[1] - cy, p[0] - cx), p[1], p[0]))
    start = min(range(4), key=lambda i: (pts[i][0] + pts[i][1], pts[i][1], pts[i][0]))
    return [pts[(start + i) % 4] for i in range(4)]


def quad_area(corners):
    if len(corners) != 4:
        return 0.0
    total = 0.0
    for i in range(4):
        x1, y1 = corners[i]
        x2, y2 = corners[(i + 1) % 4]
        total += x1 * y2 - x2 * y1
    return abs(total) / 2.0


def is_convex(corners):
    if len(corners) != 4:
        return False
    sign = 0
    for i in range(4):
        a, b, c = corners[i], corners[(i + 1) % 4], corners[(i + 2) % 4]
        cross = (b[0] - a[0]) * (c[1] - b[1]) - (b[1] - a[1]) * (c[0] - b[0])
        if abs(cross) <= 1e-6:
            return False
        s = 1 if cross > 0 else -1
        if sign == 0:
            sign = s
        elif sign != s:
            return False
    return True


def turns_clockwise(corners):
    for i in range(4):
        a, b, c = corners[i], corners[(i + 1) % 4], corners[(i + 2) % 4]
        cross = (b[0] - a[0]) * (c[1] - b[1]) - (b[1] - a[1]) * (c[0] - b[0])
        if cross <= 1e-6:
            return False
    return True


def valid_quad(corners, min_area=MIN_AREA):
    if len(corners) != 4:
        return False
    if any(not math.isfinite(v) or v < 0 or v > 1 for p in corners for v in p):
        return False
    area = quad_area(corners)
    return area >= min_area and area <= 1.0001 and is_convex(corners) and turns_clockwise(corners)


def target_size(corners, sw, sh, max_long=3500):
    if not valid_quad(corners):
        return None
    tl, tr, br, bl = [np.array([p[0] * sw, p[1] * sh]) for p in corners]
    width = max(np.linalg.norm(tl - tr), np.linalg.norm(bl - br))
    height = max(np.linalg.norm(tl - bl), np.linalg.norm(tr - br))
    w, h = max(1, int(round(width))), max(1, int(round(height)))
    long_edge = max(w, h)
    if long_edge > max_long:
        scale = max_long / long_edge
        w, h = max(1, int(round(w * scale))), max(1, int(round(h * scale)))
    return w, h


def aspect_ok(corners, sw, sh):
    size = target_size(corners, sw, sh, max_long=2**30)
    if size is None:
        return False
    ratio = size[0] / size[1]
    return max(ratio, 1.0 / ratio) <= MAX_ASPECT + 1e-4


def shares_border_edge(corners, margin=0.015):
    if len(corners) != 4 or margin < 0:
        return False
    for i in range(4):
        a, b = corners[i], corners[(i + 1) % 4]
        if a[0] <= margin and b[0] <= margin: return True
        if a[0] >= 1 - margin and b[0] >= 1 - margin: return True
        if a[1] <= margin and b[1] <= margin: return True
        if a[1] >= 1 - margin and b[1] >= 1 - margin: return True
    return False

def triangle_area(a, b, c):
    return abs((b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0])) / 2.0


def simplify_polygon(poly, min_area=0.0):
    work = list(poly)
    if len(work) < 4:
        return None
    while len(work) > 4:
        smallest = float("inf")
        remove = 0
        for i in range(len(work)):
            ear = triangle_area(work[(i - 1) % len(work)], work[i], work[(i + 1) % len(work)])
            if ear < smallest:
                smallest = ear
                remove = i
        work.pop(remove)
    ordered = order_corners(work)
    return ordered if valid_quad(ordered, min_area) else None


def median_of_gray(gray):
    return int(np.median(gray))


def odd_block(min_side, preferred=51):
    max_odd = 3 if min_side <= 3 else (min_side if min_side % 2 == 1 else min_side - 1)
    pref = preferred + 1 if preferred % 2 == 0 else preferred
    chosen = max(3, min(pref, max_odd))
    return chosen - 1 if chosen % 2 == 0 else chosen


def find_quad(mask, w, h, retrieval):
    contours, _ = cv2.findContours(mask, retrieval, cv2.CHAIN_APPROX_SIMPLE)
    if not contours:
        return None, {"max": 0.0, "reason": "no_contour", "notes": []}
    contours = sorted(contours, key=cv2.contourArea, reverse=True)
    max_ratio = 0.0
    primary = None
    notes = []
    frame_area = float(w * h)
    for index, contour in enumerate(contours):
        area = cv2.contourArea(contour)
        ratio = area / frame_area
        max_ratio = max(max_ratio, ratio)
        if ratio < MIN_AREA:
            primary = primary or "no_contour"
        elif ratio > MAX_AREA:
            primary = "area_filtered"
        if index >= 12 or ratio < MIN_AREA or ratio > MAX_AREA:
            continue
        points = contour.reshape(-1, 2)
        if len(points) < 4:
            primary = "approx_failed"
            continue
        hull = cv2.convexHull(points).reshape(-1, 2)
        if len(hull) < 4:
            primary = "approx_failed"
            continue
        hull_curve = hull.reshape(-1, 1, 2).astype(np.float32)
        perimeter = cv2.arcLength(hull_curve, True)
        last_count = -1
        for eps in EPSILONS:
            approx = cv2.approxPolyDP(hull_curve, eps * perimeter, True).reshape(-1, 2)
            count = len(approx)
            last_count = count
            if count < 4:
                continue
            if count == 4:
                normalized = [(float(p[0]) / w, float(p[1]) / h) for p in approx]
            elif 5 <= count <= 12:
                normalized = [(float(p[0]) / w, float(p[1]) / h) for p in approx]
                normalized = simplify_polygon(normalized)
                if normalized is None:
                    primary = "approx_failed"
                    continue
            else:
                if eps == EPSILONS[-1]:
                    primary = "approx_failed"
                continue
            ordered = order_corners(normalized)
            if not valid_quad(ordered):
                primary = "geometry_rejected"
                notes.append(f"geometry(count={count})")
                continue
            if shares_border_edge(ordered):
                primary = "geometry_rejected"
                notes.append(f"frame_edge(count={count})")
                continue
            if not aspect_ok(ordered, w, h):
                primary = "aspect_rejected"
                notes.append(f"aspect(count={count})")
                continue
            return (ordered, ratio, eps, count), {"max": max_ratio, "reason": None, "notes": notes}
        if last_count <= 3:
            primary = "approx_failed"
    return None, {"max": max_ratio, "reason": primary or "no_contour", "notes": notes}


def run_detection(scene, max_dim=960, skip_canny=False):
    h0, w0 = scene.shape[:2]
    longest = max(h0, w0)
    if longest > max_dim:
        scale = max_dim / longest
        work = cv2.resize(scene, (int(round(w0 * scale)), int(round(h0 * scale))), interpolation=cv2.INTER_AREA)
    else:
        work = scene.copy()
    h, w = work.shape[:2]
    bgr = work
    gray = cv2.cvtColor(bgr, cv2.COLOR_BGR2GRAY)
    gaussian = cv2.GaussianBlur(gray, (5, 5), 0)
    smooth_gray = cv2.bilateralFilter(gaussian, 5, 45, 45)
    attempts = []
    failures = []

    def try_mask(mask, kernel, iterations, retrieval, strategy):
        mask = cv2.morphologyEx(mask, cv2.MORPH_CLOSE, kernel, iterations=iterations)
        match, info = find_quad(mask, w, h, retrieval)
        attempts.append(1)
        if match is not None:
            corners, ratio, eps, count = match
            return corners, ratio, f"{strategy}(eps={eps},vertices={count})"
        failures.append((strategy, info["reason"], info["max"], info["notes"]))
        return None

    # Canny
    median = median_of_gray(smooth_gray)
    auto_low = max(10.0, median * 0.5)
    auto_high = min(255.0, max(auto_low + 25.0, median * 1.0))
    pairs = []
    for pair in [(auto_low, auto_high), (30.0, 90.0), (55.0, 160.0), (20.0, 60.0)]:
        if pair not in pairs:
            pairs.append(pair)
    kernel5 = cv2.getStructuringElement(cv2.MORPH_RECT, (5, 5))
    if not skip_canny:
        for low, high in pairs:
            edges = cv2.Canny(smooth_gray, low, high, L2gradient=True)
            res = try_mask(edges, kernel5, 2, cv2.RETR_LIST, f"canny({round(low)}/{round(high)},median={median})")
            if res is not None:
                return res, failures, attempts

    kernel9 = cv2.getStructuringElement(cv2.MORPH_RECT, (9, 9))
    lab = cv2.cvtColor(bgr, cv2.COLOR_BGR2Lab)
    luma = lab[:, :, 0]
    luma_smooth = cv2.GaussianBlur(luma, (5, 5), 0)
    block = odd_block(min(w, h), 51)
    adaptive = cv2.adaptiveThreshold(luma_smooth, 255, cv2.ADAPTIVE_THRESH_GAUSSIAN_C, cv2.THRESH_BINARY, block, 8.0)
    res = try_mask(adaptive, kernel9, 1, cv2.RETR_EXTERNAL, f"luma-adaptive(block={block},C=8)")
    if res is not None:
        return res, failures, attempts
    _, otsu = cv2.threshold(luma_smooth, 0, 255, cv2.THRESH_BINARY + cv2.THRESH_OTSU)
    res = try_mask(otsu, kernel9, 1, cv2.RETR_EXTERNAL, "luma-otsu")
    if res is not None:
        return res, failures, attempts

    hsv = cv2.cvtColor(bgr, cv2.COLOR_BGR2HSV)
    sat_smooth = cv2.GaussianBlur(hsv[:, :, 1], (5, 5), 0)
    _, low_sat = cv2.threshold(sat_smooth, 0, 255, cv2.THRESH_BINARY_INV + cv2.THRESH_OTSU)
    res = try_mask(low_sat, kernel9, 1, cv2.RETR_EXTERNAL, "saturation-otsu-inv")
    if res is not None:
        return res, failures, attempts
    _, high_sat = cv2.threshold(sat_smooth, 0, 255, cv2.THRESH_BINARY + cv2.THRESH_OTSU)
    res = try_mask(high_sat, kernel9, 1, cv2.RETR_EXTERNAL, "saturation-otsu")
    if res is not None:
        return res, failures, attempts

    gx = cv2.Sobel(smooth_gray, cv2.CV_16S, 1, 0, ksize=3)
    gy = cv2.Sobel(smooth_gray, cv2.CV_16S, 0, 1, ksize=3)
    grad = cv2.addWeighted(cv2.convertScaleAbs(gx), 0.5, cv2.convertScaleAbs(gy), 0.5, 0)
    grad = cv2.GaussianBlur(grad, (3, 3), 0)
    _, grad_mask = cv2.threshold(grad, 0, 255, cv2.THRESH_BINARY + cv2.THRESH_OTSU)
    res = try_mask(grad_mask, kernel9, 2, cv2.RETR_EXTERNAL, "gradient-otsu")
    if res is not None:
        return res, failures, attempts
    return None, failures, attempts


def normalize_luminance(lum):
    h, w = lum.shape[:2]
    longest = max(h, w)
    scale = min(1.0, 360.0 / longest)
    sw, sh = max(1, int(round(w * scale))), max(1, int(round(h * scale)))
    small = cv2.resize(lum, (sw, sh), interpolation=cv2.INTER_AREA) if scale < 1.0 else lum.copy()
    kernel_side = (min(11, max(3, min(sw, sh) // 8)) // 2 * 2 + 1)
    kernel = cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (kernel_side, kernel_side))
    small = cv2.morphologyEx(small, cv2.MORPH_CLOSE, kernel)
    small = cv2.GaussianBlur(small, (0, 0), 8.0)
    background = cv2.resize(small, (w, h), interpolation=cv2.INTER_LINEAR)
    background = np.maximum(background, 24).astype(np.float32)
    background = np.maximum(background, NORMALIZE_TARGET / MAX_SHADOW_GAIN)
    normalized = np.clip(lum.astype(np.float32) / background * NORMALIZE_TARGET, 0, 255).astype(np.uint8)
    return normalized


def percentile_levels(lum):
    sample = cv2.resize(lum, (512, max(1, int(round(512 * lum.shape[0] / lum.shape[1])))), interpolation=cv2.INTER_AREA)
    low = int(np.percentile(sample, 2))
    high = int(np.percentile(sample, 85))
    black = min(float(low), 80.0)
    white = min(max(float(high), black + 50.0), 252.0)
    scale = 255.0 / max(1.0, white - black)
    mapped = np.clip((lum.astype(np.float32) - black) * scale, 0, 255).astype(np.uint8)
    return mapped, (black, white, low, high)


def enhance(image):
    lab = cv2.cvtColor(image, cv2.COLOR_BGR2Lab)
    l, a, b = cv2.split(lab)
    norm = normalize_luminance(l)
    leveled, levels = percentile_levels(norm)
    denoised = cv2.bilateralFilter(leveled, 7, 22.0, 4.0)
    blur = cv2.GaussianBlur(denoised, (0, 0), 0.9)
    sharp = cv2.addWeighted(denoised, 1.28, blur, -0.28, 0.0)
    out = cv2.cvtColor(cv2.merge([sharp, a, b]), cv2.COLOR_Lab2BGR)
    return out, levels


def black_white(image):
    gray = cv2.cvtColor(image, cv2.COLOR_BGR2GRAY)
    norm = normalize_luminance(gray)
    leveled, levels = percentile_levels(norm)
    denoised = cv2.bilateralFilter(leveled, 5, 20.0, 3.0)
    smoothed = cv2.GaussianBlur(denoised, (3, 3), 0.0)
    min_side = min(smoothed.shape)
    desired = int(round(min_side / 17.5))
    desired = max(25, min(75, desired))
    if desired % 2 == 0:
        desired += 1
    max_odd = 3 if min_side <= 3 else (min_side if min_side % 2 == 1 else min_side - 1)
    block = min(desired, max(3, max_odd))
    binary = cv2.adaptiveThreshold(smoothed, 255, cv2.ADAPTIVE_THRESH_GAUSSIAN_C, cv2.THRESH_BINARY, block, 16.0)
    return cv2.cvtColor(binary, cv2.COLOR_GRAY2BGR), (levels, block)


def make_paper(rng):
    pw, ph = 900, 1200
    paper = np.full((ph, pw, 3), 246, np.uint8)
    texture = rng.normal(0, 2.2, (ph, pw, 1)).astype(np.float32)
    paper = np.clip(paper.astype(np.float32) + texture, 0, 255).astype(np.uint8)
    ink = (40, 40, 42)
    # A fixed light-gray blank region used for noise checks: y 35..145, x 80..820.
    cv2.putText(paper, "OFFLINE SCAN TEST DOCUMENT", (80, 230), cv2.FONT_HERSHEY_SIMPLEX, 1.15, ink, 3, cv2.LINE_AA)
    cv2.putText(paper, "Contract / Invoice / PPT - synthetic validation sheet", (80, 295), cv2.FONT_HERSHEY_SIMPLEX, 0.64, ink, 1, cv2.LINE_AA)
    for i in range(13):
        y = 360 + i * 48
        text = f"Clause {i + 1:02d}: The quick brown fox jumps over the lazy dog 0123456789."
        cv2.putText(paper, text, (85, y), cv2.FONT_HERSHEY_SIMPLEX, 0.56, ink, 1, cv2.LINE_AA)
    # thin table lines and small text
    for y in (980, 1010, 1060, 1110, 1150):
        cv2.line(paper, (80, y), (820, y), (75, 75, 75), 1, cv2.LINE_AA)
    for x in (80, 300, 560, 820):
        cv2.line(paper, (x, 980), (x, 1150), (75, 75, 75), 1, cv2.LINE_AA)
    cv2.putText(paper, "Total", (105, 1092), cv2.FONT_HERSHEY_SIMPLEX, 0.6, ink, 1, cv2.LINE_AA)
    cv2.putText(paper, "CNY 12,800.00", (585, 1092), cv2.FONT_HERSHEY_SIMPLEX, 0.6, ink, 1, cv2.LINE_AA)
    # colored stamp (keep color in ENHANCE)
    cv2.circle(paper, (720, 640), 62, (40, 40, 205), 4, cv2.LINE_AA)
    cv2.putText(paper, "PAID", (668, 652), cv2.FONT_HERSHEY_SIMPLEX, 0.78, (40, 40, 205), 2, cv2.LINE_AA)
    return paper


def make_scene(rng, desk_kind, shadow_strength):
    sw, sh = 1280, 960
    if desk_kind == "dark":
        base = np.full((sh, sw, 3), (52, 76, 112), np.uint8)
    elif desk_kind == "light":
        base = np.full((sh, sw, 3), (196, 201, 205), np.uint8)
    else:
        base = np.full((sh, sw, 3), (80, 105, 140), np.uint8)
    noise = rng.normal(0, 5, (sh, sw, 1)).astype(np.float32)
    wood = np.linspace(-10, 10, sw, dtype=np.float32)[None, :, None]
    desk = np.clip(base.astype(np.float32) + noise + wood, 0, 255).astype(np.uint8)

    paper = make_paper(rng)
    ph, pw = paper.shape[:2]
    dst_quad = np.array([[300, 80], [940, 120], [990, 860], [270, 800]], np.float32)
    src_quad = np.array([[0, 0], [pw - 1, 0], [pw - 1, ph - 1], [0, ph - 1]], np.float32)
    warped = cv2.warpPerspective(paper, cv2.getPerspectiveTransform(src_quad, dst_quad), (sw, sh), flags=cv2.INTER_CUBIC)
    mask = np.zeros((sh, sw), np.uint8)
    cv2.fillConvexPoly(mask, dst_quad.astype(np.int32), 255)
    scene = desk.copy()
    scene[mask > 0] = warped[mask > 0]
    # Soft cast shadow / uneven illumination, including inside paper area.
    yy, xx = np.mgrid[0:sh, 0:sw].astype(np.float32)
    diagonal = np.clip((xx / sw) * 0.55 + (yy / sh) * 0.15, 0, 1)
    illumination = 1.0 - shadow_strength * (1.0 - diagonal)
    # a deeper local shadow band across the left/lower part
    band = np.exp(-(((xx - 260) / 230.0) ** 2 + ((yy - 690) / 170.0) ** 2))
    illumination -= shadow_strength * 0.28 * band
    illumination = cv2.GaussianBlur(np.clip(illumination, 0.35, 1.0), (0, 0), 25)
    scene = np.clip(scene.astype(np.float32) * illumination[:, :, None], 0, 255)
    # sensor noise, stronger in dark regions
    scene += rng.normal(0, 2.8, (sh, sw, 1)).astype(np.float32)
    scene = np.clip(scene, 0, 255).astype(np.uint8)
    return scene, dst_quad


def evaluate_detection(result, gt_quad, scene):
    if result is None:
        return None
    corners = result[0]
    sh, sw = scene.shape[:2]
    pts = np.array([[p[0] * sw, p[1] * sh] for p in corners], np.float32)
    gt = np.array(order_corners([(float(x) / sw, float(y) / sh) for x, y in gt_quad]), np.float32) * [sw, sh]
    # match in canonical order
    err = float(np.mean(np.linalg.norm(pts - gt, axis=1)))
    return err


def main():
    os.makedirs(OUT, exist_ok=True)
    rng = np.random.default_rng(20261223)
    cases = [("dark_desk", "dark", 0.55), ("light_desk", "light", 0.35), ("noisy_shadow", "dark", 0.80)]
    print("== DocumentDetector synthetic validation ==")
    for name, kind, shadow in cases:
        scene, gt = make_scene(rng, kind, shadow)
        cv2.imwrite(os.path.join(OUT, f"scene_{name}.png"), scene)
        for max_dim in (960, 1280):
            result, failures, attempts = run_detection(scene, max_dim=max_dim)
            if result is None:
                print(f"{name} dim={max_dim}: FAIL, attempts={len(attempts)}, " +
                      "; ".join(f"{s}:{r}({m*100:.1f}%)" for s, r, m, _ in failures[:6]))
            else:
                corners, ratio, strategy = result
                err = evaluate_detection(result, gt, scene)
                print(f"{name} dim={max_dim}: HIT {strategy}, contour={ratio*100:.1f}%, mean_corner_err={err:.1f}px, attempts={len(attempts)}")
                if max_dim == 1280:
                    # Filter validation on the perspective-corrected paper from this scene.
                    sh, sw = scene.shape[:2]
                    src = np.array([[p[0] * sw, p[1] * sh] for p in corners], np.float32)
                    dst = np.array([[0, 0], [900, 0], [900, 1200], [0, 1200]], np.float32)
                    corrected = cv2.warpPerspective(scene, cv2.getPerspectiveTransform(src, dst), (900, 1200), flags=cv2.INTER_CUBIC)
                    cv2.imwrite(os.path.join(OUT, f"corrected_{name}.png"), corrected)
                    enhanced, levels_e = enhance(corrected)
                    bw, (levels_bw, block) = black_white(corrected)
                    cv2.imwrite(os.path.join(OUT, f"enhance_{name}.png"), enhanced)
                    cv2.imwrite(os.path.join(OUT, f"bw_{name}.png"), bw)
                    # Blank region for noise: avoid drawn text/stamp.
                    blank = (slice(45, 135), slice(80, 820))
                    def region_stats(img):
                        g = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY)[blank].astype(np.float32)
                        highpass = g - cv2.GaussianBlur(g, (0, 0), 4.0)
                        return float(g.mean()), float(g.std()), float(highpass.std())
                    c_mean, c_std, c_hp = region_stats(corrected)
                    e_mean, e_std, e_hp = region_stats(enhanced)
                    bw_arr = cv2.cvtColor(bw, cv2.COLOR_BGR2GRAY)[blank]
                    black_pct = float((bw_arr < 128).mean() * 100.0)
                    print(f"  filter [{name}] levelsE={tuple(round(v,1) for v in levels_e)} levelsBW={tuple(round(v,1) for v in levels_bw[:2])} block={block}")
                    print(f"  blank region: input mean/std/hp={c_mean:.1f}/{c_std:.1f}/{c_hp:.1f} -> enhance={e_mean:.1f}/{e_std:.1f}/{e_hp:.1f}; bw black={black_pct:.2f}%")
    # 禁用 Canny 的兜底链验证：确认亮度/饱和度策略能在主策略完全失效时找回。
    print("== fallback-only validation (Canny disabled) ==")
    fallback_rng = np.random.default_rng(20261223)
    for name, kind, shadow in cases:
        scene, gt = make_scene(fallback_rng, kind, shadow)
        result, failures, attempts = run_detection(scene, max_dim=1280, skip_canny=True)
        if result is None:
            print(f"{name}: FAIL, " + "; ".join(f"{s}:{r}({m*100:.1f}%)" for s, r, m, _ in failures[:6]))
        else:
            err = evaluate_detection(result, gt, scene)
            print(f"{name}: HIT {result[2]}, mean_corner_err={err:.1f}px, attempts={len(attempts)}")
    print("outputs:", OUT)


if __name__ == "__main__":
    sys.exit(main())
