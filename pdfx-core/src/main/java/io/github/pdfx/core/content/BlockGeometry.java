package io.github.pdfx.core.content;

import io.github.pdfx.core.geom.Box;

/** Display-orientation geometry for content on rotated pages. */
public final class BlockGeometry {

    private BlockGeometry() {
    }

    /**
     * The transform from block space (x to the right, y up, origin at the block's top-left corner as
     * displayed) to PDF user space, for a page displayed with {@code rot} degrees: {a, b, c, d, e, f}.
     */
    public static double[] matrix(int rot, double x, double y) {
        return switch (rot) {
            case 90 -> new double[] {0, 1, -1, 0, x, y};
            case 180 -> new double[] {-1, 0, 0, -1, x, y};
            case 270 -> new double[] {0, -1, 1, 0, x, y};
            default -> new double[] {1, 0, 0, 1, x, y};
        };
    }

    /** The PDF-space box of a w x h (display size) box whose displayed top-left corner is at (x, y). */
    public static Box displayBox(int rot, double x, double y, double w, double h) {
        double[] m = matrix(rot, x, y);
        // block space corners: (0,0) top-left, (w,0), (0,-h), (w,-h)
        double[][] pts = {{0, 0}, {w, 0}, {0, -h}, {w, -h}};
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        for (double[] p : pts) {
            double px = m[0] * p[0] + m[2] * p[1] + m[4];
            double py = m[1] * p[0] + m[3] * p[1] + m[5];
            minX = Math.min(minX, px);
            minY = Math.min(minY, py);
            maxX = Math.max(maxX, px);
            maxY = Math.max(maxY, py);
        }
        return new Box(minX, minY, maxX, maxY);
    }

    /** The PDF point that is the displayed top-left corner of {@code b} on a page rotated by {@code rot}. */
    public static double[] topLeft(int rot, Box b) {
        return switch (rot) {
            case 90 -> new double[] {b.x1(), b.y1()};
            case 180 -> new double[] {b.x2(), b.y1()};
            case 270 -> new double[] {b.x2(), b.y2()};
            default -> new double[] {b.x1(), b.y2()};
        };
    }

    /** Converts a PDF-space displacement into display orientation (dx right, dy down). */
    public static double[] toDisplay(int rot, double dx, double dy) {
        return switch (rot) {
            case 90 -> new double[] {dy, dx};
            case 180 -> new double[] {-dx, dy};
            case 270 -> new double[] {-dy, -dx};
            default -> new double[] {dx, -dy};
        };
    }
}
