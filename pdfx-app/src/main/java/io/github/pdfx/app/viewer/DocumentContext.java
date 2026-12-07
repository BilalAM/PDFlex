package io.github.pdfx.app.viewer;

import io.github.pdfx.core.annot.AnnotationInfo;
import io.github.pdfx.core.annot.AnnotationService;
import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.forms.FieldInfo;
import io.github.pdfx.core.forms.FormService;
import io.github.pdfx.core.geom.PageInfo;
import io.github.pdfx.core.nav.LinkInfo;
import io.github.pdfx.core.nav.NavigationService;
import io.github.pdfx.core.text.PageText;
import io.github.pdfx.core.undo.UndoManager;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * FX-thread view of an open document: caches of per-page models (text layer, annotations, links, form
 * fields) that are loaded lazily from the worker, plus change notification. All public methods must be
 * called on the FX thread.
 */
public final class DocumentContext {

    private static final Logger LOG = LoggerFactory.getLogger(DocumentContext.class);
    private static final AtomicInteger IDS = new AtomicInteger();

    /** Listener for per-page model changes; pageIndex -1 means "everything". */
    public interface PageListener {
        void pageChanged(int pageIndex, What what);
    }

    public enum What { TEXT, ANNOTATIONS, LINKS, FIELDS, RENDER, STRUCTURE, SEARCH }

    private final int id = IDS.incrementAndGet();
    private final PdfSession session;
    private final ObjectProperty<List<PageInfo>> pages = new SimpleObjectProperty<>(List.of());
    private final ObjectProperty<UndoManager.State> undoState = new SimpleObjectProperty<>(
            new UndoManager.State(false, null, false, null, false));
    /** Text of recently shown pages (limited: a long book's text would not fit in memory). */
    private final Map<Integer, PageText> texts = new java.util.LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, PageText> eldest) {
            return size() > 120;
        }
    };
    private final Map<Integer, List<AnnotationInfo>> annotations = new HashMap<>();
    private final Map<Integer, List<LinkInfo>> links = new HashMap<>();
    private final Map<Integer, List<FieldInfo>> fields = new HashMap<>();
    private final Map<Integer, List<io.github.pdfx.core.edit.TextEditService.TextRun>> textRuns = new HashMap<>();
    private final Map<Integer, List<io.github.pdfx.core.content.Block>> blocks = new HashMap<>();
    private final Map<Integer, List<io.github.pdfx.core.forms.FormDesignService.DesignWidget>> designWidgets =
            new HashMap<>();
    private final Map<Integer, List<io.github.pdfx.core.edit.PageObjectService.PageObject>> pageObjects = new HashMap<>();
    private final Set<String> loading = new HashSet<>();
    private final List<PageListener> pageListeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<PdfSession.Change>> documentListeners = new CopyOnWriteArrayList<>();
    private final SearchModel search;
    /** Incremented on reload so that late results from the old document are dropped. */
    private int epoch;

    public DocumentContext(PdfSession session) {
        this.session = session;
        this.pages.set(session.pages());
        this.search = new SearchModel(this);
        session.addListener(e -> Platform.runLater(() -> handle(e)));
        session.undoManager().addListener(s -> Platform.runLater(() -> undoState.set(s)));
    }

    public int id() {
        return id;
    }

    public PdfSession session() {
        return session;
    }

    public ReadOnlyObjectProperty<List<PageInfo>> pagesProperty() {
        return pages;
    }

    public List<PageInfo> pages() {
        return pages.get();
    }

    public ReadOnlyObjectProperty<UndoManager.State> undoStateProperty() {
        return undoState;
    }

    public SearchModel search() {
        return search;
    }

    public void addPageListener(PageListener l) {
        pageListeners.add(l);
    }

    public void removePageListener(PageListener l) {
        pageListeners.remove(l);
    }

    public void addDocumentListener(Consumer<PdfSession.Change> l) {
        documentListeners.add(l);
    }

    // ------------------------------------------------------------------ cached models

    public PageText text(int page) {
        return texts.get(page);
    }

    /** How a page is called, as shown in the page box: its label ("iv") with the number when they differ. */
    public String pageName(int index) {
        var p = pages();
        if (index >= 0 && index < p.size() && p.get(index).label() != null
                && !p.get(index).label().equals(String.valueOf(index + 1))) {
            return p.get(index).label() + " (" + (index + 1) + ")";
        }
        return String.valueOf(index + 1);
    }

    public List<AnnotationInfo> annotations(int page) {
        return annotations.getOrDefault(page, List.of());
    }

    public List<LinkInfo> links(int page) {
        return links.getOrDefault(page, List.of());
    }

    public List<FieldInfo> fields(int page) {
        return fields.getOrDefault(page, List.of());
    }

    /** Editable text runs (Edit Text tool), or an empty list while loading. */
    public List<io.github.pdfx.core.edit.TextEditService.TextRun> textRuns(int page) {
        List<io.github.pdfx.core.edit.TextEditService.TextRun> r = textRuns.get(page);
        if (r == null) {
            load("runs", page, Priority.UI_QUERY, s -> io.github.pdfx.core.edit.TextEditService.runs(s, page),
                    l -> textRuns.put(page, l), What.TEXT);
            return List.of();
        }
        return r;
    }

    /** Form field widgets for "Prepare a form", or an empty list while loading. */
    public List<io.github.pdfx.core.forms.FormDesignService.DesignWidget> designWidgets(int page) {
        var r = designWidgets.get(page);
        if (r == null) {
            load("design", page, Priority.UI_QUERY, s -> io.github.pdfx.core.forms.FormDesignService.widgets(s, page),
                    l -> designWidgets.put(page, l), What.FIELDS);
            return List.of();
        }
        return r;
    }

    /** Content blocks made with PDFx (text, shapes, images), or an empty list while loading. */
    public List<io.github.pdfx.core.content.Block> blocks(int page) {
        List<io.github.pdfx.core.content.Block> r = blocks.get(page);
        if (r == null) {
            load("blocks", page, Priority.UI_QUERY, s -> io.github.pdfx.core.content.BlockService.blocks(s, page),
                    l -> blocks.put(page, l), What.TEXT);
            return List.of();
        }
        return r;
    }

    /** Movable images / graphics of a page (Edit tool), or an empty list while loading. */
    public List<io.github.pdfx.core.edit.PageObjectService.PageObject> pageObjects(int page) {
        List<io.github.pdfx.core.edit.PageObjectService.PageObject> r = pageObjects.get(page);
        if (r == null) {
            load("objects", page, Priority.UI_QUERY, s -> io.github.pdfx.core.edit.PageObjectService.objects(s, page),
                    l -> pageObjects.put(page, l), What.TEXT);
            return List.of();
        }
        return r;
    }

    /** Requests all models of a page that are not cached yet. */
    public void ensureLoaded(int page) {
        if (page < 0 || page >= pages().size()) {
            return;
        }
        if (!texts.containsKey(page)) {
            load("text", page, Priority.TEXT_PRELOAD, s -> s.pageText(page), t -> texts.put(page, t), What.TEXT);
        }
        if (!annotations.containsKey(page)) {
            loadAnnotations(page);
        }
        if (!links.containsKey(page)) {
            load("links", page, Priority.UI_QUERY, s -> NavigationService.links(s, page), l -> links.put(page, l),
                    What.LINKS);
        }
        if (!fields.containsKey(page)) {
            loadFields(page);
        }
    }

    /** Loads the text layer now (high priority) and calls back when available. */
    public void withText(int page, Consumer<PageText> callback) {
        PageText t = texts.get(page);
        if (t != null) {
            callback.accept(t);
            return;
        }
        int myEpoch = epoch;
        session.submit(Priority.UI_QUERY, s -> s.pageText(page)).whenComplete((t2, err) -> Platform.runLater(() -> {
            if (err == null && myEpoch == epoch) {
                texts.put(page, t2);
                callback.accept(t2);
            }
        }));
    }

    private void loadAnnotations(int page) {
        load("annots", page, Priority.UI_QUERY, s -> AnnotationService.list(s, page), l -> annotations.put(page, l),
                What.ANNOTATIONS);
    }

    private void loadFields(int page) {
        load("fields", page, Priority.UI_QUERY, s -> FormService.fieldsForPage(s, page), l -> fields.put(page, l),
                What.FIELDS);
    }

    private <T> void load(String kind, int page, int priority, PdfSession.DocTask<T> task, Consumer<T> store,
                          What what) {
        String key = kind + ":" + page;
        if (!loading.add(key)) {
            return;
        }
        int myEpoch = epoch;
        session.submit(priority, task).whenComplete((value, err) -> Platform.runLater(() -> {
            if (myEpoch != epoch) {
                return;
            }
            loading.remove(key);
            if (err != null) {
                LOG.debug("cannot load {} of page {}", kind, page, err);
                return;
            }
            store.accept(value);
            firePage(page, what);
        }));
    }

    // ------------------------------------------------------------------ change handling

    private void handle(PdfSession.ChangeEvent e) {
        switch (e.type()) {
            case PAGE_CONTENT -> {
                int p = e.pageIndex();
                annotations.remove(p);
                links.remove(p);
                loading.remove("links:" + p);
                loading.remove("annots:" + p);
                loadAnnotations(p);
                load("links", p, Priority.UI_QUERY, s -> NavigationService.links(s, p), l -> links.put(p, l),
                        What.LINKS);
                firePage(p, What.RENDER);
            }
            case PAGE_TEXT -> {
                int p = e.pageIndex();
                texts.remove(p);
                textRuns.remove(p);
                blocks.remove(p);
                pageObjects.remove(p);
                loading.remove("blocks:" + p);
                loading.remove("text:" + p);
                loading.remove("runs:" + p);
                loading.remove("objects:" + p);
                annotations.remove(p);
                loading.remove("annots:" + p);
                loadAnnotations(p);
                search.documentChanged();
                firePage(p, What.RENDER);
                firePage(p, What.TEXT);
            }
            case FORMS -> {
                List<Integer> loaded = new ArrayList<>(fields.keySet());
                fields.clear();
                designWidgets.clear();
                loading.removeIf(k -> k.startsWith("fields:") || k.startsWith("design:"));
                for (int p : loaded) {
                    loadFields(p);
                }
            }
            case PAGES, RELOADED -> resetAll();
            case LAYERS -> firePage(-1, What.RENDER);
            default -> {
                // outline / metadata: document listeners only
            }
        }
        for (Consumer<PdfSession.Change> l : documentListeners) {
            l.accept(e.type());
        }
    }

    private void resetAll() {
        epoch++;
        texts.clear();
        annotations.clear();
        links.clear();
        fields.clear();
        textRuns.clear();
        blocks.clear();
        designWidgets.clear();
        pageObjects.clear();
        loading.clear();
        ImageCache.invalidateDocument(id);
        pages.set(session.pages());
        search.documentChanged();
        firePage(-1, What.STRUCTURE);
    }

    /**
     * Areas marked for redaction on a page: the page's /Redact annotations (saved with the document, so
     * they survive page changes and saving, and are undoable like other marks).
     */
    public List<io.github.pdfx.core.geom.Box> redactions(int page) {
        List<io.github.pdfx.core.geom.Box> out = new ArrayList<>();
        List<AnnotationInfo> list = annotations(page);
        if (list == null) {
            return out;
        }
        for (AnnotationInfo a : list) {
            if ("Redact".equals(a.subtype()) && a.rect() != null) {
                out.add(a.rect());
            }
        }
        return out;
    }

    /** Marks on the pages loaded so far (a hint for messages; applying asks the document). */
    public int redactionCount() {
        int n = 0;
        for (List<AnnotationInfo> l : annotations.values()) {
            for (AnnotationInfo a : l) {
                if ("Redact".equals(a.subtype())) {
                    n++;
                }
            }
        }
        return n;
    }

    public void addRedaction(int page, io.github.pdfx.core.geom.Box box) {
        session.execute(io.github.pdfx.core.annot.AnnotationService.createRedact(page, box,
                io.github.pdfx.app.AppPrefs.author()));
    }

    /** Removes the mark at a point (undoable). */
    public void removeRedaction(int page, io.github.pdfx.core.geom.Box box) {
        List<AnnotationInfo> list = annotations(page);
        if (list == null) {
            return;
        }
        for (AnnotationInfo a : list) {
            if ("Redact".equals(a.subtype()) && box.equals(a.rect())) {
                session.execute(io.github.pdfx.core.annot.AnnotationService.delete(a));
                return;
            }
        }
    }

    /** Search results of a page changed (-1 = all pages). */
    void pageListenerBridge(int page) {
        firePage(page, What.SEARCH);
    }

    private void firePage(int page, What what) {
        for (PageListener l : pageListeners) {
            l.pageChanged(page, what);
        }
    }

    /** Called when the tab closes. */
    public void dispose() {
        pageListeners.clear();
        documentListeners.clear();
        search.cancel();
        ImageCache.invalidateDocument(id);
    }
}
