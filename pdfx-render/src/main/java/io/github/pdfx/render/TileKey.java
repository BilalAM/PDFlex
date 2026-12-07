package io.github.pdfx.render;

/**
 * Identifies a rendered bitmap. {@code generation} and {@code pageVersion} come from the session and
 * change whenever the page must be re-rendered (edits, page operations, layer toggles, reload).
 *
 * @param scaleMilli device pixels per point x 1000 (rounded, so tiny zoom changes reuse tiles)
 * @param x          tile origin in device pixels within the rendered page
 * @param y          tile origin in device pixels within the rendered page
 * @param w          tile width in device pixels
 * @param h          tile height in device pixels
 */
public record TileKey(long generation, int pageIndex, long pageVersion, int scaleMilli, int viewRotation, int x, int y,
                      int w, int h) {

    public double scale() {
        return scaleMilli / 1000.0;
    }
}
