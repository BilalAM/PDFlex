package io.github.pdfx.core.text;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The text layer of one page: the extracted text plus a mapping from every character to the glyph that
 * produced it (-1 for inserted separators). Immutable and thread-safe.
 */
public final class PageText {

    public static final PageText EMPTY = new PageText(0, "", new int[0], List.of());

    private final int pageIndex;
    private final String text;
    private final int[] charToGlyph;
    private final List<Glyph> glyphs;
    private final int[] glyphFirstChar;
    private final int[] glyphLastChar;

    public PageText(int pageIndex, String text, int[] charToGlyph, List<Glyph> glyphs) {
        if (text.length() != charToGlyph.length) {
            throw new IllegalArgumentException("mapping length mismatch");
        }
        this.pageIndex = pageIndex;
        this.text = text;
        this.charToGlyph = charToGlyph.clone();
        this.glyphs = List.copyOf(glyphs);
        this.glyphFirstChar = new int[glyphs.size()];
        this.glyphLastChar = new int[glyphs.size()];
        Arrays.fill(glyphFirstChar, -1);
        for (int c = 0; c < charToGlyph.length; c++) {
            int g = charToGlyph[c];
            if (g >= 0) {
                if (glyphFirstChar[g] < 0) {
                    glyphFirstChar[g] = c;
                }
                glyphLastChar[g] = c;
            }
        }
    }

    public int pageIndex() {
        return pageIndex;
    }

    public String text() {
        return text;
    }

    public List<Glyph> glyphs() {
        return glyphs;
    }

    public int glyphCount() {
        return glyphs.size();
    }

    public boolean isEmpty() {
        return glyphs.isEmpty();
    }

    public int glyphOfChar(int charIndex) {
        return charToGlyph[charIndex];
    }

    /** Glyph index of the first real glyph at or after {@code charIndex}, or -1. */
    public int glyphAtOrAfter(int charIndex) {
        for (int c = Math.max(0, charIndex); c < charToGlyph.length; c++) {
            if (charToGlyph[c] >= 0) {
                return charToGlyph[c];
            }
        }
        return -1;
    }

    /** Glyph index of the last real glyph at or before {@code charIndex}, or -1. */
    public int glyphAtOrBefore(int charIndex) {
        for (int c = Math.min(charIndex, charToGlyph.length - 1); c >= 0; c--) {
            if (charToGlyph[c] >= 0) {
                return charToGlyph[c];
            }
        }
        return -1;
    }

    /** Glyph under the point (PDF user space), or -1. */
    public int glyphAt(double x, double y) {
        for (int i = 0; i < glyphs.size(); i++) {
            if (glyphs.get(i).contains(x, y)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Glyph closest to the point, used while drag-selecting. Prefers glyphs on the same line. Returns -1
     * when the page has no text.
     */
    public int nearestGlyph(double x, double y) {
        int best = -1;
        double bestScore = Double.MAX_VALUE;
        for (int i = 0; i < glyphs.size(); i++) {
            Glyph g = glyphs.get(i);
            double a = g.along(x, y);
            double c = g.across(x, y);
            double da = a < 0 ? -a : (a > g.width() ? a - g.width() : 0);
            double dc = c < 0 ? -c : (c > g.height() ? c - g.height() : 0);
            // vertical distance weighs more: dragging below a line should select towards the line end
            double score = dc * 4 + da;
            if (score < bestScore) {
                bestScore = score;
                best = i;
            }
        }
        return best;
    }

    /** Word boundaries (glyph indices, inclusive) around a glyph. */
    public int[] wordAround(int glyph) {
        int first = glyphFirstChar[glyph];
        int last = glyphLastChar[glyph];
        if (first < 0) {
            return new int[] {glyph, glyph};
        }
        int s = first;
        while (s > 0 && isWordChar(text.charAt(s - 1))) {
            s--;
        }
        int e = last;
        while (e + 1 < text.length() && isWordChar(text.charAt(e + 1))) {
            e++;
        }
        return new int[] {Math.min(glyph, glyphAtOrAfter(s)), Math.max(glyph, glyphAtOrBefore(e))};
    }

    /** Line boundaries (glyph indices, inclusive) around a glyph. */
    public int[] lineAround(int glyph) {
        int s = glyph;
        while (s > 0 && glyphs.get(s - 1).sameLine(glyphs.get(s))) {
            s--;
        }
        int e = glyph;
        while (e + 1 < glyphs.size() && glyphs.get(e).sameLine(glyphs.get(e + 1))) {
            e++;
        }
        return new int[] {s, e};
    }

    private static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '\'' || c == '-';
    }

    /** Text of glyphs {@code [from, to]} inclusive, in either order. */
    public String textBetween(int fromGlyph, int toGlyph) {
        if (glyphs.isEmpty() || fromGlyph < 0 || toGlyph < 0) {
            return "";
        }
        int a = Math.min(fromGlyph, toGlyph);
        int b = Math.max(fromGlyph, toGlyph);
        int start = glyphFirstChar[a];
        int end = glyphLastChar[b];
        if (start < 0 || end < 0 || end < start) {
            return "";
        }
        return text.substring(start, end + 1);
    }

    public String charsBetween(int fromChar, int toCharExclusive) {
        return text.substring(Math.max(0, fromChar), Math.min(text.length(), toCharExclusive));
    }

    /**
     * Quads (PDF space, Acrobat order) covering glyphs {@code [from, to]}, merged per text line. Suitable
     * for both selection display and text markup annotation QuadPoints.
     */
    public List<double[]> lineQuads(int fromGlyph, int toGlyph) {
        List<double[]> out = new ArrayList<>();
        if (glyphs.isEmpty() || fromGlyph < 0 || toGlyph < 0) {
            return out;
        }
        int a = Math.min(fromGlyph, toGlyph);
        int b = Math.min(Math.max(fromGlyph, toGlyph), glyphs.size() - 1);
        int runStart = a;
        for (int i = a; i <= b; i++) {
            boolean endOfRun = i == b || !glyphs.get(i).sameLine(glyphs.get(i + 1));
            if (endOfRun) {
                out.add(mergeQuad(runStart, i));
                runStart = i + 1;
            }
        }
        return out;
    }

    private double[] mergeQuad(int from, int to) {
        Glyph first = glyphs.get(from);
        // extent along the baseline of the first glyph
        double minA = 0;
        double maxA = first.width();
        double maxH = first.height();
        for (int i = from; i <= to; i++) {
            Glyph g = glyphs.get(i);
            double s = first.along(g.ox(), g.oy());
            minA = Math.min(minA, s);
            maxA = Math.max(maxA, s + g.width());
            maxH = Math.max(maxH, g.height());
        }
        double dx = first.dirX(), dy = first.dirY(), ux = first.upX(), uy = first.upY();
        double blx = first.ox() + dx * minA, bly = first.oy() + dy * minA;
        double brx = first.ox() + dx * maxA, bry = first.oy() + dy * maxA;
        return new double[] {
            blx + ux * maxH, bly + uy * maxH,
            brx + ux * maxH, bry + uy * maxH,
            blx, bly,
            brx, bry
        };
    }
}
