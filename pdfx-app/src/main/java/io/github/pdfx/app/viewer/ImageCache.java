package io.github.pdfx.app.viewer;

import io.github.pdfx.app.AppPrefs;
import io.github.pdfx.render.LruCache;
import io.github.pdfx.render.RenderedImage;
import io.github.pdfx.render.TileKey;
import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;

/** Process-wide, memory-bounded cache of rendered page bitmaps. */
public final class ImageCache {

    public record Key(int documentId, TileKey tile) {
    }

    private static final LruCache<Key, Image> CACHE = new LruCache<>(AppPrefs.cacheMegabytes() * 1024L * 1024L,
            img -> (long) (img.getWidth() * img.getHeight() * 4));

    private ImageCache() {
    }

    public static Image get(int documentId, TileKey key) {
        return CACHE.get(new Key(documentId, key));
    }

    public static void put(int documentId, TileKey key, Image image) {
        CACHE.put(new Key(documentId, key), image);
    }

    public static void invalidateDocument(int documentId) {
        CACHE.removeIf(k -> k.documentId() == documentId);
    }

    public static void invalidatePage(int documentId, int pageIndex) {
        CACHE.removeIf(k -> k.documentId() == documentId && k.tile().pageIndex() == pageIndex);
    }

    public static void setBudgetMegabytes(int mb) {
        CACHE.setBudget(mb * 1024L * 1024L);
    }

    /** Must be called on the FX thread. */
    public static Image toFx(RenderedImage r) {
        WritableImage img = new WritableImage(r.width(), r.height());
        img.getPixelWriter().setPixels(0, 0, r.width(), r.height(), PixelFormat.getIntArgbPreInstance(), r.argb(), 0,
                r.width());
        return img;
    }
}
