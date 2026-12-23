# DroidSansFallbackFull.ttf (Apache-2.0)

Bundled file: `assets/fonts/DroidSansFallbackFull.ttf`

- Size: 4,529,044 bytes
- SHA-256: `97320619b0f1ce4a7cda74cf064a0ce44ef3091287bc42755597e177cccf94c2`
- Source: AOSP mirror of `platform/frameworks/base`, tag `android-4.4.4_r1`,
  path `data/fonts/DroidSansFallbackFull.ttf`.
  <https://github.com/aosp-mirror/platform_frameworks_base/blob/android-4.4.4_r1/data/fonts/DroidSansFallbackFull.ttf>
- The downloaded file's Git blob SHA-1 was verified as
  `a9df00585a4e44cf91238b7b31385e7e36e1dea7`, matching the AOSP repository tree entry.
- Android's NOTICE identifies the Android-specific code and bundled fonts as
  Apache License 2.0. The full license text is in `APACHE-2.0.txt` next to this file.

Use in this app: PDFBox embeds only the glyph subset used by the OCR text layer
(`PDType0Font.load(..., embedSubset = true)`). The invisible text rendering mode
`3 Tr` keeps the visible PDF appearance unchanged while allowing Chinese text
search and selection. The subset is generated at export time; the full 4.3 MiB
font is not embedded into every PDF.
