package io.github.pdfx.app.viewer;

import io.github.pdfx.app.I18n;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.text.SearchService;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

/**
 * Document-wide text search. Pages are searched one job at a time at {@link Priority#SEARCH}, so
 * rendering of visible pages stays responsive. FX-thread only.
 */
public final class SearchModel {

    private final DocumentContext context;
    private final ObservableList<SearchService.Hit> hits = FXCollections.observableArrayList();
    private final Map<Integer, List<SearchService.Hit>> byPage = new HashMap<>();
    private final IntegerProperty current = new SimpleIntegerProperty(-1);
    private final StringProperty status = new SimpleStringProperty("");
    private final BooleanProperty running = new SimpleBooleanProperty(false);
    private volatile int token;
    private String lastQuery = "";
    private SearchService.Options lastOptions = SearchService.Options.DEFAULT;

    SearchModel(DocumentContext context) {
        this.context = context;
    }

    public ObservableList<SearchService.Hit> hits() {
        return hits;
    }

    public IntegerProperty currentProperty() {
        return current;
    }

    public StringProperty statusProperty() {
        return status;
    }

    public BooleanProperty runningProperty() {
        return running;
    }

    public List<SearchService.Hit> hitsOnPage(int page) {
        return byPage.getOrDefault(page, List.of());
    }

    public SearchService.Hit currentHit() {
        int i = current.get();
        return i >= 0 && i < hits.size() ? hits.get(i) : null;
    }

    public String query() {
        return lastQuery;
    }

    public boolean isSame(String query, SearchService.Options options) {
        return query.equals(lastQuery) && options.equals(lastOptions) && (running.get() || !hits.isEmpty());
    }

    /**
     * Starts a new search.
     *
     * @param startPage    first page to look at for the initial "current" hit
     * @param onFirstHit   called once with the first hit at/after startPage (may be null)
     */
    public void search(String query, SearchService.Options options, int startPage,
                       java.util.function.Consumer<SearchService.Hit> onFirstHit) {
        cancel();
        clearResults();
        lastQuery = query == null ? "" : query.strip();
        lastOptions = options;
        if (lastQuery.isEmpty()) {
            status.set("");
            fireAll();
            return;
        }
        int myToken = ++token;
        int count = context.pages().size();
        running.set(true);
        status.set(I18n.t("search.running"));
        int[] done = {0};
        boolean[] reported = {false};
        String q = lastQuery; // read on the FX thread; the tasks run on the document thread
        for (int k = 0; k < count; k++) {
            int page = (startPage + k) % count; // search from the current page onwards, wrapping around
            context.session().submit(Priority.SEARCH,
                    s -> SearchService.search(s.pageText(page), q, options),
                    () -> token == myToken).whenComplete((result, err) -> Platform.runLater(() -> {
                        if (token != myToken) {
                            return;
                        }
                        done[0]++;
                        if (err == null && !result.isEmpty()) {
                            byPage.put(page, result);
                            insertSorted(result);
                            context.pageListenerBridge(page);
                            if (!reported[0]) {
                                reported[0] = true;
                                SearchService.Hit first = result.get(0);
                                current.set(hits.indexOf(first));
                                if (onFirstHit != null) {
                                    onFirstHit.accept(first);
                                }
                            }
                        }
                        if (done[0] == count) {
                            running.set(false);
                            status.set(hits.isEmpty() ? I18n.t("search.none")
                                    : I18n.t("search.count", hits.size()));
                        } else {
                            status.set(I18n.t("search.progress", hits.size(), done[0], count));
                        }
                    }));
        }
    }

    private void insertSorted(List<SearchService.Hit> pageHits) {
        SearchService.Hit cur = currentHit();
        hits.addAll(pageHits);
        FXCollections.sort(hits, Comparator.comparingInt(SearchService.Hit::pageIndex)
                .thenComparingInt(SearchService.Hit::startChar));
        if (cur != null) {
            current.set(hits.indexOf(cur));
        }
    }

    /** Moves to the next/previous hit; returns it or null. */
    public SearchService.Hit step(boolean forward) {
        if (hits.isEmpty()) {
            return null;
        }
        int i = current.get();
        i = forward ? (i + 1) % hits.size() : (i - 1 + hits.size()) % hits.size();
        SearchService.Hit old = currentHit();
        current.set(i);
        if (old != null) {
            context.pageListenerBridge(old.pageIndex());
        }
        SearchService.Hit h = hits.get(i);
        context.pageListenerBridge(h.pageIndex());
        status.set(I18n.t("search.position", i + 1, hits.size()));
        return h;
    }

    public void select(SearchService.Hit hit) {
        SearchService.Hit old = currentHit();
        current.set(hits.indexOf(hit));
        if (old != null) {
            context.pageListenerBridge(old.pageIndex());
        }
        context.pageListenerBridge(hit.pageIndex());
    }

    public void cancel() {
        token++;
        running.set(false);
    }

    public void clear() {
        cancel();
        clearResults();
        lastQuery = "";
        status.set("");
        fireAll();
    }

    private void clearResults() {
        List<Integer> pages = new ArrayList<>(byPage.keySet());
        hits.clear();
        byPage.clear();
        current.set(-1);
        for (int p : pages) {
            context.pageListenerBridge(p);
        }
    }

    private void fireAll() {
        context.pageListenerBridge(-1);
    }

    void documentChanged() {
        boolean had = !lastQuery.isEmpty();
        cancel();
        hits.clear();
        byPage.clear();
        current.set(-1);
        if (had) {
            status.set(I18n.t("search.stale"));
        }
    }
}
