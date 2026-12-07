package io.github.pdfx.core.text;

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.apache.pdfbox.util.Matrix;

/** Builds {@link PageText} with glyph geometry using PDFBox's text stripper. */
public final class TextExtractor {

    private static final double ASCENT = 0.88;
    private static final double DESCENT = 0.24;

    private TextExtractor() {
    }

    /** Must be called on the thread that owns {@code doc}. */
    public static PageText extract(PDDocument doc, int pageIndex) throws IOException {
        PDPage page = doc.getPage(pageIndex);
        PDRectangle crop = page.getCropBox();
        Collector c = new Collector(crop.getLowerLeftX(), crop.getLowerLeftY());
        c.setSortByPosition(false);
        c.setStartPage(pageIndex + 1);
        c.setEndPage(pageIndex + 1);
        c.setAddMoreFormatting(false);
        c.writeText(doc, Writer.nullWriter());
        return c.result(pageIndex);
    }

/**
 * Oriented glyph box in PDF user space for a text position. {@code offsetX/Y} is the CropBox origin
 * (PDFBox reports positions relative to it). Returns null for degenerate glyphs.
 */
    /** The point on the baseline where a glyph starts (its box starts a little below, on the descent line). */
    public static double[] baselineOf(Glyph g) {
        double d = g.fontSize() * DESCENT;
        return new double[] {g.ox() + g.upX() * d, g.oy() + g.upY() * d};
    }

    public static Glyph glyphOf(TextPosition tp, double offsetX, double offsetY) {
        Matrix m = tp.getTextMatrix(); // crop-relative user space (PDFBox subtracts the CropBox origin)
        double ax = m.getValue(0, 0), ay = m.getValue(0, 1);
        double cx = m.getValue(1, 0), cy = m.getValue(1, 1);
        double sx = m.getTranslateX(), sy = m.getTranslateY();
        double ex = tp.getEndX(), ey = tp.getEndY();
        double aLen = Math.hypot(ax, ay);
        double fs = Math.hypot(cx, cy);
        if (aLen < 1e-6 || fs < 1e-6 || !Double.isFinite(fs)) {
            return null;
        }
        double dx = ax / aLen, dy = ay / aLen;
        double ux = cx / fs, uy = cy / fs;
        // remove the skew component so "up" is perpendicular to the baseline
        double dot = ux * dx + uy * dy;
        ux -= dot * dx;
        uy -= dot * dy;
        double uLen = Math.hypot(ux, uy);
        if (uLen < 1e-6) {
            ux = -dy;
            uy = dx;
        } else {
            ux /= uLen;
            uy /= uLen;
        }
        double width = (ex - sx) * dx + (ey - sy) * dy;
        if (!(width > 0)) {
            width = Math.max(tp.getWidthDirAdj(), fs * 0.2);
        }
        double ox = sx - ux * fs * DESCENT + offsetX;
        double oy = sy - uy * fs * DESCENT + offsetY;
        return new Glyph(ox, oy, dx, dy, ux, uy, width, fs * (ASCENT + DESCENT), fs);
    }


    private static final class Collector extends PDFTextStripper {
        private final double offsetX;
        private final double offsetY;
        private final StringBuilder text = new StringBuilder();
        private final List<Integer> map = new ArrayList<>();
        private final List<Glyph> glyphs = new ArrayList<>();
        /** Text index where each line starts. */
        private final List<Integer> lineStarts = new ArrayList<>(List.of(0));
        /** Lines whose right-to-left glyphs came in logical (reading) order. */
        private final java.util.Set<Integer> logicalLines = new java.util.HashSet<>();
        private boolean prevRtl;

        Collector(double offsetX, double offsetY) {
            this.offsetX = offsetX;
            this.offsetY = offsetY;
        }

        @Override
        protected void writeString(String ignored, List<TextPosition> positions) {
            for (TextPosition tp : positions) {
                Glyph g = toGlyph(tp);
                if (g == null) {
                    continue;
                }
                String u = tp.getUnicode();
                if (u == null || u.isEmpty()) {
                    u = "\uFFFD";
                }
                u = normalize(u);
                boolean rtl = isRtl(u);
                // Word and line breaks are derived from geometry instead of PDFTextStripper's heuristics,
                // which assume text that is upright relative to the page rotation.
                Glyph prev = glyphs.isEmpty() ? null : glyphs.get(glyphs.size() - 1);
                if (prev != null) {
                    boolean forward = prev.sameLine(g);
                    boolean backward = !forward && rtl && prevRtl && prev.sameLineRtl(g);
                    if (!forward && !backward) {
                        appendSeparator('\n');
                        lineStarts.add(text.length());
                    } else {
                        double gap = backward ? -prev.along(g.ox(), g.oy()) - g.width()
                                : prev.along(g.ox(), g.oy()) - prev.width();
                        if (gap > 0.15 * Math.max(prev.fontSize(), g.fontSize()) && !Character.isWhitespace(u.charAt(0))) {
                            appendSeparator(' ');
                        }
                        if (backward) {
                            logicalLines.add(lineStarts.get(lineStarts.size() - 1));
                        }
                    }
                }
                prevRtl = rtl;
                int gi = glyphs.size();
                glyphs.add(g);
                for (int i = 0; i < u.length(); i++) {
                    text.append(u.charAt(i));
                    map.add(gi);
                }
            }
        }

        @Override
        protected void writeWordSeparator() {
            // handled in writeString
        }

        @Override
        protected void writeLineSeparator() {
            // handled in writeString
        }

        private void appendSeparator(char c) {
            if (text.isEmpty()) {
                return;
            }
            char last = text.charAt(text.length() - 1);
            boolean inserted = map.get(map.size() - 1) < 0;
            if (!Character.isWhitespace(last)) {
                text.append(c);
                map.add(-1);
            } else if (c == '\n' && last == ' ' && inserted) {
                text.setCharAt(text.length() - 1, '\n');
            } else if (c == '\n' && last != '\n' && !inserted) {
                text.append('\n'); // the line ended with a real space glyph
                map.add(-1);
            }
        }

        private Glyph toGlyph(TextPosition tp) {
            return glyphOf(tp, offsetX, offsetY);
        }

        PageText result(int pageIndex) {
            int[] arr = new int[map.size()];
            for (int i = 0; i < arr.length; i++) {
                arr[i] = map.get(i);
            }
            char[] chars = text.toString().toCharArray();
            // right-to-left lines whose glyphs were placed left to right (visual order): reorder them into
            // reading order, as PDFBox does
            for (int k = 0; k < lineStarts.size(); k++) {
                int from = lineStarts.get(k);
                int to = k + 1 < lineStarts.size() ? lineStarts.get(k + 1) : chars.length;
                while (to > from && chars[to - 1] == '\n') {
                    to--;
                }
                if (to - from > 1 && !logicalLines.contains(from) && hasRtl(chars, from, to)) {
                    reorder(chars, arr, from, to);
                }
            }
            return new PageText(pageIndex, new String(chars), arr, glyphs);
        }
    }

    /** Ligatures and presentation forms (ﬁ, ﬂ, Arabic forms) become plain letters for search and copy. */
    static String normalize(String u) {
        for (int i = 0; i < u.length(); i++) {
            char c = u.charAt(i);
            if ((c >= 0xFB00 && c <= 0xFB4F) || (c >= 0xFE70 && c <= 0xFEFF) || (c >= 0xFB50 && c <= 0xFDFF)) {
                return java.text.Normalizer.normalize(u, java.text.Normalizer.Form.NFKC);
            }
        }
        return u;
    }

    static boolean isRtl(String u) {
        for (int i = 0; i < u.length(); i++) {
            byte d = Character.getDirectionality(u.charAt(i));
            if (d == Character.DIRECTIONALITY_RIGHT_TO_LEFT || d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasRtl(char[] c, int from, int to) {
        return isRtl(new String(c, from, to - from));
    }

    /** Converts a visually ordered line into logical order (reverses right-to-left runs). */
    private static void reorder(char[] chars, int[] map, int from, int to) {
        String line = new String(chars, from, to - from);
        java.text.Bidi bidi = new java.text.Bidi(line, java.text.Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT);
        if (bidi.isLeftToRight()) {
            return;
        }
        int runs = bidi.getRunCount();
        byte[] levels = new byte[runs];
        Integer[] order = new Integer[runs];
        for (int r = 0; r < runs; r++) {
            levels[r] = (byte) bidi.getRunLevel(r);
            order[r] = r;
        }
        java.text.Bidi.reorderVisually(levels, 0, order, 0, runs);
        char[] outC = new char[to - from];
        int[] outM = new int[to - from];
        int w = 0;
        for (int k = 0; k < runs; k++) {
            int r = order[k];
            int s = bidi.getRunStart(r);
            int e = bidi.getRunLimit(r);
            boolean reverse = (bidi.getRunLevel(r) & 1) == 1;
            for (int i = 0; i < e - s; i++) {
                int src = reverse ? e - 1 - i : s + i;
                char ch = line.charAt(src);
                outC[w] = reverse ? mirror(ch) : ch;
                outM[w] = map[from + src];
                w++;
            }
        }
        System.arraycopy(outC, 0, chars, from, outC.length);
        System.arraycopy(outM, 0, map, from, outM.length);
    }

    private static char mirror(char c) {
        return switch (c) {
            case '(' -> ')';
            case ')' -> '(';
            case '[' -> ']';
            case ']' -> '[';
            case '{' -> '}';
            case '}' -> '{';
            case '<' -> '>';
            case '>' -> '<';
            default -> c;
        };
    }

}
