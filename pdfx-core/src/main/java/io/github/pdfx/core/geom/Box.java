package io.github.pdfx.core.geom;

/** Axis-aligned rectangle with normalized corners (x1 &lt;= x2, y1 &lt;= y2). Units depend on context. */
public record Box(double x1, double y1, double x2, double y2) {

    public Box {
        if (x1 > x2) {
            double t = x1;
            x1 = x2;
            x2 = t;
        }
        if (y1 > y2) {
            double t = y1;
            y1 = y2;
            y2 = t;
        }
    }

    public static Box ofPoints(double[] xy) {
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
        for (int i = 0; i + 1 < xy.length; i += 2) {
            minX = Math.min(minX, xy[i]);
            maxX = Math.max(maxX, xy[i]);
            minY = Math.min(minY, xy[i + 1]);
            maxY = Math.max(maxY, xy[i + 1]);
        }
        return new Box(minX, minY, maxX, maxY);
    }

    public double width() {
        return x2 - x1;
    }

    public double height() {
        return y2 - y1;
    }

    public boolean contains(double x, double y) {
        return x >= x1 && x <= x2 && y >= y1 && y <= y2;
    }

    public boolean intersects(Box o) {
        return o.x1 < x2 && o.x2 > x1 && o.y1 < y2 && o.y2 > y1;
    }

    public Box union(Box o) {
        return new Box(Math.min(x1, o.x1), Math.min(y1, o.y1), Math.max(x2, o.x2), Math.max(y2, o.y2));
    }

    public Box inflate(double d) {
        return new Box(x1 - d, y1 - d, x2 + d, y2 + d);
    }

    public Box translate(double dx, double dy) {
        return new Box(x1 + dx, y1 + dy, x2 + dx, y2 + dy);
    }

    public Box scale(double s) {
        return new Box(x1 * s, y1 * s, x2 * s, y2 * s);
    }
}
