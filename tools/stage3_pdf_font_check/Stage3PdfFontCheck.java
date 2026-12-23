import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.file.Files;
import java.util.List;
import javax.imageio.ImageIO;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSNumber;
import org.apache.pdfbox.pdfparser.PDFStreamParser;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.util.Matrix;

/**
 * Build-host validation only. Requires desktop PDFBox 2.0.27 (pdfbox, fontbox,
 * commons-logging jars). Verifies that the bundled AOSP font can be embedded as
 * a Type0/CID subset and that invisible 3-Tr Chinese text is searchable/extractable.
 *
 * Usage:
 *   java -cp ".:pdfbox-2.0.27.jar:fontbox-2.0.27.jar:commons-logging-1.2.jar" \
 *     Stage3PdfFontCheck <DroidSansFallbackFull.ttf> <out.pdf>
 */
public class Stage3PdfFontCheck {
    public static void main(String[] args) throws Exception {
        File fontFile = new File(args[0]);
        File outFile = new File(args[1]);

        BufferedImage image = new BufferedImage(1240, 1754, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        g.setColor(Color.DARK_GRAY);
        g.drawRect(80, 80, 1080, 1594);
        g.dispose();
        ByteArrayOutputStream jpegOut = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", jpegOut);

        String[] lines = {
            "离线扫描测试文档",
            "第一行：中文识别测试 2026-12-23",
            "Mixed English: Offline OCR Test 100%",
        };

        try (PDDocument doc = new PDDocument()) {
            PDType0Font font = PDType0Font.load(
                doc, new FileInputStream(fontFile), true);
            PDPage page = new PDPage(new PDRectangle(0f, 0f, 595f, 842f));
            doc.addPage(page);
            PDImageXObject imageXObject = JPEGFactory.createFromByteArray(doc, jpegOut.toByteArray());
            try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                content.drawImage(imageXObject, 0f, 0f, 595f, 842f);
                content.beginText();
                content.setFont(font, 18f);
                content.setRenderingMode(RenderingMode.NEITHER);
                float[] ys = {780f, 700f, 620f};
                for (int i = 0; i < lines.length; i++) {
                    content.setFont(font, 18f);
                    content.setTextMatrix(Matrix.getTranslateInstance(60f, ys[i]));
                    content.setHorizontalScaling(100f);
                    content.showText(lines[i]);
                }
                content.endText();
            }
            doc.save(outFile);
        }

        try (PDDocument loaded = PDDocument.load(outFile)) {
            String text = new PDFTextStripper().getText(loaded);
            PDFStreamParser parser = new PDFStreamParser(loaded.getPage(0));
            parser.parse();
            List<Object> tokens = parser.getTokens();
            int trValue = -1;
            int trCount = 0;
            for (int i = 1; i < tokens.size(); i++) {
                Object token = tokens.get(i);
                if (token instanceof Operator && "Tr".equals(((Operator) token).getName())) {
                    trCount++;
                    if (tokens.get(i - 1) instanceof COSNumber) {
                        trValue = ((COSNumber) tokens.get(i - 1)).intValue();
                    }
                }
            }
            byte[] raw = Files.readAllBytes(outFile.toPath());
            String rawText = new String(raw, java.nio.charset.StandardCharsets.ISO_8859_1);
            System.out.println("invisible_tr_count=" + trCount + " last_tr=" + trValue);
            System.out.println("contains_first_line=" + text.contains(lines[0]));
            System.out.println("contains_chinese_mixed=" + text.contains("中文识别测试"));
            System.out.println("contains_english=" + text.contains("Mixed English"));
            System.out.println("type0=" + rawText.contains("/Subtype /Type0"));
            System.out.println("to_unicode=" + rawText.contains("/ToUnicode"));
            System.out.println("font_subset_prefix=" + rawText.contains("+DroidSansFallback"));
            System.out.println("pdf_bytes=" + outFile.length());
        }
    }
}
