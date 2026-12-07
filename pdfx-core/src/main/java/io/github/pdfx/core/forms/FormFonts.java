package io.github.pdfx.core.forms;

import io.github.pdfx.core.content.FileFace;
import io.github.pdfx.core.content.FontCatalog;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDVariableText;

/**
 * Fonts for form fields and text boxes with characters the standard fonts lack (ł, ö, Arabic, Chinese ...):
 * an installed font that has them is embedded completely (forms are typed into later, so a subset would
 * not do) and the field's default appearance is pointed at it.
 */
public final class FormFonts {

    private static final Pattern DA_FONT = Pattern.compile("/([^\\s/]+)\\s+([\\d.]+)\\s+Tf");

    private FormFonts() {
    }

    /** True if the standard Helvetica of form fields can show the text. */
    public static boolean standardCanShow(String text) {
        try {
            new org.apache.pdfbox.pdmodel.font.PDType1Font(
                    org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA).encode(text);
            return true;
        } catch (IOException | IllegalArgumentException e) {
            return false;
        }
    }

    /** The smallest installed font file that has every character of {@code text}, or null. */
    public static FileFace faceFor(String text) {
        List<FileFace> candidates = new java.util.ArrayList<>();
        for (FileFace f : FontCatalog.wideCoverage()) {
            if (f.canShow(text) && !f.ref().collection()) {
                candidates.add(f);
            }
        }
        candidates.sort(Comparator.comparingLong(f -> {
            try {
                return Files.size(f.ref().path());
            } catch (IOException e) {
                return Long.MAX_VALUE;
            }
        }));
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    /**
     * Adds (or finds) a font for {@code text} in the form's default resources and points the field's /DA at
     * it, keeping size and colour. Returns false if no installed font has the characters.
     */
    public static boolean useFontFor(PDDocument doc, PDAcroForm form, PDVariableText field, String text)
            throws IOException {
        FileFace face = faceFor(text);
        if (face == null || form == null) {
            return false;
        }
        PDResources dr = form.getDefaultResources();
        if (dr == null) {
            dr = new PDResources();
            form.setDefaultResources(dr);
        }
        String resName = "PXU" + Integer.toHexString(face.ref().path().getFileName().toString().hashCode());
        COSName name = COSName.getPDFName(resName);
        PDFont existing = null;
        try {
            existing = dr.getFont(name);
        } catch (IOException ignored) {
            // add it again
        }
        if (existing == null) {
            PDFont font;
            try (var in = Files.newInputStream(face.ref().path())) {
                font = PDType0Font.load(doc, in, false);
            }
            dr.put(name, font);
        }
        String da = field.getDefaultAppearance();
        if (da == null || da.isBlank()) {
            da = "/Helv 0 Tf 0 g";
        }
        Matcher m = DA_FONT.matcher(da);
        String newDa = m.find() ? m.replaceFirst("/" + resName + " " + m.group(2) + " Tf") : "/" + resName + " 0 Tf " + da;
        field.setDefaultAppearance(newDa);
        return true;
    }

    /** The /DR resource name of a face added by {@link #useFontFor}, as in a /DA string ("/PXU1a2b 0 Tf"). */
    static String daFor(FileFace face, double size, float[] rgb) {
        String resName = "PXU" + Integer.toHexString(face.ref().path().getFileName().toString().hashCode());
        return String.format(java.util.Locale.ROOT, "/%s %s Tf %.3f %.3f %.3f rg", resName,
                size <= 0 ? "0" : String.format(java.util.Locale.ROOT, "%.1f", size), rgb[0], rgb[1], rgb[2]);
    }
}
