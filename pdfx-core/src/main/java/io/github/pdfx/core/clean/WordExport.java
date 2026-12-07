package io.github.pdfx.core.clean;

import io.github.pdfx.core.content.Block;
import io.github.pdfx.core.content.BlockService;
import io.github.pdfx.core.content.Paragraph;
import io.github.pdfx.core.content.ParagraphService;
import io.github.pdfx.core.content.TextStyle;
import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.edit.PageObjectService;
import io.github.pdfx.core.edit.TextEditService;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;

/**
 * Export to Word (.docx): the text of each page as paragraphs with their font, size, bold, italic,
 * underline and colour, the pictures in reading order, and a page break after every page. The layout is
 * reflowed (as in Acrobat's export), so the result can be edited like any Word document. Worker-only.
 */
public final class WordExport {

    private WordExport() {
    }

    /** One thing on a page, in reading order (top = PDF y of its top edge). */
    private record Item(double top, double left, List<Paragraph> paragraphs, byte[] png, double widthPt,
                        double heightPt) {
    }

    public static void export(PdfSession s, Path target) throws IOException {
        StringBuilder body = new StringBuilder();
        List<byte[]> media = new ArrayList<>();
        for (int page = 0; page < s.pageCount(); page++) {
            List<Item> items = new ArrayList<>();
            List<TextEditService.TextRun> runs = TextEditService.runs(s, page);
            for (ParagraphService.Group g : ParagraphService.group(runs)) {
                TextEditService.TextRun r = g.first();
                TextStyle st = new TextStyle(styleFamily(r.fontName()), r.fontSize(), r.rgb(), r.bold(), r.italic(),
                        false, false);
                items.add(new Item(g.bounds().y2(), g.bounds().x1(), List.of(Paragraph.of(g.text(), st)), null, 0, 0));
            }
            for (Block b : BlockService.blocks(s, page)) {
                if (b.kind() == Block.Kind.TEXT) {
                    items.add(new Item(b.bounds().y2(), b.bounds().x1(), b.paragraphs(), null, 0, 0));
                }
            }
            PDResources res = s.page(page).getResources();
            for (PageObjectService.PageObject o : PageObjectService.objects(s, page)) {
                if (o.kind() != PageObjectService.Kind.IMAGE || res == null) {
                    continue;
                }
                try {
                    PDXObject x = res.getXObject(COSName.getPDFName(o.name()));
                    if (x instanceof PDImageXObject img) {
                        BufferedImage bi = img.getImage();
                        ByteArrayOutputStream png = new ByteArrayOutputStream();
                        ImageIO.write(bi, "png", png);
                        items.add(new Item(o.bounds().y2(), o.bounds().x1(), null, png.toByteArray(),
                                o.bounds().width(), o.bounds().height()));
                    }
                } catch (IOException | RuntimeException e) {
                    // a picture that cannot be decoded is left out
                }
            }
            // reading order: top to bottom, then left to right
            items.sort((a, b) -> Math.abs(a.top() - b.top()) > 4 ? Double.compare(b.top(), a.top())
                    : Double.compare(a.left(), b.left()));
            for (Item it : items) {
                if (it.png() != null) {
                    media.add(it.png());
                    body.append(picture(media.size(), it.widthPt(), it.heightPt()));
                } else {
                    for (Paragraph p : it.paragraphs()) {
                        body.append(paragraph(p));
                    }
                }
            }
            if (page < s.pageCount() - 1) {
                body.append("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>");
            }
        }
        write(target, body.toString(), media);
    }

    private static String styleFamily(String fontName) {
        String key = io.github.pdfx.core.edit.FontMatcher.familyKey(fontName);
        return switch (key) {
            case "times" -> "Times New Roman";
            case "courier" -> "Courier New";
            case "georgia" -> "Georgia";
            case "verdana" -> "Verdana";
            case "calibri" -> "Calibri";
            default -> "Arial";
        };
    }

    private static String paragraph(Paragraph p) {
        StringBuilder sb = new StringBuilder("<w:p><w:pPr>");
        if (p.list() != Paragraph.ListType.NONE) {
            sb.append("<w:ind w:left=\"360\" w:hanging=\"360\"/>");
        }
        sb.append(String.format(Locale.ROOT, "<w:spacing w:after=\"%d\" w:line=\"%d\" w:lineRule=\"auto\"/>",
                Math.round(p.spaceAfter() * 20), Math.round(p.lineSpacing() / 1.15 * 240)));
        String jc = switch (p.align()) {
            case CENTER -> "center";
            case RIGHT -> "right";
            case JUSTIFY -> "both";
            default -> null;
        };
        if (jc != null) {
            sb.append("<w:jc w:val=\"").append(jc).append("\"/>");
        }
        sb.append("</w:pPr>");
        if (p.list() == Paragraph.ListType.BULLET) {
            sb.append(run("•\t", p.style()));
        }
        String t = p.text();
        int i = 0;
        while (i < t.length()) {
            TextStyle st = p.styleAt(i);
            int j = i + 1;
            while (j < t.length() && p.styleAt(j).equals(st)) {
                j++;
            }
            sb.append(run(t.substring(i, j), st));
            i = j;
        }
        return sb.append("</w:p>").toString();
    }

    private static String run(String text, TextStyle st) {
        StringBuilder sb = new StringBuilder("<w:r><w:rPr>");
        String f = xml(st.family());
        sb.append("<w:rFonts w:ascii=\"").append(f).append("\" w:hAnsi=\"").append(f).append("\" w:cs=\"").append(f)
                .append("\"/>");
        if (st.bold()) {
            sb.append("<w:b/>");
        }
        if (st.italic()) {
            sb.append("<w:i/>");
        }
        if (st.underline()) {
            sb.append("<w:u w:val=\"single\"/>");
        }
        if (st.strike()) {
            sb.append("<w:strike/>");
        }
        sb.append(String.format(Locale.ROOT, "<w:color w:val=\"%02X%02X%02X\"/>", c(st.rgb()[0]), c(st.rgb()[1]),
                c(st.rgb()[2])));
        sb.append("<w:sz w:val=\"").append(Math.max(2, Math.round(st.size() * 2))).append("\"/>");
        sb.append("</w:rPr><w:t xml:space=\"preserve\">").append(xml(text)).append("</w:t></w:r>");
        return sb.toString();
    }

    private static int c(float v) {
        return Math.max(0, Math.min(255, Math.round(v * 255)));
    }

    /** An inline picture (sizes in EMU: 12700 per point), at most the text width. */
    private static String picture(int n, double wPt, double hPt) {
        double scale = Math.min(1, 451 / Math.max(1, wPt)); // 451 pt: A4 text width with default margins
        long cx = Math.round(wPt * scale * 12700);
        long cy = Math.round(hPt * scale * 12700);
        return "<w:p><w:r><w:drawing><wp:inline><wp:extent cx=\"" + cx + "\" cy=\"" + cy + "\"/>"
                + "<wp:docPr id=\"" + n + "\" name=\"Picture " + n + "\"/>"
                + "<a:graphic xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\">"
                + "<a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">"
                + "<pic:pic xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">"
                + "<pic:nvPicPr><pic:cNvPr id=\"" + n + "\" name=\"image" + n + ".png\"/><pic:cNvPicPr/></pic:nvPicPr>"
                + "<pic:blipFill><a:blip r:embed=\"rIdImg" + n + "\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>"
                + "<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"" + cx + "\" cy=\"" + cy + "\"/></a:xfrm>"
                + "<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic>"
                + "</wp:inline></w:drawing></w:r></w:p>";
    }

    private static String xml(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                default -> {
                    if (ch >= 0x20 || ch == '\t') {
                        sb.append(ch);
                    }
                }
            }
        }
        return sb.toString();
    }

    private static void write(Path target, String body, List<byte[]> media) throws IOException {
        Path tmp = target.resolveSibling("." + target.getFileName() + ".tmp");
        try (OutputStream fo = Files.newOutputStream(tmp); ZipOutputStream zip = new ZipOutputStream(fo)) {
            entry(zip, "[Content_Types].xml", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                    + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                    + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                    + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                    + "<Default Extension=\"png\" ContentType=\"image/png\"/>"
                    + "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>"
                    + "</Types>");
            entry(zip, "_rels/.rels", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                    + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                    + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>"
                    + "</Relationships>");
            StringBuilder rels = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                    + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">");
            for (int i = 1; i <= media.size(); i++) {
                rels.append("<Relationship Id=\"rIdImg").append(i).append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" Target=\"media/image")
                        .append(i).append(".png\"/>");
            }
            rels.append("</Relationships>");
            entry(zip, "word/_rels/document.xml.rels", rels.toString());
            entry(zip, "word/document.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                    + "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\""
                    + " xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\""
                    + " xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\">"
                    + "<w:body>" + body + "<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/>"
                    + "<w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\"/></w:sectPr>"
                    + "</w:body></w:document>");
            for (int i = 0; i < media.size(); i++) {
                zip.putNextEntry(new ZipEntry("word/media/image" + (i + 1) + ".png"));
                zip.write(media.get(i));
                zip.closeEntry();
            }
        }
        Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private static void entry(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
