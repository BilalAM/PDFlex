package io.github.pdfx.core.content;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One paragraph of a text block: its text (no line breaks; lines are wrapped to the block width), base
 * style, alignment, line spacing (multiple of the font size), space after it, list formatting, and
 * optional style spans for parts of the text (a bold word, a red phrase).
 *
 * @param spans       character ranges with their own style; text outside every span uses {@code style}
 * @param indent      left indent of every line, in points
 * @param firstIndent extra indent of the first line (negative: a hanging first line, e.g. "2." or "•")
 * @param tabs        tab stops in points from the left edge of the block ('\t' moves to the next one;
 *                    after the last, every 36 pt)
 * @param breaks      where the lines of the original text started (character indices): the layout breaks
 *                    there too when a line is (nearly) full, so text that was not changed keeps its lines
 */
public record Paragraph(String text, TextStyle style, Align align, double lineSpacing, double spaceAfter,
                        ListType list, List<Span> spans, double indent, double firstIndent, List<Double> tabs,
                        List<Integer> breaks) {

    public enum Align { LEFT, CENTER, RIGHT, JUSTIFY }

    public enum ListType { NONE, BULLET, NUMBER }

    /** Characters [start, end) drawn with {@code style}. */
    public record Span(int start, int end, TextStyle style) {
    }

    /** Style presets (as in word processors): what "Heading 1" etc. look like. */
    public enum Preset {
        TITLE(28, true, 0.4), HEADING_1(22, true, 0.35), HEADING_2(17, true, 0.3), HEADING_3(14, true, 0.25),
        BODY(11, false, 0.5), CAPTION(9, false, 0.4), QUOTE(12, false, 0.5);

        public final double size;
        public final boolean bold;
        /** Space after the paragraph, as a multiple of the font size. */
        public final double after;

        Preset(double size, boolean bold, double after) {
            this.size = size;
            this.bold = bold;
            this.after = after;
        }

        /** Applies the preset to a paragraph, keeping its text, font family and colour. */
        public Paragraph apply(Paragraph p) {
            TextStyle s = p.style().withSize(size).withBold(bold).withItalic(this == QUOTE);
            // inline formatting other than size and weight (colour, underline ...) stays
            List<Span> keep = new ArrayList<>();
            for (Span sp : p.spans()) {
                TextStyle t = sp.style().withSize(size).withBold(bold).withItalic(this == QUOTE)
                        .withFamily(s.family());
                keep.add(new Span(sp.start(), sp.end(), t));
            }
            return new Paragraph(p.text(), s, p.align(), this.ordinal() <= HEADING_3.ordinal() ? 1.15 : 1.25,
                    size * after, p.list(), keep, p.indent(), p.firstIndent(), p.tabs());
        }
    }

    public Paragraph {
        text = text == null ? "" : text.replace("\r", "").replace("\n", " ");
        style = style == null ? TextStyle.BODY : style;
        align = align == null ? Align.LEFT : align;
        lineSpacing = lineSpacing <= 0 ? 1.25 : Math.min(4, lineSpacing);
        spaceAfter = Math.max(0, spaceAfter);
        list = list == null ? ListType.NONE : list;
        spans = normalize(spans, text.length(), style);
        indent = Math.max(0, indent);
        tabs = tabs == null ? List.of() : tabs.stream().filter(t -> t != null && t > 0).sorted().toList();
        int len = text.length();
        breaks = breaks == null ? List.of() : breaks.stream().filter(b -> b != null && b > 0 && b < len).distinct()
                .sorted().toList();
    }

    public Paragraph(String text, TextStyle style, Align align, double lineSpacing, double spaceAfter,
                     ListType list, List<Span> spans, double indent, double firstIndent, List<Double> tabs) {
        this(text, style, align, lineSpacing, spaceAfter, list, spans, indent, firstIndent, tabs, List.of());
    }

    public Paragraph(String text, TextStyle style, Align align, double lineSpacing, double spaceAfter,
                     ListType list, List<Span> spans) {
        this(text, style, align, lineSpacing, spaceAfter, list, spans, 0, 0, List.of());
    }

    public Paragraph(String text, TextStyle style, Align align, double lineSpacing, double spaceAfter, ListType list) {
        this(text, style, align, lineSpacing, spaceAfter, list, List.of());
    }

    /** The same paragraph settings with other text and spans (and no line-break hints). */
    public Paragraph with(String newText, TextStyle base, List<Span> newSpans) {
        return new Paragraph(newText, base, align, lineSpacing, spaceAfter, list, newSpans, indent, firstIndent, tabs);
    }

    /** The same paragraph settings with other text, spans and line-break hints. */
    public Paragraph with(String newText, TextStyle base, List<Span> newSpans, List<Integer> newBreaks) {
        return new Paragraph(newText, base, align, lineSpacing, spaceAfter, list, newSpans, indent, firstIndent, tabs,
                newBreaks);
    }

    public Paragraph withIndents(double left, double first, List<Double> stops) {
        return new Paragraph(text, style, align, lineSpacing, spaceAfter, list, spans, left, first, stops, breaks);
    }

    public Paragraph withSpaceAfter(double after) {
        return new Paragraph(text, style, align, lineSpacing, after, list, spans, indent, firstIndent, tabs, breaks);
    }

    /** The position of the tab stop after {@code x} (points from the block's left edge). */
    public double nextTab(double x) {
        for (double t : tabs) {
            if (t > x + 0.01) {
                return t;
            }
        }
        double step = 36;
        return (Math.floor(x / step + 1e-6) + 1) * step;
    }

    /** Sorted, clipped, without empty spans or spans equal to the base style; neighbours merged. */
    private static List<Span> normalize(List<Span> in, int len, TextStyle base) {
        if (in == null || in.isEmpty()) {
            return List.of();
        }
        List<Span> sorted = new ArrayList<>(in);
        sorted.sort(java.util.Comparator.comparingInt(Span::start));
        List<Span> out = new ArrayList<>();
        for (Span s : sorted) {
            int a = Math.max(0, s.start());
            int b = Math.min(len, s.end());
            if (b <= a || s.style() == null || s.style().equals(base)) {
                continue;
            }
            if (!out.isEmpty()) {
                Span last = out.get(out.size() - 1);
                if (a < last.end()) {
                    a = last.end(); // overlapping: the earlier span wins
                    if (b <= a) {
                        continue;
                    }
                }
                if (last.end() == a && last.style().equals(s.style())) {
                    out.set(out.size() - 1, new Span(last.start(), b, last.style()));
                    continue;
                }
            }
            out.add(new Span(a, b, s.style()));
        }
        return List.copyOf(out);
    }

    public static Paragraph of(String text, TextStyle style) {
        return new Paragraph(text, style, Align.LEFT, 1.25, style.size() * 0.5, ListType.NONE);
    }

    /** The style of character {@code i}. */
    public TextStyle styleAt(int i) {
        for (Span s : spans) {
            if (i >= s.start() && i < s.end()) {
                return s.style();
            }
        }
        return style;
    }

    /** All styles used in the paragraph. */
    public List<TextStyle> styles() {
        List<TextStyle> out = new ArrayList<>();
        out.add(style);
        for (Span s : spans) {
            if (!out.contains(s.style())) {
                out.add(s.style());
            }
        }
        return out;
    }

    /** New text, all in the base style. */
    public Paragraph withText(String t) {
        return new Paragraph(t, style, align, lineSpacing, spaceAfter, list, List.of(), indent, firstIndent, tabs);
    }

    /** One style for the whole paragraph. */
    public Paragraph withStyle(TextStyle s) {
        return new Paragraph(text, s, align, lineSpacing, spaceAfter, list, List.of(), indent, firstIndent, tabs);
    }

    /** Changes every style of the paragraph (base and spans) the same way, e.g. "make it bold". */
    public Paragraph restyleAll(java.util.function.UnaryOperator<TextStyle> f) {
        List<Span> ss = new ArrayList<>();
        for (Span s : spans) {
            ss.add(new Span(s.start(), s.end(), f.apply(s.style())));
        }
        return new Paragraph(text, f.apply(style), align, lineSpacing, spaceAfter, list, ss, indent, firstIndent, tabs,
                breaks);
    }

    public Paragraph withSpans(List<Span> ss) {
        return new Paragraph(text, style, align, lineSpacing, spaceAfter, list, ss, indent, firstIndent, tabs, breaks);
    }

    public Paragraph withAlign(Align a) {
        return new Paragraph(text, style, a, lineSpacing, spaceAfter, list, spans, indent, firstIndent, tabs, breaks);
    }

    public Paragraph withLineSpacing(double ls) {
        return new Paragraph(text, style, align, ls, spaceAfter, list, spans, indent, firstIndent, tabs, breaks);
    }

    public Paragraph withList(ListType l) {
        return new Paragraph(text, style, align, lineSpacing, spaceAfter, l, spans, indent, firstIndent, tabs, breaks);
    }

    Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("text", text);
        m.put("style", style.toMap());
        m.put("align", align.name());
        m.put("ls", lineSpacing);
        m.put("after", spaceAfter);
        m.put("list", list.name());
        if (indent != 0 || firstIndent != 0) {
            m.put("ind", indent);
            m.put("first", firstIndent);
        }
        if (!tabs.isEmpty()) {
            m.put("tabs", new ArrayList<Object>(tabs));
        }
        if (!breaks.isEmpty()) {
            m.put("breaks", new ArrayList<Object>(breaks));
        }
        if (!spans.isEmpty()) {
            List<Object> ss = new ArrayList<>();
            for (Span s : spans) {
                Map<String, Object> sm = new LinkedHashMap<>();
                sm.put("a", s.start());
                sm.put("b", s.end());
                sm.put("style", s.style().toMap());
                ss.add(sm);
            }
            m.put("spans", ss);
        }
        return m;
    }

    @SuppressWarnings("unchecked")
    static Paragraph fromMap(Map<String, Object> m) {
        List<Span> spans = new ArrayList<>();
        for (Object o : (List<Object>) m.getOrDefault("spans", List.of())) {
            Map<String, Object> sm = (Map<String, Object>) o;
            spans.add(new Span((int) TextStyle.num(sm.get("a")), (int) TextStyle.num(sm.get("b")),
                    TextStyle.fromMap((Map<String, Object>) sm.get("style"))));
        }
        return new Paragraph((String) m.get("text"), TextStyle.fromMap((Map<String, Object>) m.get("style")),
                Align.valueOf((String) m.getOrDefault("align", "LEFT")), TextStyle.num(m.getOrDefault("ls", 1.25)),
                TextStyle.num(m.getOrDefault("after", 0)), ListType.valueOf((String) m.getOrDefault("list", "NONE")),
                spans, TextStyle.num(m.getOrDefault("ind", 0)), TextStyle.num(m.getOrDefault("first", 0)),
                ((List<Object>) m.getOrDefault("tabs", List.of())).stream().map(o -> (double) TextStyle.num(o))
                        .toList(),
                ((List<Object>) m.getOrDefault("breaks", List.of())).stream().map(o -> (int) TextStyle.num(o))
                        .toList());
    }
}
