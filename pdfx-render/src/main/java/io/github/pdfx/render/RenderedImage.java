package io.github.pdfx.render;

/**
 * Opaque ARGB pixels (alpha always 0xFF), row-major. Can be converted to a JavaFX image with
 * {@code PixelFormat.getIntArgbPreInstance()} without the javafx.swing module.
 */
public record RenderedImage(int width, int height, int[] argb) {

    public long byteSize() {
        return (long) width * height * 4L;
    }
}
