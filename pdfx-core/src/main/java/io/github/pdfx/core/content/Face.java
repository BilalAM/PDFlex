package io.github.pdfx.core.content;

import java.io.IOException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.font.PDFont;

/**
 * A font as used for laying out and writing text: its metrics (widths, ascent, which characters it has)
 * and how to write it into a PDF. Three kinds exist: an installed font file (embedded as a subset), a
 * standard PDF font, and a font that is already in the document (reused as it is, so edited text keeps
 * the exact original look). Metrics can be read from any thread.
 */
public interface Face {

    /** A display name, e.g. "Bitstream Vera Sans Bold". */
    String name();

    /** The family name shown to the user, e.g. "Bitstream Vera Sans". */
    String family();

    /** True if the font itself is bold / italic (otherwise PDFx imitates the style when asked for it). */
    boolean bold();

    boolean italic();

    /** True if the font has a glyph for the character. */
    boolean canShow(int codePoint);

    /** True if every visible character of {@code s} can be shown. */
    default boolean canShow(String s) {
        return s.codePoints().allMatch(cp -> Character.isWhitespace(cp) || Character.isISOControl(cp) || canShow(cp));
    }

    /** Advance width of {@code s} at {@code size} points. */
    double width(String s, double size);

    /** Ascent as a fraction of the font size. */
    double ascent();

    /**
     * An installed family that looks like this font, for showing it on screen (JavaFX cannot use fonts
     * embedded in a PDF). For installed fonts, the family itself.
     */
    String displayFamily();

    /** The font to put into the PDF (a new embedded subset, a standard font, or the document's own font). */
    PDFont pdfFont(PDDocument doc) throws IOException;

    /** The bytes that show {@code s} with {@code font} (the object {@link #pdfFont} returned). */
    default byte[] encode(PDFont font, String s) throws IOException {
        return font.encode(s);
    }

    /** True if text written with this face must be registered for subsetting. */
    default boolean subsets() {
        return false;
    }
}
