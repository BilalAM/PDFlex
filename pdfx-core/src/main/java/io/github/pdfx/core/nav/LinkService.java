package io.github.pdfx.core.nav;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.geom.Box;
import io.github.pdfx.core.undo.Command;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination;

/** Adding, changing and removing links (Edit > Link). Each is an undoable command. Worker-only. */
public final class LinkService {

    /** Where a link goes: a web address, or a page (0-based) of this document. */
    public record Target(String uri, int page) {
        public static Target web(String uri) {
            return new Target(uri, -1);
        }

        public static Target page(int page) {
            return new Target(null, page);
        }
    }

    private LinkService() {
    }

    public static Command add(int pageIndex, Box rect, Target target) {
        return new LinkCommand("Add Link", pageIndex) {
            @Override
            void change(PdfSession s, PDPage page, List<PDAnnotation> annots) throws IOException {
                PDAnnotationLink link = new PDAnnotationLink();
                link.setRectangle(new PDRectangle((float) rect.x1(), (float) rect.y1(), (float) rect.width(),
                        (float) rect.height()));
                PDBorderStyleDictionary bs = new PDBorderStyleDictionary();
                bs.setWidth(0); // invisible, as links made in Acrobat usually are
                link.setBorderStyle(bs);
                link.setPage(page);
                set(s, link, target);
                annots.add(link);
            }
        };
    }

    public static Command update(int pageIndex, Box rect, Target target) {
        return new LinkCommand("Edit Link", pageIndex) {
            @Override
            void change(PdfSession s, PDPage page, List<PDAnnotation> annots) throws IOException {
                PDAnnotationLink link = find(annots, rect);
                // replace by a copy so that undo can put the original object back
                PDAnnotationLink copy = new PDAnnotationLink(new org.apache.pdfbox.cos.COSDictionary(link.getCOSObject()));
                copy.getCOSObject().removeItem(COSName.A);
                copy.getCOSObject().removeItem(COSName.DEST);
                set(s, copy, target);
                annots.set(annots.indexOf(link), copy);
            }
        };
    }

    public static Command remove(int pageIndex, Box rect) {
        return new LinkCommand("Remove Link", pageIndex) {
            @Override
            void change(PdfSession s, PDPage page, List<PDAnnotation> annots) {
                annots.remove(find(annots, rect));
            }
        };
    }

    private static void set(PdfSession s, PDAnnotationLink link, Target t) {
        if (t.uri() != null && !t.uri().isBlank()) {
            PDActionURI a = new PDActionURI();
            String uri = t.uri().strip();
            if (!uri.matches("(?i)^[a-z][a-z0-9+.-]*:.*")) {
                uri = uri.contains("@") && !uri.contains("/") ? "mailto:" + uri : "https://" + uri;
            }
            a.setURI(uri);
            link.setAction(a);
        } else {
            int p = Math.max(0, Math.min(t.page(), s.pageCount() - 1));
            PDPageFitDestination d = new PDPageFitDestination();
            d.setPage(s.page(p));
            link.setDestination(d);
        }
    }

    private static PDAnnotationLink find(List<PDAnnotation> annots, Box rect) {
        for (PDAnnotation a : annots) {
            PDRectangle r = a.getRectangle();
            if (a instanceof PDAnnotationLink l && r != null && Math.abs(r.getLowerLeftX() - rect.x1()) < 0.5
                    && Math.abs(r.getLowerLeftY() - rect.y1()) < 0.5 && Math.abs(r.getUpperRightX() - rect.x2()) < 0.5
                    && Math.abs(r.getUpperRightY() - rect.y2()) < 0.5) {
                return l;
            }
        }
        throw new IllegalStateException("The link no longer exists");
    }

    private abstract static class LinkCommand implements Command {
        private final String name;
        private final int pageIndex;
        private COSBase oldAnnots;

        LinkCommand(String name, int pageIndex) {
            this.name = name;
            this.pageIndex = pageIndex;
        }

        abstract void change(PdfSession s, PDPage page, List<PDAnnotation> annots) throws IOException;

        @Override
        public String name() {
            return name;
        }

        @Override
        public void execute(PdfSession s) throws IOException {
            PDPage page = s.page(pageIndex);
            oldAnnots = page.getCOSObject().getItem(COSName.ANNOTS);
            List<PDAnnotation> annots = new ArrayList<>(page.getAnnotations());
            change(s, page, annots);
            page.setAnnotations(annots); // a new /Annots array: undo puts the old one back
            s.pageContentChanged(pageIndex);
        }

        @Override
        public void undo(PdfSession s) {
            PDPage page = s.page(pageIndex);
            if (oldAnnots == null) {
                page.getCOSObject().removeItem(COSName.ANNOTS);
            } else {
                page.getCOSObject().setItem(COSName.ANNOTS, oldAnnots);
            }
            s.pageContentChanged(pageIndex);
        }
    }
}
