package io.github.pdfx.core.clean;

import io.github.pdfx.core.document.PdfSession;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentCatalog;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationFileAttachment;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationPopup;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDField;

/** Removes hidden or potentially sensitive data from a document. Not undoable. Worker-only. */
public final class SanitizeService {

    public record Options(boolean metadata, boolean javascript, boolean attachments, boolean comments,
                          boolean bookmarks) {
        public static final Options ALL = new Options(true, true, true, false, false);
    }

    /** What was removed, for the confirmation message. */
    public record Report(int scripts, int attachments, int comments, boolean metadata, boolean bookmarks) {
    }

    /** A JavaScript action that only calls one of Acrobat's built-in AF formatting functions. */
    private static boolean isStandardFormat(org.apache.pdfbox.cos.COSBase action) {
        if (!(action instanceof COSDictionary d)) {
            return false;
        }
        org.apache.pdfbox.cos.COSBase js = d.getDictionaryObject(COSName.JS);
        String code = js instanceof org.apache.pdfbox.cos.COSString str ? str.getString()
                : js instanceof org.apache.pdfbox.cos.COSStream st ? streamText(st) : null;
        return code != null && code.strip().matches(
                "(AF(Date|Number|Percent|Special|Time|Simple|Range)_[A-Za-z]+\\([^;(){}]*\\);?\\s*)+");
    }

    private static String streamText(org.apache.pdfbox.cos.COSStream st) {
        try (var in = st.createInputStream()) {
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.ISO_8859_1);
        } catch (java.io.IOException e) {
            return null;
        }
    }

    private SanitizeService() {
    }

    public static Report sanitize(PdfSession s, Options o) throws IOException {
        PDDocument doc = s.document();
        PDDocumentCatalog catalog = doc.getDocumentCatalog();
        COSDictionary cat = catalog.getCOSObject();
        int scripts = 0;
        int attachments = 0;
        int comments = 0;
        boolean changed = false;
        if (o.metadata()) {
            changed = !doc.getDocumentInformation().getCOSObject().keySet().isEmpty()
                    || catalog.getMetadata() != null || cat.containsKey(COSName.PIECE_INFO);
            doc.setDocumentInformation(new PDDocumentInformation());
            catalog.setMetadata(null);
            cat.removeItem(COSName.PIECE_INFO);
            for (PDPage page : doc.getPages()) {
                changed |= page.getCOSObject().containsKey(COSName.METADATA)
                        || page.getCOSObject().containsKey(COSName.PIECE_INFO);
                page.getCOSObject().removeItem(COSName.METADATA);
                page.getCOSObject().removeItem(COSName.PIECE_INFO);
            }
        }
        var names = catalog.getNames();
        if (o.javascript()) {
            if (names != null && names.getCOSObject().containsKey(COSName.JAVA_SCRIPT)) {
                names.getCOSObject().removeItem(COSName.JAVA_SCRIPT);
                scripts++;
            }
            if (cat.containsKey(COSName.AA)) {
                cat.removeItem(COSName.AA);
                scripts++;
            }
            scripts += cleanAction(cat, COSName.OPEN_ACTION, 0);
            if (catalog.getDocumentOutline() != null) {
                scripts += cleanOutline(catalog.getDocumentOutline().getCOSObject(), 0);
            }
            PDAcroForm form = catalog.getAcroForm(null);
            if (form != null) {
                for (PDField f : form.getFieldTree()) {
                    if (f.getCOSObject().getDictionaryObject(COSName.AA) instanceof COSDictionary aa) {
                        // the standard formatting scripts of dates, numbers and sums stay (they cannot do
                        // anything but format the field); everything else goes
                        for (COSName k : new java.util.ArrayList<>(aa.keySet())) {
                            if (!isStandardFormat(aa.getDictionaryObject(k))) {
                                aa.removeItem(k);
                                scripts++;
                            }
                        }
                        if (aa.size() == 0) {
                            f.getCOSObject().removeItem(COSName.AA);
                        }
                    }
                }
            }
        }
        if (o.attachments() && names != null && names.getCOSObject().containsKey(COSName.EMBEDDED_FILES)) {
            names.getCOSObject().removeItem(COSName.EMBEDDED_FILES);
            attachments++;
        }
        if (o.bookmarks() && catalog.getDocumentOutline() != null) {
            catalog.setDocumentOutline(null);
            changed = true;
        }
        for (PDPage page : doc.getPages()) {
            if (o.javascript() && page.getCOSObject().containsKey(COSName.AA)) {
                page.getCOSObject().removeItem(COSName.AA);
                scripts++;
            }
            List<PDAnnotation> keep = new ArrayList<>();
            boolean pageChanged = false;
            for (PDAnnotation a : page.getAnnotations()) {
                COSDictionary d = a.getCOSObject();
                if (o.javascript()) {
                    if (d.containsKey(COSName.AA)) {
                        d.removeItem(COSName.AA);
                        scripts++;
                    }
                    scripts += cleanAction(d, COSName.A, 0);
                }
                if (o.attachments() && a instanceof PDAnnotationFileAttachment) {
                    attachments++;
                    pageChanged = true;
                    continue;
                }
                boolean isComment = !(a instanceof PDAnnotationLink) && !(a instanceof PDAnnotationWidget);
                if (o.comments() && (isComment || a instanceof PDAnnotationPopup)) {
                    if (!(a instanceof PDAnnotationPopup)) {
                        comments++;
                    }
                    pageChanged = true;
                    continue;
                }
                keep.add(a);
            }
            if (pageChanged) {
                page.setAnnotations(keep);
            }
        }
        changed |= scripts > 0 || attachments > 0 || comments > 0;
        if (!changed) {
            return new Report(0, 0, 0, false, false); // nothing to remove: keep the undo history
        }
        s.requireFullRewrite(); // removed data must not survive in an earlier revision of the file
        s.undoManager().irreversibleChange(s);
        s.pagesChanged();
        s.changed(PdfSession.Change.OUTLINE);
        s.changed(PdfSession.Change.METADATA);
        return new Report(scripts, attachments, comments, o.metadata(), o.bookmarks());
    }

    /** Action types that run code or open other programs/files. */
    private static boolean isDangerous(COSDictionary action) {
        COSName type = action.getCOSName(COSName.S);
        return COSName.JAVA_SCRIPT.equals(type) || COSName.getPDFName("Launch").equals(type)
                || COSName.getPDFName("ImportData").equals(type)
                || COSName.getPDFName("RichMediaExecute").equals(type);
    }

    /** Removes a dangerous action stored under {@code key}, or dangerous actions in its /Next chain. */
    private static int cleanAction(COSDictionary holder, COSName key, int depth) {
        if (depth > 64 || !(holder.getDictionaryObject(key) instanceof COSDictionary action)) {
            return 0;
        }
        if (isDangerous(action)) {
            holder.removeItem(key);
            return 1;
        }
        COSBase next = action.getDictionaryObject(COSName.NEXT);
        if (next instanceof COSDictionary) {
            return cleanAction(action, COSName.NEXT, depth + 1);
        }
        int n = 0;
        if (next instanceof COSArray arr) {
            for (int i = arr.size() - 1; i >= 0; i--) {
                if (arr.getObject(i) instanceof COSDictionary d) {
                    if (isDangerous(d)) {
                        arr.remove(i);
                        n++;
                    } else {
                        COSDictionary wrapper = new COSDictionary();
                        wrapper.setItem(COSName.A, d);
                        n += cleanAction(wrapper, COSName.A, depth + 1);
                    }
                }
            }
        }
        return n;
    }

    /** Walks bookmarks (children and siblings) and cleans their actions. */
    private static int cleanOutline(COSDictionary node, int depth) {
        int n = 0;
        java.util.Set<COSDictionary> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        java.util.ArrayDeque<COSDictionary> todo = new java.util.ArrayDeque<>();
        if (node.getDictionaryObject(COSName.FIRST) instanceof COSDictionary first) {
            todo.push(first);
        }
        while (!todo.isEmpty()) {
            COSDictionary item = todo.pop();
            if (!seen.add(item)) {
                continue; // malformed (cyclic) outline
            }
            n += cleanAction(item, COSName.A, depth);
            if (item.getDictionaryObject(COSName.FIRST) instanceof COSDictionary child) {
                todo.push(child);
            }
            if (item.getDictionaryObject(COSName.NEXT) instanceof COSDictionary sibling) {
                todo.push(sibling);
            }
        }
        return n;
    }
}
