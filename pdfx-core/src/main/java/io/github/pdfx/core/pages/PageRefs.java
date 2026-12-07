package io.github.pdfx.core.pages;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSNull;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDPageLabelRange;
import org.apache.pdfbox.pdmodel.common.PDPageLabels;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;

/**
 * Low-level helpers that keep a document consistent when pages are removed, moved or copied: inherited
 * page attributes, references to deleted pages (bookmarks, links, named destinations, form fields, tags),
 * form fields of copied pages, and page labels. Changes are recorded in an {@link Edits} log for undo.
 */
final class PageRefs {

    private PageRefs() {
    }

    /** A reversible log of low-level changes. */
    static final class Edits {
        private final List<Runnable> undo = new ArrayList<>();

        void set(COSArray a, int i, COSBase v) {
            COSBase old = a.get(i);
            a.set(i, v);
            undo.add(() -> a.set(i, old));
        }

        void put(COSDictionary d, COSName k, COSBase v) {
            COSBase old = d.getItem(k);
            if (v == null) {
                d.removeItem(k);
            } else {
                d.setItem(k, v);
            }
            undo.add(() -> {
                if (old == null) {
                    d.removeItem(k);
                } else {
                    d.setItem(k, old);
                }
            });
        }

        /** Replaces the whole content of {@code a}. */
        void replace(COSArray a, List<COSBase> content) {
            List<COSBase> old = items(a);
            a.clear();
            content.forEach(a::add);
            undo.add(() -> {
                a.clear();
                old.forEach(a::add);
            });
        }

        boolean isEmpty() {
            return undo.isEmpty();
        }

        void undoAll() {
            for (int i = undo.size() - 1; i >= 0; i--) {
                undo.get(i).run();
            }
            undo.clear();
        }
    }

    static List<COSBase> items(COSArray a) {
        List<COSBase> out = new ArrayList<>(a.size());
        for (int i = 0; i < a.size(); i++) {
            out.add(a.get(i));
        }
        return out;
    }

    static COSBase deref(COSBase b) {
        return b instanceof COSObject o ? o.getObject() : b;
    }

    // ------------------------------------------------------------------ inherited attributes

    /**
     * Writes the attributes a page inherits from its parent nodes (/Rotate, /MediaBox, /CropBox,
     * /Resources) onto the page itself, so it looks the same wherever it is moved in the page tree.
     */
    static void materialize(PDPage page) {
        COSDictionary d = page.getCOSObject();
        if (!d.containsKey(COSName.ROTATE)) {
            page.setRotation(page.getRotation());
        }
        if (!d.containsKey(COSName.MEDIA_BOX)) {
            PDRectangle mb = page.getMediaBox();
            page.setMediaBox(new PDRectangle(mb.getLowerLeftX(), mb.getLowerLeftY(), mb.getWidth(), mb.getHeight()));
        }
        if (!d.containsKey(COSName.CROP_BOX)) {
            COSBase inherited = inherited(d, COSName.CROP_BOX);
            if (inherited instanceof COSArray) {
                d.setItem(COSName.CROP_BOX, inherited);
            }
        }
        if (!d.containsKey(COSName.RESOURCES)) {
            PDResources r = page.getResources();
            if (r != null) {
                page.setResources(r);
            }
        }
    }

    private static COSBase inherited(COSDictionary page, COSName key) {
        for (COSDictionary n = page.getCOSDictionary(COSName.PARENT); n != null; n = n.getCOSDictionary(COSName.PARENT)) {
            COSBase v = n.getDictionaryObject(key);
            if (v != null) {
                return v;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ references to removed pages

    /**
     * Removes everything that refers to the {@code removed} pages, so they are not kept alive (and saved)
     * through other objects: destinations of bookmarks, links and named destinations are cleared, form
     * fields lose the widgets on those pages (fields left without widgets are removed), and tagged-PDF
     * elements drop their page reference.
     */
    static void scrubRemoved(PDDocument doc, Set<COSDictionary> removed, Edits edits) {
        COSDictionary catalog = doc.getDocumentCatalog().getCOSObject();
        // bookmarks
        if (catalog.getDictionaryObject(COSName.OUTLINES) instanceof COSDictionary outlines) {
            Set<COSDictionary> seen = identitySet();
            ArrayDeque<COSDictionary> todo = new ArrayDeque<>();
            if (outlines.getDictionaryObject(COSName.FIRST) instanceof COSDictionary f) {
                todo.push(f);
            }
            while (!todo.isEmpty()) {
                COSDictionary item = todo.pop();
                if (!seen.add(item)) {
                    continue;
                }
                scrubDestinationHolder(item, removed, edits);
                if (item.getDictionaryObject(COSName.FIRST) instanceof COSDictionary c) {
                    todo.push(c);
                }
                if (item.getDictionaryObject(COSName.NEXT) instanceof COSDictionary n) {
                    todo.push(n);
                }
            }
        }
        // open action
        COSBase open = catalog.getDictionaryObject(COSName.OPEN_ACTION);
        if (open instanceof COSArray dest) {
            scrubDestination(dest, removed, edits);
        } else if (open instanceof COSDictionary action) {
            scrubAction(action, removed, edits);
        }
        // named destinations: old-style /Dests dictionary and the /Names tree
        if (catalog.getDictionaryObject(COSName.DESTS) instanceof COSDictionary dests) {
            for (COSName k : dests.keySet()) {
                scrubNamedValue(dests.getDictionaryObject(k), removed, edits);
            }
        }
        if (catalog.getDictionaryObject(COSName.NAMES) instanceof COSDictionary names
                && names.getDictionaryObject(COSName.DESTS) instanceof COSDictionary tree) {
            scrubNameTree(tree, removed, edits, 0);
        }
        // links on the remaining pages
        for (PDPage p : doc.getPages()) {
            if (removed.contains(p.getCOSObject())) {
                continue;
            }
            COSArray annots = p.getCOSObject().getCOSArray(COSName.ANNOTS);
            if (annots == null) {
                continue;
            }
            for (int i = 0; i < annots.size(); i++) {
                if (annots.getObject(i) instanceof COSDictionary a) {
                    scrubDestinationHolder(a, removed, edits);
                }
            }
        }
        // form fields
        PDAcroForm form = doc.getDocumentCatalog().getAcroForm(null);
        if (form != null) {
            Set<COSDictionary> widgets = identitySet();
            for (COSDictionary page : removed) {
                COSArray annots = page.getCOSArray(COSName.ANNOTS);
                if (annots == null) {
                    continue;
                }
                for (int i = 0; i < annots.size(); i++) {
                    if (annots.getObject(i) instanceof COSDictionary a
                            && COSName.WIDGET.equals(a.getCOSName(COSName.SUBTYPE))) {
                        widgets.add(a);
                    }
                }
            }
            removeWidgets(form, widgets, edits);
        }
        // tagged PDF: elements pointing at a removed page
        if (catalog.getDictionaryObject(COSName.STRUCT_TREE_ROOT) instanceof COSDictionary root) {
            Set<COSDictionary> seen = identitySet();
            ArrayDeque<COSDictionary> todo = new ArrayDeque<>();
            todo.push(root);
            while (!todo.isEmpty()) {
                COSDictionary el = todo.pop();
                if (!seen.add(el)) {
                    continue;
                }
                if (el.getDictionaryObject(COSName.PG) instanceof COSDictionary pg && removed.contains(pg)) {
                    edits.put(el, COSName.PG, null);
                }
                COSBase k = el.getDictionaryObject(COSName.K);
                if (k instanceof COSDictionary kd) {
                    todo.push(kd);
                } else if (k instanceof COSArray arr) {
                    for (int i = 0; i < arr.size(); i++) {
                        if (arr.getObject(i) instanceof COSDictionary kd) {
                            todo.push(kd);
                        }
                    }
                }
            }
        }
    }

    /** Bookmark or link: /Dest and /A (GoTo) may point at a page. */
    private static void scrubDestinationHolder(COSDictionary holder, Set<COSDictionary> removed, Edits edits) {
        if (holder.getDictionaryObject(COSName.DEST) instanceof COSArray dest) {
            scrubDestination(dest, removed, edits);
        }
        if (holder.getDictionaryObject(COSName.A) instanceof COSDictionary action) {
            scrubAction(action, removed, edits);
        }
    }

    private static void scrubAction(COSDictionary action, Set<COSDictionary> removed, Edits edits) {
        if (action.getDictionaryObject(COSName.D) instanceof COSArray dest) {
            scrubDestination(dest, removed, edits);
        }
    }

    private static void scrubNamedValue(COSBase v, Set<COSDictionary> removed, Edits edits) {
        if (v instanceof COSArray dest) {
            scrubDestination(dest, removed, edits);
        } else if (v instanceof COSDictionary d && d.getDictionaryObject(COSName.D) instanceof COSArray dest) {
            scrubDestination(dest, removed, edits);
        }
    }

    private static void scrubNameTree(COSDictionary node, Set<COSDictionary> removed, Edits edits, int depth) {
        if (depth > 32) {
            return;
        }
        COSArray names = node.getCOSArray(COSName.NAMES);
        if (names != null) {
            for (int i = 1; i < names.size(); i += 2) {
                scrubNamedValue(names.getObject(i), removed, edits);
            }
        }
        COSArray kids = node.getCOSArray(COSName.KIDS);
        if (kids != null) {
            for (int i = 0; i < kids.size(); i++) {
                if (kids.getObject(i) instanceof COSDictionary kid) {
                    scrubNameTree(kid, removed, edits, depth + 1);
                }
            }
        }
    }

    /** An explicit destination [page /XYZ ...]: the page reference is replaced by null. */
    private static void scrubDestination(COSArray dest, Set<COSDictionary> removed, Edits edits) {
        if (dest.size() > 0 && deref(dest.get(0)) instanceof COSDictionary page && removed.contains(page)) {
            edits.set(dest, 0, COSNull.NULL);
        }
    }

    /**
     * Removes {@code widgets} from the form's field tree; fields (and parents) left without widgets are
     * removed too.
     */
    static void removeWidgets(PDAcroForm form, Set<COSDictionary> widgets, Edits edits) {
        if (widgets.isEmpty()) {
            return;
        }
        for (COSDictionary w : widgets) {
            COSDictionary node = w;
            while (node != null) {
                COSDictionary parent = node.getCOSDictionary(COSName.PARENT);
                COSArray list = parent != null ? parent.getCOSArray(COSName.KIDS)
                        : form.getCOSObject().getCOSArray(COSName.FIELDS);
                if (list == null) {
                    break;
                }
                List<COSBase> keep = new ArrayList<>();
                boolean found = false;
                for (int i = 0; i < list.size(); i++) {
                    if (deref(list.get(i)) == node) {
                        found = true;
                    } else {
                        keep.add(list.get(i));
                    }
                }
                if (!found) {
                    break;
                }
                edits.replace(list, keep);
                if (parent == null || !keep.isEmpty()) {
                    break;
                }
                node = parent; // the parent field has no widgets left
            }
        }
    }

    // ------------------------------------------------------------------ form fields of copied pages

    /**
     * After pages were copied into {@code out} (annotations already cloned and pointing at the new pages),
     * builds an AcroForm for the widgets on those pages. Parent fields are copied (without their other
     * kids), so no reference leads back into the source document's other pages.
     *
     * @return the root fields of the new form
     */
    static List<COSDictionary> rebuildForm(PDAcroForm source, PDDocument out) {
        List<COSDictionary> roots = new ArrayList<>();
        if (source == null) {
            return roots;
        }
        Map<COSDictionary, COSDictionary> clones = new IdentityHashMap<>();
        for (PDPage p : out.getPages()) {
            List<PDAnnotation> annots;
            try {
                annots = p.getAnnotations();
            } catch (java.io.IOException e) {
                continue;
            }
            for (PDAnnotation a : annots) {
                if (!(a instanceof PDAnnotationWidget)) {
                    continue;
                }
                COSDictionary w = a.getCOSObject();
                COSDictionary parent = w.getCOSDictionary(COSName.PARENT);
                if (parent == null) {
                    if (w.containsKey(COSName.FT) || w.containsKey(COSName.T)) {
                        roots.add(w); // a field merged with its widget
                    }
                    continue;
                }
                COSDictionary child = w;
                while (parent != null) {
                    COSDictionary copy = clones.get(parent);
                    boolean fresh = copy == null;
                    if (fresh) {
                        copy = new COSDictionary();
                        for (Map.Entry<COSName, COSBase> e : parent.entrySet()) {
                            if (!COSName.KIDS.equals(e.getKey()) && !COSName.PARENT.equals(e.getKey())) {
                                copy.setItem(e.getKey(), e.getValue());
                            }
                        }
                        copy.setItem(COSName.KIDS, new COSArray());
                        clones.put(parent, copy);
                    }
                    copy.getCOSArray(COSName.KIDS).add(child);
                    child.setItem(COSName.PARENT, copy);
                    if (!fresh) {
                        break;
                    }
                    COSDictionary grand = parent.getCOSDictionary(COSName.PARENT);
                    if (grand == null) {
                        roots.add(copy);
                    }
                    child = copy;
                    parent = grand;
                }
            }
        }
        if (!roots.isEmpty()) {
            PDAcroForm form = new PDAcroForm(out);
            COSDictionary src = source.getCOSObject();
            for (COSName k : List.of(COSName.DR, COSName.DA, COSName.Q, COSName.NEED_APPEARANCES)) {
                if (src.containsKey(k)) {
                    form.getCOSObject().setItem(k, src.getItem(k));
                }
            }
            COSArray fields = new COSArray();
            roots.forEach(fields::add);
            form.getCOSObject().setItem(COSName.FIELDS, fields);
            out.getDocumentCatalog().setAcroForm(form);
        }
        return roots;
    }

    // ------------------------------------------------------------------ page labels

    /**
     * Shifts page label ranges after {@code count} pages were removed at {@code index} (count &lt; 0) or
     * inserted at {@code index} (count &gt; 0). Inserted pages continue the range of the page before them,
     * as in Acrobat.
     */
    static void shiftLabels(PDDocument doc, int index, int count, int pagesAfter, Edits edits) {
        COSDictionary catalog = doc.getDocumentCatalog().getCOSObject();
        if (!(catalog.getDictionaryObject(COSName.PAGE_LABELS) instanceof COSDictionary old)) {
            return;
        }
        PDPageLabels labels;
        try {
            labels = new PDPageLabels(doc, old);
        } catch (java.io.IOException e) {
            return;
        }
        java.util.TreeMap<Integer, PDPageLabelRange> shifted = new java.util.TreeMap<>();
        for (int start : labels.getPageIndices()) {
            PDPageLabelRange r = labels.getPageLabelRange(start);
            int s = start;
            if (count < 0) {
                int removedEnd = index - count; // exclusive
                if (start >= removedEnd) {
                    s = start + count;
                } else if (start >= index) {
                    // the range started on a removed page: it now starts at the first page after them,
                    // continuing its numbering
                    PDPageLabelRange copy = new PDPageLabelRange(new COSDictionary(r.getCOSObject()));
                    copy.setStart(Math.max(1, r.getStart()) + (removedEnd - start));
                    r = copy;
                    s = index;
                }
            } else if (start >= index && start > 0) {
                s = start + count;
            }
            shifted.put(s, r); // a later range at the same index wins
        }
        int pages = pagesAfter;
        PDPageLabels fresh = new PDPageLabels(doc);
        boolean any = false;
        for (Map.Entry<Integer, PDPageLabelRange> e : shifted.entrySet()) {
            if (e.getKey() >= 0 && e.getKey() < pages) {
                fresh.setLabelItem(e.getKey(), e.getValue());
                any = true;
            }
        }
        if (!shifted.containsKey(0) && any) {
            PDPageLabelRange plain = new PDPageLabelRange();
            plain.setStyle(PDPageLabelRange.STYLE_DECIMAL);
            fresh.setLabelItem(0, plain);
        }
        edits.put(catalog, COSName.PAGE_LABELS, any ? fresh.getCOSObject() : null);
    }

    static <T> Set<T> identitySet() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }
}
