package io.github.pdfx.core.content;

import java.io.IOException;
import java.util.EnumMap;
import java.util.Map;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

/** One of the 14 standard PDF fonts (no embedding; WinAnsi characters only). The last resort. */
public final class StandardFace implements Face {

    private static final Map<Standard14Fonts.FontName, StandardFace> CACHE = new EnumMap<>(Standard14Fonts.FontName.class);

    private final Standard14Fonts.FontName name;
    private final PDType1Font font;

    private StandardFace(Standard14Fonts.FontName name) {
        this.name = name;
        this.font = new PDType1Font(name);
    }

    public static synchronized StandardFace of(Standard14Fonts.FontName name) {
        return CACHE.computeIfAbsent(name, StandardFace::new);
    }

    /** Helvetica, Times or Courier in the wanted style. */
    public static StandardFace of(String kind, boolean bold, boolean italic) {
        return of(switch (kind) {
            case "serif" -> bold && italic ? Standard14Fonts.FontName.TIMES_BOLD_ITALIC
                    : bold ? Standard14Fonts.FontName.TIMES_BOLD
                    : italic ? Standard14Fonts.FontName.TIMES_ITALIC : Standard14Fonts.FontName.TIMES_ROMAN;
            case "mono" -> bold && italic ? Standard14Fonts.FontName.COURIER_BOLD_OBLIQUE
                    : bold ? Standard14Fonts.FontName.COURIER_BOLD
                    : italic ? Standard14Fonts.FontName.COURIER_OBLIQUE : Standard14Fonts.FontName.COURIER;
            default -> bold && italic ? Standard14Fonts.FontName.HELVETICA_BOLD_OBLIQUE
                    : bold ? Standard14Fonts.FontName.HELVETICA_BOLD
                    : italic ? Standard14Fonts.FontName.HELVETICA_OBLIQUE : Standard14Fonts.FontName.HELVETICA;
        });
    }

    @Override
    public String name() {
        return name.getName();
    }

    @Override
    public String family() {
        String n = name.getName();
        return n.startsWith("Times") ? "Times" : n.startsWith("Courier") ? "Courier" : "Helvetica";
    }

    @Override
    public boolean bold() {
        return name.getName().contains("Bold");
    }

    @Override
    public boolean italic() {
        return name.getName().contains("Italic") || name.getName().contains("Oblique");
    }

    @Override
    public synchronized boolean canShow(int cp) {
        try {
            font.encode(new String(Character.toChars(cp)));
            return true;
        } catch (IOException | IllegalArgumentException e) {
            return false;
        }
    }

    @Override
    public synchronized double width(String s, double size) {
        double total = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            try {
                total += font.getStringWidth(new String(Character.toChars(cp)));
            } catch (IOException | IllegalArgumentException e) {
                total += 500;
            }
        }
        return total / 1000 * size;
    }

    @Override
    public double ascent() {
        return TextLayout.ascent(font);
    }

    @Override
    public String displayFamily() {
        String f = family();
        return f.equals("Times") ? "Times New Roman" : f.equals("Courier") ? "Courier New" : "Arial";
    }

    @Override
    public PDFont pdfFont(PDDocument doc) {
        return font;
    }
}
