package io.github.pdfx.core.annot;

import io.github.pdfx.core.content.Face;
import io.github.pdfx.core.content.FileFace;
import io.github.pdfx.core.content.StandardFace;
import io.github.pdfx.core.edit.TextEditService;
import io.github.pdfx.core.forms.FormFonts;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationFreeText;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream;

/**
 * Text box (free text) sizing with wrapping, and an appearance for text the standard Helvetica cannot show
 * (Polish, Cyrillic, Chinese, emoji ...): drawn with an installed font that has the characters, embedded as
 * a subset. Without this the box would be blank in every viewer.
 */
final class FreeTextLayout {

    /** Widest a new text box grows before its text wraps (points). */
    static final double MAX_WIDTH = 320;
    static final double PAD = 4;

    private FreeTextLayout() {
    }

    static Face faceFor(String text) {
        if (FormFonts.standardCanShow(text)) {
            return StandardFace.of("sans", false, false);
        }
        FileFace f = FormFonts.faceFor(text);
        return f != null ? f : StandardFace.of("sans", false, false);
    }

    /** The text's lines after wrapping to {@code width} points. */
    static List<String> wrap(String text, Face face, double size, double width) {
        List<String> out = new ArrayList<>();
        for (String para : text.split("\\R", -1)) {
            StringBuilder line = new StringBuilder();
            for (String word : para.split(" ", -1)) {
                String candidate = line.isEmpty() ? word : line + " " + word;
                if (!line.isEmpty() && face.width(candidate, size) > width) {
                    out.add(line.toString());
                    line.setLength(0);
                    line.append(word);
                } else {
                    line.setLength(0);
                    line.append(candidate);
                }
            }
            out.add(line.toString());
        }
        return out;
    }

    /** Width and height of a box that fits {@code text}: as wide as its longest line, at most MAX_WIDTH. */
    static double[] size(String text, float size) {
        Face face = faceFor(text);
        double w = 20;
        for (String line : text.split("\\R", -1)) {
            w = Math.max(w, face.width(line, size));
        }
        w = Math.min(w, MAX_WIDTH);
        int lines = wrap(text, face, size, w + 0.5).size();
        return new double[] {w + 2 * PAD, lines * size * 1.2 + PAD};
    }

    /** Builds the appearance when the text needs a font other than Helvetica. True if it did. */
    static boolean appearance(PDDocument doc, PDAnnotationFreeText ft, float size, float[] rgb) throws IOException {
        String text = ft.getContents() == null ? "" : ft.getContents();
        if (FormFonts.standardCanShow(text)) {
            return false;
        }
        FileFace face = FormFonts.faceFor(text);
        if (face == null) {
            return false;
        }
        PDRectangle r = ft.getRectangle();
        int rot = ((ft.getCOSObject().getInt(COSName.ROTATE, 0) % 360) + 360) % 360;
        boolean sideways = rot == 90 || rot == 270;
        float w = sideways ? r.getHeight() : r.getWidth();
        float h = sideways ? r.getWidth() : r.getHeight();
        PDFont font = face.pdfFont(doc);
        PDAppearanceStream ap = new PDAppearanceStream(doc);
        ap.setBBox(new PDRectangle(0, 0, w, h));
        if (rot != 0) {
            ap.setMatrix(java.awt.geom.AffineTransform.getRotateInstance(Math.toRadians(rot)));
        }
        PDResources res = new PDResources();
        COSName fn = res.add(font);
        ap.setResources(res);
        StringBuilder cs = new StringBuilder();
        List<byte[]> strings = new ArrayList<>();
        cs.append("BT\n/").append(fn.getName()).append(' ').append(fmt(size)).append(" Tf\n")
                .append(fmt(rgb[0])).append(' ').append(fmt(rgb[1])).append(' ').append(fmt(rgb[2])).append(" rg\n");
        double y = h - PAD / 2 - size;
        boolean first = true;
        double prevY = 0;
        for (String line : wrap(text, face, size, w - 2 * PAD + 0.5)) {
            if (first) {
                cs.append(fmt(PAD)).append(' ').append(fmt(y)).append(" Td\n");
                first = false;
            } else {
                cs.append("0 ").append(fmt(y - prevY)).append(" Td\n");
            }
            prevY = y;
            line.codePoints().forEach(font::addToSubset);
            strings.add(font.encode(line));
            cs.append("@").append(strings.size() - 1).append(" Tj\n");
            y -= size * 1.2;
        }
        cs.append("ET\n");
        try (OutputStream out = ap.getContentStream().createOutputStream()) {
            // the encoded strings are written as hex, which is safe for any byte
            String[] parts = cs.toString().split("@");
            out.write(parts[0].getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
            for (int i = 1; i < parts.length; i++) {
                int sp = parts[i].indexOf(' ');
                int idx = Integer.parseInt(parts[i].substring(0, sp));
                StringBuilder hex = new StringBuilder("<");
                for (byte b : strings.get(idx)) {
                    hex.append(String.format("%02X", b & 0xFF));
                }
                hex.append('>');
                out.write(hex.toString().getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
                out.write(parts[i].substring(sp).getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
            }
        }
        TextEditService.finishSubset(doc, font);
        PDAppearanceDictionary dict = new PDAppearanceDictionary();
        dict.setNormalAppearance(ap);
        ft.setAppearance(dict);
        return true;
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.3f", v);
    }
}
