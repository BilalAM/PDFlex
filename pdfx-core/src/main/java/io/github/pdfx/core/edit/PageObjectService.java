package io.github.pdfx.core.edit;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.geom.Box;
import io.github.pdfx.core.undo.Command;
import java.awt.geom.AffineTransform;
import java.awt.geom.NoninvertibleTransformException;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSFloat;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSNumber;
import org.apache.pdfbox.pdfparser.PDFStreamParser;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;

/**
 * Images and graphic blocks (image XObjects, inline images, form XObjects) drawn directly by the page
 * content. They can be moved or deleted; the image data itself is never modified, only where it is
 * placed. Worker-only.
 */
public final class PageObjectService {

    public enum Kind { IMAGE, INLINE_IMAGE, GRAPHIC }

    /** @param index position among the page's movable objects (content order) */
    public record PageObject(int index, Kind kind, Box bounds, String name) {
    }

    private record Found(PageObject object, int firstToken, int lastToken, AffineTransform ctm) {
    }

    private PageObjectService() {
    }

    public static List<PageObject> objects(PdfSession s, int pageIndex) throws IOException {
        PDPage page = s.document().getPage(pageIndex);
        List<PageObject> out = new ArrayList<>();
        for (Found f : scan(page, new PDFStreamParser(page).parse())) {
            out.add(f.object());
        }
        return out;
    }

    /**
     * Walks the page-level content (not inside forms) tracking the CTM through q/Q/cm and records every
     * image / form drawn with Do and every inline image.
     */
    private static List<Found> scan(PDPage page, List<Object> tokens) throws IOException {
        List<Found> out = new ArrayList<>();
        PDResources res = page.getResources();
        PDRectangle crop = page.getCropBox();
        double pageArea = crop.getWidth() * crop.getHeight();
        Deque<AffineTransform> stack = new ArrayDeque<>();
        Deque<Integer> qStack = new ArrayDeque<>();
        AffineTransform ctm = new AffineTransform();
        int[] match = matchSaveRestore(tokens);
        boolean[] inBlock = io.github.pdfx.core.content.BlockService.insideBlocks(tokens);
        for (int i = 0; i < tokens.size(); i++) {
            if (!(tokens.get(i) instanceof Operator op)) {
                continue;
            }
            if (inBlock[i] && ("Do".equals(op.getName()) || "BI".equals(op.getName()))) {
                continue; // images of PDFx blocks are edited as blocks
            }
            switch (op.getName()) {
                case "q" -> {
                    stack.push(new AffineTransform(ctm));
                    qStack.push(i);
                }
                case "Q" -> {
                    if (!stack.isEmpty()) {
                        ctm = stack.pop();
                        qStack.pop();
                    }
                }
                case "cm" -> {
                    if (i >= 6) {
                        double[] m = new double[6];
                        boolean ok = true;
                        for (int k = 0; k < 6; k++) {
                            if (tokens.get(i - 6 + k) instanceof COSNumber n) {
                                m[k] = n.floatValue();
                            } else {
                                ok = false;
                            }
                        }
                        if (ok) {
                            AffineTransform cm = new AffineTransform(m[0], m[1], m[2], m[3], m[4], m[5]);
                            AffineTransform next = new AffineTransform(ctm);
                            next.concatenate(cm);
                            ctm = next;
                        }
                    }
                }
                case "Do" -> {
                    if (i >= 1 && tokens.get(i - 1) instanceof COSName name && res != null) {
                        PDXObject x = res.getXObject(name);
                        Kind kind = null;
                        double[] unit = null;
                        if (x instanceof PDImageXObject) {
                            kind = Kind.IMAGE;
                            unit = new double[] {0, 0, 1, 0, 1, 1, 0, 1};
                        } else if (x instanceof PDFormXObject form && form.getBBox() != null) {
                            kind = Kind.GRAPHIC;
                            PDRectangle b = form.getBBox();
                            AffineTransform fm = form.getMatrix().createAffineTransform();
                            double[] pts = {b.getLowerLeftX(), b.getLowerLeftY(), b.getUpperRightX(), b.getLowerLeftY(),
                                b.getUpperRightX(), b.getUpperRightY(), b.getLowerLeftX(), b.getUpperRightY()};
                            fm.transform(pts, 0, pts, 0, 4);
                            unit = pts;
                        }
                        if (kind != null) {
                            Box box = transformBox(ctm, unit);
                            // full-page backgrounds are not offered for dragging
                            if (box.width() * box.height() < pageArea * 0.85) {
                                out.add(group(new PageObject(out.size(), kind, box, name.getName()), i - 1, i, ctm,
                                        tokens, qStack, stack, match));
                            }
                        }
                    }
                }
                case "BI" -> {
                    Box box = transformBox(ctm, new double[] {0, 0, 1, 0, 1, 1, 0, 1});
                    out.add(group(new PageObject(out.size(), Kind.INLINE_IMAGE, box, "inline"), i, i, ctm, tokens,
                            qStack, stack, match));
                }
                default -> {
                    // other operators do not affect placement of XObjects at page level
                }
            }
        }
        return out;
    }

    /**
     * If the object's group starts with "q a b c d e f cm" whose block contains only that cm and the
     * original group (the wrapper written by a previous move), returns that matrix.
     */
    private static AffineTransform wrapperMatrix(List<Object> tokens, Found f) {
        int q = f.firstToken();
        if (q + 8 > tokens.size() || !(tokens.get(q) instanceof Operator op0) || !"q".equals(op0.getName())
                || !(tokens.get(q + 7) instanceof Operator op7) || !"cm".equals(op7.getName())
                || !(tokens.get(q + 8) instanceof Operator op8) || !"q".equals(op8.getName())) {
            return null;
        }
        double[] v = new double[6];
        for (int k = 0; k < 6; k++) {
            if (!(tokens.get(q + 1 + k) instanceof COSNumber n)) {
                return null;
            }
            v[k] = n.floatValue();
        }
        return new AffineTransform(v[0], v[1], v[2], v[3], v[4], v[5]);
    }

    /** Operators that put marks on the page. */
    private static final java.util.Set<String> PAINT = java.util.Set.of("S", "s", "f", "F", "f*", "B", "B*", "b",
            "b*", "sh", "Tj", "TJ", "'", "\"", "Do", "BI");

    /** For every q token index, the index of its matching Q (or -1). */
    private static int[] matchSaveRestore(List<Object> tokens) {
        int[] match = new int[tokens.size()];
        java.util.Arrays.fill(match, -1);
        Deque<Integer> open = new ArrayDeque<>();
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.get(i) instanceof Operator op) {
                if ("q".equals(op.getName())) {
                    open.push(i);
                } else if ("Q".equals(op.getName()) && !open.isEmpty()) {
                    match[open.pop()] = i;
                }
            }
        }
        return match;
    }

    /**
     * Widens the object to the outermost enclosing q...Q block that draws nothing else, so that its clip
     * path, transparency and transforms move together with it (otherwise a moved image can end up
     * outside its own clipping rectangle and disappear).
     */
    private static Found group(PageObject object, int first, int last, AffineTransform ctm, List<Object> tokens,
                               Deque<Integer> qStack, Deque<AffineTransform> ctmStack, int[] match) {
        int bestFirst = first;
        int bestLast = last;
        AffineTransform bestCtm = new AffineTransform(ctm);
        java.util.Iterator<Integer> qs = qStack.iterator();          // innermost first
        java.util.Iterator<AffineTransform> cs = ctmStack.iterator();
        while (qs.hasNext() && cs.hasNext()) {
            int q = qs.next();
            AffineTransform before = cs.next();
            int end = match[q];
            if (end < 0 || !onlyThisObject(tokens, q, end, first, last)) {
                break;
            }
            bestFirst = q;
            bestLast = end;
            bestCtm = new AffineTransform(before);
        }
        return new Found(object, bestFirst, bestLast, bestCtm);
    }

    private static boolean onlyThisObject(List<Object> tokens, int from, int to, int objFirst, int objLast) {
        for (int k = from; k <= to; k++) {
            if (k >= objFirst && k <= objLast) {
                continue;
            }
            if (tokens.get(k) instanceof Operator op && PAINT.contains(op.getName())) {
                return false;
            }
        }
        return true;
    }

    private static Box transformBox(AffineTransform ctm, double[] pts) {
        double[] t = new double[pts.length];
        ctm.transform(pts, 0, t, 0, pts.length / 2);
        return Box.ofPoints(t);
    }

    /** Moves object {@code index} by (dx, dy) in PDF user space. */
    public static Command move(int pageIndex, int index, Box expectedBounds, double dx, double dy) {
        return edit(pageIndex, index, expectedBounds, "Move Image", (tokens, f) -> {
            AffineTransform inv;
            try {
                inv = f.ctm().createInverse();
            } catch (NoninvertibleTransformException e) {
                throw new IOException("This object cannot be moved", e);
            }
            // cm M with  CTM * M = T * CTM  (column-vector form)  =>  M = CTM^-1 * T * CTM
            AffineTransform m = new AffineTransform(inv);
            m.concatenate(AffineTransform.getTranslateInstance(dx, dy));
            m.concatenate(f.ctm());
            AffineTransform existing = wrapperMatrix(tokens, f);
            if (existing != null) {
                // moved before: fold the new translation into the existing wrapper instead of nesting again
                m.concatenate(existing);
                double[] v = {m.getScaleX(), m.getShearY(), m.getShearX(), m.getScaleY(), m.getTranslateX(),
                    m.getTranslateY()};
                for (int k = 0; k < 6; k++) {
                    tokens.set(f.firstToken() + 1 + k, new COSFloat((float) v[k]));
                }
                return;
            }
            List<Object> before = new ArrayList<>();
            before.add(Operator.getOperator("q"));
            for (double v : new double[] {m.getScaleX(), m.getShearY(), m.getShearX(), m.getScaleY(),
                m.getTranslateX(), m.getTranslateY()}) {
                before.add(new COSFloat((float) v));
            }
            before.add(Operator.getOperator("cm"));
            tokens.add(f.lastToken() + 1, Operator.getOperator("Q"));
            tokens.addAll(f.firstToken(), before);
        });
    }

    public static Command delete(int pageIndex, int index, Box expectedBounds) {
        return edit(pageIndex, index, expectedBounds, "Delete Image", (tokens, f) -> {
            for (int k = f.lastToken(); k >= f.firstToken(); k--) {
                tokens.remove(k);
            }
        });
    }

    @FunctionalInterface
    private interface TokenEdit {
        void apply(List<Object> tokens, Found target) throws IOException;
    }

    private static Command edit(int pageIndex, int index, Box expectedBounds, String name, TokenEdit change) {
        return new Command() {
            private PageContentSnapshot snapshot;

            @Override
            public String name() {
                return name;
            }

            @Override
            public void execute(PdfSession s) throws IOException {
                PDDocument doc = s.document();
                PDPage page = doc.getPage(pageIndex);
                List<Object> tokens = new ArrayList<>(new PDFStreamParser(page).parse());
                List<Found> found = scan(page, tokens);
                if (index >= found.size()) {
                    throw new IllegalStateException("The object is no longer on the page");
                }
                Found f = found.get(index);
                if (expectedBounds != null && !close(f.object().bounds(), expectedBounds)) {
                    throw new IllegalStateException("The page changed; please try again");
                }
                snapshot = PageContentSnapshot.begin(page);
                try {
                    change.apply(tokens, f);
                    PageContentSnapshot.writeContent(doc, page, tokens, null);
                } catch (IOException | RuntimeException e) {
                    snapshot.restore();
                    throw e;
                }
                s.pageTextChanged(pageIndex);
            }

            @Override
            public void undo(PdfSession s) {
                snapshot.restore();
                s.pageTextChanged(pageIndex);
            }
        };
    }

    private static boolean close(Box a, Box b) {
        return Math.abs(a.x1() - b.x1()) < 0.5 && Math.abs(a.y1() - b.y1()) < 0.5 && Math.abs(a.x2() - b.x2()) < 0.5
                && Math.abs(a.y2() - b.y2()) < 0.5;
    }
}
