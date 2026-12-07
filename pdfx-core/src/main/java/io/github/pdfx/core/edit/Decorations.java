package io.github.pdfx.core.edit;

import java.awt.geom.Point2D;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.contentstream.PDContentStream;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.pdmodel.graphics.form.PDTransparencyGroup;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.util.Matrix;

/**
 * Thin straight lines and bars that the page content draws (outside text), with the content tokens that
 * draw them. Word processors draw underlines and strike-throughs this way, so they can be recognised
 * under text and removed together with it when the text is rewritten.
 */
final class Decorations extends PDFGraphicsStreamEngine {

    /**
     * A painted path made only of thin horizontal (in its own direction) pieces.
     *
     * @param x1        start (page space); {@code x2, y2} the end
     * @param thickness line width or bar height
     * @param from      first content token of the path (its first operand)
     * @param to        the painting operator's token (inclusive)
     */
    record Line(double x1, double y1, double x2, double y2, double thickness, int from, int to) {
    }

    final List<Line> lines = new ArrayList<>();
    private final List<Integer> operatorTokens = new ArrayList<>(); // operator ordinal -> token index
    private final List<double[]> segments = new ArrayList<>(); // x1 y1 x2 y2 thickness(-1: stroke width)
    private Point2D current;
    private int ordinal = -1;
    private int depth;
    private int pathStart = -1; // ordinal of the first operator of the current path
    private int lastPaint = -1; // ordinal of the last operator that ended a path

    Decorations(PDPage page, List<Object> tokens) {
        super(page);
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.get(i) instanceof Operator) {
                operatorTokens.add(i);
            }
        }
    }

    static List<Line> find(PDPage page, List<Object> tokens) {
        Decorations d = new Decorations(page, tokens);
        try {
            d.processPage(page);
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
        if (d.ordinal + 1 != d.operatorTokens.size()) {
            return List.of(); // operators could not be matched to the content tokens: do not touch anything
        }
        return d.lines;
    }

    @Override
    protected void processOperator(Operator operator, List<COSBase> operands) throws IOException {
        if (depth == 0) {
            ordinal++;
        }
        super.processOperator(operator, operands);
    }

    @Override
    public void showForm(PDFormXObject form) throws IOException {
        depth++;
        try {
            super.showForm(form);
        } finally {
            depth--;
        }
    }

    @Override
    public void showTransparencyGroup(PDTransparencyGroup form) throws IOException {
        depth++;
        try {
            super.showTransparencyGroup(form);
        } finally {
            depth--;
        }
    }

    @Override
    protected void processChildStream(PDContentStream contentStream, PDPage page) throws IOException {
        depth++;
        try {
            super.processChildStream(contentStream, page);
        } finally {
            depth--;
        }
    }

    private void startPath() {
        if (pathStart < 0 && depth == 0) {
            pathStart = ordinal;
        }
    }

    @Override
    public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {
        startPath();
        // a thin bar: its long side is the line, its short side the thickness
        double a = p0.distance(p1);
        double b = p1.distance(p2);
        if (a >= b) {
            Point2D m1 = mid(p0, p3);
            Point2D m2 = mid(p1, p2);
            segments.add(new double[] {m1.getX(), m1.getY(), m2.getX(), m2.getY(), b});
        } else {
            Point2D m1 = mid(p0, p1);
            Point2D m2 = mid(p3, p2);
            segments.add(new double[] {m1.getX(), m1.getY(), m2.getX(), m2.getY(), a});
        }
        current = p0;
    }

    private static Point2D mid(Point2D a, Point2D b) {
        return new Point2D.Double((a.getX() + b.getX()) / 2, (a.getY() + b.getY()) / 2);
    }

    @Override
    public void moveTo(float x, float y) {
        startPath();
        current = new Point2D.Double(x, y);
    }

    @Override
    public void lineTo(float x, float y) {
        startPath();
        if (current != null) {
            segments.add(new double[] {current.getX(), current.getY(), x, y, -1});
        }
        current = new Point2D.Double(x, y);
    }

    @Override
    public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) {
        startPath();
        segments.add(null); // a curve: not a decoration
        current = new Point2D.Double(x3, y3);
    }

    @Override
    public Point2D getCurrentPoint() {
        return current;
    }

    @Override
    public void closePath() {
    }

    @Override
    public void endPath() {
        reset();
    }

    private void reset() {
        segments.clear();
        pathStart = -1;
        lastPaint = ordinal;
    }

    @Override
    public void strokePath() {
        double w = strokeWidth();
        paint(w, true);
    }

    @Override
    public void fillPath(int windingRule) {
        paint(0, false);
    }

    @Override
    public void fillAndStrokePath(int windingRule) {
        paint(strokeWidth(), true);
    }

    private double strokeWidth() {
        Matrix ctm = getGraphicsState().getCurrentTransformationMatrix();
        double det = Math.abs(ctm.getScaleX() * ctm.getScaleY() - ctm.getShearX() * ctm.getShearY());
        return Math.max(0.1, getGraphicsState().getLineWidth() * Math.sqrt(det));
    }

    /** Records the path if it is one straight thin piece (a line, or a thin bar). */
    private void paint(double strokeWidth, boolean stroked) {
        if (depth == 0 && pathStart >= 0 && segments.size() == 1 && segments.get(0) != null) {
            double[] s = segments.get(0);
            double thickness = s[4] < 0 ? (stroked ? strokeWidth : 0) : s[4] + (stroked ? strokeWidth : 0);
            double len = Math.hypot(s[2] - s[0], s[3] - s[1]);
            if (thickness > 0 && len > thickness * 3 && thickness < 6) {
                int from = pathStart == 0 ? 0 : operatorTokens.get(pathStart - 1) + 1;
                int to = operatorTokens.get(Math.min(ordinal, operatorTokens.size() - 1));
                lines.add(new Line(s[0], s[1], s[2], s[3], thickness, from, to));
            }
        }
        reset();
    }

    @Override
    public void clip(int windingRule) {
        // the path still gets painted or ended next
    }

    @Override
    public void drawImage(PDImage pdImage) {
    }

    @Override
    public void shadingFill(COSName shadingName) {
    }
}
