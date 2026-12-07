package io.github.pdfx.core.text;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;

/** Plain-text search over a {@link PageText}. Pure function, thread-safe. */
public final class SearchService {

    public record Options(boolean matchCase, boolean wholeWords, boolean ignoreDiacritics) {
        public static final Options DEFAULT = new Options(false, false, true);
    }

    /**
     * @param startChar inclusive char index in {@link PageText#text()}
     * @param endChar   exclusive char index
     * @param context   snippet around the hit for result lists
     */
    public record Hit(int pageIndex, int startChar, int endChar, int firstGlyph, int lastGlyph, String context) {
    }

    private SearchService() {
    }

    public static List<Hit> search(PageText page, String query, Options options) {
        List<Hit> hits = new ArrayList<>();
        String q = query == null ? "" : query.strip();
        if (q.isEmpty() || page.isEmpty()) {
            return hits;
        }
        String text = page.text();
        char[] t = fold(text, options);
        char[] p = fold(q, options);
        int i = 0;
        while (i < t.length) {
            int end = matchAt(t, i, p);
            if (end > i && (!options.wholeWords() || isBoundary(t, i - 1) && isBoundary(t, end))) {
                // min/max: in right-to-left text the reading order runs against the glyph order
                int g1 = Integer.MAX_VALUE;
                int g2 = -1;
                for (int k = i; k < end; k++) {
                    int g = page.glyphOfChar(k);
                    if (g >= 0) {
                        g1 = Math.min(g1, g);
                        g2 = Math.max(g2, g);
                    }
                }
                if (g2 >= 0) {
                    hits.add(new Hit(page.pageIndex(), i, end, g1, g2, context(text, i, end)));
                }
                i = end;
            } else {
                i++;
            }
        }
        return hits;
    }

    /** Returns end index (exclusive) if the pattern matches at {@code start}, else -1. Whitespace runs match any whitespace run. */
    private static int matchAt(char[] t, int start, char[] p) {
        if (Character.isWhitespace(t[start])) {
            return -1;
        }
        int ti = start;
        int pi = 0;
        while (pi < p.length) {
            if (Character.isWhitespace(p[pi])) {
                if (ti >= t.length || !Character.isWhitespace(t[ti])) {
                    return -1;
                }
                while (pi < p.length && Character.isWhitespace(p[pi])) {
                    pi++;
                }
                while (ti < t.length && Character.isWhitespace(t[ti])) {
                    ti++;
                }
                continue;
            }
            if (ti < t.length && t[ti] == '-' && t[ti] != p[pi] && pi > 0 && Character.isLetter(p[pi])) {
                // a word hyphenated at the end of a line ("exam-" + newline + "ple") matches "example"
                int k = ti + 1;
                boolean newline = false;
                while (k < t.length && Character.isWhitespace(t[k])) {
                    newline |= t[k] == '\n';
                    k++;
                }
                if (newline) {
                    ti = k;
                }
            }
            if (ti >= t.length || t[ti] != p[pi]) {
                return -1;
            }
            ti++;
            pi++;
        }
        return ti;
    }

    private static boolean isBoundary(char[] t, int index) {
        return index < 0 || index >= t.length || !Character.isLetterOrDigit(t[index]);
    }

    /** One output char per input char so indices stay aligned with the original text. */
    static char[] fold(String s, Options o) {
        char[] out = new char[s.length()];
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (o.ignoreDiacritics() && c > 0x7F && !(c >= 0xAC00 && c <= 0xD7A3)) {
                // drop accents only: the rest of the decomposition must be combining marks (a Hangul
                // syllable decomposes into letters and must stay as it is)
                String d = Normalizer.normalize(String.valueOf(c), Normalizer.Form.NFD);
                if (d.length() > 1 && d.codePoints().skip(1).allMatch(cp ->
                        Character.getType(cp) == Character.NON_SPACING_MARK)) {
                    c = d.charAt(0);
                }
            }
            if (!o.matchCase()) {
                c = Character.toLowerCase(Character.toUpperCase(c));
            }
            // typographic punctuation matches what people type: ’ ‘ ′ -> ', “ ” -> ", – — ‐ -> -
            c = switch (c) {
                case '\u00A0', '\u2007', '\u202F' -> ' ';
                case '\u2018', '\u2019', '\u201A', '\u2032', '\u00B4', '`' -> '\'';
                case '\u201C', '\u201D', '\u201E', '\u2033', '\u00AB', '\u00BB' -> '"';
                case '\u2010', '\u2011', '\u2012', '\u2013', '\u2014', '\u2212' -> '-';
                default -> c;
            };
            out[i] = c;
        }
        return out;
    }

    private static String context(String text, int start, int end) {
        int s = Math.max(0, start - 30);
        int e = Math.min(text.length(), end + 30);
        String snippet = text.substring(s, e).replace('\n', ' ');
        return (s > 0 ? "…" : "") + snippet + (e < text.length() ? "…" : "");
    }
}
