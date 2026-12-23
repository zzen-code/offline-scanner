# PaddleOCR PP-OCRv4 ONNX models (Apache-2.0)

These files are bundled in `assets/models/ocr/` and are used for fully offline Chinese
printed-text detection and recognition.

| File | Upstream model | Size | SHA-256 |
| --- | --- | ---: | --- |
| `ch_PP-OCRv4_det_mobile.onnx` | PP-OCRv4 mobile Chinese detection | 4,745,517 B | `d2a7720d45a54257208b1e13e36a8479894cb74155a5efe29462512d42f49da9` |
| `ch_PP-OCRv4_rec_mobile.onnx` | PP-OCRv4 mobile Chinese recognition | 10,857,958 B | `48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b` |
| `ppocr_keys_v1.txt` | PP-OCRv4 Chinese character dictionary | 26,250 B | `a1c84d9bdb9ab29043c58896224d32941783eb821629618416dcb08f12886492` |

Sources:

- Upstream model owner: PaddleOCR, <https://github.com/PaddlePaddle/PaddleOCR>
  (Apache License 2.0).
- ONNX conversion and distribution: RapidOCR v3.10.0,
  <https://github.com/RapidAI/RapidOCR>. Model registry:
  `python/rapidocr/default_models.yaml`, release asset paths under
  `https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/onnx/PP-OCRv4/`.
- RapidOCR's `MODEL_LICENSES.md` states that models registered in
  `default_models.yaml` are licensed under Apache-2.0.
- Character dictionary: `ppocr/utils/ppocr_keys_v1.txt` from PaddleOCR.
- The SHA-256 values above match RapidOCR's published SHA-256 registry and were
  re-verified after download and again when packaged in this APK.

Conversion note: the models are the real published ONNX files, not re-trained,
pruned, quantized, or placeholder weights. No model weights are downloaded at
runtime; the app has no INTERNET permission.
