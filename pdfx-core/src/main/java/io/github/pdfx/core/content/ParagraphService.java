package io.github.pdfx.core.content;

import io.github.pdfx.core.edit.TextEditService;
import io.github.pdfx.core.edit.TextEditService.TextRun;
import io.github.pdfx.core.geom.Box;
import io.github.pdfx.core.undo.Command;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Paragraphs of existing page text, as Acrobat shows them in Edit mode. The runs of the page are first
 * joined into visual lines (a bold word, a link or an underlined name is a run of its own within the
 * line), then lines that follow each other at a regular distance, with the same size and aligned edges,
 * into paragraphs. A paragraph keeps its look when it is turned into a PDFx text block for editing: every
 * character's font, size, colour, weight, slant, underline and strike-through, the alignment (left,
 * centred, right, justified), the first-line or hanging indent, list numbers with their tab, and the
 * line spacing.
 */
public final class ParagraphService {

    /**
     * A paragraph of page text.
     *
     * @param runs        indices of the runs in reading order
     * @param texts       their texts (to detect that the page changed)
     * @param lineSpacing distance between baselines divided by the font size
     * @param paragraph   the paragraph as an editable, formatted paragraph
     * @param left        left edge of the paragraph's box, along the text direction (page space)
     * @param width       width of the box
     * @param lines       number of lines
     */
    public record Group(List<Integer> runs, List<String> texts, String text, Box bounds, TextRun first,
                        double lineSpacing, Paragraph paragraph, double left, double width, int lines) {
    }

    /** One visual line: runs on the same baseline, left to right. */
    private record Line(List<TextRun> runs, double left, double right, double across, double size,
                        double[] dir, double[] up) {
        TextRun first() {
            return runs.get(0);
        }
    }

    /** List markers: bullets, "2.", "(a)", "iv)", "1.2" ... */
    private static final Pattern MARKER = Pattern.compile(
            "[•●○■□▪▫‣◦\\-–—*➢➤►✓✔]|\\(?[0-9]{1,3}(\\.[0-9]{1,3})*[.)]?|\\(?[a-zA-Z][.)]|\\(?[ivxlcdmIVXLCDM]{1,6}[.)]");

    private ParagraphService() {
    }

    /** Groups the runs of a page into paragraphs (pure function, any thread). */
    public static List<Group> group(List<TextRun> runs) {
        return group(runs, null);
    }

    /**
     * Groups the runs of a page into paragraphs.
     *
     * @param page the page's crop box (to recognise centred single lines), may be null
     */
    public static List<Group> group(List<TextRun> runs, Box page) {
        List<Line> lines = lines(runs);
        double colMin = Double.MAX_VALUE;
        double colMax = -Double.MAX_VALUE;
        for (Line l : lines) {
            colMin = Math.min(colMin, l.left());
            colMax = Math.max(colMax, l.right());
        }
        List<Group> out = new ArrayList<>();
        List<Line> cur = new ArrayList<>();
        for (Line l : lines) {
            if (!cur.isEmpty() && !continues(cur, l)) {
                out.add(make(cur, colMin, colMax, page));
                cur = new ArrayList<>();
            }
            cur.add(l);
        }
        if (!cur.isEmpty()) {
            out.add(make(cur, colMin, colMax, page));
        }
        return out;
    }

    // ------------------------------------------------------------------ lines

    private static double along(double[] p, double[] d) {
        return p[0] * d[0] + p[1] * d[1];
    }

    private static List<Line> lines(List<TextRun> runs) {
        List<Line> out = new ArrayList<>();
        List<TextRun> cur = new ArrayList<>();
        for (TextRun r : runs) {
            if (r.renderMode() == 3 || r.text().isBlank()) {
                continue; // invisible text (a scan's OCR layer) is not offered as a paragraph
            }
            if (!cur.isEmpty() && !sameLine(cur, r)) {
                out.add(line(cur));
                cur = new ArrayList<>();
            }
            cur.add(r);
        }
        if (!cur.isEmpty()) {
            out.add(line(cur));
        }
        return out;
    }

    /** True if {@code next} continues the line made of {@code cur} (to its right, on the same baseline). */
    private static boolean sameLine(List<TextRun> cur, TextRun next) {
        TextRun prev = cur.get(cur.size() - 1);
        double[] d = prev.dir();
        if (d[0] * next.dir()[0] + d[1] * next.dir()[1] < 0.99) {
            return false;
        }
        double[] u = prev.up();
        double size = Math.max(prev.fontSize(), next.fontSize());
        double off = (next.baseline()[0] - prev.baseline()[0]) * u[0] + (next.baseline()[1] - prev.baseline()[1]) * u[1];
        if (Math.abs(off) > size * 0.4) {
            return false; // superscripts (a raised "th") stay on the line; the next line does not
        }
        double gap = next.startAlong() - prev.endAlong();
        if (gap < -size * 0.5) {
            return false; // goes back: a new line or another column
        }
        // after a list number ("2.") a tab may leave a wide gap; elsewhere a wide gap means a table column
        boolean afterMarker = cur.size() == 1 && MARKER.matcher(prev.text().strip()).matches();
        return gap < size * (afterMarker ? 12 : 3);
    }

    private static Line line(List<TextRun> runs) {
        List<TextRun> sorted = new ArrayList<>(runs);
        sorted.sort(Comparator.comparingDouble(TextRun::startAlong));
        double left = Double.MAX_VALUE;
        double right = -Double.MAX_VALUE;
        Map<Double, Integer> sizes = new HashMap<>();
        for (TextRun r : sorted) {
            left = Math.min(left, r.startAlong() + (r.xs().length > 0 ? r.xs()[0] : 0));
            right = Math.max(right, r.endAlong());
            sizes.merge(round(r.fontSize()), r.text().length(), Integer::sum);
        }
        // the size most of the line's characters have (a small footnote mark does not count)
        double size = sizes.entrySet().stream().max(Map.Entry.comparingByValue()).get().getKey();
        TextRun f = sorted.get(0);
        for (TextRun r : sorted) {
            if (round(r.fontSize()) == size) {
                f = r; // the line's baseline is that of its normal text, not of a raised "th"
                break;
            }
        }
        double across = f.baseline()[0] * f.up()[0] + f.baseline()[1] * f.up()[1];
        return new Line(sorted, left, right, across, size, f.dir(), f.up());
    }

    private static double round(double size) {
        return Math.round(size * 20) / 20.0;
    }

    // ------------------------------------------------------------------ paragraphs

    /** Whether line {@code next} continues the paragraph made of {@code cur}. */
    private static boolean continues(List<Line> cur, Line next) {
        Line prev = cur.get(cur.size() - 1);
        Line first = cur.get(0);
        double size = prev.size();
        if (prev.dir()[0] * next.dir()[0] + prev.dir()[1] * next.dir()[1] < 0.99) {
            return false;
        }
        if (Math.abs(size - next.size()) > Math.max(0.6, size * 0.12)) {
            return false;
        }
        double down = prev.across() - next.across(); // positive: next line is below
        if (down < size * 0.8 || down > size * 3.2) {
            return false; // the same line, or a gap (new paragraph)
        }
        if (cur.size() >= 2) {
            // the distance between lines stays regular
            Line p2 = cur.get(cur.size() - 2);
            double prevDown = p2.across() - prev.across();
            if (Math.abs(prevDown - down) > size * 0.25) {
                return false;
            }
        }
        if (startsWithMarker(next)) {
            return false; // a new list item or numbered paragraph
        }
        // the previous line was full: the next line's first word did not fit on it (text wraps greedily)
        double colRight = Math.max(prev.right(), next.right());
        for (Line l : cur) {
            colRight = Math.max(colRight, l.right());
        }
        double firstWord = firstWordWidth(next);
        boolean full = prev.right() + size * 0.25 + firstWord > colRight - size * 0.3;
        // left edges: aligned, or the first line indented / hanging
        double dLeft = next.left() - prev.left();
        boolean aligned = Math.abs(dLeft) < size * 0.6;
        boolean firstIndented = cur.size() == 1 && dLeft < 0 && dLeft > -size * 10;
        boolean hanging = cur.size() == 1 && startsWithMarker(first) && dLeft > 0
                && Math.abs(next.left() - textStart(first)) < size * 0.8;
        double centerPrev = (prev.left() + prev.right()) / 2;
        double centerNext = (next.left() + next.right()) / 2;
        boolean centred = Math.abs(centerPrev - centerNext) < size * 0.8 && !aligned;
        boolean rightAligned = Math.abs(prev.right() - next.right()) < size * 0.6 && !aligned;
        if (cur.size() >= 2) {
            // later lines line up with the second line
            Line second = cur.get(1);
            aligned |= Math.abs(next.left() - second.left()) < size * 0.6;
        }
        return full && (aligned || firstIndented || hanging || centred || rightAligned);
    }

    private static boolean startsWithMarker(Line l) {
        String t = l.first().text().strip();
        int sp = t.indexOf(' ');
        String head = sp < 0 ? t : t.substring(0, sp);
        if (!MARKER.matcher(head).matches()) {
            return false;
        }
        // a marker is followed by a gap (a tab), or is a run of its own
        double size = l.size();
        if (sp < 0) {
            return l.runs().size() > 1 && head.length() <= 6;
        }
        TextRun r = l.first();
        int after = sp;
        while (after < t.length() && t.charAt(after) == ' ') {
            after++;
        }
        int off = r.text().indexOf(t);
        double gap = r.xs()[off + after] - (off + sp < r.xs().length ? r.xs()[off + sp] : r.end());
        return gap > size * 0.8 || head.equals("•") || head.equals("●") || head.equals("▪");
    }

    /** Where the text after a list marker starts (along the line). */
    private static double textStart(Line l) {
        TextRun r = l.first();
        String t = r.text();
        int sp = t.indexOf(' ');
        if (sp < 0) {
            return l.runs().size() > 1 ? l.runs().get(1).startAlong() + l.runs().get(1).xs()[0] : l.right();
        }
        int after = sp;
        while (after < t.length() && t.charAt(after) == ' ') {
            after++;
        }
        return after < t.length() ? r.startAlong() + r.xs()[after] : l.right();
    }

    private static double firstWordWidth(Line l) {
        TextRun r = l.first();
        String t = r.text();
        int sp = t.indexOf(' ');
        double end = sp < 0 ? r.end() : r.xs()[sp];
        return Math.max(0, end - r.xs()[0]);
    }

    /** Builds the editable paragraph of some lines: text, styles, alignment, indents and tab. */
    private static Group make(List<Line> lines, double colMin, double colMax, Box page) {
        List<Integer> idx = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        List<TextStyle> styles = new ArrayList<>();
        Box bounds = null;
        Line first = lines.get(0);
        double size = first.size();
        double tabAt = -1;
        boolean marker = startsWithMarker(first);
        List<Integer> breaks = new ArrayList<>();
        for (int li = 0; li < lines.size(); li++) {
            Line l = lines.get(li);
            TextRun prevRun = null;
            boolean lineStart = li > 0;
            for (TextRun r : l.runs()) {
                idx.add(r.index());
                texts.add(r.text());
                bounds = bounds == null ? r.bounds() : bounds.union(r.bounds());
                String t = r.text();
                if (!text.isEmpty()) {
                    char lastCh = text.charAt(text.length() - 1);
                    if (prevRun == null) {
                        // a new line; a word broken after a hyphen ("non-" / "compliance") is joined again
                        // (the hyphen stays: word processors only break at real hyphens unless told to
                        // hyphenate, and a real hyphen must not be lost)
                        boolean hyphen = (lastCh == '-' || lastCh == '\u00AD') && !t.isEmpty()
                                && Character.isLetter(t.charAt(0)) && text.length() >= 2
                                && Character.isLetter(text.charAt(text.length() - 2));
                        if (hyphen && lastCh == '\u00AD') {
                            text.setLength(text.length() - 1); // a soft hyphen: only shown at a line end
                            styles.remove(styles.size() - 1);
                        } else if (hyphen) {
                            // joined without a space
                        } else if (lastCh != ' ') {
                            text.append(' ');
                            styles.add(styles.get(styles.size() - 1));
                        }
                    } else {
                        double gap = r.startAlong() + r.xs()[0] - prevRun.endAlong();
                        if (li == 0 && marker && prevRun == l.first() && gap > size * 0.8) {
                            text.append('\t');
                            styles.add(styles.get(styles.size() - 1));
                            tabAt = r.startAlong() + r.xs()[0];
                        } else if (gap > size * 0.12 && lastCh != ' ' && !t.startsWith(" ")) {
                            text.append(' ');
                            styles.add(styles.get(styles.size() - 1));
                        }
                    }
                }
                if (lineStart) {
                    breaks.add(text.length());
                    lineStart = false;
                }
                int base = text.length();
                double raised = r.baseline()[0] * r.up()[0] + r.baseline()[1] * r.up()[1] - l.across();
                double rise = Math.abs(raised) > l.size() * 0.12 ? Math.round(raised * 100) / 100.0 : 0;
                String fam = DocumentFonts.familyOf(r.fontName());
                for (int i = 0; i < t.length(); i++) {
                    char c = t.charAt(i);
                    TextStyle st = new TextStyle(fam, round(r.fontSize()), r.rgb(),
                            r.bold(), r.italic(), r.underline().get(i), r.strike().get(i), rise);
                    if (li == 0 && marker && prevRun == null && r == l.first() && c == ' ' && tabAt < 0) {
                        // "2.<wide gap>It was": the gap after the number is a tab
                        int after = i;
                        while (after < t.length() && t.charAt(after) == ' ') {
                            after++;
                        }
                        if (after < t.length() && r.xs()[after] - r.xs()[i] > size * 0.8) {
                            text.append('\t');
                            styles.add(st);
                            tabAt = r.startAlong() + r.xs()[after];
                            i = after - 1;
                            continue;
                        }
                    }
                    text.append(c);
                    styles.add(st);
                }
                if (text.length() == base) {
                    continue;
                }
                prevRun = r;
            }
        }
        // base style: the one most characters have
        Map<TextStyle, Integer> count = new HashMap<>();
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) != ' ' && text.charAt(i) != '\t') {
                count.merge(styles.get(i), 1, Integer::sum);
            }
        }
        TextStyle baseStyle = count.isEmpty() ? styles.get(0)
                : count.entrySet().stream().max(Map.Entry.comparingByValue()).get().getKey();
        List<Paragraph.Span> spans = new ArrayList<>();
        int i = 0;
        while (i < text.length()) {
            TextStyle s = styles.get(i);
            int j = i + 1;
            while (j < text.length() && styles.get(j).equals(s)) {
                j++;
            }
            if (!s.equals(baseStyle)) {
                spans.add(new Paragraph.Span(i, j, s));
            }
            i = j;
        }

        // geometry and alignment
        double ls = 1.2;
        if (lines.size() >= 2) {
            ls = (lines.get(0).across() - lines.get(1).across()) / Math.max(1, size);
        }
        double minLeft = Double.MAX_VALUE;
        double maxRight = -Double.MAX_VALUE;
        for (Line l : lines) {
            minLeft = Math.min(minLeft, l.left());
            maxRight = Math.max(maxRight, l.right());
        }
        double bodyLeft = lines.size() >= 2 ? lines.get(1).left() : first.left();
        Paragraph.Align align = align(lines, page, colMin, colMax);
        double left;
        double width;
        double eps = 0.5;
        switch (align) {
            case JUSTIFY -> {
                left = minLeft;
                width = maxRight - minLeft;
            }
            case CENTER -> {
                double centre = (lines.get(0).left() + lines.get(0).right()) / 2;
                double half;
                if (lines.size() == 1) {
                    // a single centred line (a title): room to grow on both sides
                    half = Math.max(maxRight - centre, Math.min(centre - colMin, colMax - centre));
                } else {
                    half = maxRight - centre + eps;
                    for (Line l : lines) {
                        half = Math.max(half, Math.max(l.right() - centre, centre - l.left()) + eps);
                    }
                }
                left = centre - half;
                width = 2 * half;
            }
            case RIGHT -> {
                left = minLeft - eps;
                width = maxRight - left;
            }
            default -> {
                left = minLeft;
                width = maxRight - minLeft + eps;
                if (lines.size() == 1) {
                    // a single line (heading, list entry): room up to the right edge of the page's text
                    width = Math.max(width, colMax - minLeft);
                }
            }
        }
        double indent = 0;
        double firstIndent = 0;
        if (align == Paragraph.Align.LEFT || align == Paragraph.Align.JUSTIFY) {
            indent = Math.max(0, bodyLeft - left);
            firstIndent = first.left() - left - indent;
            if (lines.size() == 1 && marker && tabAt > 0) {
                // a one-line list item: following lines would hang under the text
                indent = Math.max(0, tabAt - left);
                firstIndent = first.left() - left - indent;
            }
        }
        List<Double> tabs = new ArrayList<>();
        if (tabAt > 0) {
            tabs.add(tabAt - left);
        }
        Paragraph p = new Paragraph(text.toString(), baseStyle, align, Math.max(1.0, Math.min(3.5, ls)), 0,
                Paragraph.ListType.NONE, spans, indent, firstIndent, tabs, breaks);
        String plain = text.toString().replace('\t', ' ');
        return new Group(List.copyOf(idx), List.copyOf(texts), plain, bounds, first.first(), ls, p, left, width,
                lines.size());
    }

    /** Alignment from the line edges (and, for justified text, the wider word gaps). */
    private static Paragraph.Align align(List<Line> lines, Box page, double colMin, double colMax) {
        Line first = lines.get(0);
        double size = first.size();
        if (lines.size() == 1) {
            double centre = (first.left() + first.right()) / 2;
            double colCentre = (colMin + colMax) / 2;
            double pageCentre = page == null ? colCentre
                    : (page.x1() + page.x2()) / 2 * first.dir()[0] + (page.y1() + page.y2()) / 2 * first.dir()[1];
            double pageWidth = page == null ? colMax - colMin
                    : Math.abs(page.width() * first.dir()[0]) + Math.abs(page.height() * first.dir()[1]);
            boolean narrow = first.right() - first.left() < (colMax - colMin) * 0.8;
            if (narrow && first.left() - colMin > size * 2
                    && (Math.abs(centre - colCentre) < size * 0.8 || Math.abs(centre - pageCentre) < pageWidth * 0.015)) {
                return Paragraph.Align.CENTER;
            }
            if (narrow && Math.abs(first.right() - colMax) < size * 0.5 && first.left() - colMin > size * 4) {
                return Paragraph.Align.RIGHT;
            }
            return Paragraph.Align.LEFT;
        }
        double maxRight = -Double.MAX_VALUE;
        for (Line l : lines) {
            maxRight = Math.max(maxRight, l.right());
        }
        boolean flushRight = true;
        boolean flushLeft = true;
        boolean sameCentre = true;
        double c0 = (first.left() + first.right()) / 2;
        double bodyLeft = lines.get(1).left();
        for (int k = 0; k < lines.size(); k++) {
            Line l = lines.get(k);
            if (k < lines.size() - 1 && Math.abs(l.right() - maxRight) > size * 0.6) {
                flushRight = false;
            }
            if (k > 0 && Math.abs(l.left() - bodyLeft) > size * 0.6) {
                flushLeft = false;
            }
            if (Math.abs((l.left() + l.right()) / 2 - c0) > size * 0.8) {
                sameCentre = false;
            }
        }
        boolean lastShort = lines.get(lines.size() - 1).right() < maxRight - size;
        if (flushRight && flushLeft) {
            if (lines.size() >= 3 || stretched(lines)) {
                return Paragraph.Align.JUSTIFY;
            }
            return lastShort ? Paragraph.Align.LEFT : Paragraph.Align.JUSTIFY;
        }
        if (sameCentre && !flushLeft) {
            return Paragraph.Align.CENTER;
        }
        boolean rightEdges = true;
        for (Line l : lines) {
            if (Math.abs(l.right() - maxRight) > size * 0.6) {
                rightEdges = false;
            }
        }
        if (rightEdges && !flushLeft) {
            return Paragraph.Align.RIGHT;
        }
        return Paragraph.Align.LEFT;
    }

    /** True if the first line's word gaps are clearly wider than the last line's (justified spacing). */
    private static boolean stretched(List<Line> lines) {
        double a = averageGap(lines.get(0));
        double b = averageGap(lines.get(lines.size() - 1));
        if (b <= 0) {
            b = lines.get(0).size() * 0.28;
        }
        return a > b * 1.2;
    }

    private static double averageGap(Line l) {
        double total = 0;
        int n = 0;
        for (TextRun r : l.runs()) {
            String t = r.text();
            for (int i = 0; i + 1 < t.length(); i++) {
                if (t.charAt(i) == ' ' && t.charAt(i + 1) != ' ' && i > 0) {
                    total += r.xs()[i + 1] - r.xs()[i];
                    n++;
                }
            }
        }
        return n == 0 ? 0 : total / n;
    }

    /** An installed or document font family for a PDF font name ("ArialMT" -> "Arial"). */
    static String family(String fontName) {
        return DocumentFonts.familyOf(fontName);
    }

    // ------------------------------------------------------------------ blocks

    /**
     * The text block that takes the place of a paragraph: same position, box, styles, alignment, indents
     * and line spacing, so that it looks unchanged until it is edited.
     *
     * @param pageRotation the page's /Rotate (the block is laid out upright on screen)
     */
    public static Block toBlock(Group g, int pageRotation, String id, TextLayout.Faces faces) {
        return toBlock(g, List.of(g.paragraph()), pageRotation, id, faces);
    }

    /** As {@link #toBlock(Group, int, String, TextLayout.Faces)} with a new, plain text. */
    public static Block toBlock(Group g, String newText, int pageRotation, String id) {
        return toBlock(g, List.of(g.paragraph().withText(newText)), pageRotation, id, Fonts.of(null));
    }

    /** The block for a paragraph with (edited) paragraphs, placed where the paragraph was. */
    public static Block toBlock(Group g, List<Paragraph> paragraphs, int pageRotation, String id,
                                TextLayout.Faces faces) {
        TextRun r = g.first();
        double[] d = r.dir();
        double[] u = r.up();
        double[] right = rightVector(pageRotation);
        double[] up = upVector(pageRotation);
        // the turn of the text against the page as displayed (rotated text, a diagonal watermark ...)
        double angle = Math.toDegrees(Math.atan2(right[0] * d[1] - right[1] * d[0], right[0] * d[0] + right[1] * d[1]));
        if (Math.abs(angle) < 0.5) {
            angle = 0;
        }
        // where the first baseline lies below the block's top (from the same layout the block will use)
        TextLayout.Result layout = TextLayout.layout(List.of(g.paragraph()), g.width(), faces);
        double firstBaseline = layout.lines().isEmpty() ? r.fontSize() : layout.lines().get(0).baseline();
        double height = TextLayout.layout(paragraphs, g.width(), faces).height();
        double[] b = r.baseline();
        // the displayed top-left corner of the text's own frame
        double alongB = b[0] * d[0] + b[1] * d[1];
        double px = b[0] + d[0] * (g.left() - alongB) + u[0] * firstBaseline;
        double py = b[1] + d[1] * (g.left() - alongB) + u[1] * firstBaseline;
        if (angle == 0) {
            return Block.text(id, px, py, g.width(), pageRotation, paragraphs);
        }
        // a turned block: the unturned box has the same centre
        double w = g.width();
        double cx = px + d[0] * w / 2 - u[0] * height / 2;
        double cy = py + d[1] * w / 2 - u[1] * height / 2;
        double qx = cx - right[0] * w / 2 + up[0] * height / 2;
        double qy = cy - right[1] * w / 2 + up[1] * height / 2;
        return Block.text(id, qx, qy, w, pageRotation, paragraphs).withHeight(height).withAngle(angle);
    }

    /** The PDF direction of "right" on screen for a page displayed with {@code rot}. */
    private static double[] rightVector(int rot) {
        return switch (rot) {
            case 90 -> new double[] {0, 1};
            case 180 -> new double[] {-1, 0};
            case 270 -> new double[] {0, -1};
            default -> new double[] {1, 0};
        };
    }

    /** The PDF direction of "up" on screen for a page displayed with {@code rot}. */
    private static double[] upVector(int rot) {
        return switch (rot) {
            case 90 -> new double[] {-1, 0};
            case 180 -> new double[] {0, -1};
            case 270 -> new double[] {1, 0};
            default -> new double[] {0, 1};
        };
    }

    /** Replaces the paragraph's lines with {@code block} (one undoable step). */
    public static Command replace(int pageIndex, Group g, Block block) {
        return TextEditService.replaceRuns(pageIndex, g.runs(), g.texts(), "Edit Paragraph",
                (doc, page) -> BlockService.write(doc, page, block));
    }
}
