package io.github.pdfx.core.nav;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.geom.Box;
import io.github.pdfx.core.undo.Command;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentCatalog;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.action.PDAction;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionGoTo;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionNamed;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitRectangleDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitWidthDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Bookmarks, links and destinations. All methods are worker-only. */
public final class NavigationService {

    private static final Logger LOG = LoggerFactory.getLogger(NavigationService.class);
    private static final int MAX_OUTLINE_ITEMS = 100_000;

    private NavigationService() {
    }

    // ------------------------------------------------------------------ outline

    public static List<OutlineNode> outline(PdfSession session) {
        PDDocument doc = session.document();
        PDDocumentOutline outline = doc.getDocumentCatalog().getDocumentOutline();
        if (outline == null) {
            return List.of();
        }
        int[] budget = {MAX_OUTLINE_ITEMS};
        return children(doc, outline, List.of(), budget);
    }

    private static List<OutlineNode> children(PDDocument doc, PDOutlineNode parent, List<Integer> path, int[] budget) {
        List<OutlineNode> out = new ArrayList<>();
        int i = 0;
        // PDFBox's iterator stops at cycles; the budget guards against pathological files
        for (PDOutlineItem item : parent.children()) {
            if (budget[0]-- <= 0) {
                break;
            }
            List<Integer> p = append(path, i++);
            Destination dest = null;
            String uri = null;
            try {
                PDDestination d = item.getDestination();
                if (d == null && item.getAction() instanceof PDActionGoTo goTo) {
                    d = goTo.getDestination();
                }
                if (d == null && item.getAction() instanceof PDActionURI u) {
                    uri = u.getURI();
                }
                dest = resolve(doc, d);
            } catch (IOException | RuntimeException e) {
                LOG.debug("bad outline destination", e);
            }
            String title = item.getTitle() == null ? "" : item.getTitle().strip();
            out.add(new OutlineNode(title, dest, uri, item.isNodeOpen(), p, children(doc, item, p, budget)));
        }
        return out;
    }

    private static List<Integer> append(List<Integer> path, int i) {
        List<Integer> p = new ArrayList<>(path);
        p.add(i);
        return List.copyOf(p);
    }

    /** Resolves named and explicit destinations to a page index; returns null when unresolvable. */
    public static Destination resolve(PDDocument doc, PDDestination d) throws IOException {
        if (d instanceof PDNamedDestination named) {
            PDDocumentCatalog catalog = doc.getDocumentCatalog();
            d = catalog.findNamedDestinationPage(named);
        }
        if (!(d instanceof PDPageDestination pd)) {
            return null;
        }
        int index = pd.retrievePageNumber();
        if (index < 0 || index >= doc.getNumberOfPages()) {
            return null;
        }
        double top = Double.NaN;
        double left = Double.NaN;
        if (pd instanceof PDPageXYZDestination xyz) {
            top = xyz.getTop() == -1 ? Double.NaN : xyz.getTop();
            left = xyz.getLeft() == -1 ? Double.NaN : xyz.getLeft();
        } else if (pd instanceof PDPageFitWidthDestination fw) {
            top = fw.getTop() == -1 ? Double.NaN : fw.getTop();
        } else if (pd instanceof PDPageFitRectangleDestination fr) {
            top = fr.getTop();
            left = fr.getLeft();
        }
        return new Destination(index, left, top);
    }

    /** Resolves the item at {@code path} or returns null. */
    private static PDOutlineItem itemAt(PDDocument doc, List<Integer> path) {
        PDDocumentOutline outline = doc.getDocumentCatalog().getDocumentOutline();
        if (outline == null || path.isEmpty()) {
            return null;
        }
        PDOutlineNode node = outline;
        PDOutlineItem item = null;
        for (int idx : path) {
            item = null;
            int i = 0;
            for (PDOutlineItem child : node.children()) {
                if (i++ == idx) {
                    item = child;
                    break;
                }
            }
            if (item == null) {
                return null;
            }
            node = item;
        }
        return item;
    }

    /** Adds a bookmark at the end of the root level pointing at the top of {@code pageIndex}. */
    public static Command addBookmark(String title, int pageIndex) {
        return new Command() {
            private PDOutlineItem added;

            @Override
            public String name() {
                return "Add Bookmark";
            }

            @Override
            public void execute(PdfSession s) {
                PDDocument doc = s.document();
                PDDocumentOutline outline = doc.getDocumentCatalog().getDocumentOutline();
                if (outline == null) {
                    outline = new PDDocumentOutline();
                    doc.getDocumentCatalog().setDocumentOutline(outline);
                }
                if (added == null) {
                    PDPage page = doc.getPage(pageIndex);
                    PDPageXYZDestination dest = new PDPageXYZDestination();
                    dest.setPage(page);
                    PDRectangle crop = page.getCropBox();
                    dest.setTop((int) crop.getUpperRightY());
                    dest.setLeft((int) crop.getLowerLeftX());
                    added = new PDOutlineItem();
                    added.setTitle(title);
                    added.setDestination(dest);
                }
                outline.addLast(added);
                s.changed(PdfSession.Change.OUTLINE);
            }

            @Override
            public void undo(PdfSession s) {
                removeOutlineItem(s.document(), added);
                s.changed(PdfSession.Change.OUTLINE);
            }
        };
    }

    public static Command renameBookmark(List<Integer> path, String newTitle) {
        return new Command() {
            private PDOutlineItem item;
            private String oldTitle;

            @Override
            public String name() {
                return "Rename Bookmark";
            }

            @Override
            public void execute(PdfSession s) {
                if (item == null) {
                    item = itemAt(s.document(), path);
                    if (item == null) {
                        throw new IllegalArgumentException("bookmark not found");
                    }
                    oldTitle = item.getTitle();
                }
                item.setTitle(newTitle);
                s.changed(PdfSession.Change.OUTLINE);
            }

            @Override
            public void undo(PdfSession s) {
                item.setTitle(oldTitle);
                s.changed(PdfSession.Change.OUTLINE);
            }
        };
    }

    /** Deletes a bookmark (with the bookmarks under it); undo puts it back at the same place. */
    public static Command deleteBookmark(List<Integer> path) {
        return new Command() {
            private PDOutlineItem item;
            private COSBase parent;
            private COSBase prev;
            private COSBase next;

            @Override
            public String name() {
                return "Delete Bookmark";
            }

            @Override
            public void execute(PdfSession s) {
                if (item == null) {
                    item = itemAt(s.document(), path);
                    if (item == null) {
                        throw new IllegalArgumentException("bookmark not found");
                    }
                }
                COSDictionary d = item.getCOSObject();
                parent = d.getDictionaryObject(COSName.PARENT);
                prev = d.getDictionaryObject(COSName.PREV);
                next = d.getDictionaryObject(COSName.NEXT);
                removeOutlineItem(s.document(), item);
                s.changed(PdfSession.Change.OUTLINE);
            }

            @Override
            public void undo(PdfSession s) {
                COSDictionary d = item.getCOSObject();
                if (parent != null) {
                    d.setItem(COSName.PARENT, parent);
                }
                if (prev instanceof COSDictionary p) {
                    d.setItem(COSName.PREV, p);
                    p.setItem(COSName.NEXT, d);
                } else if (parent instanceof COSDictionary par) {
                    par.setItem(COSName.FIRST, d);
                }
                if (next instanceof COSDictionary n) {
                    d.setItem(COSName.NEXT, n);
                    n.setItem(COSName.PREV, d);
                } else if (parent instanceof COSDictionary par) {
                    par.setItem(COSName.LAST, d);
                }
                PDDocumentOutline outline = s.document().getDocumentCatalog().getDocumentOutline();
                if (outline != null) {
                    int visible = recount(outline, 0);
                    if (visible > 0) {
                        outline.getCOSObject().setInt(COSName.COUNT, visible);
                    }
                }
                s.changed(PdfSession.Change.OUTLINE);
            }
        };
    }

    /** Deletes a bookmark right away (as an undoable step of the session). */
    public static void deleteBookmark(PdfSession s, List<Integer> path) throws Exception {
        s.undoManager().execute(s, deleteBookmark(path));
    }

    /** Unlinks an item from its siblings/parent and fixes the /Count entries of the whole outline. */
    static void removeOutlineItem(PDDocument doc, PDOutlineItem item) {
        COSDictionary dict = item.getCOSObject();
        COSBase parentBase = dict.getDictionaryObject(COSName.PARENT);
        COSBase prevBase = dict.getDictionaryObject(COSName.PREV);
        COSBase nextBase = dict.getDictionaryObject(COSName.NEXT);
        COSDictionary parent = parentBase instanceof COSDictionary p ? p : null;
        COSDictionary prev = prevBase instanceof COSDictionary p ? p : null;
        COSDictionary next = nextBase instanceof COSDictionary n ? n : null;
        if (prev != null) {
            if (next != null) {
                prev.setItem(COSName.NEXT, next);
            } else {
                prev.removeItem(COSName.NEXT);
            }
        } else if (parent != null) {
            if (next != null) {
                parent.setItem(COSName.FIRST, next);
            } else {
                parent.removeItem(COSName.FIRST);
            }
        }
        if (next != null) {
            if (prev != null) {
                next.setItem(COSName.PREV, prev);
            } else {
                next.removeItem(COSName.PREV);
            }
        } else if (parent != null) {
            if (prev != null) {
                parent.setItem(COSName.LAST, prev);
            } else {
                parent.removeItem(COSName.LAST);
            }
        }
        dict.removeItem(COSName.PARENT);
        dict.removeItem(COSName.PREV);
        dict.removeItem(COSName.NEXT);
        PDDocumentOutline outline = doc.getDocumentCatalog().getDocumentOutline();
        if (outline != null) {
            int visible = recount(outline, 0);
            if (visible == 0) {
                outline.getCOSObject().removeItem(COSName.COUNT);
            } else {
                outline.getCOSObject().setInt(COSName.COUNT, visible);
            }
        }
    }

    /** Sets /Count on all descendants and returns the number of visible descendants of {@code node}. */
    private static int recount(PDOutlineNode node, int depth) {
        if (depth > 64) {
            return 0;
        }
        int visible = 0;
        for (PDOutlineItem child : node.children()) {
            boolean open = child.isNodeOpen();
            int below = recount(child, depth + 1);
            if (below == 0) {
                child.getCOSObject().removeItem(COSName.COUNT);
            } else {
                child.getCOSObject().setInt(COSName.COUNT, open ? below : -below);
            }
            visible += 1 + (open ? below : 0);
        }
        return visible;
    }

    // ------------------------------------------------------------------ links

    public static List<LinkInfo> links(PdfSession session, int pageIndex) throws IOException {
        PDDocument doc = session.document();
        PDPage page = doc.getPage(pageIndex);
        List<LinkInfo> out = new ArrayList<>();
        for (PDAnnotation a : page.getAnnotations()) {
            if (!(a instanceof PDAnnotationLink link)) {
                continue;
            }
            PDRectangle r = link.getRectangle();
            if (r == null) {
                continue;
            }
            Box box = new Box(r.getLowerLeftX(), r.getLowerLeftY(), r.getUpperRightX(), r.getUpperRightY());
            try {
                PDAction action = link.getAction();
                PDDestination d = link.getDestination();
                if (d == null && action instanceof PDActionGoTo goTo) {
                    d = goTo.getDestination();
                }
                if (d != null) {
                    Destination dest = resolve(doc, d);
                    if (dest != null) {
                        out.add(new LinkInfo(box, dest, null, null));
                    }
                } else if (action instanceof PDActionURI uri && uri.getURI() != null) {
                    out.add(new LinkInfo(box, null, uri.getURI(), null));
                } else if (action instanceof PDActionNamed named && named.getN() != null) {
                    out.add(new LinkInfo(box, null, null, named.getN()));
                }
            } catch (IOException | RuntimeException e) {
                LOG.debug("bad link on page {}", pageIndex, e);
            }
        }
        return out;
    }

    /** The document's /OpenAction destination, if it is an internal page destination. */
    public static Destination openAction(PdfSession session) {
        try {
            PDDocument doc = session.document();
            var oa = doc.getDocumentCatalog().getOpenAction();
            if (oa instanceof PDDestination d) {
                return resolve(doc, d);
            }
            if (oa instanceof PDActionGoTo goTo) {
                return resolve(doc, goTo.getDestination());
            }
        } catch (IOException | RuntimeException e) {
            LOG.debug("bad open action", e);
        }
        return null;
    }
}
