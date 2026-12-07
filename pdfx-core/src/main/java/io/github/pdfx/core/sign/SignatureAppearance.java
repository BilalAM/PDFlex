package io.github.pdfx.core.sign;

import io.github.pdfx.core.content.FileFace;
import io.github.pdfx.core.forms.FormFonts;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;

/**
 * What a visible digital signature shows, as in Acrobat: the handwritten signature (if drawn) on the
 * left, and "Digitally signed by NAME", the date and the reason on the right.
 */
final class SignatureAppearance {

    private SignatureAppearance() {
    }

    static PDAppearanceDictionary build(PDDocument doc, PDRectangle rect, PDSignature sig,
                                        SignatureService.SignatureRequest req) throws IOException {
        float w = rect.getWidth();
        float h = rect.getHeight();
        PDAppearanceStream ap = new PDAppearanceStream(doc);
        ap.setBBox(new PDRectangle(w, h));
        ap.setResources(new PDResources());
        List<String> lines = new ArrayList<>();
        lines.add("Digitally signed by");
        lines.add(sig.getName() == null ? "" : sig.getName());
        lines.add("Date: " + new SimpleDateFormat("yyyy.MM.dd HH:mm:ss Z").format(sig.getSignDate().getTime()));
        if (sig.getReason() != null && !sig.getReason().isBlank()) {
            lines.add("Reason: " + sig.getReason());
        }
        if (sig.getLocation() != null && !sig.getLocation().isBlank()) {
            lines.add("Location: " + sig.getLocation());
        }
        String all = String.join(" ", lines);
        PDFont font;
        FileFace face = FormFonts.standardCanShow(all) ? null : FormFonts.faceFor(all);
        font = face != null ? face.pdfFont(doc) : new PDType1Font(Standard14Fonts.FontName.HELVETICA);
        float textX = 2;
        try (PDPageContentStream cs = new PDPageContentStream(doc, ap)) {
            if (req.image() != null && req.image().length > 0) {
                PDImageXObject img = PDImageXObject.createFromByteArray(doc, req.image(), "signature");
                float boxW = w * 0.45f;
                float scale = Math.min(boxW / img.getWidth(), (h - 4) / img.getHeight());
                float iw = img.getWidth() * scale;
                float ih = img.getHeight() * scale;
                cs.drawImage(img, (boxW - iw) / 2, (h - ih) / 2, iw, ih);
                textX = boxW + 4;
            }
            float avail = w - textX - 2;
            float size = Math.min(h / (lines.size() * 1.25f), 10);
            for (String l : lines) {
                float lw = width(font, l) * size / 1000;
                if (lw > avail && lw > 0) {
                    size = Math.min(size, avail * 1000 / width(font, l));
                }
            }
            size = Math.max(3, size);
            cs.beginText();
            cs.setFont(font, size);
            cs.setNonStrokingColor(0.1f, 0.1f, 0.1f);
            float y = h - (h - lines.size() * size * 1.2f) / 2 - size;
            cs.newLineAtOffset(textX, y);
            for (int i = 0; i < lines.size(); i++) {
                if (i > 0) {
                    cs.newLineAtOffset(0, -size * 1.2f);
                }
                cs.showText(lines.get(i));
            }
            cs.endText();
        }
        io.github.pdfx.core.edit.TextEditService.finishSubset(doc, font);
        PDAppearanceDictionary d = new PDAppearanceDictionary();
        d.setNormalAppearance(ap);
        return d;
    }

    private static float width(PDFont f, String s) {
        try {
            return f.getStringWidth(s);
        } catch (IOException | IllegalArgumentException e) {
            return s.length() * 500;
        }
    }
}
