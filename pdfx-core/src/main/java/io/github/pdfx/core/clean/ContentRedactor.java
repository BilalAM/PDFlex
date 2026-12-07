package io.github.pdfx.core.clean;

import io.github.pdfx.core.geom.Box;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.pdfbox.contentstream.PDContentStream;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSFloat;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSNumber;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdfparser.PDFStreamParser;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.pdmodel.graphics.form.PDTransparencyGroup;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.util.Matrix;
import org.apache.pdfbox.util.Vector;

/**
 * Redaction as Acrobat does it: only what lies under a redaction mark is removed from the page content.
 * Characters under a mark are taken out of the text (the rest of the line keeps its place), pictures
 * under a mark get the area blacked out in a new copy of the picture, and a black box is drawn on top.
 * The rest of the page stays text and vector graphics. If the page draws marked content in a way this
 * cannot take apart (text inside embedded graphics, inline images), {@link #redact} returns false and the
 * caller falls back to turning the page into an image.
 */
final class ContentRedactor {

    private ContentRedactor() {
    }

    private record Glyph(int op, int index, Box box) {
    }

    private record ShowState(PDFont font, float size, float charSpacing, float wordSpacing) {
    }

    private record ImageDraw(int op, COSName name, Matrix ctm) {
    }

    /** Finds what the page draws under the marks. */
    private static final class Scanner extends PDFGraphicsStreamEngine {
        final List<Box> marks;
        final List<Integer> operatorTokens = new ArrayList<>();
        final Map<Integer, List<Glyph>> glyphs = new HashMap<>(); // show op ordinal -> its glyphs
        final Map<Integer, ShowState> states = new HashMap<>();
        final List<ImageDraw> images = new ArrayList<>();
        boolean complex;
        int ordinal = -1;
        int depth;
        int currentShow = -1;
        int glyphIndex;
        COSName lastName;

        Scanner(PDPage page, List<Object> tokens, List<Box> marks) {
            super(page);
            this.marks = marks;
            for (int i = 0; i < tokens.size(); i++) {
                if (tokens.get(i) instanceof Operator) {
                    operatorTokens.add(i);
                }
            }
        }

        @Override
        protected void processOperator(Operator operator, List<COSBase> operands) throws IOException {
            boolean top = depth == 0;
            if (top) {
                ordinal++;
            }
            String n = operator.getName();
            boolean show = top && currentShow < 0
                    && ("Tj".equals(n) || "TJ".equals(n) || "'".equals(n) || "\"".equals(n));
            if (show) {
                currentShow = ordinal;
                glyphIndex = 0;
                var ts = getGraphicsState().getTextState();
                states.put(ordinal, new ShowState(ts.getFont(), ts.getFontSize(), ts.getCharacterSpacing(),
                        ts.getWordSpacing()));
            }
            if (top && "Do".equals(n) && !operands.isEmpty() && operands.get(0) instanceof COSName name) {
                lastName = name;
            }
            if (top && "BI".equals(n)) {
                lastName = null;
            }
            try {
                super.processOperator(operator, operands);
            } finally {
                if (show) {
                    currentShow = -1;
                }
            }
        }

        @Override
        protected void showGlyph(Matrix trm, PDFont font, int code, Vector displacement) throws IOException {
            double w = displacement.getX();
            double[][] pts = {{0, -0.22}, {w, -0.22}, {0, 0.9}, {w, 0.9}};
            double minX = Double.MAX_VALUE;
            double minY = Double.MAX_VALUE;
            double maxX = -Double.MAX_VALUE;
            double maxY = -Double.MAX_VALUE;
            for (double[] p : pts) {
                Point2D.Float q = trm.transformPoint((float) p[0], (float) p[1]);
                minX = Math.min(minX, q.x);
                minY = Math.min(minY, q.y);
                maxX = Math.max(maxX, q.x);
                maxY = Math.max(maxY, q.y);
            }
            Box b = new Box(minX, minY, maxX, maxY);
            if (depth == 0 && currentShow >= 0) {
                glyphs.computeIfAbsent(currentShow, k -> new ArrayList<>()).add(new Glyph(currentShow, glyphIndex, b));
                glyphIndex++;
            } else if (hits(b)) {
                complex = true; // text inside an embedded graphic under a mark
            }
            super.showGlyph(trm, font, code, displacement);
        }

        boolean hits(Box b) {
            double area = Math.max(1e-6, b.width() * b.height());
            for (Box m : marks) {
                double ix = Math.min(b.x2(), m.x2()) - Math.max(b.x1(), m.x1());
                double iy = Math.min(b.y2(), m.y2()) - Math.max(b.y1(), m.y1());
                if (ix > 0 && iy > 0 && ix * iy >= area * 0.1) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public void drawImage(PDImage pdImage) {
            Matrix ctm = getGraphicsState().getCurrentTransformationMatrix().clone();
            Box b = unitBox(ctm);
            if (!hits(b) && !touches(b)) {
                return;
            }
            if (depth == 0 && lastName != null && pdImage instanceof PDImageXObject) {
                images.add(new ImageDraw(ordinal, lastName, ctm));
            } else {
                complex = true; // an inline image, or one inside an embedded graphic
            }
        }

        private boolean touches(Box b) {
            for (Box m : marks) {
                if (m.intersects(b)) {
                    return true;
                }
            }
            return false;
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

        // paths are drawn over by the black box; nothing to record
        @Override
        public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {
        }

        @Override
        public void clip(int windingRule) {
        }

        @Override
        public void moveTo(float x, float y) {
        }

        @Override
        public void lineTo(float x, float y) {
        }

        @Override
        public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) {
        }

        @Override
        public Point2D getCurrentPoint() {
            return new Point2D.Float();
        }

        @Override
        public void closePath() {
        }

        @Override
        public void endPath() {
        }

        @Override
        public void strokePath() {
        }

        @Override
        public void fillPath(int windingRule) {
        }

        @Override
        public void fillAndStrokePath(int windingRule) {
        }

        @Override
        public void shadingFill(COSName shadingName) {
        }
    }

    private static Box unitBox(Matrix m) {
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        for (float[] p : new float[][] {{0, 0}, {1, 0}, {0, 1}, {1, 1}}) {
            Point2D.Float q = m.transformPoint(p[0], p[1]);
            minX = Math.min(minX, q.x);
            minY = Math.min(minY, q.y);
            maxX = Math.max(maxX, q.x);
            maxY = Math.max(maxY, q.y);
        }
        return new Box(minX, minY, maxX, maxY);
    }

    private record Edit(int start, int end, List<Object> with) {
    }

    /**
     * Removes what lies under {@code marks} from the page content and draws black boxes over them.
     *
     * @return false if the page must be redacted as an image instead (nothing was changed then)
     */
    static boolean redact(PDDocument doc, PDPage page, List<Box> marks) throws IOException {
        // the page's own copy of its resources: other pages may share them
        io.github.pdfx.core.edit.PageContentSnapshot.begin(page);
        List<Object> tokens = new ArrayList<>(new PDFStreamParser(page).parse());
        Scanner sc = new Scanner(page, tokens, marks);
        try {
            sc.processPage(page);
        } catch (IOException | RuntimeException e) {
            return false;
        }
        if (sc.complex || sc.ordinal + 1 != sc.operatorTokens.size()) {
            return false;
        }
        List<Edit> edits = new ArrayList<>();
        for (Map.Entry<Integer, List<Glyph>> e : sc.glyphs.entrySet()) {
            java.util.BitSet remove = new java.util.BitSet();
            for (Glyph g : e.getValue()) {
                if (sc.hits(g.box())) {
                    remove.set(g.index());
                }
            }
            if (remove.isEmpty()) {
                continue;
            }
            ShowState st = sc.states.get(e.getKey());
            if (st == null || st.font() == null) {
                return false;
            }
            Edit edit = rewriteShow(tokens, sc.operatorTokens.get(e.getKey()), st, remove);
            if (edit == null) {
                return false;
            }
            edits.add(edit);
        }
        PDResources res = page.getResources();
        int n = 1;
        for (ImageDraw d : sc.images) {
            PDImageXObject img;
            try {
                img = (PDImageXObject) res.getXObject(d.name());
            } catch (IOException | RuntimeException ex) {
                return false;
            }
            PDImageXObject blacked = blackOut(doc, img, d.ctm(), marks);
            if (blacked == null) {
                return false;
            }
            COSName name;
            do {
                name = COSName.getPDFName("PXRD" + n++);
            } while (containsName(res, name));
            res.put(name, blacked);
            int ti = sc.operatorTokens.get(d.op());
            edits.add(new Edit(ti - 1, ti - 1, List.of(name)));
        }
        edits.sort((a, b) -> Integer.compare(b.start(), a.start()));
        for (Edit e : edits) {
            for (int k = e.end(); k >= e.start(); k--) {
                tokens.remove(k);
            }
            tokens.addAll(e.start(), e.with());
        }
        // black boxes on top
        List<Object> boxes = new ArrayList<>();
        boxes.add(Operator.getOperator("q"));
        boxes.add(COSFloat.ZERO);
        boxes.add(Operator.getOperator("g"));
        for (Box b : marks) {
            for (double v : new double[] {b.x1(), b.y1(), b.width(), b.height()}) {
                boxes.add(new COSFloat((float) v));
            }
            boxes.add(Operator.getOperator("re"));
        }
        boxes.add(Operator.getOperator("f"));
        boxes.add(Operator.getOperator("Q"));
        io.github.pdfx.core.edit.PageContentSnapshot.writeContent(doc, page, tokens, boxes);
        // the replaced pictures are no longer used on this page
        for (ImageDraw d : sc.images) {
            boolean stillUsed = false;
            for (Object t : tokens) {
                if (d.name().equals(t)) {
                    stillUsed = true;
                    break;
                }
            }
            if (!stillUsed && res.getCOSObject().getCOSDictionary(COSName.XOBJECT) != null) {
                res.getCOSObject().getCOSDictionary(COSName.XOBJECT).removeItem(d.name());
            }
        }
        return true;
    }

    private static boolean containsName(PDResources res, COSName name) {
        for (COSName n : res.getXObjectNames()) {
            if (n.equals(name)) {
                return true;
            }
        }
        return false;
    }

    /** The show operator at token {@code ti} with the glyphs in {@code remove} turned into gaps. */
    private static Edit rewriteShow(List<Object> tokens, int ti, ShowState st, java.util.BitSet remove)
            throws IOException {
        Operator op = (Operator) tokens.get(ti);
        String name = op.getName();
        int operands = "\"".equals(name) ? 3 : 1;
        int first = ti - operands;
        COSBase text = (COSBase) tokens.get(ti - 1);
        List<COSBase> parts = new ArrayList<>();
        if (text instanceof COSArray arr) {
            for (int i = 0; i < arr.size(); i++) {
                parts.add(arr.getObject(i));
            }
        } else {
            parts.add(text);
        }
        PDFont font = st.font();
        float size = st.size() == 0 ? 1 : st.size();
        COSArray out = new COSArray();
        int g = 0;
        for (COSBase part : parts) {
            if (part instanceof COSNumber num) {
                out.add(num);
            } else if (part instanceof COSString str) {
                ByteArrayOutputStream keep = new ByteArrayOutputStream();
                InputStream in = new ByteArrayInputStream(str.getBytes());
                while (in.available() > 0) {
                    int before = in.available();
                    int code = font.readCode(in);
                    int bytes = before - in.available();
                    byte[] raw = java.util.Arrays.copyOfRange(str.getBytes(), str.getBytes().length - before,
                            str.getBytes().length - before + bytes);
                    if (remove.get(g)) {
                        if (keep.size() > 0) {
                            out.add(new COSString(keep.toByteArray()));
                            keep.reset();
                        }
                        float adv = font.getDisplacement(code).getX() * 1000f + st.charSpacing() * 1000f / size;
                        if (bytes == 1 && code == 32) {
                            adv += st.wordSpacing() * 1000f / size;
                        }
                        out.add(new COSFloat(-adv));
                    } else {
                        keep.write(raw);
                    }
                    g++;
                }
                if (keep.size() > 0) {
                    out.add(new COSString(keep.toByteArray()));
                }
            } else {
                return null;
            }
        }
        List<Object> replacement = new ArrayList<>();
        if ("\"".equals(name)) {
            replacement.add(tokens.get(first));
            replacement.add(Operator.getOperator("Tw"));
            replacement.add(tokens.get(first + 1));
            replacement.add(Operator.getOperator("Tc"));
            replacement.add(Operator.getOperator("T*"));
        } else if ("'".equals(name)) {
            replacement.add(Operator.getOperator("T*"));
        }
        replacement.add(out);
        replacement.add(Operator.getOperator("TJ"));
        return new Edit(first, ti, replacement);
    }

    /** A copy of the picture with the marked areas black (in the picture's own pixels). */
    private static PDImageXObject blackOut(PDDocument doc, PDImageXObject img, Matrix ctm, List<Box> marks) {
        try {
            BufferedImage src = img.getImage();
            BufferedImage copy = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = copy.createGraphics();
            g.drawImage(src, 0, 0, null);
            g.setColor(Color.BLACK);
            java.awt.geom.AffineTransform toPage = ctm.createAffineTransform();
            java.awt.geom.AffineTransform toUnit = toPage.createInverse();
            for (Box m : marks) {
                java.awt.geom.Path2D.Double p = new java.awt.geom.Path2D.Double();
                double[][] corners = {{m.x1(), m.y1()}, {m.x2(), m.y1()}, {m.x2(), m.y2()}, {m.x1(), m.y2()}};
                for (int i = 0; i < 4; i++) {
                    Point2D q = toUnit.transform(new Point2D.Double(corners[i][0], corners[i][1]), null);
                    double px = q.getX() * src.getWidth();
                    double py = (1 - q.getY()) * src.getHeight();
                    if (i == 0) {
                        p.moveTo(px, py);
                    } else {
                        p.lineTo(px, py);
                    }
                }
                p.closePath();
                g.fill(p);
                g.draw(p);
            }
            g.dispose();
            return LosslessFactory.createFromImage(doc, copy);
        } catch (IOException | RuntimeException | java.awt.geom.NoninvertibleTransformException e) {
            return null;
        }
    }
}
