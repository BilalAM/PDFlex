package io.github.pdfx.core.content;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.pdmodel.font.PDFont;

/**
 * Lays out the paragraphs of a text block in block space (x to the right, y downwards from the top):
 * wraps words to the block width with the real font measurements (each part of the text in its own style
 * and font; characters a font lacks are measured in the font that will draw them), applies indents, tab
 * stops, alignment (justify spreads the words after the last tab), list markers, line and paragraph
 * spacing. The editor and the PDF writer use the same layout, so what is typed is what is saved.
 */
public final class TextLayout {

    /** Chooses fonts: per style, and per character for characters the style's font lacks. */
    public interface Faces {
        Face face(TextStyle st);

        Face forChar(TextStyle st, int codePoint);
    }

    /**
     * A piece of a line in one style and font; x relative to the block's left edge. May contain spaces.
     *
     * @param start index of the first character in the paragraph's text
     */
    public record Word(String text, double x, double width, TextStyle style, Face face, int start) {
        /** x of each character boundary (length + 1 values), relative to the block's left edge. */
        public double[] offsets() {
            double[] out = new double[text.length() + 1];
            out[0] = x;
            double acc = 0;
            for (int i = 0; i < text.length(); i++) {
                int cp = text.codePointAt(i);
                int n = Character.charCount(cp);
                double w = face.width(text.substring(i, i + n), style.size());
                acc += w;
                for (int k = 1; k <= n && i + k <= text.length(); k++) {
                    out[i + k] = x + acc;
                }
                i += n - 1;
            }
            // rounding: the last boundary is the word's end
            out[text.length()] = x + width;
            return out;
        }
    }

    /**
     * One laid-out line. {@code baseline} is measured downwards from the top of the block.
     *
     * @param size  the largest font size on the line
     * @param start first character of the line in the paragraph's text; {@code end} is exclusive (the next
     *              line's start)
     */
    public record Line(int paragraph, double baseline, double x, double width, List<Word> words, String marker,
                       double markerX, boolean last, double size, int start, int end, double top, double height,
                       Face markerFace) {
    }

    public record Result(List<Line> lines, double height) {
    }

    private enum Kind { WORD, SPACE, TAB }

    /**
     * Characters in one style and font, all of one kind.
     *
     * @param breakAfter a line may break after this token although no space follows (after a hyphen)
     */
    private record Token(String text, TextStyle style, Face face, double width, Kind kind, int start,
                         boolean breakAfter) {
        Token(String text, TextStyle style, Face face, double width, Kind kind, int start) {
            this(text, style, face, width, kind, start, false);
        }
    }

    private TextLayout() {
    }

    /** Ascent as a fraction of the font size (used to place the first baseline). */
    static double ascent(PDFont font) {
        try {
            var d = font.getFontDescriptor();
            if (d != null && d.getAscent() > 0) {
                return Math.min(1.1, d.getAscent() / 1000.0);
            }
        } catch (RuntimeException ignored) {
            // fall through
        }
        return 0.8;
    }

    static double width(PDFont font, String s, double size) {
        try {
            return font.getStringWidth(s) / 1000.0 * size;
        } catch (IOException | IllegalArgumentException e) {
            return s.length() * size * 0.5; // glyph missing: rough estimate
        }
    }

    /** Width of the list marker column. */
    private static double listIndent(Paragraph p, Faces faces, String marker) {
        if (p.list() == Paragraph.ListType.NONE) {
            return 0;
        }
        double base = p.style().size();
        double mw = marker == null ? 0 : faces.face(p.style()).width(marker, base);
        return Math.max(base * 1.4, mw + base * 0.5);
    }

    public static Result layout(List<Paragraph> paragraphs, double boxWidth, Faces faces) {
        List<Line> lines = new ArrayList<>();
        double y = 0;
        double lastAfter = 0;
        int number = 0;
        for (int pi = 0; pi < paragraphs.size(); pi++) {
            Paragraph p = paragraphs.get(pi);
            double base = p.style().size();
            String marker = null;
            if (p.list() == Paragraph.ListType.BULLET) {
                marker = "•";
                number = 0;
            } else if (p.list() == Paragraph.ListType.NUMBER) {
                marker = (++number) + ".";
            } else {
                number = 0;
            }
            double listIndent = listIndent(p, faces, marker);
            double left = Math.min(boxWidth - base, p.indent() + listIndent);
            double firstLeft = Math.max(0, Math.min(boxWidth - base, left + p.firstIndent()));
            List<List<Token>> wrapped = wrap(p, tokens(p, faces), boxWidth, left, firstLeft);
            for (int li = 0; li < wrapped.size(); li++) {
                List<Token> units = wrapped.get(li);
                boolean last = li == wrapped.size() - 1;
                double lineLeft = li == 0 ? firstLeft : left;
                // trailing spaces do not count for alignment
                int lastVisible = units.size() - 1;
                while (lastVisible >= 0 && units.get(lastVisible).kind() != Kind.WORD) {
                    lastVisible--;
                }
                double size = 0;
                double asc = 0;
                for (Token t : units) {
                    if (t.kind() == Kind.WORD) {
                        size = Math.max(size, t.style().size());
                        asc = Math.max(asc, t.face().ascent() * t.style().size());
                    }
                }
                if (size == 0) {
                    size = base;
                    asc = faces.face(p.style()).ascent() * base;
                }
                // positions with tabs, before alignment
                double[] xs = new double[units.size()];
                double[] ws = new double[units.size()];
                double cx = lineLeft;
                int lastTab = -1;
                for (int k = 0; k < units.size(); k++) {
                    Token t = units.get(k);
                    xs[k] = cx;
                    if (t.kind() == Kind.TAB) {
                        double to = p.nextTab(cx);
                        ws[k] = Math.max(0, to - cx);
                        lastTab = k;
                    } else {
                        ws[k] = t.width();
                    }
                    cx += ws[k];
                }
                double natural = lastVisible < 0 ? 0 : xs[lastVisible] + ws[lastVisible] - lineLeft;
                double avail = boxWidth - lineLeft;
                double shift = 0;
                double extra = 0;
                int spaces = 0;
                for (int k = lastTab + 1; k < lastVisible; k++) {
                    if (units.get(k).kind() == Kind.SPACE) {
                        spaces++;
                    }
                }
                switch (p.align()) {
                    case CENTER -> shift = Math.max(0, (avail - natural) / 2);
                    case RIGHT -> shift = Math.max(0, avail - natural);
                    case JUSTIFY -> {
                        if (!last && spaces > 0 && natural < avail) {
                            extra = (avail - natural) / spaces;
                        }
                    }
                    default -> {
                        // left
                    }
                }
                List<Word> placed = new ArrayList<>();
                double add = shift;
                for (int k = 0; k < units.size(); k++) {
                    Token t = units.get(k);
                    double x = xs[k] + add;
                    if (t.kind() == Kind.SPACE && extra != 0 && k > lastTab && k < lastVisible) {
                        add += extra; // the space is drawn wider (as a gap)
                        continue;
                    }
                    if (t.kind() != Kind.WORD && k > lastVisible) {
                        continue; // trailing spaces
                    }
                    if (t.kind() == Kind.TAB) {
                        continue;
                    }
                    Word prev = placed.isEmpty() ? null : placed.get(placed.size() - 1);
                    if (prev != null && prev.style().equals(t.style()) && prev.face() == t.face()
                            && Math.abs(prev.x() + prev.width() - x) < 1e-6
                            && prev.start() + prev.text().length() == t.start()) {
                        placed.set(placed.size() - 1, new Word(prev.text() + t.text(), prev.x(),
                                prev.width() + t.width(), t.style(), t.face(), prev.start()));
                    } else {
                        placed.add(new Word(t.text(), x, t.width(), t.style(), t.face(), t.start()));
                    }
                }
                double lineH = size * p.lineSpacing();
                double baseline = y + (lineH - size) / 2 + asc;
                int start = li == 0 || units.isEmpty() ? (li == 0 ? 0 : lines.get(lines.size() - 1).end())
                        : units.get(0).start();
                int end = last || wrapped.get(li + 1).isEmpty() ? p.text().length() : wrapped.get(li + 1).get(0).start();
                Face markerFace = marker == null ? null : faceFor(faces, p.style(), marker);
                double markerX = marker == null ? 0
                        : Math.max(0, left - base * 0.35 - markerFace.width(marker, base));
                lines.add(new Line(pi, baseline, lineLeft + shift, natural + extra * spaces, placed,
                        li == 0 ? marker : null, markerX, last, size, start, end, y, lineH, markerFace));
                y += lineH;
            }
            y += p.spaceAfter();
            lastAfter = p.spaceAfter();
        }
        return new Result(lines, Math.max(0, y - lastAfter));
    }

    private static Face faceFor(Faces faces, TextStyle st, String s) {
        Face f = faces.face(st);
        if (f.canShow(s)) {
            return f;
        }
        return faces.forChar(st, s.codePointAt(0));
    }

    /** Splits a paragraph into tokens: each in one style and font, all spaces, a tab, or no spaces. */
    private static List<Token> tokens(Paragraph p, Faces faces) {
        List<Token> out = new ArrayList<>();
        String text = p.text();
        int i = 0;
        while (i < text.length()) {
            TextStyle st = p.styleAt(i);
            int cp = text.codePointAt(i);
            Kind kind = kindOf(cp);
            if (kind == Kind.TAB) {
                out.add(new Token("\t", st, faces.face(st), 0, Kind.TAB, i));
                i++;
                continue;
            }
            Face face = kind == Kind.SPACE ? spaceFace(faces, st) : faces.forChar(st, cp);
            int j = i + Character.charCount(cp);
            boolean hyphenBreak = false;
            while (j < text.length()) {
                if (kind == Kind.WORD && isHyphen(text.charAt(j - 1)) && Character.isLetter(text.charAt(j))
                        && j - 1 > i - 1 && j >= 2 && Character.isLetter(text.charAt(j - 2))) {
                    hyphenBreak = true; // "Attorney-|General": a line may break after the hyphen
                    break;
                }
                int c2 = text.codePointAt(j);
                Kind k2 = kindOf(c2);
                if (k2 != kind || !p.styleAt(j).equals(st)) {
                    break;
                }
                Face f2 = kind == Kind.SPACE ? face : faces.forChar(st, c2);
                if (f2 != face) {
                    break;
                }
                j += Character.charCount(c2);
            }
            String part = text.substring(i, j);
            out.add(new Token(part, st, face, face.width(part, st.size()), kind, i, hyphenBreak));
            i = j;
        }
        return out;
    }

    private static boolean isHyphen(char c) {
        return c == '-' || c == '\u2010';
    }

    private static Face spaceFace(Faces faces, TextStyle st) {
        Face f = faces.face(st);
        return f.canShow(' ') ? f : faces.forChar(st, ' ');
    }

    private static Kind kindOf(int cp) {
        return cp == '\t' ? Kind.TAB : cp == ' ' || cp == ' ' && false ? Kind.SPACE : Kind.WORD;
    }

    /**
     * Greedy wrapping of words (groups of adjacent word tokens), spaces and tabs. A word longer than the
     * line is broken between characters.
     */
    private static List<List<Token>> wrap(Paragraph p, List<Token> tokens, double boxWidth, double left,
                                          double firstLeft) {
        // units: words (one or more tokens), spaces, tabs
        List<List<Token>> units = new ArrayList<>();
        for (Token t : tokens) {
            List<Token> last = units.isEmpty() ? null : units.get(units.size() - 1);
            if (last != null && last.get(0).kind() == Kind.WORD && t.kind() == Kind.WORD
                    && !last.get(last.size() - 1).breakAfter()) {
                last.add(t);
            } else {
                units.add(new ArrayList<>(List.of(t)));
            }
        }
        List<List<Token>> lines = new ArrayList<>();
        List<Token> cur = new ArrayList<>();
        double x = firstLeft;
        for (List<Token> u : units) {
            Kind kind = u.get(0).kind();
            if (kind == Kind.SPACE) {
                cur.addAll(u);
                x += u.get(0).width();
                continue;
            }
            if (kind == Kind.TAB) {
                double to = p.nextTab(x);
                if (to > boxWidth && hasWord(cur)) {
                    lines.add(cur);
                    cur = new ArrayList<>();
                    x = left;
                    to = p.nextTab(x);
                }
                cur.addAll(u);
                x = Math.min(Math.max(to, x), boxWidth);
                continue;
            }
            double w = 0;
            for (Token t : u) {
                w += t.width();
            }
            double lineLeft = lines.isEmpty() ? firstLeft : left;
            double avail = boxWidth - lineLeft;
            if (w > avail) {
                // a word wider than the line: on lines of its own, split between characters
                if (hasWord(cur)) {
                    lines.add(cur);
                    cur = new ArrayList<>();
                    x = left;
                }
                List<List<Token>> parts = breakWord(u, boxWidth - left);
                for (int k = 0; k < parts.size(); k++) {
                    if (k > 0) {
                        lines.add(cur);
                        cur = new ArrayList<>();
                        x = left;
                    }
                    cur.addAll(parts.get(k));
                    for (Token t : parts.get(k)) {
                        x += t.width();
                    }
                }
                continue;
            }
            // where the original text broke: break again if the line is (nearly) full, so that measuring
            // differences of a fraction of a point do not move a word to another line
            boolean hint = p.breaks().contains(u.get(0).start());
            double tolerance = Math.max(u.get(0).style().size() * 0.4, boxWidth * 0.012);
            if (hasWord(cur) && (x + w > boxWidth + 1e-6 || hint && x + w > boxWidth - tolerance)) {
                lines.add(cur);
                cur = new ArrayList<>();
                x = left;
            }
            cur.addAll(u);
            x += w;
        }
        lines.add(cur);
        // a line break leaves the spaces before it on the previous line: drop leading spaces of later lines
        for (int li = 1; li < lines.size(); li++) {
            List<Token> l = lines.get(li);
            while (!l.isEmpty() && l.get(0).kind() == Kind.SPACE) {
                List<Token> prev = lines.get(li - 1);
                prev.add(l.remove(0));
            }
        }
        return lines;
    }

    private static boolean hasWord(List<Token> line) {
        for (Token t : line) {
            if (t.kind() == Kind.WORD || t.kind() == Kind.TAB) {
                return true;
            }
        }
        return false;
    }

    /** Splits a word unit into parts that fit the width (character by character). */
    private static List<List<Token>> breakWord(List<Token> word, double avail) {
        List<List<Token>> parts = new ArrayList<>();
        List<Token> cur = new ArrayList<>();
        double curW = 0;
        for (Token t : word) {
            int pieceStart = 0;
            double pieceW = 0;
            String s = t.text();
            for (int i = 0; i < s.length(); ) {
                int cp = s.codePointAt(i);
                int n = Character.charCount(cp);
                double cw = t.face().width(s.substring(i, i + n), t.style().size());
                if (curW + cw > avail && (i > pieceStart || !cur.isEmpty())) {
                    if (i > pieceStart) {
                        cur.add(new Token(s.substring(pieceStart, i), t.style(), t.face(), pieceW, Kind.WORD,
                                t.start() + pieceStart));
                    }
                    parts.add(cur);
                    cur = new ArrayList<>();
                    curW = 0;
                    pieceStart = i;
                    pieceW = 0;
                }
                curW += cw;
                pieceW += cw;
                i += n;
            }
            if (s.length() > pieceStart) {
                cur.add(new Token(s.substring(pieceStart), t.style(), t.face(), pieceW, Kind.WORD,
                        t.start() + pieceStart));
            }
        }
        if (!cur.isEmpty()) {
            parts.add(cur);
        }
        return parts;
    }
}
