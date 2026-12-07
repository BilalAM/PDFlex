package io.github.pdfx.core.edit;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

/**
 * Picks a font for new or replaced text that looks like the original: same family (sans / serif / mono,
 * or a known family such as Arial) and weight/style. Installed TrueType fonts are embedded as subsets so
 * that any Unicode text works; the PDF standard fonts are the fallback.
 */
public final class FontMatcher {

    private static final List<Path> FONT_DIRS = List.of(
            Path.of("/System/Library/Fonts/Supplemental"), Path.of("/System/Library/Fonts"),
            Path.of("/Library/Fonts"), Path.of(System.getProperty("user.home"), "Library", "Fonts"),
            Path.of("C:\\Windows\\Fonts"),
            Path.of("/usr/share/fonts/truetype/liberation"), Path.of("/usr/share/fonts/truetype/liberation2"),
            Path.of("/usr/share/fonts/liberation"), Path.of("/usr/share/fonts/truetype/dejavu"),
            Path.of("/usr/share/fonts/truetype/noto"), Path.of("/usr/share/fonts/noto"),
            Path.of("/usr/share/fonts/TTF"));

    private FontMatcher() {
    }

    /** Fonts with wide Unicode coverage, used when the matching font lacks some characters. */
    private static final List<String> FALLBACKS = List.of("Arial Unicode.ttf", "ARIALUNI.TTF",
            "NotoSans-Regular.ttf", "DejaVuSans.ttf", "Tahoma.ttf", "tahoma.ttf");

    private static final java.util.Map<Path, org.apache.fontbox.ttf.CmapLookup> CMAPS = new java.util.HashMap<>();

    /**
     * The closest installed font that can show every character of {@code text}, embedded as a subset.
     *
     * @throws IllegalArgumentException if no installed font can show the text
     */
    static PDFont match(PDDocument doc, String originalName, boolean bold, boolean italic, String text)
            throws IOException {
        // A new font object per edit: PDFBox builds the embedded subset at save time, so a font object must
        // not be reused for text added after the document was saved.
        for (Path file : files(originalName, bold, italic)) {
            if (!covers(file, text)) {
                continue;
            }
            try {
                return PDType0Font.load(doc, file.toFile());
            } catch (IOException | RuntimeException e) {
                // unreadable / unsupported font file: try the next candidate
            }
        }
        PDType1Font std = new PDType1Font(standard(family(originalName), bold, italic));
        try {
            std.encode(text); // throws IllegalArgumentException if the text needs glyphs outside WinAnsi
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("No installed font can show some of these characters. "
                    + "Install a font that supports them (for example Noto Sans) and try again.", e);
        }
        return std;
    }

    /** True if {@link #match} would succeed for {@code text}. */
    static boolean canShow(String originalName, boolean bold, boolean italic, String text) {
        for (Path file : files(originalName, bold, italic)) {
            if (covers(file, text)) {
                return true;
            }
        }
        try {
            new PDType1Font(standard(family(originalName), bold, italic)).encode(text);
            return true;
        } catch (IOException | IllegalArgumentException e) {
            return false;
        }
    }

    /** Installed fonts with wide Unicode coverage (fallbacks for characters a chosen font lacks). */
    public static List<Path> fallbackFiles() {
        List<Path> out = new ArrayList<>();
        for (Path dir : FONT_DIRS) {
            for (String n : FALLBACKS) {
                Path p = dir.resolve(n);
                if (Files.isRegularFile(p) && !out.contains(p)) {
                    out.add(p);
                }
            }
        }
        return out;
    }

    private static List<Path> files(String originalName, boolean bold, boolean italic) {
        List<Path> out = new ArrayList<>();
        for (Path p : candidates(family(originalName), bold, italic)) {
            if (Files.isRegularFile(p)) {
                out.add(p);
            }
        }
        for (Path dir : FONT_DIRS) {
            for (String n : FALLBACKS) {
                Path p = dir.resolve(n);
                if (Files.isRegularFile(p) && !out.contains(p)) {
                    out.add(p);
                }
            }
        }
        return out;
    }

    /** True if the TrueType font has a glyph for every visible character of {@code text}. */
    public static synchronized boolean covers(Path file, String text) {
        org.apache.fontbox.ttf.CmapLookup cmap = CMAPS.get(file);
        if (cmap == null && !CMAPS.containsKey(file)) {
            try (org.apache.fontbox.ttf.TrueTypeFont ttf = new org.apache.fontbox.ttf.TTFParser()
                    .parse(new org.apache.pdfbox.io.RandomAccessReadBufferedFile(file.toFile()))) {
                cmap = ttf.getUnicodeCmapLookup(false);
            } catch (IOException | RuntimeException e) {
                cmap = null;
            }
            CMAPS.put(file, cmap);
        }
        if (cmap == null) {
            return false;
        }
        org.apache.fontbox.ttf.CmapLookup lookup = cmap;
        return text.codePoints().allMatch(cp -> Character.isWhitespace(cp) || Character.isISOControl(cp)
                || lookup.getGlyphId(cp) != 0);
    }

    /** The family key ("arial", "times", "courier", ...) of a PDF font name. */
    public static String familyKey(String name) {
        return family(name);
    }

    static String family(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        int plus = n.indexOf('+');
        if (plus == 6) {
            n = n.substring(7); // subset prefix "ABCDEF+"
        }
        if (n.contains("arial") || n.contains("helvetica") || n.contains("liberationsans") || n.contains("arimo")) {
            return "arial";
        }
        if (n.contains("times") || n.contains("liberationserif") || n.contains("tinos")) {
            return "times";
        }
        if (n.contains("courier") || n.contains("mono") || n.contains("consolas") || n.contains("monaco")
                || n.contains("menlo") || n.contains("andale") || n.contains("inconsolata")) {
            return "courier";
        }
        if (n.contains("georgia")) {
            return "georgia";
        }
        if (n.contains("verdana")) {
            return "verdana";
        }
        if (n.contains("calibri") || n.contains("carlito")) {
            return "calibri";
        }
        if (n.contains("serif") && !n.contains("sans")) {
            return "times";
        }
        return "arial";
    }

    private static List<Path> candidates(String family, boolean bold, boolean italic) {
        String style = bold && italic ? "bi" : bold ? "b" : italic ? "i" : "r";
        List<String> names = new ArrayList<>();
        switch (family) {
            case "times" -> {
                names.add(switch (style) {
                    case "bi" -> "Times New Roman Bold Italic.ttf";
                    case "b" -> "Times New Roman Bold.ttf";
                    case "i" -> "Times New Roman Italic.ttf";
                    default -> "Times New Roman.ttf";
                });
                names.add(switch (style) {
                    case "bi" -> "timesbi.ttf";
                    case "b" -> "timesbd.ttf";
                    case "i" -> "timesi.ttf";
                    default -> "times.ttf";
                });
                names.add("LiberationSerif-" + liberation(style) + ".ttf");
            }
            case "courier" -> {
                names.add(switch (style) {
                    case "bi" -> "Courier New Bold Italic.ttf";
                    case "b" -> "Courier New Bold.ttf";
                    case "i" -> "Courier New Italic.ttf";
                    default -> "Courier New.ttf";
                });
                names.add(switch (style) {
                    case "bi" -> "courbi.ttf";
                    case "b" -> "courbd.ttf";
                    case "i" -> "couri.ttf";
                    default -> "cour.ttf";
                });
                names.add("LiberationMono-" + liberation(style) + ".ttf");
            }
            case "georgia", "verdana" -> {
                String base = family.substring(0, 1).toUpperCase(Locale.ROOT) + family.substring(1);
                names.add(switch (style) {
                    case "bi" -> base + " Bold Italic.ttf";
                    case "b" -> base + " Bold.ttf";
                    case "i" -> base + " Italic.ttf";
                    default -> base + ".ttf";
                });
            }
            default -> {
                names.add(switch (style) {
                    case "bi" -> "Arial Bold Italic.ttf";
                    case "b" -> "Arial Bold.ttf";
                    case "i" -> "Arial Italic.ttf";
                    default -> "Arial.ttf";
                });
                names.add(switch (style) {
                    case "bi" -> "arialbi.ttf";
                    case "b" -> "arialbd.ttf";
                    case "i" -> "ariali.ttf";
                    default -> "arial.ttf";
                });
                names.add("LiberationSans-" + liberation(style) + ".ttf");
                names.add(bold ? "DejaVuSans-Bold.ttf" : "DejaVuSans.ttf");
            }
        }
        List<Path> out = new ArrayList<>();
        for (Path dir : FONT_DIRS) {
            for (String n : names) {
                out.add(dir.resolve(n));
            }
        }
        return out;
    }

    private static String liberation(String style) {
        return switch (style) {
            case "bi" -> "BoldItalic";
            case "b" -> "Bold";
            case "i" -> "Italic";
            default -> "Regular";
        };
    }

    private static Standard14Fonts.FontName standard(String family, boolean bold, boolean italic) {
        return switch (family) {
            case "times", "georgia" -> bold && italic ? Standard14Fonts.FontName.TIMES_BOLD_ITALIC
                    : bold ? Standard14Fonts.FontName.TIMES_BOLD
                    : italic ? Standard14Fonts.FontName.TIMES_ITALIC : Standard14Fonts.FontName.TIMES_ROMAN;
            case "courier" -> bold && italic ? Standard14Fonts.FontName.COURIER_BOLD_OBLIQUE
                    : bold ? Standard14Fonts.FontName.COURIER_BOLD
                    : italic ? Standard14Fonts.FontName.COURIER_OBLIQUE : Standard14Fonts.FontName.COURIER;
            default -> bold && italic ? Standard14Fonts.FontName.HELVETICA_BOLD_OBLIQUE
                    : bold ? Standard14Fonts.FontName.HELVETICA_BOLD
                    : italic ? Standard14Fonts.FontName.HELVETICA_OBLIQUE : Standard14Fonts.FontName.HELVETICA;
        };
    }
}
