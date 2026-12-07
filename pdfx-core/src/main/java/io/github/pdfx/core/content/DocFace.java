package io.github.pdfx.core.content;

import java.io.IOException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.font.PDCIDFont;
import org.apache.pdfbox.pdmodel.font.PDCIDFontType0;
import org.apache.pdfbox.pdmodel.font.PDCIDFontType2;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDFontDescriptor;
import org.apache.pdfbox.pdmodel.font.PDSimpleFont;
import org.apache.pdfbox.pdmodel.font.PDTrueTypeFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1CFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.PDType3Font;

/**
 * A font that is already in the document, reused for edited text so that it keeps the exact original
 * look and spacing (as Acrobat does). Embedded fonts are usually subsets: only the characters the
 * original text used are available; others are drawn with a similar font. The character map is built
 * from the font's ToUnicode table once; metrics are immutable afterwards (readable from any thread).
 */
public final class DocFace implements Face {

    private final PDFont font;
    private final COSBase object;
    private final String family;
    private final boolean bold;
    private final boolean italic;
    private final boolean serif;
    private final boolean mono;
    private final int codeBytes;
    private final Map<Integer, Integer> codes; // code point -> character code
    private final Map<Integer, Float> widths; // character code -> width (1/1000 em)
    private final double ascent;
    private final String displayFamily;

    private DocFace(PDFont font, String family, boolean bold, boolean italic, boolean serif, boolean mono,
                    int codeBytes, Map<Integer, Integer> codes, Map<Integer, Float> widths, double ascent) {
        this.font = font;
        this.object = font.getCOSObject();
        this.family = family;
        this.bold = bold;
        this.italic = italic;
        this.serif = serif;
        this.mono = mono;
        this.codeBytes = codeBytes;
        this.codes = codes;
        this.widths = widths;
        this.ascent = ascent;
        this.displayFamily = FontCatalog.similar(family, serif, mono);
    }

    /** The reusable face of a document font, or null if it cannot be reused (Type 3, unusual encodings). */
    static DocFace of(PDFont font) {
        try {
            if (font == null || font instanceof PDType3Font || font.getName() == null) {
                return null;
            }
            Map<Integer, Integer> codes = new HashMap<>();
            Map<Integer, Float> widths = new HashMap<>();
            int bytes;
            if (font instanceof PDType0Font t0) {
                if (t0.getCMap() == null || t0.getCMap().getName() == null
                        || !t0.getCMap().getName().startsWith("Identity")) {
                    return null;
                }
                bytes = 2;
                PDCIDFont cid = t0.getDescendantFont();
                for (int code = 1; code < 65536; code++) {
                    String u = t0.toUnicode(code);
                    if (u == null || u.codePointCount(0, u.length()) != 1) {
                        continue;
                    }
                    int gid = cid instanceof PDCIDFontType2 t2 ? t2.codeToGID(code)
                            : cid instanceof PDCIDFontType0 c0 ? c0.codeToGID(code) : code;
                    if (gid <= 0 && t0.isEmbedded()) {
                        continue;
                    }
                    add(codes, widths, u.codePointAt(0), code, t0.getWidth(code));
                }
            } else if (font instanceof PDSimpleFont simple) {
                bytes = 1;
                for (int code = 1; code < 256; code++) {
                    String u = simple.toUnicode(code);
                    if (u == null || u.codePointCount(0, u.length()) != 1 || !hasGlyph(simple, code)) {
                        continue;
                    }
                    add(codes, widths, u.codePointAt(0), code, simple.getWidth(code));
                }
            } else {
                return null;
            }
            if (codes.isEmpty()) {
                return null;
            }
            String base = font.getName();
            String lower = base.toLowerCase(Locale.ROOT);
            PDFontDescriptor fd = font.getFontDescriptor();
            boolean bold = lower.contains("bold") || lower.contains("black") || lower.contains("heavy")
                    || lower.contains("semibold") || (fd != null && (fd.isForceBold() || fd.getFontWeight() >= 600));
            boolean italic = lower.contains("italic") || lower.contains("oblique")
                    || (fd != null && (fd.isItalic() || Math.abs(fd.getItalicAngle()) > 3));
            String family = DocumentFonts.familyOf(base);
            String fk = family.toLowerCase(Locale.ROOT);
            boolean serifName = fk.contains("times") || fk.contains("serif") && !fk.contains("sans")
                    || fk.contains("roman") || fk.contains("georgia") || fk.contains("garamond")
                    || fk.contains("minion") || fk.contains("palatino") || fk.contains("cambria")
                    || fk.contains("book");
            boolean serif = serifName || (fd != null && fd.isSerif() && !fk.contains("sans"));
            boolean mono = fk.contains("mono") || fk.contains("courier") || (fd != null && fd.isFixedPitch());
            double asc = fd == null ? 0 : fd.getAscent() / 1000.0;
            if (!(asc > 0.3 && asc < 1.3)) {
                asc = 0.8;
            }
            return new DocFace(font, family, bold, italic, serif, mono, bytes, Map.copyOf(codes), Map.copyOf(widths),
                    Math.min(1.1, asc));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static void add(Map<Integer, Integer> codes, Map<Integer, Float> widths, int cp, int code, float width) {
        if (!codes.containsKey(cp)) {
            codes.put(cp, code);
            widths.put(code, width);
        }
    }

    /** True if the (possibly subset) embedded font has a glyph for the code. */
    private static boolean hasGlyph(PDSimpleFont f, int code) throws IOException {
        if (!f.isEmbedded()) {
            return true; // the viewer supplies the font
        }
        if (f instanceof PDTrueTypeFont tt) {
            return tt.codeToGID(code) > 0;
        }
        if (f instanceof PDType1Font || f instanceof PDType1CFont) {
            String name = f.getEncoding() == null ? null : f.getEncoding().getName(code);
            return name != null && !".notdef".equals(name) && f.hasGlyph(name);
        }
        return false;
    }

    COSBase object() {
        return object;
    }

    /** The number of characters this font can show (a subset has few). */
    int size() {
        return codes.size();
    }

    @Override
    public String name() {
        return font.getName();
    }

    @Override
    public String family() {
        return family;
    }

    @Override
    public boolean bold() {
        return bold;
    }

    @Override
    public boolean italic() {
        return italic;
    }

    boolean serif() {
        return serif;
    }

    boolean mono() {
        return mono;
    }

    @Override
    public boolean canShow(int cp) {
        return codes.containsKey(cp);
    }

    @Override
    public double width(String s, double size) {
        double total = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            Integer code = codes.get(cp);
            total += code == null ? 500 : widths.getOrDefault(code, 500f);
        }
        return total / 1000 * size;
    }

    @Override
    public double ascent() {
        return ascent;
    }

    @Override
    public String displayFamily() {
        return displayFamily;
    }

    @Override
    public PDFont pdfFont(PDDocument doc) {
        return font;
    }

    @Override
    public byte[] encode(PDFont f, String s) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            Integer code = codes.get(cp);
            if (code == null) {
                code = codes.getOrDefault((int) '?', codes.getOrDefault((int) ' ', 0));
            }
            if (codeBytes == 2) {
                out.write((code >> 8) & 0xFF);
            }
            out.write(code & 0xFF);
        }
        return out.toByteArray();
    }

    @Override
    public String toString() {
        return "DocFace[" + font.getName() + " " + codes.size() + " chars]";
    }
}
