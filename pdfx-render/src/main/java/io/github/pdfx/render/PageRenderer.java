package io.github.pdfx.render;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.geom.PageGeometry;
import io.github.pdfx.core.geom.PageInfo;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.rendering.RenderDestination;

/**
 * Renders pages or rectangular tiles of pages, with an extra clockwise view rotation, on the session's
 * worker thread.
 */
public final class PageRenderer {

    /** Hard limit for a single bitmap (pixels). Bigger pages are rendered in tiles. */
    public static final long MAX_SINGLE_IMAGE_PIXELS = 16L * 1024 * 1024;

    private PageRenderer() {
    }

    /** Size in device pixels of the whole page at the given scale and view rotation. */
    public static int[] pageSizePx(PageInfo page, double scale, int viewRotation) {
        int w = (int) Math.max(1, Math.floor(PageGeometry.displayWidth(page, viewRotation) * scale));
        int h = (int) Math.max(1, Math.floor(PageGeometry.displayHeight(page, viewRotation) * scale));
        return new int[] {w, h};
    }

    /** Asynchronously renders the tile described by {@code key}. */
    public static CompletableFuture<RenderedImage> render(PdfSession session, TileKey key, int priority,
                                                          BooleanSupplier stillWanted) {
        return session.submit(priority, s -> {
            if (s.generation() != key.generation()) {
                throw new java.util.concurrent.CancellationException("stale generation");
            }
            return renderNow(s.renderer(), s.pages().get(key.pageIndex()), key);
        }, stillWanted);
    }

    public static CompletableFuture<RenderedImage> renderThumbnail(PdfSession session, int pageIndex, double scale,
                                                                   BooleanSupplier stillWanted) {
        return session.submit(Priority.THUMBNAIL, s -> {
            PageInfo info = s.pages().get(pageIndex);
            int[] size = pageSizePx(info, scale, 0);
            TileKey key = new TileKey(s.generation(), pageIndex, s.pageVersion(pageIndex), (int) Math.round(scale * 1000),
                    0, 0, 0, size[0], size[1]);
            return renderNow(s.previewRenderer(), info, key);
        }, stillWanted);
    }

    /** Must run on the worker thread that owns {@code renderer}. */
    public static RenderedImage renderNow(PDFRenderer renderer, PageInfo page, TileKey key) throws IOException {
        int tw = Math.max(1, key.w());
        int th = Math.max(1, key.h());
        if ((long) tw * th > MAX_SINGLE_IMAGE_PIXELS * 2) {
            throw new IllegalArgumentException("tile too large: " + tw + "x" + th);
        }
        float scale = (float) key.scale();
        BufferedImage img = new BufferedImage(tw, th, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setBackground(Color.WHITE);
            g.clearRect(0, 0, tw, th);
            g.translate(-key.x(), -key.y());
            // Size of the page after PDFBox applied /Rotate, in device pixels.
            double pw = PageGeometry.displayWidth(page, 0) * scale;
            double ph = PageGeometry.displayHeight(page, 0) * scale;
            switch (PageGeometry.normalize(key.viewRotation())) {
                case 90 -> {
                    g.translate(ph, 0);
                    g.rotate(Math.PI / 2);
                }
                case 180 -> {
                    g.translate(pw, ph);
                    g.rotate(Math.PI);
                }
                case 270 -> {
                    g.translate(0, pw);
                    g.rotate(Math.PI * 1.5);
                }
                default -> {
                    // no view rotation
                }
            }
            renderer.renderPageToGraphics(page.index(), g, scale, scale, RenderDestination.VIEW);
        } finally {
            g.dispose();
        }
        int[] data = ((DataBufferInt) img.getRaster().getDataBuffer()).getData();
        for (int i = 0; i < data.length; i++) {
            data[i] |= 0xFF000000;
        }
        return new RenderedImage(tw, th, data);
    }
}
