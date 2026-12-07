package io.github.pdfx.core.clean;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.geom.Box;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import java.util.Map;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDField;
import org.apache.pdfbox.pdmodel.interactive.form.PDTerminalField;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;

/**
 * Permanent redaction. What lies under the marks is removed from the page content (characters and the
 * marked parts of pictures; see {@link ContentRedactor}) and black boxes are drawn in its place; the rest
 * of the page stays as it was. Pages whose content cannot be taken apart safely are turned into an image
 * with the marked areas painted black instead. Annotations overlapping a mark are removed. Marks are
 * /Redact annotations (Acrobat's kind), so they are saved with the document until they are applied.
 * Not undoable. Worker-only.
 */
public final class RedactionService {

    private RedactionService() {
    }

    /**
     * @param areas page index to areas in PDF user space
     * @param dpi   resolution of the replacement image (150-300 recommended)
     * @return number of redacted pages
     */
    public static int apply(PdfSession s, Map<Integer, List<Box>> areas, float dpi) throws IOException {
        PDDocument doc = s.document();
        int pages = 0;
        Set<COSDictionary> removedWidgets = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Map.Entry<Integer, List<Box>> e : areas.entrySet()) {
            if (e.getValue().isEmpty()) {
                continue;
            }
            removedWidgets.addAll(redactPage(doc, e.getKey(), e.getValue(), dpi));
            pages++;
        }
        if (pages > 0) {
            removeFields(doc, removedWidgets);
            s.requireFullRewrite(); // the old content must not survive in an earlier revision of the file
            s.undoManager().irreversibleChange(s);
            s.pagesChanged();
            s.changed(PdfSession.Change.FORMS);
        }
        return pages;
    }

    /**
     * Form fields whose widgets were redacted lose those widgets; a field without widgets is removed, and
     * the value of every affected field is cleared (it was visible inside the redacted area).
     */
    static void removeFields(PDDocument doc, Set<COSDictionary> removedWidgets) {
        PDAcroForm form = doc.getDocumentCatalog().getAcroForm(null);
        if (form == null || removedWidgets.isEmpty()) {
            return;
        }
        List<PDField> affected = new ArrayList<>();
        for (PDField f : form.getFieldTree()) {
            if (f instanceof PDTerminalField t) {
                for (PDAnnotationWidget w : t.getWidgets()) {
                    if (removedWidgets.contains(w.getCOSObject())) {
                        affected.add(t);
                        break;
                    }
                }
            }
        }
        for (PDField f : affected) {
            COSDictionary d = f.getCOSObject();
            d.removeItem(COSName.V);
            d.removeItem(COSName.DV);
            COSArray kids = d.getCOSArray(COSName.KIDS);
            if (kids != null) {
                for (int i = kids.size() - 1; i >= 0; i--) {
                    if (kids.getObject(i) instanceof COSDictionary k && removedWidgets.contains(k)) {
                        kids.remove(i);
                    }
                }
            }
            boolean empty = removedWidgets.contains(d) || (kids != null && kids.size() == 0);
            if (empty) {
                detach(form, d);
            }
        }
    }

    /** Removes a field from its parent's /Kids (or the form's /Fields), pruning parents left empty. */
    private static void detach(PDAcroForm form, COSDictionary field) {
        COSDictionary node = field;
        while (node != null) {
            COSDictionary parent = node.getCOSDictionary(COSName.PARENT);
            COSArray list = parent != null ? parent.getCOSArray(COSName.KIDS)
                    : form.getCOSObject().getCOSArray(COSName.FIELDS);
            if (list == null) {
                return;
            }
            for (int i = list.size() - 1; i >= 0; i--) {
                if (list.getObject(i) == node) {
                    list.remove(i);
                }
            }
            if (parent == null || list.size() > 0) {
                return;
            }
            node = parent;
        }
    }

    /** The marks (/Redact annotations) of every page, in PDF space. */
    public static Map<Integer, List<Box>> marks(PdfSession s) throws IOException {
        Map<Integer, List<Box>> out = new java.util.TreeMap<>();
        for (int i = 0; i < s.pageCount(); i++) {
            for (PDAnnotation a : s.page(i).getAnnotations()) {
                if ("Redact".equals(a.getSubtype()) && a.getRectangle() != null) {
                    out.computeIfAbsent(i, k -> new ArrayList<>()).addAll(areas(a));
                }
            }
        }
        return out;
    }

    /** The areas of a /Redact annotation: its QuadPoints if present, else its rectangle. */
    static List<Box> areas(PDAnnotation a) {
        List<Box> out = new ArrayList<>();
        COSArray q = a.getCOSObject().getCOSArray(COSName.QUADPOINTS);
        if (q != null && q.size() >= 8 && q.size() % 8 == 0) {
            for (int i = 0; i < q.size(); i += 8) {
                double[] pts = new double[8];
                for (int k = 0; k < 8; k++) {
                    pts[k] = q.getObject(i + k) instanceof org.apache.pdfbox.cos.COSNumber n ? n.floatValue() : 0;
                }
                out.add(Box.ofPoints(pts));
            }
        } else {
            PDRectangle r = a.getRectangle();
            out.add(new Box(r.getLowerLeftX(), r.getLowerLeftY(), r.getUpperRightX(), r.getUpperRightY()));
        }
        return out;
    }

    /** Applies every mark of the document (see {@link #marks}); returns the number of pages redacted. */
    public static int applyMarks(PdfSession s, float dpi) throws IOException {
        Map<Integer, List<Box>> marks = marks(s);
        for (int i : marks.keySet()) {
            PDPage page = s.page(i);
            List<PDAnnotation> keep = new ArrayList<>();
            for (PDAnnotation a : page.getAnnotations()) {
                if (!"Redact".equals(a.getSubtype())) {
                    keep.add(a);
                }
            }
            page.setAnnotations(keep);
        }
        return apply(s, marks, dpi);
    }

    /** @return the widget annotations that were removed */
    static List<COSDictionary> redactPage(PDDocument doc, int index, List<Box> boxes, float dpi)
            throws IOException {
        PDPage page = doc.getPage(index);
        if (ContentRedactor.redact(doc, page, boxes)) {
            return afterRedaction(doc, page, boxes);
        }
        PDRectangle crop = page.getCropBox();
        int rotation = page.getRotation();
        // render in unrotated page space, without annotations (they stay separate objects)
        page.setRotation(0);
        BufferedImage img;
        try {
            PDFRenderer renderer = new PDFRenderer(doc);
            renderer.setAnnotationsFilter(a -> false);
            img = renderer.renderImageWithDPI(index, dpi, ImageType.RGB);
        } finally {
            page.setRotation(rotation);
        }
        double scale = dpi / 72.0;
        Graphics2D g = img.createGraphics();
        g.setColor(Color.BLACK);
        for (Box b : boxes) {
            int x = (int) Math.floor((b.x1() - crop.getLowerLeftX()) * scale);
            int y = (int) Math.floor((crop.getUpperRightY() - b.y2()) * scale);
            int w = (int) Math.ceil(b.width() * scale) + 1;
            int h = (int) Math.ceil(b.height() * scale) + 1;
            g.fillRect(x, y, w, h);
        }
        g.dispose();
        PDImageXObject xobj = LosslessFactory.createFromImage(doc, img);
        page.setResources(new PDResources()); // drop fonts, images, forms of the old content
        try (PDPageContentStream cs = new PDPageContentStream(doc, page, PDPageContentStream.AppendMode.OVERWRITE,
                true)) {
            cs.drawImage(xobj, crop.getLowerLeftX(), crop.getLowerLeftY(), crop.getWidth(), crop.getHeight());
        }
        return afterRedaction(doc, page, boxes);
    }

    /** Removes other copies of the redacted content and the annotations over the marks. */
    private static List<COSDictionary> afterRedaction(PDDocument doc, PDPage page, List<Box> boxes)
            throws IOException {
        // other copies of the old content: thumbnail, private application data, per-page metadata
        page.getCOSObject().removeItem(COSName.THUMB);
        page.getCOSObject().removeItem(COSName.PIECE_INFO);
        page.getCOSObject().removeItem(COSName.METADATA);
        stripStructureText(doc, page.getCOSObject());
        List<COSDictionary> removed = new ArrayList<>();
        List<PDAnnotation> keep = new ArrayList<>();
        for (PDAnnotation a : page.getAnnotations()) {
            PDRectangle r = a.getRectangle();
            boolean hit = false;
            if (r != null) {
                Box ab = new Box(r.getLowerLeftX(), r.getLowerLeftY(), r.getUpperRightX(), r.getUpperRightY());
                for (Box b : boxes) {
                    if (b.intersects(ab)) {
                        hit = true;
                        break;
                    }
                }
            }
            if (!hit) {
                keep.add(a);
            } else if (a instanceof PDAnnotationWidget) {
                removed.add(a.getCOSObject());
            }
        }
        page.setAnnotations(keep);
        return removed;
    }

    /**
     * The structure tree (tagged PDF) can repeat page text as replacement or alternate text; remove it for
     * elements on the redacted page.
     */
    static void stripStructureText(PDDocument doc, COSDictionary page) {
        if (!(doc.getDocumentCatalog().getCOSObject().getDictionaryObject(COSName.STRUCT_TREE_ROOT)
                instanceof COSDictionary root)) {
            return;
        }
        Set<COSDictionary> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        java.util.ArrayDeque<Object[]> todo = new java.util.ArrayDeque<>();
        todo.push(new Object[] {root, null});
        while (!todo.isEmpty()) {
            Object[] item = todo.pop();
            COSDictionary el = (COSDictionary) item[0];
            if (!seen.add(el)) {
                continue;
            }
            COSBase pg = el.getDictionaryObject(COSName.PG);
            COSDictionary elPage = pg instanceof COSDictionary d ? d : (COSDictionary) item[1];
            if (elPage == page) {
                el.removeItem(COSName.ACTUAL_TEXT);
                el.removeItem(COSName.ALT);
                el.removeItem(COSName.E);
                el.removeItem(COSName.T);
            }
            COSBase k = el.getDictionaryObject(COSName.K);
            if (k instanceof COSDictionary kd) {
                todo.push(new Object[] {kd, elPage});
            } else if (k instanceof COSArray arr) {
                for (int i = 0; i < arr.size(); i++) {
                    if (arr.getObject(i) instanceof COSDictionary kd) {
                        todo.push(new Object[] {kd, elPage});
                    }
                }
            }
        }
    }
}
