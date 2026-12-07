package io.github.pdfx.core.content;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.pdfbox.pdmodel.PDDocument;

/**
 * Chooses the font for each piece of text, the way Acrobat does when editing: the document's own font
 * when it has the characters (exact original look), otherwise the installed font of that family, a
 * look-alike, or a font with wide Unicode coverage. Usable from any thread once the document's fonts
 * were scanned ({@link DocumentFonts#scanPage}).
 */
public final class Fonts implements TextLayout.Faces {

    private final PDDocument doc;
    private final Map<String, Face> primary = new ConcurrentHashMap<>();
    private final Map<String, Face> perChar = new ConcurrentHashMap<>();

    private Fonts(PDDocument doc) {
        this.doc = doc;
    }

    /** Fonts for a document (null: installed fonts only). */
    public static Fonts of(PDDocument doc) {
        return new Fonts(doc);
    }

    private static String key(TextStyle st) {
        return DocumentFonts.key(st.family()) + "|" + st.bold() + "|" + st.italic();
    }

    @Override
    public Face face(TextStyle st) {
        return primary.computeIfAbsent(key(st), k -> resolve(st));
    }

    private Face resolve(TextStyle st) {
        if (doc != null) {
            DocFace d = DocumentFonts.find(doc, st.family(), st.bold(), st.italic(), "");
            if (d != null) {
                return d;
            }
        }
        FontCatalog.Family f = FontCatalog.family(st.family());
        if (f != null) {
            FileFace ff = f.face(st.bold(), st.italic());
            if (ff != null) {
                return ff;
            }
        }
        if (doc != null) {
            // the document has the family in another style: keep its look (bold / italic are imitated)
            for (boolean[] v : new boolean[][] {{st.bold(), false}, {false, st.italic()}, {false, false},
                {true, true}, {true, false}, {false, true}}) {
                DocFace d = DocumentFonts.find(doc, st.family(), v[0], v[1], "");
                if (d != null) {
                    return d;
                }
            }
        }
        FontCatalog.Family similar = FontCatalog.family(FontCatalog.similar(st.family(), false, false));
        if (similar != null && similar.face(st.bold(), st.italic()) != null) {
            return similar.face(st.bold(), st.italic());
        }
        return StandardFace.of("sans", st.bold(), st.italic());
    }

    @Override
    public Face forChar(TextStyle st, int cp) {
        Face f = face(st);
        if (f.canShow(cp)) {
            return f;
        }
        return perChar.computeIfAbsent(key(st) + "|" + cp, k -> fallback(st, f, cp));
    }

    private Face fallback(TextStyle st, Face primaryFace, int cp) {
        String s = new String(Character.toChars(cp));
        if (doc != null) {
            // another subset of the same font (fonts are often subset per page)
            DocFace d = DocumentFonts.find(doc, st.family(), st.bold(), st.italic(), s);
            if (d != null && d.canShow(cp)) {
                return d;
            }
        }
        FontCatalog.Family f = FontCatalog.family(st.family());
        if (f != null && f.face(st.bold(), st.italic()) != null && f.face(st.bold(), st.italic()).canShow(cp)) {
            return f.face(st.bold(), st.italic());
        }
        boolean serif = primaryFace instanceof DocFace d && d.serif();
        boolean mono = primaryFace instanceof DocFace d2 && d2.mono();
        FontCatalog.Family similar = FontCatalog.family(FontCatalog.similar(st.family(), serif, mono));
        if (similar != null) {
            FileFace ff = similar.face(st.bold(), st.italic());
            if (ff != null && ff.canShow(cp)) {
                return ff;
            }
        }
        for (FileFace w : FontCatalog.wideCoverage()) {
            if (w.canShow(cp)) {
                return w;
            }
        }
        StandardFace std = StandardFace.of(serif ? "serif" : mono ? "mono" : "sans", st.bold(), st.italic());
        return std.canShow(cp) ? std : primaryFace;
    }

    /** The families of the document's own fonts (to offer them in the font list). */
    public List<String> documentFamilies() {
        return DocumentFonts.families(doc);
    }
}
