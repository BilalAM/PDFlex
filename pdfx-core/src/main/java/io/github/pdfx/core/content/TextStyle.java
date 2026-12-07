package io.github.pdfx.core.content;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * How a paragraph's text looks: font family (an installed font or one of the document's), size in points,
 * colour, the bold / italic / underline / strikethrough switches, and how far the text is raised above the
 * baseline (superscript; negative: subscript), in points.
 */
public record TextStyle(String family, double size, float[] rgb, boolean bold, boolean italic, boolean underline,
                        boolean strike, double rise) {

    public static final TextStyle BODY = new TextStyle("Arial", 11, new float[] {0.13f, 0.13f, 0.13f}, false,
            false, false, false);

    public TextStyle {
        family = family == null || family.isBlank() ? "Arial" : family;
        size = Math.max(1, Math.min(400, size));
        rgb = rgb == null || rgb.length < 3 ? new float[] {0, 0, 0} : new float[] {rgb[0], rgb[1], rgb[2]};
        rise = Double.isFinite(rise) ? Math.max(-size * 2, Math.min(size * 2, rise)) : 0;
    }

    public TextStyle(String family, double size, float[] rgb, boolean bold, boolean italic, boolean underline,
                     boolean strike) {
        this(family, size, rgb, bold, italic, underline, strike, 0);
    }

    public TextStyle withRise(double r) {
        return new TextStyle(family, size, rgb, bold, italic, underline, strike, r);
    }

    public TextStyle withFamily(String f) {
        return new TextStyle(f, size, rgb, bold, italic, underline, strike, rise);
    }

    public TextStyle withSize(double s) {
        return new TextStyle(family, s, rgb, bold, italic, underline, strike, rise);
    }

    public TextStyle withColor(float[] c) {
        return new TextStyle(family, size, c, bold, italic, underline, strike, rise);
    }

    public TextStyle withBold(boolean b) {
        return new TextStyle(family, size, rgb, b, italic, underline, strike, rise);
    }

    public TextStyle withItalic(boolean i) {
        return new TextStyle(family, size, rgb, bold, i, underline, strike, rise);
    }

    public TextStyle withUnderline(boolean u) {
        return new TextStyle(family, size, rgb, bold, italic, u, strike, rise);
    }

    public TextStyle withStrike(boolean s) {
        return new TextStyle(family, size, rgb, bold, italic, underline, s, rise);
    }

    Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("font", family);
        m.put("size", size);
        m.put("rgb", List.of(rgb[0], rgb[1], rgb[2]));
        m.put("b", bold);
        m.put("i", italic);
        m.put("u", underline);
        m.put("s", strike);
        if (rise != 0) {
            m.put("rise", rise);
        }
        return m;
    }

    @SuppressWarnings("unchecked")
    static TextStyle fromMap(Map<String, Object> m) {
        List<Object> c = (List<Object>) m.getOrDefault("rgb", List.of(0, 0, 0));
        float[] rgb = {num(c.get(0)), num(c.get(1)), num(c.get(2))};
        return new TextStyle((String) m.get("font"), num(m.getOrDefault("size", 11)), rgb,
                Boolean.TRUE.equals(m.get("b")), Boolean.TRUE.equals(m.get("i")), Boolean.TRUE.equals(m.get("u")),
                Boolean.TRUE.equals(m.get("s")), num(m.getOrDefault("rise", 0)));
    }

    static float num(Object o) {
        return o instanceof Number n ? n.floatValue() : 0f;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof TextStyle t && t.family.equals(family) && t.size == size && t.bold == bold
                && t.italic == italic && t.underline == underline && t.strike == strike && t.rise == rise
                && java.util.Arrays.equals(t.rgb, rgb);
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(family, size, bold, italic, underline, strike, rise,
                java.util.Arrays.hashCode(rgb));
    }
}
