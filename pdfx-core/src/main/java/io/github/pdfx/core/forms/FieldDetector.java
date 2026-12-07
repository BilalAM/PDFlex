package io.github.pdfx.core.forms;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.geom.Box;
import io.github.pdfx.core.undo.Command;
import io.github.pdfx.core.undo.CompoundCommand;
import java.awt.geom.Point2D;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

/**
 * Finds places where a form field belongs (Acrobat's "Prepare a form" auto-detection): fill-in lines
 * (drawn lines and "_____" runs) and empty boxes become text fields, small squares become check boxes.
 * Places already covered by a field are skipped. Worker-only.
 */
public final class FieldDetector {

    /** A proposed field (PDF space). */
    public record Proposal(int pageIndex, FormDesignService.Type type, Box rect) {
    }

    private FieldDetector() {
    }

    public static List<Proposal> detect(PdfSession s, int pageIndex) throws IOException {
        PDPage page = s.page(pageIndex);
        Shapes shapes = new Shapes(page);
        shapes.processPage(page);
        List<Box> taken = new ArrayList<>();
        for (PDAnnotation a : page.getAnnotations()) {
            if (a instanceof PDAnnotationWidget && a.getRectangle() != null) {
                var r = a.getRectangle();
                taken.add(new Box(r.getLowerLeftX(), r.getLowerLeftY(), r.getUpperRightX(), r.getUpperRightY()));
            }
        }
        List<Proposal> out = new ArrayList<>();
        // lines -> text field just above the line
        for (Box l : shapes.lines) {
            if (l.width() >= 40 && l.height() <= 2.5) {
                add(out, taken, new Proposal(pageIndex, FormDesignService.Type.TEXT,
                        new Box(l.x1(), l.y2() + 0.5, l.x2(), l.y2() + 18)));
            }
        }
        for (Box r : shapes.rects) {
            double w = r.width();
            double h = r.height();
            if (w >= 7 && w <= 20 && h >= 7 && h <= 20 && Math.abs(w - h) < 3) {
                add(out, taken, new Proposal(pageIndex, FormDesignService.Type.CHECKBOX, r.inflate(-0.5)));
            } else if (w >= 40 && h >= 12 && h <= 60 && w <= 560) {
                add(out, taken, new Proposal(pageIndex, FormDesignService.Type.TEXT, r.inflate(-1)));
            } else if (w >= 40 && h > 2.5 && h < 12) {
                // thin filled bars used as lines
                add(out, taken, new Proposal(pageIndex, FormDesignService.Type.TEXT,
                        new Box(r.x1(), r.y2() + 0.5, r.x2(), r.y2() + 18)));
            }
        }
        // "_____" in the text
        for (Box u : underscores(s, pageIndex)) {
            add(out, taken, new Proposal(pageIndex, FormDesignService.Type.TEXT,
                    new Box(u.x1(), u.y1() + 1, u.x2(), u.y1() + 17)));
        }
        return out;
    }

    private static void add(List<Proposal> out, List<Box> taken, Proposal p) {
        for (Box t : taken) {
            if (t.intersects(p.rect())) {
                return;
            }
        }
        taken.add(p.rect());
        out.add(p);
    }

    /** Runs of 4 or more underscores, as boxes in PDF space. */
    private static List<Box> underscores(PdfSession s, int pageIndex) throws IOException {
        List<Box> out = new ArrayList<>();
        var crop = s.page(pageIndex).getCropBox();
        PDFTextStripper st = new PDFTextStripper() {
            @Override
            protected void writeString(String text, List<TextPosition> ps) {
                int i = 0;
                while (i < ps.size()) {
                    if ("_".equals(ps.get(i).getUnicode())) {
                        int j = i;
                        while (j + 1 < ps.size() && "_".equals(ps.get(j + 1).getUnicode())) {
                            j++;
                        }
                        if (j - i >= 3) {
                            TextPosition a = ps.get(i);
                            TextPosition b = ps.get(j);
                            double y = crop.getUpperRightY() - a.getYDirAdj(); // baseline in PDF space
                            out.add(new Box(a.getXDirAdj() + crop.getLowerLeftX(), y,
                                    b.getXDirAdj() + b.getWidthDirAdj() + crop.getLowerLeftX(), y + 1));
                        }
                        i = j + 1;
                    } else {
                        i++;
                    }
                }
            }
        };
        st.setStartPage(pageIndex + 1);
        st.setEndPage(pageIndex + 1);
        st.getText(s.document());
        return out;
    }

    /** Lines and rectangles painted on the page. */
    private static final class Shapes extends PDFGraphicsStreamEngine {
        final List<Box> lines = new ArrayList<>();
        final List<Box> rects = new ArrayList<>();
        private final List<double[]> path = new ArrayList<>();
        private final List<Box> pathRects = new ArrayList<>();
        private Point2D current;

        Shapes(PDPage page) {
            super(page);
        }

        @Override
        public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {
            double x1 = Math.min(Math.min(p0.getX(), p1.getX()), Math.min(p2.getX(), p3.getX()));
            double x2 = Math.max(Math.max(p0.getX(), p1.getX()), Math.max(p2.getX(), p3.getX()));
            double y1 = Math.min(Math.min(p0.getY(), p1.getY()), Math.min(p2.getY(), p3.getY()));
            double y2 = Math.max(Math.max(p0.getY(), p1.getY()), Math.max(p2.getY(), p3.getY()));
            pathRects.add(new Box(x1, y1, x2, y2));
        }

        @Override
        public void moveTo(float x, float y) {
            current = new Point2D.Double(x, y);
        }

        @Override
        public void lineTo(float x, float y) {
            if (current != null) {
                path.add(new double[] {current.getX(), current.getY(), x, y});
            }
            current = new Point2D.Double(x, y);
        }

        @Override
        public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) {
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
            path.clear();
            pathRects.clear();
        }

        @Override
        public void strokePath() {
            for (double[] l : path) {
                if (Math.abs(l[1] - l[3]) < 1) { // horizontal segment
                    lines.add(new Box(Math.min(l[0], l[2]), Math.min(l[1], l[3]), Math.max(l[0], l[2]),
                            Math.max(l[1], l[3])));
                }
            }
            rects.addAll(pathRects);
            endPath();
        }

        @Override
        public void fillPath(int windingRule) {
            for (Box r : pathRects) {
                if (r.height() <= 2.5 && r.width() >= 40) {
                    lines.add(r); // a filled hairline is a line
                } else {
                    rects.add(r);
                }
            }
            endPath();
        }

        @Override
        public void fillAndStrokePath(int windingRule) {
            fillPath(windingRule);
        }

        @Override
        public void shadingFill(COSName shadingName) {
        }

        @Override
        public void drawImage(PDImage pdImage) {
        }

        @Override
        public void clip(int windingRule) {
            path.clear();
            pathRects.clear();
        }
    }

    /** Adds fields for the proposals as one undoable step (named Text1, Check Box1, ...). */
    public static Command addAll(PdfSession s, List<Proposal> proposals) {
        List<Command> cmds = new ArrayList<>();
        java.util.Set<String> used = new java.util.HashSet<>();
        int[] n = new int[FormDesignService.Type.values().length];
        for (Proposal p : proposals) {
            String name;
            do {
                n[p.type().ordinal()]++;
                name = (p.type() == FormDesignService.Type.CHECKBOX ? "Check Box" : "Text") + n[p.type().ordinal()];
            } while (used.contains(name) || exists(s, name));
            used.add(name);
            cmds.add(FormDesignService.add(p.pageIndex(), p.type(), p.rect(),
                    FormDesignService.Props.defaults(p.type(), name)));
        }
        return new CompoundCommand("Detect Form Fields", cmds);
    }

    private static boolean exists(PdfSession s, String name) {
        var form = s.document().getDocumentCatalog().getAcroForm(null);
        return form != null && form.getField(name) != null;
    }

    // ------------------------------------------------------------------ tab order

    public enum TabOrder { ROWS, COLUMNS, STRUCTURE }

    /**
     * Sets the order in which Tab moves through the fields (/Tabs on every page). For rows and columns the
     * annotations are also sorted that way, for viewers that follow the annotation order.
     */
    public static Command tabOrder(TabOrder order) {
        return new Command() {
            private final List<Object[]> old = new ArrayList<>(); // page dict, /Tabs, /Annots

            @Override
            public String name() {
                return "Set Tab Order";
            }

            @Override
            public void execute(PdfSession s) throws IOException {
                old.clear();
                for (int i = 0; i < s.pageCount(); i++) {
                    PDPage page = s.page(i);
                    var d = page.getCOSObject();
                    old.add(new Object[] {d, d.getItem(COSName.getPDFName("Tabs")), d.getItem(COSName.ANNOTS)});
                    d.setName(COSName.getPDFName("Tabs"), switch (order) {
                        case ROWS -> "R";
                        case COLUMNS -> "C";
                        case STRUCTURE -> "S";
                    });
                    if (order != TabOrder.STRUCTURE) {
                        List<PDAnnotation> annots = new ArrayList<>(page.getAnnotations());
                        java.util.Comparator<PDAnnotation> top = java.util.Comparator.comparingDouble(
                                a -> a.getRectangle() == null ? 0 : -Math.round(a.getRectangle().getUpperRightY() / 6));
                        java.util.Comparator<PDAnnotation> left = java.util.Comparator.comparingDouble(
                                a -> a.getRectangle() == null ? 0 : Math.round(a.getRectangle().getLowerLeftX() / 6));
                        annots.sort(order == TabOrder.ROWS ? top.thenComparing(left) : left.thenComparing(top));
                        page.setAnnotations(annots);
                    }
                }
                s.formsChanged(-1);
            }

            @Override
            public void undo(PdfSession s) {
                for (Object[] o : old) {
                    var d = (org.apache.pdfbox.cos.COSDictionary) o[0];
                    restore(d, COSName.getPDFName("Tabs"), (COSBase) o[1]);
                    restore(d, COSName.ANNOTS, (COSBase) o[2]);
                }
                s.formsChanged(-1);
            }

            private void restore(org.apache.pdfbox.cos.COSDictionary d, COSName k, COSBase v) {
                if (v == null) {
                    d.removeItem(k);
                } else {
                    d.setItem(k, v);
                }
            }
        };
    }
}
