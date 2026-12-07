package io.github.pdfx.core.content;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.fontbox.ttf.CmapLookup;
import org.apache.fontbox.ttf.TTFParser;
import org.apache.fontbox.ttf.TrueTypeCollection;
import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;

/**
 * An installed TrueType font (a .ttf file, a TrueType-flavoured .otf, or one font of a .ttc collection),
 * embedded as a subset when text is written with it.
 */
public final class FileFace implements Face {

    /** A font file and, for collections, the PostScript name of the font inside it. */
    public record Ref(Path path, String psName) {
        public boolean collection() {
            return psName != null;
        }
    }

    private static final Map<Ref, FileFace> CACHE = new ConcurrentHashMap<>();

    private final Ref ref;
    private final String family;
    private final boolean bold;
    private final boolean italic;
    private final float unitsPerEm;
    private final double ascent;
    private final CmapLookup cmap;
    private final TrueTypeFont metrics; // guarded by this
    private final Map<Integer, Float> widths = new ConcurrentHashMap<>();

    private FileFace(Ref ref, TrueTypeFont ttf, String family, boolean bold, boolean italic) throws IOException {
        this.ref = ref;
        this.metrics = ttf;
        this.family = family;
        this.bold = bold;
        this.italic = italic;
        this.unitsPerEm = ttf.getUnitsPerEm() <= 0 ? 1000 : ttf.getUnitsPerEm();
        double asc = ttf.getHorizontalHeader() == null ? 0.8 * unitsPerEm : ttf.getHorizontalHeader().getAscender();
        this.ascent = Math.min(1.1, Math.max(0.5, asc / unitsPerEm));
        this.cmap = ttf.getUnicodeCmapLookup(false);
    }

    /** The face for a font file (parsed once), or null if it cannot be used. */
    public static FileFace of(Ref ref, String family, boolean bold, boolean italic) {
        if (ref == null) {
            return null;
        }
        FileFace f = CACHE.get(ref);
        if (f != null) {
            return f;
        }
        try {
            TrueTypeFont ttf = parse(ref);
            if (ttf == null || ttf.getUnicodeCmapLookup(false) == null) {
                return null;
            }
            f = new FileFace(ref, ttf, family, bold, italic);
            FileFace prev = CACHE.putIfAbsent(ref, f);
            return prev != null ? prev : f;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** A plain font file whose family and style are read from the file. */
    public static FileFace of(Path file) {
        try {
            TrueTypeFont ttf = parse(new Ref(file, null));
            if (ttf == null || ttf.getNaming() == null) {
                return null;
            }
            String fam = ttf.getNaming().getFontFamily();
            String sub = ttf.getNaming().getFontSubFamily() == null ? ""
                    : ttf.getNaming().getFontSubFamily().toLowerCase(Locale.ROOT);
            return of(new Ref(file, null), fam, sub.contains("bold"), sub.contains("italic") || sub.contains("oblique"));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Parses the font (for a collection: the named font inside it). */
    static TrueTypeFont parse(Ref ref) throws IOException {
        byte[] data = Files.readAllBytes(ref.path());
        if (ref.collection()) {
            TrueTypeCollection ttc = new TrueTypeCollection(new java.io.ByteArrayInputStream(data));
            return ttc.getFontByName(ref.psName());
        }
        return new TTFParser().parse(new RandomAccessReadBuffer(data));
    }

    public Ref ref() {
        return ref;
    }

    @Override
    public String name() {
        return family + (bold ? " Bold" : "") + (italic ? " Italic" : "");
    }

    @Override
    public String family() {
        return family;
    }

    @Override
    public boolean bold() {
        return bold;
    }

    @Override
    public boolean italic() {
        return italic;
    }

    @Override
    public boolean canShow(int cp) {
        return cmap != null && cmap.getGlyphId(cp) != 0;
    }

    @Override
    public double width(String s, double size) {
        double total = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            total += advance(cp);
        }
        return total / unitsPerEm * size;
    }

    private float advance(int cp) {
        Float w = widths.get(cp);
        if (w != null) {
            return w;
        }
        float v;
        synchronized (this) {
            try {
                int gid = cmap == null ? 0 : cmap.getGlyphId(cp);
                v = metrics.getAdvanceWidth(gid);
            } catch (IOException | RuntimeException e) {
                v = unitsPerEm / 2;
            }
        }
        widths.put(cp, v);
        return v;
    }

    @Override
    public double ascent() {
        return ascent;
    }

    @Override
    public String displayFamily() {
        return family;
    }

    @Override
    public PDFont pdfFont(PDDocument doc) throws IOException {
        if (!ref.collection()) {
            return PDType0Font.load(doc, ref.path().toFile());
        }
        // a font of a collection: a fresh copy (it is read again when the subset is made)
        return PDType0Font.load(doc, parse(ref), true);
    }

    @Override
    public boolean subsets() {
        return true;
    }

    @Override
    public String toString() {
        return "FileFace[" + name() + " " + ref.path().getFileName() + "]";
    }
}
