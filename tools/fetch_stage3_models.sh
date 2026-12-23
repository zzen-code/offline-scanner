#!/usr/bin/env bash
# Download and verify the exact third-party assets bundled by Stage 3.
# Optional tooling for reproducibility; the verified files are already committed
# under app/src/main/assets and the APK never downloads anything at runtime.
#
# Usage:
#   tools/fetch_stage3_models.sh
# Optional mirror overrides (content is still SHA-256 verified):
#   U2NETP_URL='https://...' FONT_URL='https://...' tools/fetch_stage3_models.sh
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="$(mktemp -d /tmp/offline-scanner-stage3-models.XXXXXX)"
trap 'rm -rf -- "$OUT"' EXIT

fetch() {
  local url="$1" dest="$2" sha256="$3"
  echo "Downloading $(basename "$dest")"
  curl -L --retry 5 --retry-all-errors --retry-delay 2 --max-time 1200 \
    -sS -o "$dest" "$url"
  printf '%s  %s\n' "$sha256" "$dest" | sha256sum -c -
}

DET_URL='https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/onnx/PP-OCRv4/det/ch_PP-OCRv4_det_mobile.onnx'
REC_URL='https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/onnx/PP-OCRv4/rec/ch_PP-OCRv4_rec_mobile.onnx'
DICT_URL='https://raw.githubusercontent.com/PaddlePaddle/PaddleOCR/main/ppocr/utils/ppocr_keys_v1.txt'
U2NETP_URL="${U2NETP_URL:-https://github.com/danielgatis/rembg/releases/download/v0.0.0/u2netp.onnx}"
FONT_URL="${FONT_URL:-https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android-4.4.4_r1/data/fonts/DroidSansFallbackFull.ttf}"

fetch "$DET_URL" "$OUT/ch_PP-OCRv4_det_mobile.onnx" \
  'd2a7720d45a54257208b1e13e36a8479894cb74155a5efe29462512d42f49da9'
fetch "$REC_URL" "$OUT/ch_PP-OCRv4_rec_mobile.onnx" \
  '48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b'
fetch "$DICT_URL" "$OUT/ppocr_keys_v1.txt" \
  'a1c84d9bdb9ab29043c58896224d32941783eb821629618416dcb08f12886492'
fetch "$U2NETP_URL" "$OUT/u2netp.onnx" \
  '309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8'
fetch "$FONT_URL" "$OUT/DroidSansFallbackFull.ttf" \
  '97320619b0f1ce4a7cda74cf064a0ce44ef3091287bc42755597e177cccf94c2'

# U2-Netp upstream rembg checksum (documented in assets/licenses/U2NET_NOTICE.md).
printf '8e83ca70e441ab06c318d82300c84806  %s\n' "$OUT/u2netp.onnx" | md5sum -c -

install -D -m 0644 "$OUT/ch_PP-OCRv4_det_mobile.onnx" \
  "$ROOT/app/src/main/assets/models/ocr/ch_PP-OCRv4_det_mobile.onnx"
install -D -m 0644 "$OUT/ch_PP-OCRv4_rec_mobile.onnx" \
  "$ROOT/app/src/main/assets/models/ocr/ch_PP-OCRv4_rec_mobile.onnx"
install -D -m 0644 "$OUT/ppocr_keys_v1.txt" \
  "$ROOT/app/src/main/assets/models/ocr/ppocr_keys_v1.txt"
install -D -m 0644 "$OUT/u2netp.onnx" \
  "$ROOT/app/src/main/assets/models/edge/u2netp.onnx"
install -D -m 0644 "$OUT/DroidSansFallbackFull.ttf" \
  "$ROOT/app/src/main/assets/fonts/DroidSansFallbackFull.ttf"

echo 'All Stage 3 model/font assets downloaded, verified and installed.'
