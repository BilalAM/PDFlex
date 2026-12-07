package io.github.pdfx.core.pages;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.undo.Command;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import java.util.TreeSet;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.multipdf.PDFMergerUtility;
import org.apache.pdfbox.multipdf.Splitter;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageTree;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;

/** Page organization: rotate, delete, insert, move, extract, merge, split. */
public final class PageService {

    private PageService() {
    }

    /** Parses "1-3, 5, 8-" style ranges (1-based, inclusive) into sorted 0-based indices. */
    public static List<Integer> parseRanges(String spec, int pageCount) {
        TreeSet<Integer> out = new TreeSet<>();
        if (spec == null || spec.isBlank()) {
            throw new IllegalArgumentException("Empty page range");
        }
        for (String part : spec.split(",")) {
            String p = part.strip();
            if (p.isEmpty()) {
                continue;
            }
            int dash = p.indexOf('-');
            int a;
            int b;
            try {
                if (dash < 0) {
                    a = b = Integer.parseInt(p);
                } else {
                    String left = p.substring(0, dash).strip();
                    String right = p.substring(dash + 1).strip();
                    a = left.isEmpty() ? 1 : Integer.parseInt(left);
                    b = right.isEmpty() ? pageCount : Integer.parseInt(right);
                }
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid page range: " + p);
            }
            if (a < 1 || b > pageCount || a > b) {
                throw new IllegalArgumentException("Page range out of bounds: " + p + " (1-" + pageCount + ")");
            }
            for (int i = a; i <= b; i++) {
                out.add(i - 1);
            }
        }
        if (out.isEmpty()) {
            throw new IllegalArgumentException("Empty page range");
        }
        return List.copyOf(out);
    }

    // ------------------------------------------------------------------ commands

    public static Command rotate(List<Integer> pageIndices, int delta) {
        List<Integer> indices = List.copyOf(pageIndices);
        return new Command() {
            private List<PDPage> pages;
            private int[] old;

            @Override
            public String name() {
                return "Rotate Pages";
            }

            @Override
            public void execute(PdfSession s) {
                if (pages == null) {
                    pages = new ArrayList<>();
                    for (int i : indices) {
                        pages.add(s.page(i));
                    }
                    old = new int[pages.size()];
                    for (int i = 0; i < pages.size(); i++) {
                        old[i] = pages.get(i).getRotation();
                    }
                }
                for (int i = 0; i < pages.size(); i++) {
                    pages.get(i).setRotation(((old[i] + delta) % 360 + 360) % 360);
                }
                s.pagesChanged();
            }

            @Override
            public void undo(PdfSession s) {
                for (int i = 0; i < pages.size(); i++) {
                    pages.get(i).setRotation(old[i]);
                }
                s.pagesChanged();
            }
        };
    }

    public static Command delete(List<Integer> pageIndices) {
        List<Integer> indices = new ArrayList<>(new TreeSet<>(pageIndices));
        return new Command() {
            private final List<PDPage> removed = new ArrayList<>();
            private PageRefs.Edits edits;

            @Override
            public String name() {
                return indices.size() == 1 ? "Delete Page" : "Delete Pages";
            }

            @Override
            public void execute(PdfSession s) {
                PDDocument doc = s.document();
                PDPageTree tree = doc.getPages();
                if (indices.size() >= tree.getCount()) {
                    throw new IllegalArgumentException("A document must keep at least one page");
                }
                removed.clear();
                Set<COSDictionary> gone = PageRefs.identitySet();
                for (int i : indices) {
                    PDPage p = tree.get(i);
                    PageRefs.materialize(p); // so undo restores it exactly, wherever it is re-inserted
                    removed.add(p);
                    gone.add(p.getCOSObject());
                }
                edits = new PageRefs.Edits();
                // nothing may keep a deleted page alive: it would still be saved in the file
                PageRefs.scrubRemoved(doc, gone, edits);
                int count = tree.getCount();
                for (int k = indices.size() - 1; k >= 0; k--) {
                    PageRefs.shiftLabels(doc, indices.get(k), -1, --count, edits);
                    tree.remove(indices.get(k).intValue());
                }
                s.pagesChanged();
            }

            @Override
            public void undo(PdfSession s) {
                PDPageTree tree = s.document().getPages();
                for (int k = 0; k < indices.size(); k++) {
                    insertAt(tree, indices.get(k), removed.get(k));
                }
                edits.undoAll();
                s.pagesChanged();
            }
        };
    }

    /** Inserts a blank page at {@code index}; size defaults to the neighbouring page. */
    public static Command insertBlank(int index, PDRectangle size) {
        return new Command() {
            private PDPage page;
            private PageRefs.Edits edits;

            @Override
            public String name() {
                return "Insert Blank Page";
            }

            @Override
            public void execute(PdfSession s) {
                PDPageTree tree = s.document().getPages();
                if (page == null) {
                    PDRectangle box = size;
                    if (box == null) {
                        int ref = Math.max(0, Math.min(index, tree.getCount() - 1));
                        PDPage neighbour = tree.getCount() > 0 ? tree.get(ref) : null;
                        if (neighbour != null) {
                            PDRectangle mb = neighbour.getMediaBox();
                            int rot = neighbour.getRotation();
                            box = (rot == 90 || rot == 270)
                                    ? new PDRectangle(mb.getHeight(), mb.getWidth())
                                    : new PDRectangle(mb.getWidth(), mb.getHeight());
                        } else {
                            box = PDRectangle.A4;
                        }
                    }
                    page = new PDPage(box);
                    page.setRotation(0); // explicit: must not inherit a rotation from its new parent node
                }
                edits = new PageRefs.Edits();
                int at = Math.max(0, Math.min(index, tree.getCount()));
                insertAt(tree, at, page);
                PageRefs.shiftLabels(s.document(), at, 1, tree.getCount(), edits);
                s.pagesChanged();
            }

            @Override
            public void undo(PdfSession s) {
                s.document().getPages().remove(page);
                edits.undoAll();
                s.pagesChanged();
            }
        };
    }

    /** Moves the given pages so that they start at {@code targetIndex} (index in the original order). */
    public static Command move(List<Integer> pageIndices, int targetIndex) {
        List<Integer> indices = new ArrayList<>(new TreeSet<>(pageIndices));
        return new Command() {
            private List<PDPage> before;

            @Override
            public String name() {
                return "Move Pages";
            }

            @Override
            public void execute(PdfSession s) {
                PDPageTree tree = s.document().getPages();
                if (before == null) {
                    before = new ArrayList<>();
                    for (PDPage p : tree) {
                        PageRefs.materialize(p); // keep inherited rotation, size and resources
                        before.add(p);
                    }
                }
                List<PDPage> order = new ArrayList<>(before);
                List<PDPage> moving = new ArrayList<>();
                for (int i : indices) {
                    moving.add(before.get(i));
                }
                int insert = targetIndex;
                for (int i : indices) {
                    if (i < targetIndex) {
                        insert--;
                    }
                }
                order.removeAll(moving);
                insert = Math.max(0, Math.min(insert, order.size()));
                order.addAll(insert, moving);
                reorder(tree, order);
                s.pagesChanged();
            }

            @Override
            public void undo(PdfSession s) {
                reorder(s.document().getPages(), before);
                s.pagesChanged();
            }
        };
    }

    /**
     * Inserts all pages of another PDF at {@code index}, including its form fields (renamed if a field
     * with the same name exists). The source stays open for the session.
     */
    public static Command insertFromFile(Path source, String password, int index) {
        return new Command() {
            private List<PDPage> inserted;
            private List<COSDictionary> newFields;
            private PDAcroForm sourceForm;
            private PageRefs.Edits edits;

            @Override
            public String name() {
                return "Insert Pages";
            }

            @Override
            public void execute(PdfSession s) throws IOException {
                PDDocument doc = s.document();
                PDPageTree tree = doc.getPages();
                if (inserted == null) {
                    PDDocument src = Loader.loadPDF(source.toFile(), password == null ? "" : password);
                    s.keepAlive(src);
                    // a clean copy: annotations belong to their pages, inherited attributes are kept
                    PDDocument clean = copyPages(src, null);
                    s.keepAlive(clean);
                    sourceForm = src.getDocumentCatalog().getAcroForm(null);
                    newFields = PageRefs.rebuildForm(sourceForm, clean);
                    inserted = new ArrayList<>();
                    for (PDPage p : clean.getPages()) {
                        PageRefs.materialize(p);
                        inserted.add(p);
                    }
                }
                edits = new PageRefs.Edits();
                int at = Math.max(0, Math.min(index, tree.getCount()));
                for (int k = 0; k < inserted.size(); k++) {
                    insertAt(tree, at + k, inserted.get(k));
                }
                PageRefs.shiftLabels(doc, at, inserted.size(), tree.getCount(), edits);
                addFields(doc, newFields, sourceForm, edits);
                s.pagesChanged();
            }

            @Override
            public void undo(PdfSession s) {
                PDPageTree tree = s.document().getPages();
                for (PDPage p : inserted) {
                    tree.remove(p);
                }
                edits.undoAll();
                s.pagesChanged();
            }
        };
    }

    /** Adds root fields to the document's form, renaming any whose name is taken. */
    private static void addFields(PDDocument doc, List<COSDictionary> roots, PDAcroForm sourceForm,
                                  PageRefs.Edits edits) {
        if (roots.isEmpty()) {
            return;
        }
        COSDictionary catalog = doc.getDocumentCatalog().getCOSObject();
        PDAcroForm form = doc.getDocumentCatalog().getAcroForm(null);
        if (form == null) {
            form = new PDAcroForm(doc);
            form.getCOSObject().setItem(COSName.FIELDS, new COSArray());
            edits.put(catalog, COSName.ACRO_FORM, form.getCOSObject());
        }
        COSDictionary fc = form.getCOSObject();
        COSArray fields = fc.getCOSArray(COSName.FIELDS);
        if (fields == null) {
            fields = new COSArray();
            edits.put(fc, COSName.FIELDS, fields);
        }
        // default appearance resources: add fonts the new fields use that the form does not have yet
        if (sourceForm != null && sourceForm.getCOSObject().getDictionaryObject(COSName.DR) instanceof COSDictionary srcDr) {
            COSDictionary dr = fc.getCOSDictionary(COSName.DR);
            if (dr == null) {
                edits.put(fc, COSName.DR, srcDr);
            } else if (srcDr.getDictionaryObject(COSName.FONT) instanceof COSDictionary srcFonts) {
                COSDictionary fonts = dr.getCOSDictionary(COSName.FONT);
                if (fonts == null) {
                    edits.put(dr, COSName.FONT, srcFonts);
                } else {
                    for (COSName n : srcFonts.keySet()) {
                        if (!fonts.containsKey(n)) {
                            edits.put(fonts, n, srcFonts.getItem(n));
                        }
                    }
                }
            }
            if (!fc.containsKey(COSName.DA) && sourceForm.getCOSObject().containsKey(COSName.DA)) {
                edits.put(fc, COSName.DA, sourceForm.getCOSObject().getItem(COSName.DA));
            }
        }
        Set<String> taken = new java.util.HashSet<>();
        for (int i = 0; i < fields.size(); i++) {
            if (fields.getObject(i) instanceof COSDictionary f && f.getString(COSName.T) != null) {
                taken.add(f.getString(COSName.T));
            }
        }
        List<COSBase> list = PageRefs.items(fields);
        for (COSDictionary root : roots) {
            String name = root.getString(COSName.T);
            if (name != null && taken.contains(name)) {
                int n = 2;
                while (taken.contains(name + "_" + n)) {
                    n++;
                }
                name = name + "_" + n;
                root.setString(COSName.T, name);
            }
            if (name != null) {
                taken.add(name);
            }
            list.add(root);
        }
        edits.replace(fields, list);
    }

    /**
     * Copies pages into a new document the way PDFBox's Splitter does (annotations cloned and attached to
     * the copied pages, links to pages outside the selection cleared, tags kept), so nothing refers back
     * to the source's other pages.
     *
     * @param wanted page indices to copy, or null for all
     */
    static PDDocument copyPages(PDDocument src, Set<Integer> wanted) throws IOException {
        int[] position = {0};
        Splitter splitter = new Splitter() {
            @Override
            protected boolean splitAtPage(int pageNumber) {
                return false; // everything goes into one document
            }

            @Override
            protected void processPage(PDPage page) throws IOException {
                int i = position[0]++;
                if (wanted == null || wanted.contains(i)) {
                    super.processPage(page);
                }
            }
        };
        splitter.setStreamCacheCreateFunction(IOUtils.createTempFileOnlyStreamCache());
        List<PDDocument> parts = splitter.split(src);
        for (int i = 1; i < parts.size(); i++) {
            parts.get(i).close();
        }
        return parts.get(0);
    }

    // ------------------------------------------------------------------ export-style operations (not commands)

    /** Writes the given pages to a new PDF file. Worker-only. */
    public static void extract(PdfSession s, List<Integer> pageIndices, File target) throws IOException {
        PDDocument doc = s.document();
        if (pageIndices.isEmpty()) {
            throw new IllegalArgumentException("no pages selected");
        }
        requireAssemble(s);
        try (PDDocument out = copyPages(doc, new java.util.HashSet<>(pageIndices))) {
            out.setVersion(doc.getVersion());
            PageRefs.rebuildForm(doc.getDocumentCatalog().getAcroForm(null), out);
            io.github.pdfx.core.document.SafeWrite.save(out, target.toPath());
        }
    }

    /** Merges files in order into {@code target}. Can run on any thread (does not touch sessions). */
    public static void merge(List<Path> sources, Path target) throws IOException {
        merge(sources, target, false);
    }

    /**
     * Merges files in order. With {@code bookmarkPerFile}, each file gets a top-level bookmark (named after
     * the file) pointing at its first page, and the file's own bookmarks are nested below it.
     */
    public static void merge(List<Path> sources, Path target, boolean bookmarkPerFile) throws IOException {
        merge(sources, target, bookmarkPerFile, f -> "");
    }

    /**
     * @param passwords password to open each source ("" if none)
     * @throws SecurityException if a source does not allow its pages to be reused (document assembly)
     */
    public static void merge(List<Path> sources, Path target, boolean bookmarkPerFile,
                             java.util.function.Function<Path, String> passwords) throws IOException {
        if (sources.isEmpty()) {
            throw new IllegalArgumentException("nothing to combine");
        }
        PDFMergerUtility merger = new PDFMergerUtility();
        try (PDDocument dest = new PDDocument(IOUtils.createTempFileOnlyStreamCache())) {
            List<PDDocument> open = new ArrayList<>();
            try {
                for (Path p : sources) {
                    PDDocument src;
                    try {
                        String pwd = passwords.apply(p);
                        src = Loader.loadPDF(p.toFile(), pwd == null ? "" : pwd, IOUtils.createTempFileOnlyStreamCache());
                    } catch (org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException e) {
                        throw new IOException(p.getFileName() + " is password protected: " + e.getMessage(), e);
                    } catch (IOException e) {
                        throw new IOException(p.getFileName() + ": " + e.getMessage(), e);
                    }
                    open.add(src);
                    if (src.isEncrypted() && !src.getCurrentAccessPermission().canAssembleDocument()) {
                        throw new SecurityException(p.getFileName()
                                + ": the document's security settings do not allow combining it");
                    }
                    if (bookmarkPerFile && src.getNumberOfPages() > 0) {
                        wrapOutline(src, p.getFileName().toString().replaceFirst("(?i)\\.pdf$", ""));
                    }
                    merger.appendDocument(dest, src);
                }
                io.github.pdfx.core.document.SafeWrite.save(dest, target);
            } finally {
                for (PDDocument d : open) {
                    d.close();
                }
            }
        }
    }

    /** Replaces the outline of {@code doc} (in memory) with one item "title" that contains the old outline. */
    private static void wrapOutline(PDDocument doc, String title) {
        var catalog = doc.getDocumentCatalog();
        var old = catalog.getDocumentOutline();
        var outline = new org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline();
        var item = new org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem();
        item.setTitle(title);
        var dest = new org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination();
        dest.setPage(doc.getPage(0));
        item.setDestination(dest);
        outline.addLast(item);
        if (old != null && old.hasChildren()) {
            var cos = item.getCOSObject();
            var oldCos = old.getCOSObject();
            org.apache.pdfbox.cos.COSName first = org.apache.pdfbox.cos.COSName.FIRST;
            org.apache.pdfbox.cos.COSName last = org.apache.pdfbox.cos.COSName.LAST;
            cos.setItem(first, oldCos.getDictionaryObject(first));
            cos.setItem(last, oldCos.getDictionaryObject(last));
            for (var child : old.children()) {
                child.getCOSObject().setItem(org.apache.pdfbox.cos.COSName.PARENT, cos);
            }
            cos.setInt(org.apache.pdfbox.cos.COSName.COUNT, -Math.max(1, Math.abs(old.getOpenCount())));
        }
        catalog.setDocumentOutline(outline);
    }

    /**
     * Splits the document so that each listed page (0-based, ascending) starts a new file. Page 0 always
     * starts the first file. Worker-only. Returns written files.
     */
    public static List<Path> splitAt(PdfSession s, List<Integer> startPages, Path directory, String baseName)
            throws IOException {
        requireAssemble(s);
        int count = s.document().getNumberOfPages();
        TreeSet<Integer> starts = new TreeSet<>();
        starts.add(0);
        for (int p : startPages) {
            if (p > 0 && p < count) {
                starts.add(p);
            }
        }
        List<Integer> list = new ArrayList<>(starts);
        List<Path> written = new ArrayList<>();
        for (int k = 0; k < list.size(); k++) {
            int from = list.get(k);
            int to = k + 1 < list.size() ? list.get(k + 1) : count;
            List<Integer> pages = new ArrayList<>();
            for (int i = from; i < to; i++) {
                pages.add(i);
            }
            Path out = directory.resolve(baseName + "-" + (k + 1) + ".pdf");
            extract(s, pages, out.toFile());
            written.add(out);
        }
        return written;
    }

    /** First pages of all top-level bookmarks (for "split by bookmarks"). Worker-only. */
    public static List<Integer> topLevelBookmarkPages(PdfSession s) {
        List<Integer> out = new ArrayList<>();
        for (var node : io.github.pdfx.core.nav.NavigationService.outline(s)) {
            if (node.destination() != null) {
                out.add(node.destination().pageIndex());
            }
        }
        return out;
    }

    /**
     * Splits the current document into files of {@code pagesPerFile} pages, named
     * {@code <baseName>-<n>.pdf} in {@code directory}. Worker-only. Returns written files.
     */
    public static List<Path> split(PdfSession s, int pagesPerFile, Path directory, String baseName) throws IOException {
        if (pagesPerFile < 1) {
            throw new IllegalArgumentException("pages per file must be >= 1");
        }
        requireAssemble(s);
        Splitter splitter = new Splitter();
        splitter.setSplitAtPage(pagesPerFile);
        List<PDDocument> parts = splitter.split(s.document());
        List<Path> written = new ArrayList<>();
        try {
            int n = 1;
            PDAcroForm form = s.document().getDocumentCatalog().getAcroForm(null);
            for (PDDocument part : parts) {
                // never overwrite a file that is already there
                Path out = io.github.pdfx.core.document.SafeWrite.unique(directory.resolve(baseName + "-" + n++ + ".pdf"));
                PageRefs.rebuildForm(form, part);
                io.github.pdfx.core.document.SafeWrite.save(part, out);
                written.add(out);
            }
        } finally {
            for (PDDocument part : parts) {
                part.close();
            }
        }
        return written;
    }

    // ------------------------------------------------------------------ helpers

    /** Extract and split write unprotected copies, so they need the document-assembly permission. */
    private static void requireAssemble(PdfSession s) {
        if (!s.permissions().canAssemble()) {
            throw new SecurityException("The document's security settings do not allow extracting pages");
        }
    }

    static void insertAt(PDPageTree tree, int index, PDPage page) {
        int count = tree.getCount();
        if (index >= count) {
            tree.add(page);
        } else {
            tree.insertBefore(page, tree.get(Math.max(0, index)));
        }
    }

    private static void reorder(PDPageTree tree, List<PDPage> order) {
        List<PDPage> current = new ArrayList<>();
        for (PDPage p : tree) {
            current.add(p);
        }
        for (PDPage p : current) {
            tree.remove(p);
        }
        for (PDPage p : order) {
            tree.add(p);
        }
    }
}
