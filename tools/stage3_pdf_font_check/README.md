# PDFBox font-layer validation (build host only)

This optional check uses **desktop PDFBox 2.0.27** (the same PDFBox core family as
`com.tom-roush:pdfbox-android:2.0.27.0`) to confirm that:

1. the bundled `DroidSansFallbackFull.ttf` can be embedded as a Type0/CID subset;
2. PDF content uses `3 Tr` (`RenderingMode.NEITHER`);
3. the invisible Chinese/English text is extractable by `PDFTextStripper`.

It is not an Android runtime test and is not packaged into the APK.

Required jars (Maven Central): `pdfbox-2.0.27.jar`, `fontbox-2.0.27.jar`,
`commons-logging-1.2.jar`.

```bash
javac -cp "pdfbox-2.0.27.jar:fontbox-2.0.27.jar:commons-logging-1.2.jar" \
  tools/stage3_pdf_font_check/Stage3PdfFontCheck.java
java -cp ".:pdfbox-2.0.27.jar:fontbox-2.0.27.jar:commons-logging-1.2.jar" \
  Stage3PdfFontCheck \
  app/src/main/assets/fonts/DroidSansFallbackFull.ttf \
  /tmp/stage3-pdf-font-check.pdf
```
