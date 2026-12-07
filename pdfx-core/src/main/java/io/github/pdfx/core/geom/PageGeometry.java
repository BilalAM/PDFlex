package io.github.pdfx.core.geom;

/**
 * The single source of truth for converting between PDF user space and "display space".
 *
 * <p>Display space: origin top-left of the visible (cropped and rotated) page, x to the right, y
 * downwards, unit = 1 point. Multiply by the zoom factor to get pixels. The rotation used is
 * {@code (page /Rotate + view rotation) mod 360}; this matches exactly what PDFBox's renderer does for
 * the page rotation (see {@code PDFRenderer#transform}) followed by an additional clockwise view
 * rotation.
 */
public final class PageGeometry {

    private PageGeometry() {
    }

    public static int normalize(int degrees) {
        int r = ((degrees % 360) + 360) % 360;
        if (r % 90 != 0) {
            throw new IllegalArgumentException("rotation must be a multiple of 90: " + degrees);
        }
        return r;
    }

    public static int totalRotation(PageInfo page, int viewRotation) {
        return normalize(page.rotation() + viewRotation);
    }

    /** Width of the page in display space (points). */
    public static double displayWidth(PageInfo page, int viewRotation) {
        int r = totalRotation(page, viewRotation);
        return (r == 90 || r == 270) ? page.cropHeight() : page.cropWidth();
    }

    /** Height of the page in display space (points). */
    public static double displayHeight(PageInfo page, int viewRotation) {
        int r = totalRotation(page, viewRotation);
        return (r == 90 || r == 270) ? page.cropWidth() : page.cropHeight();
    }

    /** PDF user space to display space. Returns {x, y}. */
    public static double[] toDisplay(PageInfo page, int viewRotation, double pdfX, double pdfY) {
        double u = pdfX - page.cropX();
        double v = pdfY - page.cropY();
        double w = page.cropWidth();
        double h = page.cropHeight();
        return switch (totalRotation(page, viewRotation)) {
            case 0 -> new double[] {u, h - v};
            case 90 -> new double[] {v, u};
            case 180 -> new double[] {w - u, v};
            case 270 -> new double[] {h - v, w - u};
            default -> throw new IllegalStateException();
        };
    }

    /** Display space to PDF user space. Returns {x, y}. */
    public static double[] toPdf(PageInfo page, int viewRotation, double dx, double dy) {
        double w = page.cropWidth();
        double h = page.cropHeight();
        double u;
        double v;
        switch (totalRotation(page, viewRotation)) {
            case 0 -> {
                u = dx;
                v = h - dy;
            }
            case 90 -> {
                v = dx;
                u = dy;
            }
            case 180 -> {
                u = w - dx;
                v = dy;
            }
            case 270 -> {
                v = h - dx;
                u = w - dy;
            }
            default -> throw new IllegalStateException();
        }
        return new double[] {u + page.cropX(), v + page.cropY()};
    }

    public static Box toDisplay(PageInfo page, int viewRotation, Box pdf) {
        double[] a = toDisplay(page, viewRotation, pdf.x1(), pdf.y1());
        double[] b = toDisplay(page, viewRotation, pdf.x2(), pdf.y2());
        return new Box(a[0], a[1], b[0], b[1]);
    }

    public static Box toPdf(PageInfo page, int viewRotation, Box display) {
        double[] a = toPdf(page, viewRotation, display.x1(), display.y1());
        double[] b = toPdf(page, viewRotation, display.x2(), display.y2());
        return new Box(a[0], a[1], b[0], b[1]);
    }

    /** Maps a quad / polygon given as x,y pairs in PDF space to display space. */
    public static double[] toDisplay(PageInfo page, int viewRotation, double[] pdfXY) {
        double[] out = new double[pdfXY.length];
        for (int i = 0; i + 1 < pdfXY.length; i += 2) {
            double[] p = toDisplay(page, viewRotation, pdfXY[i], pdfXY[i + 1]);
            out[i] = p[0];
            out[i + 1] = p[1];
        }
        return out;
    }

    /** Converts a display-space vector (dx, dy) to a PDF-space vector. */
    public static double[] vectorToPdf(PageInfo page, int viewRotation, double dx, double dy) {
        double[] o = toPdf(page, viewRotation, 0, 0);
        double[] p = toPdf(page, viewRotation, dx, dy);
        return new double[] {p[0] - o[0], p[1] - o[1]};
    }
}
