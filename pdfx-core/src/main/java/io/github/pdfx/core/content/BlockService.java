package io.github.pdfx.core.content;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.edit.PageContentSnapshot;
import io.github.pdfx.core.edit.TextEditService;
import io.github.pdfx.core.undo.Command;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import io.github.pdfx.core.geom.Box;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSFloat;
import org.apache.pdfbox.cos.COSInteger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdfparser.PDFStreamParser;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState;

/**
 * Creates and edits PDFx content blocks (text, shapes, images) in page content. Every change is an
 * undoable command that snapshots the page's content and resources. Worker-only.
 */
public final class BlockService {

    static final COSName TAG = COSName.getPDFName("PDFxBlock");
    private static final COSName DATA = COSName.getPDFName("Data");
    /** Resource names PDFx gives its fonts, images and graphics states (so unused ones can be removed). */
    private static final String PREFIX = "PX";

    /** A block found in the page content and the token range it occupies. */
    public record Found(Block block, int start, int end) {
    }

    private BlockService() {
    }

    public static String newId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    // ------------------------------------------------------------------ reading

    /** The blocks on a page, in drawing order. */
    public static List<Block> blocks(PdfSession s, int pageIndex) throws IOException {
        List<Block> out = new ArrayList<>();
        for (Found f : find(new PDFStreamParser(s.page(pageIndex)).parse())) {
            out.add(f.block());
        }
        return out;
    }

    static List<Found> find(List<Object> tokens) {
        List<Found> out = new ArrayList<>();
        for (int i = 2; i < tokens.size(); i++) {
            if (tokens.get(i) instanceof Operator op && "BDC".equals(op.getName())
                    && TAG.equals(tokens.get(i - 2)) && tokens.get(i - 1) instanceof COSDictionary props
                    && props.getDictionaryObject(DATA) instanceof COSString data) {
                int end = matchingEmc(tokens, i);
                if (end < 0) {
                    continue;
                }
                try {
                    out.add(new Found(Block.fromJson(data.getString()), i - 2, end));
                } catch (RuntimeException e) {
                    // damaged block data: leave it as ordinary content
                }
                i = end;
            }
        }
        return out;
    }

    private static int matchingEmc(List<Object> tokens, int bdc) {
        int depth = 0;
        for (int k = bdc; k < tokens.size(); k++) {
            if (tokens.get(k) instanceof Operator op) {
                switch (op.getName()) {
                    case "BDC", "BMC" -> depth++;
                    case "EMC" -> {
                        if (--depth == 0) {
                            return k;
                        }
                    }
                    default -> {
                        // not marked content
                    }
                }
            }
        }
        return -1;
    }

    /** Marks the tokens that belong to PDFx blocks (their content is edited as a block). */
    public static boolean[] insideBlocks(List<Object> tokens) {
        boolean[] in = new boolean[tokens.size()];
        for (Found f : find(tokens)) {
            for (int k = f.start(); k <= f.end() && k < in.length; k++) {
                in[k] = true;
            }
        }
        return in;
    }

    // ------------------------------------------------------------------ commands

    /** Adds a block on top of the page content. */
    public static Command add(int pageIndex, Block block) {
        return edit(pageIndex, "Add " + label(block), (doc, page, tokens) -> {
            List<Object> out = new ArrayList<>(tokens);
            return new Edit(out, write(doc, page, block));
        });
    }

    /** Adds an image (PNG/JPEG/... bytes) as page content in the given block geometry. */
    public static Command addImage(int pageIndex, Block geometry, byte[] imageBytes) {
        return edit(pageIndex, "Add Image", (doc, page, tokens) -> {
            PDImageXObject img = PDImageXObject.createFromByteArray(doc, imageBytes, "image");
            PDResources res = resources(page);
            COSName name = unique(res.getXObjectNames(), PREFIX + "Im");
            res.put(name, img);
            Block b = Block.image(geometry.id(), geometry.x(), geometry.y(), geometry.width(), geometry.height(),
                    geometry.rotation(), name.getName());
            return new Edit(new ArrayList<>(tokens), write(doc, page, b));
        });
    }

    /** Replaces block {@code id} (same place in the drawing order). */
    public static Command update(int pageIndex, String id, Block changed) {
        return edit(pageIndex, "Edit " + label(changed), (doc, page, tokens) -> {
            Found f = require(tokens, id);
            List<Object> out = new ArrayList<>(tokens.subList(0, f.start()));
            out.addAll(write(doc, page, changed));
            out.addAll(tokens.subList(f.end() + 1, tokens.size()));
            return new Edit(out, null);
        });
    }

    public static Command delete(int pageIndex, String id) {
        return edit(pageIndex, "Delete Content", (doc, page, tokens) -> {
            Found f = require(tokens, id);
            List<Object> out = new ArrayList<>(tokens.subList(0, f.start()));
            out.addAll(tokens.subList(f.end() + 1, tokens.size()));
            return new Edit(out, null);
        });
    }

    /** Moves a block to the front (drawn last) or to the back (drawn first). */
    public static Command arrange(int pageIndex, String id, boolean front) {
        return edit(pageIndex, front ? "Bring to Front" : "Send to Back", (doc, page, tokens) -> {
            Found f = require(tokens, id);
            List<Object> range = new ArrayList<>(tokens.subList(f.start(), f.end() + 1));
            List<Object> rest = new ArrayList<>(tokens.subList(0, f.start()));
            rest.addAll(tokens.subList(f.end() + 1, tokens.size()));
            if (front) {
                return new Edit(rest, range);
            }
            // the back: before everything else, isolated so that it does not inherit the content's state
            List<Object> out = new ArrayList<>(range);
            out.add(Operator.getOperator("q"));
            out.addAll(rest);
            out.add(Operator.getOperator("Q"));
            return new Edit(out, null);
        });
    }

    private static String label(Block b) {
        return switch (b.kind()) {
            case TEXT -> "Text";
            case SHAPE -> "Shape";
            case IMAGE -> "Image";
        };
    }

    private static Found require(List<Object> tokens, String id) {
        for (Found f : find(tokens)) {
            if (f.block().id().equals(id)) {
                return f;
            }
        }
        throw new IllegalStateException("The content was changed; please try again");
    }

    private record Edit(List<Object> tokens, List<Object> appended) {
    }

    @FunctionalInterface
    private interface Change {
        Edit apply(PDDocument doc, PDPage page, List<Object> tokens) throws IOException;
    }

    private static Command edit(int pageIndex, String name, Change change) {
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
                snapshot = PageContentSnapshot.begin(page);
                try {
                    List<Object> tokens = new PDFStreamParser(page).parse();
                    Edit e = change.apply(doc, page, tokens);
                    PageContentSnapshot.writeContent(doc, page, e.tokens(), e.appended());
                    removeUnused(page, e);
                } catch (IOException | RuntimeException ex) {
                    snapshot.restore();
                    throw ex;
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

    // ------------------------------------------------------------------ writing

    private static PDResources resources(PDPage page) {
        PDResources res = page.getResources();
        if (res == null) {
            res = new PDResources();
            page.setResources(res);
        }
        return res;
    }

    private static COSName unique(Iterable<COSName> existing, String base) {
        Set<String> taken = new HashSet<>();
        existing.forEach(n -> taken.add(n.getName()));
        int i = 1;
        while (taken.contains(base + i)) {
            i++;
        }
        return COSName.getPDFName(base + i);
    }

    /** The content operators of a block, wrapped in its marked-content sequence. */
    public static List<Object> write(PDDocument doc, PDPage page, Block block) throws IOException {
        List<Object> t = new ArrayList<>();
        Block stored = block;
        List<Object> body = new ArrayList<>();
        switch (block.kind()) {
            case TEXT -> {
                DocumentFonts.scanAll(doc);
                Fonts faces = Fonts.of(doc);
                TextLayout.Result r = TextLayout.layout(block.paragraphs(), block.width(), faces);
                stored = block.withHeight(r.height());
                Map<Face, Object[]> used = new java.util.IdentityHashMap<>(); // face -> {PDFont, COSName}
                text(doc, page, body, block, r, used);
                for (Object[] fu : used.values()) {
                    TextEditService.finishSubset(doc, (PDFont) fu[0]);
                }
            }
            case SHAPE -> shape(body, page, block.shape());
            case IMAGE -> {
                double[] m = BlockGeometry.matrix(block.rotation(), block.x(), block.y());
                body.add(op("q"));
                nums(body, m);
                body.add(op("cm"));
                nums(body, block.width(), 0, 0, block.height(), 0, -block.height());
                body.add(op("cm"));
                body.add(COSName.getPDFName(block.imageName()));
                body.add(op("Do"));
                body.add(op("Q"));
            }
        }
        if (Math.abs(stored.angle()) > 1e-9) {
            // turned about the centre of the block
            Box c = stored.baseBounds();
            double cx = (c.x1() + c.x2()) / 2;
            double cy = (c.y1() + c.y2()) / 2;
            double a = Math.toRadians(stored.angle());
            double cos = Math.cos(a);
            double sin = Math.sin(a);
            List<Object> turned = new ArrayList<>();
            turned.add(op("q"));
            nums(turned, cos, sin, -sin, cos, cx - cos * cx + sin * cy, cy - sin * cx - cos * cy);
            turned.add(op("cm"));
            turned.addAll(body);
            turned.add(op("Q"));
            body = turned;
        }
        COSDictionary props = new COSDictionary();
        props.setItem(DATA, new COSString(stored.toJson()));
        t.add(TAG);
        t.add(props);
        t.add(op("BDC"));
        t.addAll(body);
        t.add(op("EMC"));
        return t;
    }

    /** The PDF font of a face, added to the page resources under a PDFx name (once per write). */
    private static Object[] pdf(PDDocument doc, PDPage page, Map<Face, Object[]> used, Face face) throws IOException {
        Object[] fu = used.get(face);
        if (fu != null) {
            return fu;
        }
        PDFont f;
        try {
            f = face.pdfFont(doc);
        } catch (IOException | RuntimeException e) {
            face = StandardFace.of("sans", face.bold(), face.italic());
            f = face.pdfFont(doc);
        }
        PDResources res = resources(page);
        COSName name = null;
        if (face instanceof DocFace) {
            // the document's own font: reuse its resource name on this page if it has one
            var fonts = res.getCOSObject().getCOSDictionary(COSName.FONT);
            if (fonts != null) {
                for (COSName n : fonts.keySet()) {
                    if (fonts.getDictionaryObject(n) == f.getCOSObject()) {
                        name = n;
                        break;
                    }
                }
            }
        }
        if (name == null) {
            name = unique(res.getFontNames(), PREFIX + "F");
            res.put(name, f);
        }
        fu = new Object[] {f, name};
        used.put(face, fu);
        return fu;
    }

    private static void text(PDDocument doc, PDPage page, List<Object> t, Block block, TextLayout.Result r,
                             Map<Face, Object[]> used) throws IOException {
        double[] m = BlockGeometry.matrix(block.rotation(), block.x(), block.y());
        t.add(op("q"));
        nums(t, m);
        t.add(op("cm"));
        t.add(op("BT"));
        // explicit text state: the page content may leave any of these set
        for (String o : new String[] {"Tc", "Tw", "Ts", "Tr"}) {
            t.add(COSInteger.ZERO);
            t.add(op(o));
        }
        t.add(COSInteger.get(100));
        t.add(op("Tz"));
        List<double[]> rules = new ArrayList<>(); // x1, y, x2, width, r, g, b
        String[] state = {null}; // font + size + colour in effect
        for (TextLayout.Line line : r.lines()) {
            Paragraph p = block.paragraphs().get(line.paragraph());
            if (line.marker() != null && line.markerFace() != null) {
                Object[] fu = pdf(doc, page, used, line.markerFace());
                boolean fb = select(t, p.style(), line.markerFace(), (COSName) fu[1], state);
                show(t, line.markerFace(), (PDFont) fu[0], line.marker(), line.markerX(), -line.baseline(), p.style());
                endFakeBold(t, fb, state);
            }
            for (TextLayout.Word w : line.words()) {
                TextStyle st = w.style();
                Object[] fu = pdf(doc, page, used, w.face());
                boolean fb = select(t, st, w.face(), (COSName) fu[1], state);
                show(t, w.face(), (PDFont) fu[0], w.text(), w.x(), -line.baseline(), st);
                endFakeBold(t, fb, state);
                String visible = w.text().strip();
                if ((st.underline() || st.strike()) && !visible.isEmpty()) {
                    double x1 = w.x();
                    double x2 = w.x() + w.width();
                    if (st.underline()) {
                        rules.add(new double[] {x1, -line.baseline() - st.size() * 0.12, x2, st.size() * 0.06,
                            st.rgb()[0], st.rgb()[1], st.rgb()[2]});
                    }
                    if (st.strike()) {
                        rules.add(new double[] {x1, -line.baseline() + st.size() * 0.28, x2, st.size() * 0.06,
                            st.rgb()[0], st.rgb()[1], st.rgb()[2]});
                    }
                }
            }
        }
        t.add(op("ET"));
        // underlines of neighbouring words joined into one line
        List<double[]> joined = new ArrayList<>();
        for (double[] rl : rules) {
            double[] last = joined.isEmpty() ? null : joined.get(joined.size() - 1);
            if (last != null && Math.abs(last[1] - rl[1]) < 0.01 && rl[0] - last[2] < rl[3] * 12 + 4
                    && rl[0] >= last[0] && last[4] == rl[4] && last[5] == rl[5] && last[6] == rl[6]) {
                last[2] = Math.max(last[2], rl[2]);
            } else {
                joined.add(rl.clone());
            }
        }
        for (double[] rl : joined) {
            nums(t, rl[4], rl[5], rl[6]);
            t.add(op("RG"));
            nums(t, rl[3]);
            t.add(op("w"));
            t.add(new COSArray());
            t.add(COSInteger.ZERO);
            t.add(op("d"));
            nums(t, rl[0], rl[1]);
            t.add(op("m"));
            nums(t, rl[2], rl[1]);
            t.add(op("l"));
            t.add(op("S"));
        }
        t.add(op("Q"));
    }

    private static void endFakeBold(List<Object> t, boolean fakeBold, String[] state) {
        if (fakeBold) {
            t.add(COSInteger.ZERO);
            t.add(op("Tr"));
            state[0] = null;
        }
    }

    /**
     * Sets font, size and colour for a style if they are not in effect already.
     *
     * @return true if the text is made bold by stroking (the font has no bold); reset Tr afterwards
     */
    private static boolean select(List<Object> t, TextStyle st, Face face, COSName name, String[] state) {
        boolean fakeBold = st.bold() && !face.bold();
        String s = name.getName() + "|" + st.size() + "|" + java.util.Arrays.toString(st.rgb()) + "|" + st.rise();
        if (!fakeBold && s.equals(state[0])) {
            return false;
        }
        t.add(name);
        t.add(new COSFloat((float) st.size()));
        t.add(op("Tf"));
        nums(t, st.rgb()[0], st.rgb()[1], st.rgb()[2]);
        t.add(op("rg"));
        nums(t, st.rise());
        t.add(op("Ts"));
        state[0] = s;
        if (fakeBold) {
            nums(t, st.rgb()[0], st.rgb()[1], st.rgb()[2]);
            t.add(op("RG"));
            t.add(new COSFloat((float) (st.size() * 0.03)));
            t.add(op("w"));
            t.add(COSInteger.get(2));
            t.add(op("Tr"));
        }
        return fakeBold;
    }

    private static void show(List<Object> t, Face face, PDFont font, String text, double x, double y, TextStyle st)
            throws IOException {
        if (text.isEmpty()) {
            return;
        }
        // no italic font: slant the text (as word processors do)
        boolean fakeItalic = st.italic() && !face.italic();
        nums(t, 1, 0, fakeItalic ? 0.2 : 0, 1, x, y);
        t.add(op("Tm"));
        byte[] encoded;
        try {
            encoded = face.encode(font, text);
        } catch (IOException | IllegalArgumentException e) {
            StringBuilder safe = new StringBuilder();
            text.codePoints().forEach(cp -> safe.append(face.canShow(cp) ? new String(Character.toChars(cp)) : "?"));
            text = safe.toString();
            encoded = face.encode(font, text);
        }
        if (face.subsets() && font.willBeSubset()) {
            text.codePoints().forEach(font::addToSubset);
        }
        t.add(new COSString(encoded));
        t.add(op("Tj"));
    }

    private static void shape(List<Object> t, PDPage page, Block.Shape s) throws IOException {
        t.add(op("q"));
        if (s.opacity() < 0.999) {
            PDExtendedGraphicsState gs = new PDExtendedGraphicsState();
            gs.setStrokingAlphaConstant((float) s.opacity());
            gs.setNonStrokingAlphaConstant((float) s.opacity());
            PDResources res = resources(page);
            COSName name = unique(res.getExtGStateNames(), PREFIX + "GS");
            res.put(name, gs);
            t.add(name);
            t.add(op("gs"));
        }
        float[] stroke = s.stroke();
        if (stroke != null) {
            nums(t, stroke[0], stroke[1], stroke[2]);
            t.add(op("RG"));
        }
        if (s.fill() != null) {
            nums(t, s.fill()[0], s.fill()[1], s.fill()[2]);
            t.add(op("rg"));
        }
        nums(t, s.lineWidth());
        t.add(op("w"));
        COSArray dash = new COSArray();
        if (s.dashed()) {
            dash.add(new COSFloat((float) (s.lineWidth() * 3)));
            dash.add(new COSFloat((float) (s.lineWidth() * 2)));
        }
        t.add(dash);
        t.add(COSInteger.ZERO);
        t.add(op("d"));
        t.add(COSInteger.ONE);
        t.add(op("J")); // round caps
        String paint = stroke != null && s.fill() != null ? "B" : s.fill() != null ? "f" : "S";
        double x = Math.min(s.x1(), s.x2());
        double y = Math.min(s.y1(), s.y2());
        double w = Math.abs(s.x2() - s.x1());
        double h = Math.abs(s.y2() - s.y1());
        switch (s.type()) {
            case LINE, ARROW -> {
                nums(t, s.x1(), s.y1());
                t.add(op("m"));
                nums(t, s.x2(), s.y2());
                t.add(op("l"));
                t.add(op("S"));
                if (s.type() == Block.Shape.Type.ARROW && stroke != null) {
                    double ang = Math.atan2(s.y2() - s.y1(), s.x2() - s.x1());
                    double len = Math.max(8, s.lineWidth() * 5);
                    double[] a = {s.x2() - len * Math.cos(ang - 0.45), s.y2() - len * Math.sin(ang - 0.45)};
                    double[] b = {s.x2() - len * Math.cos(ang + 0.45), s.y2() - len * Math.sin(ang + 0.45)};
                    nums(t, stroke[0], stroke[1], stroke[2]);
                    t.add(op("rg"));
                    nums(t, s.x2(), s.y2());
                    t.add(op("m"));
                    nums(t, a[0], a[1]);
                    t.add(op("l"));
                    nums(t, b[0], b[1]);
                    t.add(op("l"));
                    t.add(op("h"));
                    t.add(op("f"));
                }
            }
            case RECTANGLE -> {
                nums(t, x, y, w, h);
                t.add(op("re"));
                t.add(op(paint));
            }
            case ELLIPSE -> {
                double k = 0.5523;
                double cx = x + w / 2;
                double cy = y + h / 2;
                double rx = w / 2;
                double ry = h / 2;
                nums(t, cx + rx, cy);
                t.add(op("m"));
                nums(t, cx + rx, cy + k * ry, cx + k * rx, cy + ry, cx, cy + ry);
                t.add(op("c"));
                nums(t, cx - k * rx, cy + ry, cx - rx, cy + k * ry, cx - rx, cy);
                t.add(op("c"));
                nums(t, cx - rx, cy - k * ry, cx - k * rx, cy - ry, cx, cy - ry);
                t.add(op("c"));
                nums(t, cx + k * rx, cy - ry, cx + rx, cy - k * ry, cx + rx, cy);
                t.add(op("c"));
                t.add(op("h"));
                t.add(op(paint));
            }
        }
        t.add(op("Q"));
    }

    private static Operator op(String name) {
        return Operator.getOperator(name);
    }

    private static void nums(List<Object> t, double... v) {
        for (double d : v) {
            t.add(new COSFloat((float) d));
        }
    }

    private static void nums(List<Object> t, float... v) {
        for (float d : v) {
            t.add(new COSFloat(d));
        }
    }

    /** Removes PDFx-named resources that the page content no longer uses (after a page design change). */
    static void removeUnused(PDPage page) {
        try {
            removeUnused(page, new Edit(new PDFStreamParser(page).parse(), List.of()));
        } catch (IOException | RuntimeException ignored) {
            // keep them
        }
    }

    /** Removes PDFx-named fonts, images and graphics states that no content refers to any more. */
    private static void removeUnused(PDPage page, Edit e) {
        Set<String> used = new HashSet<>();
        for (List<Object> list : new List[] {e.tokens(), e.appended() == null ? List.of() : e.appended()}) {
            for (Object o : list) {
                if (o instanceof COSName n && n.getName().startsWith(PREFIX)) {
                    used.add(n.getName());
                }
            }
        }
        PDResources res = page.getResources();
        if (res == null) {
            return;
        }
        for (COSName kind : List.of(COSName.FONT, COSName.XOBJECT, COSName.EXT_G_STATE)) {
            if (res.getCOSObject().getDictionaryObject(kind) instanceof COSDictionary d) {
                for (COSName n : new ArrayList<>(d.keySet())) {
                    if (n.getName().startsWith(PREFIX) && !used.contains(n.getName())) {
                        d.removeItem(n);
                    }
                }
            }
        }
    }

}
