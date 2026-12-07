package io.github.pdfx.core.content;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;

/**
 * The fonts a document already contains, found on its pages, so that edited text can reuse them. Pages
 * are scanned on the document thread; the list of faces can then be read from any thread.
 */
public final class DocumentFonts {

    private static final class Registry {
        final Map<COSBase, DocFace> byObject = new IdentityHashMap<>();
        final Set<Integer> pages = new HashSet<>();
        volatile List<DocFace> faces = List.of();
        boolean all;
    }

    private static final Map<PDDocument, Registry> REGISTRIES = Collections.synchronizedMap(new WeakHashMap<>());

    private DocumentFonts() {
    }

    private static Registry registry(PDDocument doc) {
        synchronized (REGISTRIES) {
            return REGISTRIES.computeIfAbsent(doc, d -> new Registry());
        }
    }

    /** Finds the fonts of a page (document thread). */
    public static void scanPage(PDDocument doc, int pageIndex) {
        Registry r = registry(doc);
        synchronized (r) {
            if (!r.pages.add(pageIndex) || pageIndex >= doc.getNumberOfPages()) {
                return;
            }
            scan(r, doc.getPage(pageIndex).getResources(), 0);
            r.faces = r.byObject.values().stream().filter(java.util.Objects::nonNull).toList();
        }
    }

    /** Finds the fonts of all pages (up to a limit, for very long documents). Document thread. */
    public static void scanAll(PDDocument doc) {
        Registry r = registry(doc);
        synchronized (r) {
            if (r.all) {
                return;
            }
            r.all = true;
        }
        int n = Math.min(doc.getNumberOfPages(), 400);
        for (int i = 0; i < n; i++) {
            scanPage(doc, i);
        }
    }

    /** Forgets what was found (after pages were replaced or the document reloaded). */
    public static void reset(PDDocument doc) {
        REGISTRIES.remove(doc);
    }

    private static void scan(Registry r, PDResources res, int depth) {
        if (res == null || depth > 3) {
            return;
        }
        try {
            for (COSName n : res.getFontNames()) {
                COSBase obj = res.getCOSObject().getCOSDictionary(COSName.FONT) == null ? null
                        : res.getCOSObject().getCOSDictionary(COSName.FONT).getDictionaryObject(n);
                if (obj == null || r.byObject.containsKey(obj)) {
                    continue;
                }
                PDFont f;
                try {
                    f = res.getFont(n);
                } catch (java.io.IOException | RuntimeException e) {
                    r.byObject.put(obj, null);
                    continue;
                }
                r.byObject.put(obj, DocFace.of(f));
            }
            for (COSName n : res.getXObjectNames()) {
                try {
                    PDXObject x = res.getXObject(n);
                    if (x instanceof PDFormXObject form) {
                        scan(r, form.getResources(), depth + 1);
                    }
                } catch (java.io.IOException | RuntimeException e) {
                    // skip unreadable forms
                }
            }
        } catch (RuntimeException e) {
            // a broken resource dictionary: nothing to reuse
        }
    }

    /** The reusable face of one of the document's fonts (cached), or null. Document thread. */
    public static DocFace faceOf(PDDocument doc, PDFont font) {
        if (font == null) {
            return null;
        }
        Registry r = registry(doc);
        synchronized (r) {
            COSBase obj = font.getCOSObject();
            if (r.byObject.containsKey(obj)) {
                return r.byObject.get(obj);
            }
            DocFace f = DocFace.of(font);
            r.byObject.put(obj, f);
            r.faces = List.copyOf(new ArrayList<>(r.byObject.values().stream().filter(java.util.Objects::nonNull)
                    .toList()));
            return f;
        }
    }

    /** Every reusable font found so far (any thread). */
    public static List<DocFace> faces(PDDocument doc) {
        if (doc == null) {
            return List.of();
        }
        Registry r = registry(doc);
        List<DocFace> out = new ArrayList<>();
        for (DocFace f : r.faces) {
            if (f != null) {
                out.add(f);
            }
        }
        return out;
    }

    /** Family names of the document's fonts that are not installed (for the font list). */
    public static List<String> families(PDDocument doc) {
        List<String> out = new ArrayList<>();
        for (DocFace f : faces(doc)) {
            if (!out.contains(f.family())) {
                out.add(f.family());
            }
        }
        Collections.sort(out);
        return out;
    }

    /**
     * The document font of a family and style that can show the most of {@code text} (all of it if any can),
     * or null.
     */
    public static DocFace find(PDDocument doc, String family, boolean bold, boolean italic, String text) {
        String k = key(family);
        DocFace best = null;
        int bestScore = -1;
        for (DocFace f : faces(doc)) {
            if (!key(f.family()).equals(k) || f.bold() != bold || f.italic() != italic) {
                continue;
            }
            int covered = 0;
            for (int i = 0; i < text.length(); ) {
                int cp = text.codePointAt(i);
                i += Character.charCount(cp);
                if (f.canShow(cp)) {
                    covered++;
                }
            }
            int score = covered * 10000 + Math.min(9999, f.size());
            if (score > bestScore) {
                best = f;
                bestScore = score;
            }
        }
        return best;
    }

    /** True if the document has a font of this family (any style). */
    public static boolean hasFamily(PDDocument doc, String family) {
        String k = key(family);
        for (DocFace f : faces(doc)) {
            if (key(f.family()).equals(k)) {
                return true;
            }
        }
        return false;
    }

    /** A family name for comparison: lower case without spaces, dashes and underscores. */
    public static String key(String family) {
        return family == null ? "" : family.toLowerCase(Locale.ROOT).replaceAll("[\\s_\\-]", "");
    }

    /**
     * The family of a PDF font name, as a person would write it: "ABCDEF+TimesNewRomanPS-BoldMT" gives
     * "Times New Roman", "BitstreamVeraSans-Roman" gives "Bitstream Vera Sans", "Arial,Bold" gives "Arial".
     * An installed family of the same name is returned with its own spelling.
     */
    public static String familyOf(String baseName) {
        String n = baseName == null ? "" : baseName.strip();
        int plus = n.indexOf('+');
        if (plus == 6) {
            n = n.substring(7);
        }
        int cut = n.length();
        for (char c : new char[] {',', '-'}) {
            int i = n.indexOf(c);
            if (i > 0 && i < cut) {
                cut = i;
            }
        }
        n = n.substring(0, cut);
        for (String candidate : new String[] {n, n.replaceAll("(PSMT|PS|MT|Std|LT)$", "")}) {
            String installed = FontCatalog.installedName(spaced(candidate));
            if (installed != null) {
                return installed;
            }
        }
        n = n.replaceAll("(PSMT|PS|MT|Std|LT)$", "");
        // a style written into the name without a separator ("ArialBold", "GaramondItalic")
        n = n.replaceAll("(Bold|Italic|Oblique|BoldItalic|BoldOblique|Regular)+$", "");
        String spaced = spaced(n);
        if (spaced.isEmpty()) {
            spaced = baseName == null || baseName.isBlank() ? "Arial" : baseName;
        }
        String installed = FontCatalog.installedName(spaced);
        return installed != null ? installed : spaced;
    }

    /** "TimesNewRoman" -> "Times New Roman". */
    private static String spaced(String n) {
        return n.replaceAll("([a-z])([A-Z])", "$1 $2").replaceAll("([A-Z]+)([A-Z][a-z])", "$1 $2")
                .replace('_', ' ').strip();
    }
}
