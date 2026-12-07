package io.github.pdfx.app.viewer;

import io.github.pdfx.core.geom.PageGeometry;
import io.github.pdfx.core.geom.PageInfo;
import io.github.pdfx.render.PageRenderer;
import io.github.pdfx.render.TileKey;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.scene.image.Image;

/** Shared, cached thumbnail rendering for the sidebar and the organize grid. FX thread only. */
public final class Thumbnails {

    private Thumbnails() {
    }

    /** Logical size of a thumbnail that fits a square of {@code box} logical pixels. */
    public static double[] size(PageInfo info, double box) {
        double w = PageGeometry.displayWidth(info, 0);
        double h = PageGeometry.displayHeight(info, 0);
        double scale = box / Math.max(w, h);
        return new double[] {w * scale, h * scale, scale};
    }

    /**
     * Delivers the thumbnail (immediately if cached).
     *
     * @param scale logical pixels per point
     */
    public static void load(DocumentContext ctx, int page, double scale, double outputScale, Consumer<Image> target,
                            BooleanSupplier stillWanted) {
        if (page < 0 || page >= ctx.pages().size()) {
            return;
        }
        PageInfo info = ctx.pages().get(page);
        int milli = Math.max(1, (int) Math.round(scale * outputScale * 1000));
        int[] px = PageRenderer.pageSizePx(info, milli / 1000.0, 0);
        TileKey key = new TileKey(ctx.session().generation(), page, ctx.session().pageVersion(page), milli, 0, 0, 0,
                px[0], px[1]);
        Image cached = ImageCache.get(ctx.id(), key);
        if (cached != null) {
            target.accept(cached);
            return;
        }
        PageRenderer.renderThumbnail(ctx.session(), page, milli / 1000.0, stillWanted)
                .whenComplete((img, err) -> Platform.runLater(() -> {
                    if (err != null) {
                        return;
                    }
                    Image fx = ImageCache.toFx(img);
                    ImageCache.put(ctx.id(), key, fx);
                    if (stillWanted.getAsBoolean()) {
                        target.accept(fx);
                    }
                }));
    }
}
