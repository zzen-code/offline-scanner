# U2-Netp ONNX model (Apache-2.0 / MIT distribution)

Bundled file: `assets/models/edge/u2netp.onnx`

- Size: 4,574,861 bytes
- SHA-256: `309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8`
- Source: <https://github.com/danielgatis/rembg/releases/download/v0.0.0/u2netp.onnx>
- Download integrity: rembg's `rembg/sessions/u2netp.py` pins
  `md5:8e83ca70e441ab06c318d82300c84806`; the packaged file matches that MD5.
- Upstream architecture and weights: U²-Net by Xuebin Qin et al.,
  <https://github.com/xuebinqin/U-2-Net> (Apache License 2.0).
- ONNX distribution repository: rembg, <https://github.com/danielgatis/rembg>
  (MIT License).
- Input: `[1, 3, 320, 320]` RGB, ImageNet mean `[0.485, 0.456, 0.406]`
  and std `[0.229, 0.224, 0.225]`.
- Output: first output `[1, 1, 320, 320]` saliency map.

Use in this app: saliency segmentation proposes a document-page quadrilateral,
which is validated as a convex four-corner region. Failures fall back to the
stage 2.5 OpenCV multi-strategy detector. Inference is local only.
