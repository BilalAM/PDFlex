package io.github.pdfx.core.content;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.apache.fontbox.ttf.NamingTable;
import org.apache.fontbox.ttf.OTFParser;
import org.apache.fontbox.ttf.OpenTypeFont;
import org.apache.fontbox.ttf.TTFParser;
import org.apache.fontbox.ttf.TrueTypeCollection;
import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.pdfbox.io.RandomAccessReadBufferedFile;

/**
 * The installed fonts that can be embedded in PDFs (TrueType .ttf, TrueType-flavoured .otf and the fonts
 * of .ttc collections, as macOS ships Helvetica, Times or Avenir), grouped by family with their regular,
 * bold, italic and bold-italic styles. Scanning runs once, in the background ({@link #load()}).
 */
public final class FontCatalog {

    /** Folders with installed fonts on macOS, Windows and Linux. */
    static final List<Path> FONT_DIRS = List.of(
            Path.of("/System/Library/Fonts/Supplemental"), Path.of("/System/Library/Fonts"),
            Path.of("/Library/Fonts"), Path.of(System.getProperty("user.home"), "Library", "Fonts"),
            Path.of("C:\\Windows\\Fonts"), Path.of(System.getProperty("user.home"), "AppData", "Local", "Microsoft",
                    "Windows", "Fonts"),
            Path.of("/usr/share/fonts"), Path.of("/usr/local/share/fonts"),
            Path.of(System.getProperty("user.home"), ".fonts"), Path.of(System.getProperty("user.home"), ".local",
                    "share", "fonts"));

    /** The four styles of a family (any may be null). */
    public record Family(String name, FileFace.Ref regular, FileFace.Ref bold, FileFace.Ref italic,
                         FileFace.Ref boldItalic) {
        /** The closest available font for a style. */
        public FileFace.Ref ref(boolean b, boolean i) {
            FileFace.Ref exact = b && i ? boldItalic : b ? bold : i ? italic : regular;
            if (exact != null) {
                return exact;
            }
            FileFace.Ref near = b ? bold : i ? italic : null;
            if (near != null) {
                return near;
            }
            return regular != null ? regular : bold != null ? bold : italic != null ? italic : boldItalic;
        }

        /** The face for a style (the closest one installed). */
        public FileFace face(boolean b, boolean i) {
            FileFace.Ref r = ref(b, i);
            if (r == null) {
                return null;
            }
            boolean rb = r.equals(bold) || r.equals(boldItalic);
            boolean ri = r.equals(italic) || r.equals(boldItalic);
            return FileFace.of(r, name, rb, ri);
        }

        public boolean hasStyle(boolean b, boolean i) {
            return (b && i ? boldItalic : b ? bold : i ? italic : regular) != null;
        }
    }

    private static volatile Map<String, Family> families;
    private static CompletableFuture<Map<String, Family>> loading;

    private FontCatalog() {
    }

    /** Starts (or joins) the background scan. */
    public static synchronized CompletableFuture<Map<String, Family>> load() {
        if (loading == null) {
            loading = CompletableFuture.supplyAsync(FontCatalog::scan);
            loading.thenAccept(m -> families = m);
        }
        return loading;
    }

    /** Families sorted by name (waits for the scan). */
    public static List<String> familyNames() {
        return new ArrayList<>(all().keySet());
    }

    public static Family family(String name) {
        if (name == null) {
            return null;
        }
        Map<String, Family> all = all();
        Family f = all.get(name);
        if (f == null) {
            String k = DocumentFonts.key(name);
            for (Family x : all.values()) {
                if (DocumentFonts.key(x.name()).equals(k)) {
                    return x;
                }
            }
        }
        return f;
    }

    /** The installed family's own spelling of a name ("timesnewroman" -> "Times New Roman"), or null. */
    public static String installedName(String name) {
        Family f = family(name);
        return f == null ? null : f.name();
    }

    /**
     * An installed family that looks like {@code family}: the family itself if installed, otherwise a known
     * look-alike (Bitstream Vera -> DejaVu Sans / Verdana, Helvetica -> Arial, Garamond -> a serif ...), else a
     * plain serif, monospaced or sans-serif font.
     */
    public static String similar(String family, boolean serif, boolean mono) {
        if (family != null && family(family) != null) {
            return family(family).name();
        }
        String k = DocumentFonts.key(family);
        List<String> candidates = new ArrayList<>();
        if (k.contains("vera") || k.contains("dejavu")) {
            candidates.addAll(List.of(k.contains("mono") ? "DejaVu Sans Mono" : k.contains("serif") ? "DejaVu Serif"
                    : "DejaVu Sans", k.contains("mono") ? "Menlo" : k.contains("serif") ? "Georgia" : "Verdana"));
        }
        if (k.contains("helvetica") || k.contains("arial") || k.contains("liberationsans") || k.contains("arimo")
                || k.contains("nimbussans")) {
            candidates.addAll(List.of("Helvetica", "Arial", "Liberation Sans", "Helvetica Neue"));
        }
        if (k.contains("times") || k.contains("tinos") || k.contains("liberationserif") || k.contains("nimbusrom")) {
            candidates.addAll(List.of("Times New Roman", "Times", "Liberation Serif"));
        }
        if (k.contains("calibri") || k.contains("carlito") || k.contains("segoe") || k.contains("opensans")
                || k.contains("roboto") || k.contains("lato") || k.contains("sourcesans") || k.contains("noto")
                || k.contains("frutiger") || k.contains("myriad")) {
            candidates.addAll(List.of("Calibri", "Carlito", "Segoe UI", "Helvetica Neue", "Open Sans", "Arial"));
        }
        if (k.contains("cambria") || k.contains("garamond") || k.contains("minion") || k.contains("palatino")
                || k.contains("bookantiqua") || k.contains("caslon") || k.contains("baskerville")
                || k.contains("georgia") || k.contains("century")) {
            candidates.addAll(List.of("Cambria", "Georgia", "Palatino", "Book Antiqua", "Times New Roman"));
        }
        if (k.contains("courier") || k.contains("mono") || k.contains("consolas") || k.contains("menlo")
                || k.contains("monaco")) {
            candidates.addAll(List.of("Courier New", "Menlo", "Consolas", "Liberation Mono", "Courier"));
        }
        if (k.contains("verdana") || k.contains("tahoma")) {
            candidates.addAll(List.of("Verdana", "Tahoma"));
        }
        if (k.contains("gill") || k.contains("futura") || k.contains("avenir") || k.contains("century gothic")) {
            candidates.addAll(List.of("Avenir", "Futura", "Gill Sans", "Century Gothic", "Arial"));
        }
        if (mono) {
            candidates.addAll(List.of("Courier New", "Menlo", "Consolas", "Liberation Mono"));
        }
        if (serif) {
            candidates.addAll(List.of("Times New Roman", "Times", "Georgia", "Liberation Serif", "DejaVu Serif"));
        }
        candidates.addAll(List.of("Arial", "Helvetica", "Liberation Sans", "DejaVu Sans", "Noto Sans", "Verdana",
                "Segoe UI"));
        for (String c : candidates) {
            Family f = family(c);
            if (f != null) {
                return f.name();
            }
        }
        return "Arial";
    }

    /** The installed face for a family and style; a similar family when it is not installed (null if none). */
    public static FileFace face(String family, boolean bold, boolean italic) {
        Family f = family(family);
        if (f == null) {
            f = family(similar(family, false, false));
        }
        return f == null ? null : f.face(bold, italic);
    }

    /** Installed fonts with wide Unicode coverage (for characters other fonts lack). */
    public static List<FileFace> wideCoverage() {
        List<FileFace> out = new ArrayList<>();
        for (String n : List.of("Arial Unicode MS", "Noto Sans", "DejaVu Sans", "Segoe UI", "Tahoma",
                "Lucida Grande", "Arial", "Microsoft YaHei", "PingFang SC", "Hiragino Sans", "Apple SD Gothic Neo",
                "Noto Sans CJK SC", "Malgun Gothic", "MS Gothic", "SimSun", "Nirmala UI", "Apple Symbols",
                "Segoe UI Symbol", "Apple Color Emoji")) {
            Family f = family(n);
            if (f != null && f.face(false, false) != null) {
                out.add(f.face(false, false));
            }
        }
        for (Path p : io.github.pdfx.core.edit.FontMatcher.fallbackFiles()) {
            FileFace ff = FileFace.of(p);
            if (ff != null && !out.contains(ff)) {
                out.add(ff);
            }
        }
        return out;
    }

    /** The ascent of a family's font as a fraction of the font size (0.8 if unknown). */
    public static double ascent(String family, boolean bold, boolean italic) {
        FileFace f = face(family, bold, italic);
        return f == null ? 0.8 : f.ascent();
    }

    private static Map<String, Family> all() {
        Map<String, Family> m = families;
        return m != null ? m : load().join();
    }

    private static Map<String, Family> scan() {
        Map<String, FileFace.Ref[]> found = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Path dir : FONT_DIRS) {
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(dir, 4)) {
                files.forEach(p -> {
                    String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (n.endsWith(".ttf") || n.endsWith(".otf")) {
                        add(found, p);
                    } else if (n.endsWith(".ttc")) {
                        addCollection(found, p);
                    }
                });
            } catch (IOException | RuntimeException e) {
                // unreadable folder: skip
            }
        }
        Map<String, Family> out = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Map.Entry<String, FileFace.Ref[]> e : found.entrySet()) {
            FileFace.Ref[] s = e.getValue();
            out.put(e.getKey(), new Family(e.getKey(), s[0], s[1], s[2], s[3]));
        }
        return Collections.unmodifiableMap(out);
    }

    private static void add(Map<String, FileFace.Ref[]> found, Path file) {
        boolean otf = file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".otf");
        try (TrueTypeFont ttf = otf ? new OTFParser(true).parse(new RandomAccessReadBufferedFile(file.toFile()))
                : new TTFParser(true).parse(new RandomAccessReadBufferedFile(file.toFile()))) {
            if (ttf instanceof OpenTypeFont o && o.isPostScript()) {
                return; // CFF outlines: PDFBox cannot embed these as subsets
            }
            register(found, ttf, new FileFace.Ref(file, null));
        } catch (IOException | RuntimeException e) {
            // not a usable font
        }
    }

    private static void addCollection(Map<String, FileFace.Ref[]> found, Path file) {
        try (TrueTypeCollection ttc = new TrueTypeCollection(file.toFile())) {
            ttc.processAllFonts(ttf -> {
                try {
                    if (ttf instanceof OpenTypeFont o && o.isPostScript()) {
                        return;
                    }
                    String ps = ttf.getName();
                    if (ps != null && ttf.getTableMap().containsKey("glyf")) {
                        register(found, ttf, new FileFace.Ref(file, ps));
                    }
                } catch (IOException | RuntimeException e) {
                    // skip this font of the collection
                }
            });
        } catch (IOException | RuntimeException e) {
            // not a usable collection
        }
    }

    private static void register(Map<String, FileFace.Ref[]> found, TrueTypeFont ttf, FileFace.Ref ref)
            throws IOException {
        NamingTable n = ttf.getNaming();
        if (n == null || n.getFontFamily() == null || ttf.getUnicodeCmapLookup(false) == null) {
            return;
        }
        String family = n.getFontFamily().strip();
        if (family.isEmpty() || family.startsWith(".")) {
            return; // hidden system fonts
        }
        String sub = n.getFontSubFamily() == null ? "" : n.getFontSubFamily().toLowerCase(Locale.ROOT);
        boolean bold = sub.contains("bold") || sub.contains("black") || sub.contains("heavy");
        boolean italic = sub.contains("italic") || sub.contains("oblique");
        if (!bold && !italic && !sub.isEmpty() && !sub.equals("regular") && !sub.equals("normal")
                && !sub.equals("roman") && !sub.equals("book") && !sub.equals("plain")) {
            return; // light, medium, condensed ...: only regular, bold and italic styles are offered
        }
        if (sub.contains("condensed") || sub.contains("narrow") || sub.contains("light") || sub.contains("semi")
                || sub.contains("extra") || sub.contains("ultra") || sub.contains("demi")) {
            return;
        }
        int slot = bold && italic ? 3 : bold ? 1 : italic ? 2 : 0;
        FileFace.Ref[] slots = found.computeIfAbsent(family, k -> new FileFace.Ref[4]);
        if (slots[slot] == null) {
            slots[slot] = ref;
        }
    }
}
