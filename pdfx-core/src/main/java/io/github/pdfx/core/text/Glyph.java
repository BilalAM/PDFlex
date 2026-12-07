package io.github.pdfx.core.text;

import io.github.pdfx.core.geom.Box;

/**
 * One positioned glyph in PDF user space, described as an oriented rectangle:
 * origin (bottom-left, on the descent line), unit direction vector along the baseline, unit "up" vector,
 * width along the direction and height along "up". This handles rotated and skewed text correctly.
 */
public record Glyph(double ox, double oy, double dirX, double dirY, double upX, double upY, double width,
                    double height, double fontSize) {

    /** Quad in Acrobat order: top-left, top-right, bottom-left, bottom-right (x,y pairs). */
    public double[] quad() {
        double tlx = ox + upX * height, tly = oy + upY * height;
        return new double[] {
            tlx, tly,
            tlx + dirX * width, tly + dirY * width,
            ox, oy,
            ox + dirX * width, oy + dirY * width
        };
    }

    public Box bounds() {
        return Box.ofPoints(quad());
    }

    /** Coordinate of a point along the baseline direction, relative to the origin. */
    public double along(double x, double y) {
        return (x - ox) * dirX + (y - oy) * dirY;
    }

    /** Coordinate of a point along the "up" direction, relative to the origin. */
    public double across(double x, double y) {
        return (x - ox) * upX + (y - oy) * upY;
    }

    public boolean contains(double x, double y) {
        double a = along(x, y);
        double c = across(x, y);
        return a >= 0 && a <= width && c >= 0 && c <= height;
    }

    public double centerX() {
        return ox + dirX * width / 2 + upX * height / 2;
    }

    public double centerY() {
        return oy + dirY * width / 2 + upY * height / 2;
    }

    /** True if {@code next} continues the same text line as this glyph. */
    /** Like {@link #sameLine} for right-to-left text, where each glyph is placed left of the previous one. */
    public boolean sameLineRtl(Glyph next) {
        double dot = dirX * next.dirX + dirY * next.dirY;
        if (dot < 0.99 || Math.abs(across(next.ox, next.oy)) > 0.5 * Math.max(height, next.height)) {
            return false;
        }
        double start = along(next.ox, next.oy);
        return start < width + 0.5 * height && start > -(next.width + 3 * Math.max(fontSize, 1));
    }

    public boolean sameLine(Glyph next) {
        double dot = dirX * next.dirX + dirY * next.dirY;
        if (dot < 0.99) {
            return false;
        }
        double off = across(next.ox, next.oy);
        if (Math.abs(off) > 0.5 * Math.max(height, next.height)) {
            return false;
        }
        double start = along(next.ox, next.oy);
        // allow small backwards steps (kerning) but not a jump to the start of a new line
        return start > -0.5 * height && start < width + 3 * Math.max(fontSize, 1);
    }
}
