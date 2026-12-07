package io.github.pdfx.app.viewer;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.geom.Box;
import io.github.pdfx.core.geom.PageGeometry;
import io.github.pdfx.core.geom.PageInfo;
import io.github.pdfx.core.text.PageText;
import io.github.pdfx.core.text.SearchService;
import io.github.pdfx.render.PageRenderer;
import io.github.pdfx.render.TileKey;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import javafx.application.Platform;
import javafx.geometry.Rectangle2D;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.effect.BlendMode;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Polygon;
import javafx.scene.shape.Rectangle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One page in the viewport: a base bitmap (exact resolution when small enough, otherwise a low-res
 * preview), high-resolution tiles for the visible area at large zoom, and overlay layers. Local
 * coordinates are logical pixels with origin at the page's top-left corner.
 */
public final class PageView extends Pane {

    private static final Logger LOG = LoggerFactory.getLogger(PageView.class);
    private static final int TILE = 1024;
    private static final long BASE_PREVIEW_PIXELS = 4L * 1024 * 1024;

    private final PdfViewport viewport;
    private final DocumentContext ctx;
    private final int pageIndex;
    private PageInfo info;
    private double pxPerPt;
    private int viewRotation;
    private double outputScale = 1;

    private final ImageView base = new ImageView();
    private final Group tiles = new Group();
    private final Rectangle night = new Rectangle();
    private final Group searchLayer = new Group();
    private final Group selectionLayer = new Group();
    private final Pane annotationLayer = new Pane();
    private final Pane interactionLayer = new Pane();
    private final FormLayer formLayer;

    /** Focuses the first (or last) form field of this page; false if it has none. */
    boolean focusFirstField(boolean first) {
        return formLayer.focusFirst(first);
    }

    private final Set<TileKey> wanted = ConcurrentHashMap.newKeySet();
    private final Set<TileKey> pending = new HashSet<>();
    private final Map<TileKey, ImageView> tileViews = new HashMap<>();
    private TileKey baseKey;
    private volatile boolean disposed;

    PageView(PdfViewport viewport, DocumentContext ctx, int pageIndex) {
        this.viewport = viewport;
        this.ctx = ctx;
        this.pageIndex = pageIndex;
        this.formLayer = new FormLayer(this, ctx);
        getStyleClass().add("pdf-page");
        base.setSmooth(true);
        base.setPreserveRatio(false);
        night.setFill(Color.WHITE);
        night.setBlendMode(BlendMode.DIFFERENCE);
        night.setMouseTransparent(true);
        night.setVisible(false);
        searchLayer.setMouseTransparent(true);
        selectionLayer.setMouseTransparent(true);
        annotationLayer.setMouseTransparent(true);
        interactionLayer.setMouseTransparent(true);
        tiles.setMouseTransparent(true);
        base.setMouseTransparent(true);
        getChildren().addAll(base, tiles, night, searchLayer, selectionLayer, annotationLayer, interactionLayer,
                formLayer);
        setOnMousePressed(e -> viewport.tools().pressed(this, e));
        setOnMouseDragged(e -> viewport.tools().dragged(this, e));
        setOnMouseReleased(e -> viewport.tools().released(this, e));
        setOnMouseMoved(e -> viewport.tools().moved(this, e));
        setOnMouseExited(e -> viewport.tools().exited(this, e));
        setOnContextMenuRequested(e -> viewport.tools().contextMenu(this, e));
    }

    public int pageIndex() {
        return pageIndex;
    }

    public PageInfo info() {
        return info;
    }

    public double pxPerPt() {
        return pxPerPt;
    }

    public int viewRotation() {
        return viewRotation;
    }

    public DocumentContext context() {
        return ctx;
    }

    public PdfViewport viewport() {
        return viewport;
    }

    /** Layer for transient tool feedback (rubber bands, ink strokes in progress). */
    public Pane interactionLayer() {
        return interactionLayer;
    }

    // ------------------------------------------------------------------ coordinates

    public double[] toPdf(double localX, double localY) {
        return PageGeometry.toPdf(info, viewRotation, localX / pxPerPt, localY / pxPerPt);
    }

    public double[] toLocal(double pdfX, double pdfY) {
        double[] d = PageGeometry.toDisplay(info, viewRotation, pdfX, pdfY);
        return new double[] {d[0] * pxPerPt, d[1] * pxPerPt};
    }

    public Box toLocal(Box pdf) {
        return PageGeometry.toDisplay(info, viewRotation, pdf).scale(pxPerPt);
    }

    public double[] vectorToPdf(double dx, double dy) {
        return PageGeometry.vectorToPdf(info, viewRotation, dx / pxPerPt, dy / pxPerPt);
    }

    /** Polygon (TL, TR, BR, BL) for a PDF quad given in Acrobat order (TL, TR, BL, BR). */
    public Polygon quadPolygon(double[] quad) {
        double[] tl = toLocal(quad[0], quad[1]);
        double[] tr = toLocal(quad[2], quad[3]);
        double[] bl = toLocal(quad[4], quad[5]);
        double[] br = toLocal(quad[6], quad[7]);
        return new Polygon(tl[0], tl[1], tr[0], tr[1], br[0], br[1], bl[0], bl[1]);
    }

    // ------------------------------------------------------------------ geometry & rendering

    void configure(PageInfo info, double pxPerPt, int viewRotation, double outputScale, boolean nightMode) {
        boolean changed = this.info == null || !this.info.equals(info) || this.pxPerPt != pxPerPt
                || this.viewRotation != viewRotation || this.outputScale != outputScale;
        this.info = info;
        this.pxPerPt = pxPerPt;
        this.viewRotation = viewRotation;
        this.outputScale = outputScale;
        double w = Math.round(PageGeometry.displayWidth(info, viewRotation) * pxPerPt);
        double h = Math.round(PageGeometry.displayHeight(info, viewRotation) * pxPerPt);
        setPrefSize(w, h);
        setMinSize(w, h);
        setMaxSize(w, h);
        base.setFitWidth(w);
        base.setFitHeight(h);
        night.setWidth(w);
        night.setHeight(h);
        night.setVisible(nightMode);
        // the inversion would also turn yellow highlights blue and red stamps cyan: turning the colours
        // half way round first keeps every colour's hue, so only light and dark swap
        javafx.scene.effect.Effect keepHue = nightMode ? new javafx.scene.effect.ColorAdjust(1.0, 0, 0, 0) : null;
        base.setEffect(keepHue);
        tiles.setEffect(keepHue);
        Rectangle clip = new Rectangle(w, h);
        setClip(clip);
        if (changed) {
            clearTiles();
            refreshOverlays();
            formLayer.rebuild();
        }
    }

    /**
     * Requests the bitmaps needed for the visible part of this page.
     *
     * @param visible visible area in local coordinates (may be empty for prefetched pages)
     * @param prefetch true for pages just outside the viewport (lower priority)
     */
    void updateRender(Rectangle2D visible, boolean prefetch) {
        if (info == null || disposed) {
            return;
        }
        PdfSession session = ctx.session();
        long generation = session.generation();
        long version = session.pageVersion(pageIndex);
        if (version < 0) {
            return; // page no longer exists; the viewport will drop this view
        }
        double ds = pxPerPt * outputScale;
        int milli = Math.max(1, (int) Math.round(ds * 1000));
        double sc = milli / 1000.0;
        int[] full = PageRenderer.pageSizePx(info, sc, viewRotation);
        long pixels = (long) full[0] * full[1];
        int priority = prefetch ? Priority.RENDER_PREFETCH : Priority.RENDER_VISIBLE;

        TileKey newBase;
        boolean needTiles;
        if (pixels <= PageRenderer.MAX_SINGLE_IMAGE_PIXELS) {
            newBase = new TileKey(generation, pageIndex, version, milli, viewRotation, 0, 0, full[0], full[1]);
            needTiles = false;
        } else {
            double previewScale = sc * Math.sqrt((double) BASE_PREVIEW_PIXELS / pixels);
            int pm = Math.max(1, (int) Math.round(previewScale * 1000));
            int[] ps = PageRenderer.pageSizePx(info, pm / 1000.0, viewRotation);
            newBase = new TileKey(generation, pageIndex, version, pm, viewRotation, 0, 0, ps[0], ps[1]);
            needTiles = true;
        }
        if (!newBase.equals(baseKey)) {
            if (baseKey != null) {
                wanted.remove(baseKey);
            }
            baseKey = newBase;
            wanted.add(newBase);
        }
        request(newBase, priority);

        if (!needTiles || prefetch || visible == null || visible.getWidth() <= 0 || visible.getHeight() <= 0) {
            clearTiles();
            return;
        }
        // visible tiles in device pixels
        int x0 = Math.max(0, (int) Math.floor(visible.getMinX() * outputScale / TILE));
        int y0 = Math.max(0, (int) Math.floor(visible.getMinY() * outputScale / TILE));
        int x1 = Math.min((full[0] - 1) / TILE, (int) Math.floor(visible.getMaxX() * outputScale / TILE));
        int y1 = Math.min((full[1] - 1) / TILE, (int) Math.floor(visible.getMaxY() * outputScale / TILE));
        Set<TileKey> needed = new HashSet<>();
        for (int ty = y0; ty <= y1; ty++) {
            for (int tx = x0; tx <= x1; tx++) {
                int x = tx * TILE;
                int y = ty * TILE;
                needed.add(new TileKey(generation, pageIndex, version, milli, viewRotation, x, y,
                        Math.min(TILE, full[0] - x), Math.min(TILE, full[1] - y)));
            }
        }
        // drop tiles that are no longer needed
        tileViews.entrySet().removeIf(e -> {
            if (!needed.contains(e.getKey())) {
                tiles.getChildren().remove(e.getValue());
                wanted.remove(e.getKey());
                return true;
            }
            return false;
        });
        wanted.removeIf(k -> k != baseKey && !needed.contains(k));
        for (TileKey k : needed) {
            wanted.add(k);
            if (!tileViews.containsKey(k)) {
                request(k, priority);
            }
        }
    }

    private void request(TileKey key, int priority) {
        Image cached = ImageCache.get(ctx.id(), key);
        if (cached != null) {
            apply(key, cached);
            return;
        }
        if (!pending.add(key)) {
            return;
        }
        PageRenderer.render(ctx.session(), key, priority, () -> !disposed && wanted.contains(key))
                .whenComplete((img, err) -> Platform.runLater(() -> {
                    pending.remove(key);
                    if (err != null) {
                        Throwable cause = err instanceof java.util.concurrent.CompletionException && err.getCause() != null
                                ? err.getCause() : err;
                        if (!(cause instanceof CancellationException)) {
                            LOG.warn("rendering page {} failed", pageIndex + 1, cause);
                            showRenderError();
                        }
                        return;
                    }
                    Image fx = ImageCache.toFx(img);
                    ImageCache.put(ctx.id(), key, fx);
                    if (!disposed && wanted.contains(key)) {
                        apply(key, fx);
                    }
                }));
    }

    private void apply(TileKey key, Image img) {
        if (key.equals(baseKey)) {
            base.setImage(img);
            clearRenderError();
            return;
        }
        if (!wanted.contains(key)) {
            return;
        }
        ImageView iv = tileViews.get(key);
        if (iv == null) {
            iv = new ImageView();
            iv.setSmooth(true);
            iv.setMouseTransparent(true);
            tileViews.put(key, iv);
            tiles.getChildren().add(iv);
        }
        iv.setImage(img);
        iv.setLayoutX(key.x() / outputScale);
        iv.setLayoutY(key.y() / outputScale);
        iv.setFitWidth(key.w() / outputScale);
        iv.setFitHeight(key.h() / outputScale);
    }

    private javafx.scene.control.Label renderError;

    private void showRenderError() {
        if (base.getImage() == null && renderError == null) {
            renderError = new javafx.scene.control.Label(io.github.pdfx.app.I18n.t("viewer.renderError"),
                    io.github.pdfx.app.Icons.icon(io.github.pdfx.app.Icons.WARNING, 16));
            renderError.getStyleClass().add("render-error");
            renderError.setLayoutX(12);
            renderError.setLayoutY(12);
            interactionLayer.getChildren().add(renderError);
        }
    }

    /** A later render worked (e.g. after an edit or a retry): the warning no longer applies. */
    private void clearRenderError() {
        if (renderError != null) {
            interactionLayer.getChildren().remove(renderError);
            renderError = null;
        }
    }

    private void clearTiles() {
        for (TileKey k : tileViews.keySet()) {
            wanted.remove(k);
        }
        tileViews.clear();
        tiles.getChildren().clear();
    }

    void dispose() {
        disposed = true;
        wanted.clear();
        formLayer.dispose();
    }

    // ------------------------------------------------------------------ overlays

    /** Redraws search hits, text selection and annotation selection. */
    public void refreshOverlays() {
        if (info == null) {
            return;
        }
        drawSearch();
        drawSelection();
        viewport.tools().decorate(this, annotationLayer);
    }

    void refreshForms() {
        formLayer.refreshValues();
    }

    void rebuildForms() {
        formLayer.rebuild();
    }

    private void drawSearch() {
        searchLayer.getChildren().clear();
        for (Box b : ctx.redactions(pageIndex)) {
            Box l = toLocal(b);
            Rectangle r = new Rectangle(l.x1(), l.y1(), l.width(), l.height());
            r.getStyleClass().add("redaction-mark");
            searchLayer.getChildren().add(r);
        }
        List<SearchService.Hit> hits = ctx.search().hitsOnPage(pageIndex);
        if (hits.isEmpty()) {
            return;
        }
        PageText text = ctx.text(pageIndex);
        if (text == null) {
            ctx.withText(pageIndex, t -> drawSearch());
            return;
        }
        SearchService.Hit current = ctx.search().currentHit();
        for (SearchService.Hit h : hits) {
            boolean isCurrent = h.equals(current);
            for (double[] q : text.lineQuads(h.firstGlyph(), h.lastGlyph())) {
                Polygon p = quadPolygon(q);
                p.getStyleClass().add(isCurrent ? "search-hit-current" : "search-hit");
                searchLayer.getChildren().add(p);
            }
        }
    }

    private void drawSelection() {
        selectionLayer.getChildren().clear();
        for (double[] q : viewport.tools().selectionQuads(pageIndex)) {
            Polygon p = quadPolygon(q);
            p.getStyleClass().add("text-selection");
            selectionLayer.getChildren().add(p);
        }
    }

    public void addInteraction(Node n) {
        interactionLayer.getChildren().add(n);
    }

    public void clearInteraction() {
        interactionLayer.getChildren().clear();
    }
}
