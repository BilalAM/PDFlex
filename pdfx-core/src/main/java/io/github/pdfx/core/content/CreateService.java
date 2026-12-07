package io.github.pdfx.core.content;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;

/** Creating new PDFs: blank pages, one page per image, or a text / Markdown file laid out as pages. */
public final class CreateService {

    /** Common page sizes in points (portrait). */
    public enum Size {
        A4(PDRectangle.A4), LETTER(PDRectangle.LETTER), LEGAL(PDRectangle.LEGAL), A3(PDRectangle.A3),
        A5(PDRectangle.A5);

        public final PDRectangle box;

        Size(PDRectangle box) {
            this.box = box;
        }
    }

    private CreateService() {
    }

    /** Letter in the USA, Canada and a few other countries, A4 elsewhere (by the region setting). */
    public static Size defaultSize() {
        String c = java.util.Locale.getDefault(java.util.Locale.Category.FORMAT).getCountry();
        return java.util.Set.of("US", "CA", "MX", "PH", "CL", "CO", "VE", "PR", "GT").contains(c) ? Size.LETTER
                : Size.A4;
    }

    /**
     * Reads a text file in whatever encoding it has: a byte order mark if present, UTF-8 if it is valid
     * UTF-8, otherwise Windows-1252 (what Notepad wrote for many years).
     */
    public static String readText(Path file) throws IOException {
        byte[] b = Files.readAllBytes(file);
        if (b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) {
            return new String(b, 3, b.length - 3, java.nio.charset.StandardCharsets.UTF_8);
        }
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) {
            return new String(b, 2, b.length - 2, java.nio.charset.StandardCharsets.UTF_16LE);
        }
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) {
            return new String(b, 2, b.length - 2, java.nio.charset.StandardCharsets.UTF_16BE);
        }
        try {
            return java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(b)).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            return new String(b, java.nio.charset.Charset.forName("windows-1252"));
        }
    }

    /** The EXIF orientation of a JPEG (1 = upright; 3 = upside down; 6 / 8 = turned right / left), 1 if none. */
    static int exifOrientation(byte[] jpeg) {
        try {
            if (jpeg.length < 4 || (jpeg[0] & 0xFF) != 0xFF || (jpeg[1] & 0xFF) != 0xD8) {
                return 1;
            }
            int i = 2;
            while (i + 4 < jpeg.length) {
                if ((jpeg[i] & 0xFF) != 0xFF) {
                    return 1;
                }
                int marker = jpeg[i + 1] & 0xFF;
                int len = ((jpeg[i + 2] & 0xFF) << 8) | (jpeg[i + 3] & 0xFF);
                if (marker == 0xE1 && i + 10 < jpeg.length && jpeg[i + 4] == 'E' && jpeg[i + 5] == 'x'
                        && jpeg[i + 6] == 'i' && jpeg[i + 7] == 'f') {
                    int t = i + 10; // TIFF header
                    boolean le = jpeg[t] == 'I';
                    java.util.function.IntUnaryOperator u16 = o -> le
                            ? (jpeg[t + o] & 0xFF) | ((jpeg[t + o + 1] & 0xFF) << 8)
                            : ((jpeg[t + o] & 0xFF) << 8) | (jpeg[t + o + 1] & 0xFF);
                    java.util.function.IntUnaryOperator u32 = o -> le
                            ? u16.applyAsInt(o) | (u16.applyAsInt(o + 2) << 16)
                            : (u16.applyAsInt(o) << 16) | u16.applyAsInt(o + 2);
                    int ifd = u32.applyAsInt(4);
                    int n = u16.applyAsInt(ifd);
                    for (int k = 0; k < n; k++) {
                        int e = ifd + 2 + k * 12;
                        if (u16.applyAsInt(e) == 0x0112) {
                            int v = u16.applyAsInt(e + 8);
                            return v >= 1 && v <= 8 ? v : 1;
                        }
                    }
                    return 1;
                }
                if (marker == 0xDA) {
                    return 1; // image data starts: no EXIF
                }
                i += 2 + len;
            }
        } catch (RuntimeException e) {
            // unreadable EXIF
        }
        return 1;
    }

    private static PDRectangle oriented(Size size, boolean landscape) {
        PDRectangle b = size.box;
        return landscape ? new PDRectangle(b.getHeight(), b.getWidth()) : new PDRectangle(b.getWidth(), b.getHeight());
    }

    public static void blank(Path target, int pages, Size size, boolean landscape) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            for (int i = 0; i < Math.max(1, pages); i++) {
                doc.addPage(new PDPage(oriented(size, landscape)));
            }
            doc.getDocumentInformation().setCreator("PDFx");
            io.github.pdfx.core.document.SafeWrite.save(doc, target);
        }
    }

    /**
     * One page per image. With {@code fitToPage} every page has the given size and the image is fitted
     * inside a margin; otherwise each page is the image's size (at 96 dpi).
     */
    public static void fromImages(Path target, List<Path> images, Size size, boolean fitToPage) throws IOException {
        if (images.isEmpty()) {
            throw new IllegalArgumentException("no images");
        }
        try (PDDocument doc = new PDDocument()) {
            for (Path p : images) {
                byte[] bytes = Files.readAllBytes(p);
                PDImageXObject img = PDImageXObject.createFromByteArray(doc, bytes, p.getFileName().toString());
                // phone photos are stored sideways with an "orientation" note: turn them upright
                int orientation = exifOrientation(bytes);
                int turn = switch (orientation) {
                    case 3, 4 -> 180;
                    case 6, 5 -> 90; // turned right
                    case 8, 7 -> 270;
                    default -> 0;
                };
                boolean sideways = turn == 90 || turn == 270;
                float iw = (sideways ? img.getHeight() : img.getWidth()) * 0.75f;
                float ih = (sideways ? img.getWidth() : img.getHeight()) * 0.75f;
                PDRectangle box;
                float x;
                float y;
                float w;
                float h;
                if (fitToPage) {
                    box = oriented(size, iw > ih);
                    float margin = 36;
                    float scale = Math.min(1, Math.min((box.getWidth() - 2 * margin) / iw,
                            (box.getHeight() - 2 * margin) / ih));
                    w = iw * scale;
                    h = ih * scale;
                    x = (box.getWidth() - w) / 2;
                    y = (box.getHeight() - h) / 2;
                } else {
                    box = new PDRectangle(iw, ih);
                    x = 0;
                    y = 0;
                    w = iw;
                    h = ih;
                }
                PDPage page = new PDPage(box);
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    if (turn == 0) {
                        cs.drawImage(img, x, y, w, h);
                    } else {
                        // the image's own width and height before turning
                        float dw = sideways ? h : w;
                        float dh = sideways ? w : h;
                        org.apache.pdfbox.util.Matrix m = new org.apache.pdfbox.util.Matrix();
                        m.translate(x + w / 2, y + h / 2);
                        m.rotate(Math.toRadians(-turn));
                        m.translate(-dw / 2, -dh / 2);
                        m.scale(dw, dh);
                        cs.drawImage(img, m);
                    }
                }
            }
            doc.getDocumentInformation().setCreator("PDFx");
            io.github.pdfx.core.document.SafeWrite.save(doc, target);
        }
    }

    /**
     * Lays out text as pages. Lines starting with "# ", "## " and "### " become headings, "- " or "* "
     * bullet items, "1. " numbered items (simple Markdown); everything else forms paragraphs.
     */
    public static void fromText(Path target, String text, Size size, String family) throws IOException {
        List<Paragraph> paragraphs = parse(text, family);
        try (PDDocument doc = new PDDocument()) {
            PDRectangle box = oriented(size, false);
            float margin = 64;
            double width = box.getWidth() - 2 * margin;
            java.util.Map<Face, PDFont> fonts = new java.util.IdentityHashMap<>();
            java.util.function.Function<Face, PDFont> fontOf = face -> fonts.computeIfAbsent(face, k -> {
                try {
                    return k.pdfFont(doc);
                } catch (IOException e) {
                    return new PDType1Font(Standard14Fonts.FontName.HELVETICA);
                }
            });
            TextLayout.Faces faces = Fonts.of(null);
            TextLayout.Result r = TextLayout.layout(paragraphs, width, faces);
            double pageHeight = box.getHeight() - 2 * margin;
            PDPage page = null;
            PDPageContentStream cs = null;
            double offset = 0; // layout y of the current page's top
            try {
                for (TextLayout.Line line : r.lines()) {
                    Paragraph p = paragraphs.get(line.paragraph());
                    double lineTop = line.baseline() - line.size();
                    if (page == null || line.baseline() - offset > pageHeight) {
                        if (cs != null) {
                            cs.close();
                        }
                        page = new PDPage(box);
                        doc.addPage(page);
                        cs = new PDPageContentStream(doc, page);
                        offset = Math.max(0, lineTop); // the page starts with this line
                    }
                    float yy = (float) (box.getHeight() - margin - (line.baseline() - offset));
                    cs.beginText();
                    if (line.marker() != null) {
                        PDFont mf = fontOf.apply(line.markerFace());
                        cs.setFont(mf, (float) p.style().size());
                        float[] mc = p.style().rgb();
                        cs.setNonStrokingColor(mc[0], mc[1], mc[2]);
                        cs.setTextMatrix(org.apache.pdfbox.util.Matrix.getTranslateInstance(
                                (float) (margin + line.markerX()), yy));
                        cs.showText(line.marker());
                    }
                    for (TextLayout.Word w : line.words()) {
                        cs.setFont(fontOf.apply(w.face()), (float) w.style().size());
                        float[] c = w.style().rgb();
                        cs.setNonStrokingColor(c[0], c[1], c[2]);
                        cs.setTextMatrix(org.apache.pdfbox.util.Matrix.getTranslateInstance((float) (margin + w.x()), yy));
                        cs.showText(w.text());
                    }
                    cs.endText();
                }
            } finally {
                if (cs != null) {
                    cs.close();
                }
            }
            if (doc.getNumberOfPages() == 0) {
                doc.addPage(new PDPage(box));
            }
            doc.getDocumentInformation().setCreator("PDFx");
            io.github.pdfx.core.document.SafeWrite.save(doc, target);
        }
    }

    static List<Paragraph> parse(String text, String family) {
        TextStyle body = TextStyle.BODY.withFamily(family == null ? "Arial" : family);
        List<Paragraph> out = new ArrayList<>();
        StringBuilder para = new StringBuilder();
        for (String raw : text.replace("\r", "").split("\n", -1)) {
            String line = raw.strip();
            boolean special = line.startsWith("#") || line.startsWith("- ") || line.startsWith("* ")
                    || line.matches("\\d+[.)] .*") || line.isEmpty();
            if (special && !para.isEmpty()) {
                out.add(Paragraph.of(para.toString(), body));
                para.setLength(0);
            }
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("### ")) {
                out.add(Paragraph.Preset.HEADING_3.apply(Paragraph.of(line.substring(4), body)));
            } else if (line.startsWith("## ")) {
                out.add(Paragraph.Preset.HEADING_2.apply(Paragraph.of(line.substring(3), body)));
            } else if (line.startsWith("# ")) {
                out.add(Paragraph.Preset.HEADING_1.apply(Paragraph.of(line.substring(2), body)));
            } else if (line.startsWith("- ") || line.startsWith("* ")) {
                out.add(Paragraph.of(line.substring(2), body).withList(Paragraph.ListType.BULLET));
            } else if (line.matches("\\d+[.)] .*")) {
                out.add(Paragraph.of(line.substring(line.indexOf(' ') + 1), body).withList(Paragraph.ListType.NUMBER));
            } else {
                if (!para.isEmpty()) {
                    para.append(' ');
                }
                para.append(line);
            }
        }
        if (!para.isEmpty()) {
            out.add(Paragraph.of(para.toString(), body));
        }
        return out;
    }
}
