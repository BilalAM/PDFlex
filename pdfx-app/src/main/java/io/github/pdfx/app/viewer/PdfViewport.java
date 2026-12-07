package io.github.pdfx.app.viewer;

import io.github.pdfx.app.tools.ToolController;
import io.github.pdfx.core.geom.Box;
import io.github.pdfx.core.geom.PageGeometry;
import io.github.pdfx.core.geom.PageInfo;
import io.github.pdfx.core.nav.Destination;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.geometry.Bounds;
import javafx.geometry.Rectangle2D;
import javafx.scene.control.ComboBoxBase;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextInputControl;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.input.ZoomEvent;
import javafx.scene.layout.Pane;
import javafx.scene.layout.StackPane;
import javafx.stage.Window;

/**
 * Virtualized, zoomable page viewer. Only the pages intersecting the viewport (plus a prefetch margin)
 * have scene-graph nodes; their bitmaps are rendered on demand on the document worker.
 */
public final class PdfViewport extends StackPane {

    public enum ZoomMode { CUSTOM, FIT_WIDTH, FIT_PAGE, ACTUAL_SIZE }

    public static final double[] ZOOM_LEVELS = {0.1, 0.25, 0.33, 0.5, 0.67, 0.75, 0.9, 1.0, 1.1, 1.25, 1.5, 1.75,
        2.0, 2.5, 3.0, 4.0, 5.0, 6.4, 8.0, 12.0, 16.0, 24.0, 32.0, 64.0};
    public static final double MIN_ZOOM = 0.05;
    public static final double MAX_ZOOM = 64.0;

    private record ViewState(int page, double offsetInPage) {
    }

    private final DocumentContext ctx;
    private final ScrollPane scroll = new ScrollPane();
    private final Pane content = new Pane();
    private final Map<Integer, PageView> live = new HashMap<>();
    private final DoubleProperty zoom = new SimpleDoubleProperty(1.0);
    private final ObjectProperty<ZoomMode> zoomMode = new SimpleObjectProperty<>(ZoomMode.FIT_WIDTH);
    private final ObjectProperty<PageLayout.Mode> layoutMode = new SimpleObjectProperty<>(PageLayout.Mode.CONTINUOUS);
    private final IntegerProperty viewRotation = new SimpleIntegerProperty(0);
    private final IntegerProperty currentPage = new SimpleIntegerProperty(0);
    private final BooleanProperty nightMode = new SimpleBooleanProperty(false);
    private final Deque<ViewState> back = new ArrayDeque<>();
    private final Deque<ViewState> forward = new ArrayDeque<>();
    private ToolController tools;
    private PageLayout layout;
    private boolean updateScheduled;
    private boolean relayoutScheduled;
    private double lastViewportWidth = -1;
    private double lastViewportHeight = -1;
    private double outputScale = 1;

    public PdfViewport(DocumentContext ctx) {
        this.ctx = ctx;
        getStyleClass().add("pdf-viewport");
        content.getStyleClass().add("pdf-content");
        scroll.setContent(content);
        scroll.setPannable(false);
        scroll.setFitToWidth(false);
        scroll.setFitToHeight(false);
        scroll.getStyleClass().add("pdf-scroll");
        scroll.setFocusTraversable(true);
        getChildren().add(scroll);
        // The viewport must not report the (huge) document size as its preferred size, otherwise the
        // window grows, fit-width zooms in, the content grows again, and so on.
        scroll.setMinSize(0, 0);
        scroll.setPrefSize(200, 200);
        setMinSize(0, 0);
        setPrefSize(200, 200);

        scroll.vvalueProperty().addListener((o, a, b) -> scheduleUpdate());
        scroll.hvalueProperty().addListener((o, a, b) -> scheduleUpdate());
        scroll.viewportBoundsProperty().addListener((o, a, b) -> onViewportResized(b));
        zoom.addListener((o, a, b) -> scheduleRelayout());
        layoutMode.addListener((o, a, b) -> {
            int page = currentPage.get();
            relayoutNow();
            goToPage(page, false);
        });
        viewRotation.addListener((o, a, b) -> {
            int page = currentPage.get();
            refitIfNeeded();
            relayoutNow();
            goToPage(page, false);
        });
        nightMode.addListener((o, a, b) -> scheduleUpdate());
        zoomMode.addListener((o, a, b) -> {
            if (b != ZoomMode.CUSTOM) {
                int page = currentPage.get();
                refitIfNeeded();
                relayoutNow();
                goToPage(page, false);
            }
        });
        ctx.pagesProperty().addListener((o, a, b) -> {
            disposeAll();
            relayoutNow();
        });
        ctx.addPageListener(this::onPageChanged);
        scroll.addEventFilter(ScrollEvent.SCROLL, this::onScroll);
        scroll.addEventFilter(ZoomEvent.ZOOM, e -> {
            setZoomAt(zoom.get() * e.getZoomFactor(), e.getX(), e.getY());
            e.consume();
        });
        scroll.addEventFilter(KeyEvent.KEY_PRESSED, this::onKey);
        sceneProperty().addListener((o, a, scene) -> {
            if (scene != null) {
                scene.windowProperty().addListener((o2, w1, w) -> watchOutputScale(w));
                watchOutputScale(scene.getWindow());
            }
        });
    }

    // ------------------------------------------------------------------ properties

    public void setTools(ToolController tools) {
        this.tools = tools;
    }

    public ToolController tools() {
        return tools;
    }

    public DocumentContext context() {
        return ctx;
    }

    public DoubleProperty zoomProperty() {
        return zoom;
    }

    public ObjectProperty<ZoomMode> zoomModeProperty() {
        return zoomMode;
    }

    public ObjectProperty<PageLayout.Mode> layoutModeProperty() {
        return layoutMode;
    }

    public IntegerProperty viewRotationProperty() {
        return viewRotation;
    }

    public IntegerProperty currentPageProperty() {
        return currentPage;
    }

    public BooleanProperty nightModeProperty() {
        return nightMode;
    }

    public ScrollPane scrollPane() {
        return scroll;
    }

    public PageLayout pageLayout() {
        return layout;
    }

    public Iterable<PageView> livePages() {
        return live.values();
    }

    public PageView pageView(int index) {
        return live.get(index);
    }

    public boolean canGoBack() {
        return !back.isEmpty();
    }

    public boolean canGoForward() {
        return !forward.isEmpty();
    }

    // ------------------------------------------------------------------ zoom

    public void setZoom(double z) {
        Bounds vb = scroll.getViewportBounds();
        setZoomAt(z, vb.getWidth() / 2, vb.getHeight() / 2);
    }

    /** Zooms keeping the document point under (anchorX, anchorY) (viewport coordinates) in place. */
    public void setZoomAt(double z, double anchorX, double anchorY) {
        z = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, z));
        if (Math.abs(z - zoom.get()) < 1e-4 || layout == null) {
            return;
        }
        double cx = scrollX() + anchorX;
        double cy = scrollY() + anchorY;
        int anchorPage = pageAt(cx, cy);
        double fx = 0;
        double fy = 0;
        if (anchorPage >= 0) {
            Rectangle2D r = layout.rect(anchorPage);
            fx = (cx - r.getMinX()) / r.getWidth();
            fy = (cy - r.getMinY()) / r.getHeight();
        }
        double ratioX = layout.width() > 0 ? cx / layout.width() : 0;
        double ratioY = layout.height() > 0 ? cy / layout.height() : 0;
        zoomMode.set(ZoomMode.CUSTOM);
        zoom.set(z);
        relayoutNow();
        if (anchorPage >= 0 && layout.rect(anchorPage) != null) {
            Rectangle2D r = layout.rect(anchorPage);
            setScrollX(r.getMinX() + fx * r.getWidth() - anchorX);
            setScrollY(r.getMinY() + fy * r.getHeight() - anchorY);
        } else {
            setScrollX(ratioX * layout.width() - anchorX);
            setScrollY(ratioY * layout.height() - anchorY);
        }
    }

    public void zoomIn() {
        double z = zoom.get();
        for (double level : ZOOM_LEVELS) {
            if (level > z * 1.01) {
                setZoom(level);
                return;
            }
        }
    }

    public void zoomOut() {
        double z = zoom.get();
        for (int i = ZOOM_LEVELS.length - 1; i >= 0; i--) {
            if (ZOOM_LEVELS[i] < z * 0.99) {
                setZoom(ZOOM_LEVELS[i]);
                return;
            }
        }
    }

    public void rotateView(int delta) {
        viewRotation.set(PageGeometry.normalize(viewRotation.get() + delta));
    }

    private void refitIfNeeded() {
        List<PageInfo> pages = ctx.pages();
        if (pages.isEmpty()) {
            return;
        }
        Bounds vb = scroll.getViewportBounds();
        if (vb.getWidth() <= 0) {
            return;
        }
        int page = Math.max(0, Math.min(currentPage.get(), pages.size() - 1));
        // reserve space for the vertical scrollbar so fit-width does not cause a horizontal scrollbar
        double availW = vb.getWidth() - (scrollbarVisible() ? 0 : 14);
        switch (zoomMode.get()) {
            case FIT_WIDTH -> zoom.set(PageLayout.fitWidthZoom(pages, page, viewRotation.get(), layoutMode.get(), availW));
            case FIT_PAGE -> zoom.set(PageLayout.fitPageZoom(pages, page, viewRotation.get(), layoutMode.get(),
                    vb.getWidth(), vb.getHeight()));
            case ACTUAL_SIZE -> zoom.set(1.0);
            default -> {
                // custom: keep zoom
            }
        }
    }

    private boolean scrollbarVisible() {
        return layout != null && layout.height() > scroll.getViewportBounds().getHeight();
    }

    // ------------------------------------------------------------------ navigation

    /** Moves the keyboard to the first (or last) form field of a page, scrolling there. */
    boolean focusFieldOnPage(int page, boolean first) {
        int count = ctx.pages().size();
        for (int p = page; p >= 0 && p < count; p += first ? 1 : -1) {
            if (ctx.fields(p).stream().noneMatch(f -> f.kind().isInteractive())) {
                continue; // pages without fields are skipped
            }
            int target = p;
            goToPage(target);
            javafx.application.Platform.runLater(() -> javafx.application.Platform.runLater(() -> {
                PageView pv = pageView(target);
                if (pv != null) {
                    pv.focusFirstField(first);
                }
            }));
            return true;
        }
        return false;
    }

    public void goToPage(int page) {
        goToPage(page, true);
    }

    public void goToPage(int page, boolean recordHistory) {
        goTo(Destination.page(page), recordHistory);
    }

    public void goTo(Destination d) {
        goTo(d, true);
    }

    public void goTo(Destination d, boolean recordHistory) {
        List<PageInfo> pages = ctx.pages();
        if (d == null || pages.isEmpty()) {
            return;
        }
        int page = Math.max(0, Math.min(d.pageIndex(), pages.size() - 1));
        if (recordHistory) {
            pushHistory();
        }
        if (!layoutMode.get().continuous()) {
            currentPage.set(page);
            refitIfNeeded();
            relayoutNow();
        }
        if (layout == null) {
            relayoutNow();
        }
        Rectangle2D r = layout.rect(page);
        if (r == null) {
            return;
        }
        double y = r.getMinY() - PageLayout.GAP / 2;
        double vw = scroll.getViewportBounds().getWidth();
        // center pages that fit; documents mixing portrait and landscape pages are wider than most pages
        Rectangle2D row = rowRect(page);
        double x = row.getWidth() <= vw ? row.getMinX() + row.getWidth() / 2 - vw / 2 : row.getMinX() - PageLayout.MARGIN;
        PageInfo info = pages.get(page);
        if (!Double.isNaN(d.top()) || !Double.isNaN(d.left())) {
            double top = Double.isNaN(d.top()) ? info.cropY() + info.cropHeight() : d.top();
            double left = Double.isNaN(d.left()) ? info.cropX() : d.left();
            double[] p = PageGeometry.toDisplay(info, viewRotation.get(), left, top);
            y = r.getMinY() + p[1] * layout.pxPerPt() - 8;
            if (!Double.isNaN(d.left())) {
                x = r.getMinX() + p[0] * layout.pxPerPt() - 8;
            }
        }
        setScrollY(y);
        setScrollX(x);
        currentPage.set(page);
        scheduleUpdate();
    }

    /** Scrolls so that {@code box} (PDF space) of {@code page} is visible, with some context. */
    public void reveal(int page, Box box) {
        if (!layoutMode.get().continuous() && currentPage.get() != page) {
            goToPage(page, false);
        }
        if (layout == null || layout.rect(page) == null) {
            return;
        }
        Rectangle2D r = layout.rect(page);
        Box local = PageGeometry.toDisplay(ctx.pages().get(page), viewRotation.get(), box).scale(layout.pxPerPt());
        double top = r.getMinY() + local.y1();
        double bottom = r.getMinY() + local.y2();
        double left = r.getMinX() + local.x1();
        double right = r.getMinX() + local.x2();
        Bounds vb = scroll.getViewportBounds();
        double sy = scrollY();
        if (top < sy + 40 || bottom > sy + vb.getHeight() - 40) {
            setScrollY(top - vb.getHeight() / 3);
        }
        double sx = scrollX();
        if (left < sx || right > sx + vb.getWidth()) {
            setScrollX(left - vb.getWidth() / 4);
        }
        scheduleUpdate();
    }

    public void nextPage() {
        stepPage(1);
    }

    public void previousPage() {
        stepPage(-1);
    }

    private void stepPage(int dir) {
        if (layout == null || ctx.pages().isEmpty()) {
            return;
        }
        int next = layout.neighbourRowStart(Math.min(currentPage.get(), ctx.pages().size() - 1), dir);
        if (next >= 0) {
            goToPage(next, false);
        }
    }

    public void firstPage() {
        goToPage(0);
    }

    public void lastPage() {
        goToPage(ctx.pages().size() - 1);
    }

    private void pushHistory() {
        back.push(currentState());
        if (back.size() > 100) {
            back.removeLast();
        }
        forward.clear();
    }

    private ViewState currentState() {
        int p = currentPage.get();
        Rectangle2D r = layout == null ? null : layout.rect(p);
        double off = r == null ? 0 : (scrollY() - r.getMinY()) / Math.max(1, r.getHeight());
        return new ViewState(p, off);
    }

    public void goBack() {
        if (!back.isEmpty()) {
            forward.push(currentState());
            restore(back.pop());
        }
    }

    public void goForward() {
        if (!forward.isEmpty()) {
            back.push(currentState());
            restore(forward.pop());
        }
    }

    private void restore(ViewState s) {
        goToPage(s.page(), false);
        Rectangle2D r = layout.rect(Math.min(s.page(), ctx.pages().size() - 1));
        if (r != null) {
            setScrollY(r.getMinY() + s.offsetInPage() * r.getHeight());
        }
    }

    /** "page;zoom;mode;layout;rotation" for restoring the view when the file is opened again. */
    public String saveState() {
        ViewState s = currentState();
        return s.page() + ";" + s.offsetInPage() + ";" + zoom.get() + ";" + zoomMode.get() + ";" + layoutMode.get()
                + ";" + viewRotation.get();
    }

    private ViewState pendingRestore;
    private long pendingRestoreUntil;

    public void restoreState(String state) {
        try {
            String[] p = state.split(";");
            layoutMode.set(PageLayout.Mode.valueOf(p[4]));
            viewRotation.set(Integer.parseInt(p[5]));
            ZoomMode zm = ZoomMode.valueOf(p[3]);
            if (zm == ZoomMode.CUSTOM) {
                zoomMode.set(ZoomMode.CUSTOM);
                zoom.set(Double.parseDouble(p[2]));
            } else {
                zoomMode.set(zm);
            }
            int page = Math.min(Integer.parseInt(p[0]), ctx.pages().size() - 1);
            double off = Double.parseDouble(p[1]);
            // the window is still being laid out: resizes in the next moments must keep this position
            // instead of re-reading the (not yet valid) current one
            pendingRestore = new ViewState(page, off);
            pendingRestoreUntil = System.currentTimeMillis() + 1500;
            Platform.runLater(() -> restore(pendingRestore));
        } catch (RuntimeException e) {
            // ignore malformed state from older versions
        }
    }

    // ------------------------------------------------------------------ scrolling

    public double scrollX() {
        double max = content.getWidth() - scroll.getViewportBounds().getWidth();
        return max > 0 ? scroll.getHvalue() * max : 0;
    }

    public double scrollY() {
        double max = content.getHeight() - scroll.getViewportBounds().getHeight();
        return max > 0 ? scroll.getVvalue() * max : 0;
    }

    public void setScrollX(double x) {
        double max = contentWidth() - scroll.getViewportBounds().getWidth();
        scroll.setHvalue(max > 0 ? Math.max(0, Math.min(1, x / max)) : 0);
    }

    public void setScrollY(double y) {
        double max = contentHeight() - scroll.getViewportBounds().getHeight();
        scroll.setVvalue(max > 0 ? Math.max(0, Math.min(1, y / max)) : 0);
    }

    private double contentWidth() {
        return layout != null ? layout.width() : content.getWidth();
    }

    private double contentHeight() {
        return layout != null ? layout.height() : content.getHeight();
    }

    public void scrollBy(double dx, double dy) {
        if (dy != 0) {
            double max = contentHeight() - scroll.getViewportBounds().getHeight();
            double y = scrollY() + dy;
            if (!layoutMode.get().continuous()) {
                // in single-page modes, scrolling beyond the edge turns the page
                if (y > max + 1 && dy > 0 && scrollY() >= max - 1) {
                    int next = layout.neighbourRowStart(currentPage.get(), 1);
                    if (next >= 0) {
                        goToPage(next, false);
                        setScrollY(0);
                        return;
                    }
                } else if (y < -1 && dy < 0 && scrollY() <= 1) {
                    int prev = layout.neighbourRowStart(currentPage.get(), -1);
                    if (prev >= 0) {
                        goToPage(prev, false);
                        setScrollY(Double.MAX_VALUE);
                        return;
                    }
                }
            }
            setScrollY(y);
        }
        if (dx != 0) {
            setScrollX(scrollX() + dx);
        }
    }

    private void onScroll(ScrollEvent e) {
        if (e.isShortcutDown() || e.isControlDown()) {
            double factor = Math.pow(1.0018, e.getDeltaY());
            setZoomAt(zoom.get() * factor, e.getX(), e.getY());
        } else {
            double dx = e.getDeltaX();
            double dy = e.getDeltaY();
            if (e.isShiftDown() && dx == 0) {
                dx = dy;
                dy = 0;
            }
            scrollBy(-dx, -dy);
        }
        e.consume();
    }

    private void onKey(KeyEvent e) {
        Object target = e.getTarget();
        if (target instanceof TextInputControl || target instanceof ComboBoxBase<?> || target instanceof ListView<?>) {
            return;
        }
        if (e.isAltDown() || e.isShortcutDown() || e.isControlDown() || e.isMetaDown()) {
            return; // leave modified keys to menu accelerators (Alt+Left = Back, ...)
        }
        if (target instanceof javafx.scene.Node n && isInFormControl(n)) {
            return; // Space toggles a PDF checkbox, arrows move between options
        }
        // the active tool gets the keys first (arrow keys nudge the selected object in Edit mode)
        if (tools != null && tools.keyPressed(e)) {
            e.consume();
            return;
        }
        double vh = scroll.getViewportBounds().getHeight();
        boolean handled = true;
        KeyCode code = e.getCode();
        switch (code) {
            case PAGE_DOWN -> scrollBy(0, vh * 0.9);
            case PAGE_UP -> scrollBy(0, -vh * 0.9);
            case SPACE -> scrollBy(0, e.isShiftDown() ? -vh * 0.9 : vh * 0.9);
            case DOWN -> scrollBy(0, 40);
            case UP -> scrollBy(0, -40);
            case LEFT -> {
                if (contentWidth() > scroll.getViewportBounds().getWidth() + 1) {
                    scrollBy(-40, 0);
                } else {
                    previousPage();
                }
            }
            case RIGHT -> {
                if (contentWidth() > scroll.getViewportBounds().getWidth() + 1) {
                    scrollBy(40, 0);
                } else {
                    nextPage();
                }
            }
            case HOME -> firstPage();
            case END -> lastPage();
            default -> handled = false;
        }
        if (handled) {
            e.consume();
        }
    }

    private static boolean isInFormControl(javafx.scene.Node n) {
        for (javafx.scene.Node p = n; p != null; p = p.getParent()) {
            if (p.getStyleClass().contains("pdf-checkbox") || p.getStyleClass().contains("pdf-radio")
                    || p.getStyleClass().contains("rich-editor")) {
                return true;
            }
            if (p instanceof FormLayer) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ layout & virtualization

    private void watchOutputScale(Window w) {
        if (w == null) {
            return;
        }
        outputScale = w.getOutputScaleX();
        w.outputScaleXProperty().addListener((o, a, b) -> {
            outputScale = b.doubleValue();
            scheduleUpdate();
        });
    }

    private void onViewportResized(Bounds b) {
        if (b.getWidth() == lastViewportWidth && b.getHeight() == lastViewportHeight) {
            return;
        }
        boolean widthChanged = b.getWidth() != lastViewportWidth;
        lastViewportWidth = b.getWidth();
        lastViewportHeight = b.getHeight();
        if (layout == null) {
            relayoutNow();
            return;
        }
        if (widthChanged || zoomMode.get() == ZoomMode.FIT_PAGE) {
            ViewState s = pendingRestore != null && System.currentTimeMillis() < pendingRestoreUntil
                    ? pendingRestore : currentState();
            refitIfNeeded();
            relayoutNow();
            Rectangle2D r = layout.rect(Math.min(s.page(), ctx.pages().size() - 1));
            if (r != null) {
                setScrollY(r.getMinY() + s.offsetInPage() * r.getHeight());
                Rectangle2D row = rowRect(Math.min(s.page(), ctx.pages().size() - 1));
                if (row.getWidth() <= b.getWidth()) {
                    setScrollX(row.getMinX() + row.getWidth() / 2 - b.getWidth() / 2);
                }
            }
        } else {
            scheduleUpdate();
        }
    }

    private void scheduleRelayout() {
        if (!relayoutScheduled) {
            relayoutScheduled = true;
            Platform.runLater(() -> {
                relayoutScheduled = false;
                relayoutNow();
            });
        }
    }

    /** Recomputes the layout immediately (content size changes before scroll positions are set). */
    public void relayoutNow() {
        List<PageInfo> pages = ctx.pages();
        if (layout == null && !pages.isEmpty()) {
            refitIfNeeded();
        }
        int cur = Math.max(0, Math.min(currentPage.get(), Math.max(0, pages.size() - 1)));
        layout = PageLayout.compute(pages, zoom.get(), viewRotation.get(), layoutMode.get(),
                Math.max(0, scroll.getViewportBounds().getWidth()), cur);
        if (Boolean.getBoolean("pdfx.traceLayout")) {
            System.err.println("relayout vpW=" + scroll.getViewportBounds().getWidth() + " zoom=" + zoom.get()
                    + " layoutW=" + layout.width() + " mode=" + zoomMode.get());
        }
        content.setMinSize(layout.width(), layout.height());
        content.setPrefSize(layout.width(), layout.height());
        content.setMaxSize(layout.width(), layout.height());
        content.resize(layout.width(), layout.height());
        scheduleUpdate();
    }

    public void scheduleUpdate() {
        if (!updateScheduled) {
            updateScheduled = true;
            Platform.runLater(() -> {
                updateScheduled = false;
                update();
            });
        }
    }

    private void update() {
        if (layout == null) {
            return;
        }
        if (layout.pageCount() != ctx.pages().size()) {
            relayoutNow();
            return;
        }
        Bounds vb = scroll.getViewportBounds();
        double top = scrollY();
        double left = scrollX();
        double vh = vb.getHeight();
        double vw = vb.getWidth();
        double margin = Math.max(200, vh * 0.75);
        List<Integer> visible = layout.pagesIn(top - margin, top + vh + margin);
        Set<Integer> keep = new HashSet<>(visible);
        Iterator<Map.Entry<Integer, PageView>> it = live.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, PageView> e = it.next();
            if (!keep.contains(e.getKey())) {
                e.getValue().dispose();
                content.getChildren().remove(e.getValue());
                it.remove();
            }
        }
        List<PageInfo> pages = ctx.pages();
        int current = -1;
        double probe = top + vh * 0.3;
        for (int i : visible) {
            Rectangle2D r = layout.rect(i);
            PageView pv = live.get(i);
            if (pv == null) {
                pv = new PageView(this, ctx, i);
                live.put(i, pv);
                content.getChildren().add(pv);
            }
            pv.relocate(r.getMinX(), r.getMinY());
            pv.configure(pages.get(i), layout.pxPerPt(), viewRotation.get(), outputScale, nightMode.get());
            Rectangle2D view = new Rectangle2D(left, top, Math.max(1, vw), Math.max(1, vh));
            boolean onScreen = r.intersects(view);
            Rectangle2D local = null;
            if (onScreen) {
                double x1 = Math.max(r.getMinX(), left) - r.getMinX();
                double y1 = Math.max(r.getMinY(), top) - r.getMinY();
                double x2 = Math.min(r.getMaxX(), left + vw) - r.getMinX();
                double y2 = Math.min(r.getMaxY(), top + vh) - r.getMinY();
                local = new Rectangle2D(x1, y1, Math.max(0, x2 - x1), Math.max(0, y2 - y1));
            }
            pv.updateRender(local, !onScreen);
            ctx.ensureLoaded(i);
            if (current < 0 && r.getMaxY() >= probe && r.getMinY() <= top + vh) {
                current = i;
            }
        }
        if (current < 0 && !visible.isEmpty()) {
            current = visible.get(0);
        }
        if (current >= 0 && layoutMode.get().continuous()) {
            currentPage.set(current);
        }
    }

    /** Bounds of the spread (row) containing {@code page}. */
    private Rectangle2D rowRect(int page) {
        Rectangle2D r = layout.rect(page);
        double minX = r.getMinX();
        double maxX = r.getMaxX();
        for (int p : layout.rows().get(layout.rowOf(page))) {
            Rectangle2D o = layout.rect(p);
            if (o != null) {
                minX = Math.min(minX, o.getMinX());
                maxX = Math.max(maxX, o.getMaxX());
            }
        }
        return new Rectangle2D(minX, r.getMinY(), maxX - minX, r.getHeight());
    }

    private int pageAt(double x, double y) {
        if (layout == null) {
            return -1;
        }
        for (int i : layout.pagesIn(y - 1, y + 1)) {
            Rectangle2D r = layout.rect(i);
            if (r.contains(x, y)) {
                return i;
            }
        }
        List<Integer> near = layout.pagesIn(y - PageLayout.GAP, y + PageLayout.GAP);
        return near.isEmpty() ? -1 : near.get(0);
    }

    private void onPageChanged(int page, DocumentContext.What what) {
        switch (what) {
            case STRUCTURE -> {
                // pagesProperty may not fire when the new page list equals the old one (e.g. after reload)
                disposeAll();
                relayoutNow();
            }
            case RENDER -> {
                if (page < 0) {
                    scheduleUpdate();
                } else {
                    PageView pv = live.get(page);
                    if (pv != null) {
                        scheduleUpdate();
                    }
                }
            }
            case FIELDS -> forPage(page, pv -> {
                pv.refreshForms();
                pv.refreshOverlays(); // form design boxes
            });
            case ANNOTATIONS, SEARCH, TEXT -> forPage(page, PageView::refreshOverlays);
            default -> {
                // links: nothing to redraw
            }
        }
    }

    private void forPage(int page, java.util.function.Consumer<PageView> action) {
        if (page < 0) {
            live.values().forEach(action);
        } else {
            PageView pv = live.get(page);
            if (pv != null) {
                action.accept(pv);
            }
        }
    }

    /** Redraws overlays (selection, annotation handles) of all live pages. */
    public void refreshOverlays() {
        live.values().forEach(PageView::refreshOverlays);
    }

    public void rebuildForms() {
        live.values().forEach(PageView::rebuildForms);
    }

    private void disposeAll() {
        for (PageView pv : live.values()) {
            pv.dispose();
        }
        live.clear();
        content.getChildren().clear();
    }

    public void dispose() {
        disposeAll();
    }
}
