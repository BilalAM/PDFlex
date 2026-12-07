package io.github.pdfx.core.clean;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.edit.FontMatcher;
import io.github.pdfx.core.edit.PageContentSnapshot;
import io.github.pdfx.core.edit.TextEditService;
import io.github.pdfx.core.undo.Command;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSFloat;
import org.apache.pdfbox.cos.COSInteger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdfparser.PDFStreamParser;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;

/**
 * Text recognition for scanned pages (Acrobat: Scan &amp; OCR) with the free Tesseract engine, when it is
 * installed: the page is rendered, Tesseract finds the words and their positions, and an invisible text layer
 * is added on top of the image, so the page becomes searchable and its text can be selected and copied.
 */
public final class OcrService {

    /** A recognised word: text and box in image pixels (top-left origin). */
    public record Word(String text, int left, int top, int width, int height) {
    }

    public static final int DPI = 300;

    private OcrService() {
    }

    /** The Tesseract program, or null if it is not installed. */
    public static Path tesseract() {
        List<Path> candidates = new ArrayList<>();
        String path = System.getenv("PATH");
        if (path != null) {
            for (String dir : path.split(java.io.File.pathSeparator)) {
                candidates.add(Path.of(dir, "tesseract"));
                candidates.add(Path.of(dir, "tesseract.exe"));
            }
        }
        candidates.add(Path.of("/opt/homebrew/bin/tesseract"));
        candidates.add(Path.of("/usr/local/bin/tesseract"));
        candidates.add(Path.of("/usr/bin/tesseract"));
        candidates.add(Path.of("C:\\Program Files\\Tesseract-OCR\\tesseract.exe"));
        for (Path p : candidates) {
            if (Files.isExecutable(p)) {
                return p;
            }
        }
        return null;
    }

    /** Installed recognition languages ("eng", "deu", ...). */
    public static List<String> languages(Path tesseract) {
        List<String> out = new ArrayList<>();
        try {
            for (String line : run(List.of(tesseract.toString(), "--list-langs")).split("\\R")) {
                String l = line.strip();
                if (!l.isEmpty() && !l.contains(" ") && !l.equals("osd")) {
                    out.add(l);
                }
            }
        } catch (IOException e) {
            // fall back below
        }
        if (out.isEmpty()) {
            out.add("eng");
        }
        return out;
    }

    /** True if the page already has (enough) text: OCR is not needed there. Worker-only. */
    public static boolean hasText(PdfSession s, int page) throws IOException {
        return s.pageText(page).text().strip().length() > 20;
    }

    /** Renders a page for recognition. Worker-only. */
    public static BufferedImage render(PdfSession s, int page) throws IOException {
        return new PDFRenderer(s.document()).renderImageWithDPI(page, DPI, ImageType.GRAY);
    }

    /** Runs Tesseract on an image (any thread; takes a few seconds per page). */
    public static List<Word> recognize(Path tesseract, BufferedImage image, String languages) throws IOException {
        Path tmp = Files.createTempFile("pdfx-ocr", ".png");
        try {
            ImageIO.write(image, "png", tmp.toFile());
            String tsv = run(List.of(tesseract.toString(), tmp.toString(), "stdout", "-l", languages, "tsv"));
            List<Word> out = new ArrayList<>();
            for (String line : tsv.split("\\R")) {
                String[] c = line.split("\t");
                // level page_num block_num par_num line_num word_num left top width height conf text
                if (c.length >= 12 && "5".equals(c[0])) {
                    String text = c[11].strip();
                    double conf = parse(c[10]);
                    if (!text.isEmpty() && conf >= 0) {
                        out.add(new Word(text, (int) parse(c[6]), (int) parse(c[7]), (int) parse(c[8]),
                                (int) parse(c[9])));
                    }
                }
            }
            return out;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static double parse(String s) {
        try {
            return Double.parseDouble(s.strip());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String run(List<String> cmd) throws IOException {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(false).start();
        byte[] out = p.getInputStream().readAllBytes();
        try {
            if (!p.waitFor(5, TimeUnit.MINUTES)) {
                p.destroyForcibly();
                throw new IOException("Text recognition took too long");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
        if (p.exitValue() != 0) {
            String err = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            throw new IOException("Tesseract failed: " + (err.isEmpty() ? "exit " + p.exitValue() : err));
        }
        return new String(out, StandardCharsets.UTF_8);
    }

    /**
     * Adds the recognised words as invisible text on top of the page (render mode 3), each word scaled to the
     * width the scan shows. Undoable.
     */
    public static Command addTextLayer(int pageIndex, List<Word> words, int imageWidth, int imageHeight) {
        return new Command() {
            private PageContentSnapshot snapshot;

            @Override
            public String name() {
                return "Recognize Text";
            }

            @Override
            public void execute(PdfSession s) throws IOException {
                PDDocument doc = s.document();
                PDPage page = doc.getPage(pageIndex);
                snapshot = PageContentSnapshot.begin(page);
                try {
                    StringBuilder all = new StringBuilder();
                    words.forEach(w -> all.append(w.text()).append(' '));
                    PDFont font = font(doc, all.toString());
                    PDResources res = page.getResources();
                    if (res == null) {
                        res = new PDResources();
                        page.setResources(res);
                    }
                    COSName fn = COSName.getPDFName("PXOCR");
                    res.put(fn, font);
                    PDRectangle crop = page.getCropBox();
                    int rot = ((page.getRotation() % 360) + 360) % 360;
                    // image pixels -> displayed points -> PDF space
                    double sx = (rot == 90 || rot == 270 ? crop.getHeight() : crop.getWidth()) / imageWidth;
                    double sy = (rot == 90 || rot == 270 ? crop.getWidth() : crop.getHeight()) / imageHeight;
                    double[] tl = io.github.pdfx.core.content.BlockGeometry.topLeft(rot,
                            new io.github.pdfx.core.geom.Box(crop.getLowerLeftX(), crop.getLowerLeftY(),
                                    crop.getUpperRightX(), crop.getUpperRightY()));
                    double[] m = io.github.pdfx.core.content.BlockGeometry.matrix(rot, tl[0], tl[1]);
                    List<Object> t = new ArrayList<>();
                    t.add(COSName.getPDFName("PDFxOCR"));
                    t.add(Operator.getOperator("BMC"));
                    t.add(Operator.getOperator("q"));
                    for (double v : m) {
                        t.add(new COSFloat((float) v));
                    }
                    t.add(Operator.getOperator("cm"));
                    t.add(Operator.getOperator("BT"));
                    t.add(COSInteger.get(3));
                    t.add(Operator.getOperator("Tr")); // invisible
                    for (Word w : words) {
                        String text = encodable(font, w.text());
                        if (text.isBlank()) {
                            continue;
                        }
                        double h = w.height() * sy;
                        double size = Math.max(2, h * 0.92);
                        double natural = font.getStringWidth(text) / 1000.0 * size;
                        double target = w.width() * sx;
                        double tz = natural <= 0 ? 100 : Math.max(10, Math.min(500, target / natural * 100));
                        t.add(fn);
                        t.add(new COSFloat((float) size));
                        t.add(Operator.getOperator("Tf"));
                        t.add(new COSFloat((float) tz));
                        t.add(Operator.getOperator("Tz"));
                        double x = w.left() * sx;
                        double baseline = -(w.top() + w.height() * 0.82) * sy;
                        for (double v : new double[] {1, 0, 0, 1, x, baseline}) {
                            t.add(new COSFloat((float) v));
                        }
                        t.add(Operator.getOperator("Tm"));
                        t.add(new COSString(font.encode(text)));
                        if (font.willBeSubset()) {
                            text.codePoints().forEach(font::addToSubset);
                        }
                        t.add(Operator.getOperator("Tj"));
                    }
                    t.add(Operator.getOperator("ET"));
                    t.add(Operator.getOperator("Q"));
                    t.add(Operator.getOperator("EMC"));
                    PageContentSnapshot.writeContent(doc, page, new PDFStreamParser(page).parse(), t);
                    TextEditService.finishSubset(doc, font);
                } catch (IOException | RuntimeException e) {
                    snapshot.restore();
                    throw e;
                }
                s.pageTextChanged(pageIndex);
            }

            @Override
            public void undo(PdfSession s) {
                snapshot.restore();
                s.pageTextChanged(pageIndex);
            }
        };
    }

    private static PDFont font(PDDocument doc, String text) throws IOException {
        try {
            new PDType1Font(Standard14Fonts.FontName.HELVETICA).encode(text);
            return new PDType1Font(Standard14Fonts.FontName.HELVETICA);
        } catch (IllegalArgumentException e) {
            for (Path p : FontMatcher.fallbackFiles()) {
                if (FontMatcher.covers(p, text)) {
                    return PDType0Font.load(doc, p.toFile());
                }
            }
            return new PDType1Font(Standard14Fonts.FontName.HELVETICA);
        }
    }

    private static String encodable(PDFont font, String s) {
        StringBuilder out = new StringBuilder();
        s.codePoints().forEach(cp -> {
            String c = new String(Character.toChars(cp));
            try {
                font.encode(c);
                out.append(c);
            } catch (IOException | IllegalArgumentException e) {
                out.append('?');
            }
        });
        return out.toString();
    }
}
