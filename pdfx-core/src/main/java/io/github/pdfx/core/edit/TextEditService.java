package io.github.pdfx.core.edit;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.geom.Box;
import io.github.pdfx.core.text.Glyph;
import io.github.pdfx.core.text.TextExtractor;
import io.github.pdfx.core.undo.Command;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.pdfbox.contentstream.PDContentStream;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSFloat;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSNumber;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdfparser.PDFStreamParser;
import org.apache.pdfbox.pdfwriter.ContentStreamWriter;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.color.PDColor;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.pdmodel.graphics.form.PDTransparencyGroup;
import org.apache.pdfbox.pdmodel.graphics.state.PDTextState;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.apache.pdfbox.util.Matrix;

/**
 * Editing of text that is part of the page content (headings, labels, body text).
 *
 * <p>The page content stream is analysed into <em>runs</em>: text on one line drawn with the same font,
 * size and color, together with the text-showing operators that produced it. Replacing a run rewrites
 * those operators into invisible gaps of identical width (so any text that follows on the same line keeps
 * its position) and draws the new text at the run's baseline with a matching, embedded font. Text inside
 * Form XObjects is reported as not editable. All methods are worker-only.
 */
public final class TextEditService {

    /**
     * An editable piece of text.
     *
     * @param index    position in the page's run list (content order)
     * @param bounds   area in PDF user space
     * @param baseline start of the baseline (PDF user space)
     * @param dir      unit vector along the baseline; {@code up} is perpendicular
     * @param fontSize visual size in user space units
     * @param rgb      fill color
     */
    /**
     * @param renderMode        text render mode (Tr): 0 fill, 1 stroke, 3 invisible (e.g. an OCR layer), ...
     * @param horizontalScaling Tz in percent (100 = normal)
     */
    /**
     * @param xs        for each character of {@code text}: where it starts, measured along {@code dir} from
     *                  {@code baseline}; {@code end} is where the last character ends
     * @param underline characters drawn with an underline (a line the page draws under the text)
     * @param strike    characters with a line through them
     */
    public record TextRun(int index, String text, Box bounds, double[] baseline, double[] dir, double[] up,
                          double fontSize, String fontName, boolean bold, boolean italic, float[] rgb,
                          List<Integer> operators, int renderMode, float horizontalScaling, float[] xs, float end,
                          java.util.BitSet underline, java.util.BitSet strike) {

        public TextRun(int index, String text, Box bounds, double[] baseline, double[] dir, double[] up,
                       double fontSize, String fontName, boolean bold, boolean italic, float[] rgb,
                       List<Integer> operators, int renderMode, float horizontalScaling) {
            this(index, text, bounds, baseline, dir, up, fontSize, fontName, bold, italic, rgb, operators, renderMode,
                    horizontalScaling, new float[text.length()], 0, new java.util.BitSet(), new java.util.BitSet());
        }

        /** Where the run starts and ends along its direction (the page coordinate projected on dir). */
        public double startAlong() {
            return baseline[0] * dir[0] + baseline[1] * dir[1];
        }

        public double endAlong() {
            return startAlong() + end;
        }

        /** The same run with underline / strike marks. */
        TextRun withDecorations(java.util.BitSet u, java.util.BitSet st) {
            return new TextRun(index, text, bounds, baseline, dir, up, fontSize, fontName, bold, italic, rgb, operators,
                    renderMode, horizontalScaling, xs, end, u, st);
        }
    }

    /**
     * Glyphs drawn by one show-text operator plus the exact state needed to redraw it elsewhere.
     *
     * @param start text-to-user-space matrix (Tm x CTM) at the start of the operator
     */
    private record Shown(int opIndex, List<Glyph> glyphs, List<TextPosition> positions, PDFont font, float fontSize,
                         float charSpacing, float wordSpacing, float horizontalScaling, float rise, int renderMode,
                         float[] rgb, double[] baseline, Matrix start, float[] strokeRgb, float lineWidth,
                         Matrix ctm) {
    }

    private TextEditService() {
    }

    // ------------------------------------------------------------------ analysis

    /** Editable text runs of a page in content order. */
    public static List<TextRun> runs(PdfSession s, int pageIndex) throws IOException {
        // the page's fonts can then be reused when its text is edited
        io.github.pdfx.core.content.DocumentFonts.scanPage(s.document(), pageIndex);
        Analysis a = analyse(s.document(), pageIndex);
        return a.runs;
    }

    private static final class Analysis {
        final List<Object> tokens;
        final List<Integer> showTokenIndex = new ArrayList<>(); // show-op number -> token index
        final List<COSName> fontResource = new ArrayList<>(); // show-op number -> /F name in effect
        final List<TextRun> runs = new ArrayList<>();
        final Map<Integer, Shown> shown;
        /** Underlines / strike-throughs and the runs each one belongs to. */
        final Map<Decorations.Line, java.util.Set<Integer>> decorations = new java.util.LinkedHashMap<>();

        /** Token indices inside PDFx blocks (edited as blocks, not as loose runs). */
        final boolean[] inBlock;

        Analysis(List<Object> tokens, Map<Integer, Shown> shown) {
            this.tokens = tokens;
            this.shown = shown;
            this.inBlock = io.github.pdfx.core.content.BlockService.insideBlocks(tokens);
        }
    }

    private static boolean isShow(String op) {
        return "Tj".equals(op) || "TJ".equals(op) || "'".equals(op) || "\"".equals(op);
    }

    private static Analysis analyse(PDDocument doc, int pageIndex) throws IOException {
        PDPage page = doc.getPage(pageIndex);
        List<Object> tokens = new PDFStreamParser(page).parse();
        Recorder rec = new Recorder(page.getCropBox());
        rec.setStartPage(pageIndex + 1);
        rec.setEndPage(pageIndex + 1);
        rec.setSortByPosition(false);
        rec.writeText(doc, Writer.nullWriter());
        Analysis a = new Analysis(tokens, rec.shown);
        // font in effect per show operator (Tf is part of the graphics state: saved/restored by q/Q)
        java.util.Deque<COSName> fontStack = new java.util.ArrayDeque<>();
        COSName font = null;
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.get(i) instanceof Operator op) {
                switch (op.getName()) {
                    case "q" -> fontStack.push(font == null ? COSName.getPDFName("") : font);
                    case "Q" -> {
                        if (!fontStack.isEmpty()) {
                            COSName f = fontStack.pop();
                            font = f.getName().isEmpty() ? null : f;
                        }
                    }
                    case "Tf" -> {
                        if (i >= 2 && tokens.get(i - 2) instanceof COSName n) {
                            font = n;
                        }
                    }
                    default -> {
                        if (isShow(op.getName())) {
                            a.showTokenIndex.add(i);
                            a.fontResource.add(font);
                        }
                    }
                }
            }
        }
        if (a.showTokenIndex.size() != rec.showCount) {
            // the content stream could not be interpreted consistently; refuse to edit rather than corrupt it
            return a;
        }
        buildRuns(a);
        decorate(a, page);
        return a;
    }

    /** Finds the lines drawn under or through the runs (word-processor underlines) and marks the characters. */
    private static void decorate(Analysis a, PDPage page) {
        if (a.runs.isEmpty()) {
            return;
        }
        List<Decorations.Line> lines = Decorations.find(page, a.tokens);
        if (lines.isEmpty()) {
            return;
        }
        for (int ri = 0; ri < a.runs.size(); ri++) {
            TextRun r = a.runs.get(ri);
            if (r.text().isEmpty()) {
                continue;
            }
            java.util.BitSet under = new java.util.BitSet();
            java.util.BitSet strike = new java.util.BitSet();
            double fs = r.fontSize();
            double[] b = r.baseline();
            double[] d = r.dir();
            double[] u = r.up();
            for (Decorations.Line l : lines) {
                double a1 = (l.x1() - b[0]) * d[0] + (l.y1() - b[1]) * d[1];
                double a2 = (l.x2() - b[0]) * d[0] + (l.y2() - b[1]) * d[1];
                double c1 = (l.x1() - b[0]) * u[0] + (l.y1() - b[1]) * u[1];
                double c2 = (l.x2() - b[0]) * u[0] + (l.y2() - b[1]) * u[1];
                if (Math.abs(c1 - c2) > 0.5 || l.thickness() > fs * 0.2) {
                    continue;
                }
                double c = (c1 + c2) / 2;
                boolean isUnder = c <= fs * 0.02 && c >= -fs * 0.45;
                boolean isStrike = c >= fs * 0.15 && c <= fs * 0.5;
                if (!isUnder && !isStrike) {
                    continue;
                }
                double lo = Math.min(a1, a2) - 0.5;
                double hi = Math.max(a1, a2) + 0.5;
                if (hi < r.xs()[0] || lo > r.end()) {
                    continue;
                }
                boolean any = false;
                for (int i = 0; i < r.text().length(); i++) {
                    double next = i + 1 < r.xs().length ? r.xs()[i + 1] : r.end();
                    double mid = (r.xs()[i] + next) / 2;
                    if (mid >= lo && mid <= hi) {
                        (isUnder ? under : strike).set(i);
                        any = true;
                    }
                }
                if (any) {
                    a.decorations.computeIfAbsent(l, k -> new java.util.HashSet<>()).add(ri);
                }
            }
            if (!under.isEmpty() || !strike.isEmpty()) {
                a.runs.set(ri, r.withDecorations(under, strike));
            }
        }
    }

    private static void buildRuns(Analysis a) {
        List<Shown> cur = new ArrayList<>();
        for (int op = 0; op < a.showTokenIndex.size(); op++) {
            Shown sh = a.shown.get(op);
            if (sh == null || sh.glyphs.isEmpty() || a.inBlock[a.showTokenIndex.get(op)]) {
                continue;
            }
            if (!cur.isEmpty() && !continuesRun(cur.get(cur.size() - 1), sh)) {
                addRun(a, cur);
                cur = new ArrayList<>();
            }
            cur.add(sh);
        }
        if (!cur.isEmpty()) {
            addRun(a, cur);
        }
    }

    /** Runs made only of spaces are not offered for editing. */
    private static void addRun(Analysis a, List<Shown> parts) {
        TextRun r = toRun(a.runs.size(), parts);
        if (!r.text().isBlank()) {
            a.runs.add(r);
        }
    }

    private static boolean continuesRun(Shown prev, Shown next) {
        Glyph last = prev.glyphs.get(prev.glyphs.size() - 1);
        Glyph first = next.glyphs.get(0);
        return last.sameLine(first) && fontKey(prev.font).equals(fontKey(next.font))
                && Math.abs(last.fontSize() - first.fontSize()) < 0.5 && sameColor(prev.rgb, next.rgb);
    }

    private static boolean sameColor(float[] a, float[] b) {
        return Math.abs(a[0] - b[0]) < 0.02 && Math.abs(a[1] - b[1]) < 0.02 && Math.abs(a[2] - b[2]) < 0.02;
    }

    private static String fontKey(PDFont f) {
        return f == null || f.getName() == null ? "" : f.getName();
    }

    private static TextRun toRun(int index, List<Shown> parts) {
        StringBuilder text = new StringBuilder();
        List<Double> along = new ArrayList<>(); // absolute position along the direction, per character
        List<Double> alongEnd = new ArrayList<>(); // where each character ends
        Box bounds = null;
        Glyph prev = null;
        Glyph g0 = parts.get(0).glyphs.get(0);
        double dx = g0.dirX();
        double dy = g0.dirY();
        double endAbs = 0;
        List<Integer> ops = new ArrayList<>();
        for (Shown sh : parts) {
            ops.add(sh.opIndex);
            for (int i = 0; i < sh.glyphs.size(); i++) {
                Glyph g = sh.glyphs.get(i);
                String u = sh.positions.get(i).getUnicode();
                if (u == null) {
                    u = "";
                }
                double at = g.ox() * dx + g.oy() * dy;
                if (prev != null && !Character.isWhitespace(u.isEmpty() ? 'x' : u.charAt(0))
                        && (text.isEmpty() || !Character.isWhitespace(text.charAt(text.length() - 1)))) {
                    double gap = prev.along(g.ox(), g.oy()) - prev.width();
                    if (gap > 0.15 * Math.max(prev.fontSize(), g.fontSize())) {
                        text.append(' ');
                        along.add(prev.ox() * dx + prev.oy() * dy + prev.width());
                        alongEnd.add(at);
                    }
                }
                text.append(u);
                for (int k = 0; k < u.length(); k++) {
                    along.add(at + g.width() * k / Math.max(1, u.length()));
                    alongEnd.add(at + g.width() * (k + 1) / Math.max(1, u.length()));
                }
                bounds = bounds == null ? g.bounds() : bounds.union(g.bounds());
                endAbs = Math.max(endAbs, at + g.width());
                prev = g;
            }
        }
        Shown first = parts.get(0);
        // the text is stripped, so the replacement starts where the first visible glyph is
        double[] baseline = first.baseline;
        outer:
        for (Shown sh : parts) {
            for (int i = 0; i < sh.glyphs.size(); i++) {
                String u = sh.positions.get(i).getUnicode();
                if (u != null && !u.isBlank()) {
                    if (sh != first || i > 0) {
                        baseline = TextExtractor.baselineOf(sh.glyphs.get(i));
                    }
                    break outer;
                }
            }
        }
        String all = text.toString();
        int lead = 0;
        while (lead < all.length() && Character.isWhitespace(all.charAt(lead))) {
            lead++;
        }
        int trail = all.length();
        while (trail > lead && Character.isWhitespace(all.charAt(trail - 1))) {
            trail--;
        }
        String stripped = all.substring(lead, trail);
        double origin = baseline[0] * dx + baseline[1] * dy;
        float[] xs = new float[stripped.length()];
        for (int i = 0; i < xs.length; i++) {
            xs[i] = (float) (along.get(lead + i) - origin);
        }
        String name = first.font == null || first.font.getName() == null ? "Helvetica" : first.font.getName();
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        var fd = first.font == null ? null : first.font.getFontDescriptor();
        boolean bold = lower.contains("bold") || lower.contains("black") || lower.contains("heavy")
                || lower.contains("semibold") || (fd != null && (fd.isForceBold() || fd.getFontWeight() >= 600))
                || first.renderMode == 2;
        boolean italic = lower.contains("italic") || lower.contains("oblique")
                || (fd != null && fd.isItalic());
        return new TextRun(index, stripped, bounds, baseline,
                new double[] {g0.dirX(), g0.dirY()}, new double[] {g0.upX(), g0.upY()}, g0.fontSize(), name, bold,
                italic, first.rgb, List.copyOf(ops), first.renderMode, first.horizontalScaling, xs,
                (float) ((trail > lead ? alongEnd.get(trail - 1) : endAbs) - origin), new java.util.BitSet(),
                new java.util.BitSet());
    }

    /** Text stripper that records which show-text operator produced which glyphs, with font and color. */
    private static final class Recorder extends PDFTextStripper {
        final Map<Integer, Shown> shown = new java.util.HashMap<>();
        final double offX;
        final double offY;
        int showCount;
        int currentOp = -1;
        int depth;
        Matrix pendingStart;

        Recorder(PDRectangle crop) throws IOException {
            this.offX = crop.getLowerLeftX();
            this.offY = crop.getLowerLeftY();
            // PDFTextStripper ignores colours and line width; they are needed to redraw text faithfully
            addOperator(new org.apache.pdfbox.contentstream.operator.color.SetStrokingColorSpace(this));
            addOperator(new org.apache.pdfbox.contentstream.operator.color.SetNonStrokingColorSpace(this));
            addOperator(new org.apache.pdfbox.contentstream.operator.color.SetStrokingColor(this));
            addOperator(new org.apache.pdfbox.contentstream.operator.color.SetNonStrokingColor(this));
            addOperator(new org.apache.pdfbox.contentstream.operator.color.SetStrokingColorN(this));
            addOperator(new org.apache.pdfbox.contentstream.operator.color.SetNonStrokingColorN(this));
            addOperator(new org.apache.pdfbox.contentstream.operator.color.SetStrokingDeviceRGBColor(this));
            addOperator(new org.apache.pdfbox.contentstream.operator.color.SetNonStrokingDeviceRGBColor(this));
            addOperator(new org.apache.pdfbox.contentstream.operator.color.SetStrokingDeviceGrayColor(this));
            addOperator(new org.apache.pdfbox.contentstream.operator.color.SetNonStrokingDeviceGrayColor(this));
            addOperator(new org.apache.pdfbox.contentstream.operator.color.SetStrokingDeviceCMYKColor(this));
            addOperator(new org.apache.pdfbox.contentstream.operator.color.SetNonStrokingDeviceCMYKColor(this));
            addOperator(new org.apache.pdfbox.contentstream.operator.state.SetLineWidth(this));
        }

        @Override
        protected void processOperator(Operator operator, List<COSBase> operands) throws IOException {
            // ' and " are executed as nested T*/Tj calls: count only the outer operator
            boolean show = depth == 0 && currentOp < 0 && isShow(operator.getName());
            if (show) {
                currentOp = showCount++;
                String n = operator.getName();
                // ' and " move to the next line first; their start is taken at the first glyph instead
                pendingStart = ("Tj".equals(n) || "TJ".equals(n)) && getTextMatrix() != null
                        ? getTextMatrix().multiply(getGraphicsState().getCurrentTransformationMatrix()) : null;
            }
            try {
                super.processOperator(operator, operands);
            } finally {
                if (show) {
                    currentOp = -1;
                }
            }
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

        @Override
        protected void processTextPosition(TextPosition tp) {
            if (currentOp < 0 || depth != 0) {
                return;
            }
            Glyph g = TextExtractor.glyphOf(tp, offX, offY);
            if (g == null) {
                return;
            }
            Shown sh = shown.get(currentOp);
            if (sh == null) {
                PDTextState ts = getGraphicsState().getTextState();
                Matrix m = tp.getTextMatrix();
                Matrix start = pendingStart != null ? pendingStart
                        : getTextMatrix().multiply(getGraphicsState().getCurrentTransformationMatrix());
                sh = new Shown(currentOp, new ArrayList<>(), new ArrayList<>(), tp.getFont(), ts.getFontSize(),
                        ts.getCharacterSpacing(), ts.getWordSpacing(), ts.getHorizontalScaling(), ts.getRise(),
                        ts.getRenderingMode() == null ? 0 : ts.getRenderingMode().intValue(), fillColor(),
                        new double[] {m.getTranslateX() + offX, m.getTranslateY() + offY}, start, strokeColor(),
                        effectiveLineWidth(), getGraphicsState().getCurrentTransformationMatrix().clone());
                shown.put(currentOp, sh);
            }
            sh.glyphs.add(g);
            sh.positions.add(tp);
        }

        private float[] strokeColor() {
            try {
                int rgb = getGraphicsState().getStrokingColor().toRGB();
                return new float[] {((rgb >> 16) & 0xFF) / 255f, ((rgb >> 8) & 0xFF) / 255f, (rgb & 0xFF) / 255f};
            } catch (IOException | RuntimeException e) {
                return new float[] {0, 0, 0};
            }
        }

        /** Line width in page space (the CTM is folded into the text matrix when text is redrawn). */
        private float effectiveLineWidth() {
            Matrix ctm = getGraphicsState().getCurrentTransformationMatrix();
            double det = Math.abs(ctm.getScaleX() * ctm.getScaleY() - ctm.getShearX() * ctm.getShearY());
            return (float) (getGraphicsState().getLineWidth() * Math.sqrt(det));
        }

        private float[] fillColor() {
            try {
                PDColor c = getGraphicsState().getNonStrokingColor();
                int rgb = c.toRGB();
                return new float[] {((rgb >> 16) & 0xFF) / 255f, ((rgb >> 8) & 0xFF) / 255f, (rgb & 0xFF) / 255f};
            } catch (IOException | RuntimeException e) {
                return new float[] {0, 0, 0};
            }
        }
    }

    // ------------------------------------------------------------------ editing

    /**
     * Replaces the text of run {@code runIndex} on a page. An empty replacement deletes the run.
     *
     * @param expectedText the run's current text, used to detect that the page changed in the meantime
     */
    public static Command replace(int pageIndex, int runIndex, String expectedText, String newText) {
        String replacement = newText == null ? "" : newText.replace('\n', ' ').replace('\r', ' ');
        return contentEdit(pageIndex, runIndex, expectedText, replacement.isBlank() ? "Delete Text" : "Edit Text",
                (doc, page, a, run) -> {
                    List<Object> tokens = new ArrayList<>(a.tokens);
                    hideOperators(tokens, a, run);
                    Shown orig = a.shown.get(run.operators().get(0));
                    List<Object> drawn = replacement.isBlank() ? null
                            : textTokens(doc, page, run, replacement, orig == null ? null : orig.font());
                    PageContentSnapshot.writeContent(doc, page, tokens, drawn);
                });
    }

    /** Draws new content for runs that are being replaced (e.g. a reflowed paragraph). */
    @FunctionalInterface
    public interface ContentWriter {
        List<Object> write(PDDocument doc, PDPage page) throws IOException;
    }

    /**
     * Replaces several runs (e.g. the lines of a paragraph) with new content in one undoable step: the
     * runs' text is removed (keeping the positions of everything else) and {@code writer}'s content is
     * added on top.
     *
     * @param expected the runs' current texts, to detect that the page changed meanwhile
     */
    public static Command replaceRuns(int pageIndex, List<Integer> runIndices, List<String> expected, String name,
                                      ContentWriter writer) {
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
                Analysis a = analyse(doc, pageIndex);
                List<TextRun> runs = new ArrayList<>();
                for (int k = 0; k < runIndices.size(); k++) {
                    int ri = runIndices.get(k);
                    if (ri >= a.runs.size() || (expected != null && !a.runs.get(ri).text().equals(expected.get(k)))) {
                        throw new IllegalStateException("The page changed; please try again");
                    }
                    runs.add(a.runs.get(ri));
                }
                snapshot = PageContentSnapshot.begin(page);
                try {
                    List<Object> tokens = new ArrayList<>(a.tokens);
                    List<Integer> ops = new ArrayList<>();
                    java.util.Set<Integer> replaced = new java.util.HashSet<>(runIndices);
                    for (TextRun r : runs) {
                        ops.addAll(r.operators());
                    }
                    List<Edit> edits = new ArrayList<>(hideEdits(tokens, a, ops));
                    // underlines drawn under these runs go too (the new text draws its own)
                    for (var e : a.decorations.entrySet()) {
                        if (replaced.containsAll(e.getValue())) {
                            edits.add(new Edit(e.getKey().from(), e.getKey().to(), List.of()));
                        }
                    }
                    List<Object> drawn = writer.write(doc, page);
                    int at = drawn == null || drawn.isEmpty() ? -1 : insertionPoint(tokens, a, ops);
                    if (at >= 0) {
                        // in the original's place in the content: same layer, clipping and stacking order
                        Shown first = a.shown.get(java.util.Collections.min(ops));
                        edits.add(new Edit(at, at - 1, wrap(drawn, first == null ? null : first.ctm())));
                        apply(tokens, edits);
                        PageContentSnapshot.writeContent(doc, page, tokens, null);
                    } else {
                        apply(tokens, edits);
                        PageContentSnapshot.writeContent(doc, page, tokens, drawn);
                    }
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

    /**
     * Moves a run by (dx, dy) in PDF user space. The original glyphs are redrawn with the same font
     * resource, character codes, size, spacing and render mode, so the result is identical in appearance.
     */
    public static Command move(int pageIndex, int runIndex, String expectedText, double dx, double dy) {
        return contentEdit(pageIndex, runIndex, expectedText, "Move Text", (doc, page, a, run) ->
                moveRun(doc, page, a, run, dx, dy));
    }

    /** Moves several runs together (the lines of a paragraph) by (dx, dy), as one undoable step. */
    public static Command moveRuns(int pageIndex, List<Integer> runIndices, List<String> expected, double dx,
                                   double dy) {
        return new Command() {
            private PageContentSnapshot snapshot;

            @Override
            public String name() {
                return "Move Text";
            }

            @Override
            public void execute(PdfSession s) throws IOException {
                PDDocument doc = s.document();
                PDPage page = doc.getPage(pageIndex);
                Analysis a = analyse(doc, pageIndex);
                List<Integer> ops = new ArrayList<>();
                TextRun first = null;
                for (int k = 0; k < runIndices.size(); k++) {
                    int ri = runIndices.get(k);
                    if (ri >= a.runs.size() || (expected != null && !a.runs.get(ri).text().equals(expected.get(k)))) {
                        throw new IllegalStateException("The page changed; please try again");
                    }
                    TextRun r = a.runs.get(ri);
                    first = first == null ? r : first;
                    ops.addAll(r.operators());
                }
                if (first == null) {
                    return;
                }
                java.util.Collections.sort(ops);
                TextRun merged = new TextRun(-1, first.text(), first.bounds(), first.baseline(), first.dir(), first.up(),
                        first.fontSize(), first.fontName(), first.bold(), first.italic(), first.rgb(), ops,
                        first.renderMode(), first.horizontalScaling());
                snapshot = PageContentSnapshot.begin(page);
                try {
                    moveRun(doc, page, a, merged, dx, dy);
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

    private static void moveRun(PDDocument doc, PDPage page, Analysis a, TextRun run, double dx, double dy)
            throws IOException {
        {
            List<Object> tokens = new ArrayList<>(a.tokens);
            List<Object> appended = new ArrayList<>();
            boolean exact = true;
            for (int op : run.operators()) {
                Shown sh = a.shown.get(op);
                COSName font = a.fontResource.get(op);
                if (sh == null || font == null || sh.start() == null) {
                    exact = false;
                    break;
                }
                int ti = a.showTokenIndex.get(op);
                COSBase operand = (COSBase) a.tokens.get(ti - 1);
                COSArray arr = new COSArray();
                if (operand instanceof COSArray original) {
                    for (int k = 0; k < original.size(); k++) {
                        arr.add(original.get(k));
                    }
                } else {
                    arr.add(operand);
                }
                Matrix m = sh.start();
                float[] rgb = sh.rgb();
                appended.add(Operator.getOperator("q"));
                appended.add(Operator.getOperator("BT"));
                appended.add(font);
                appended.add(new COSFloat(sh.fontSize()));
                appended.add(Operator.getOperator("Tf"));
                for (float c : rgb) {
                    appended.add(new COSFloat(c));
                }
                appended.add(Operator.getOperator("rg"));
                for (float c : sh.strokeRgb()) {
                    appended.add(new COSFloat(c));
                }
                appended.add(Operator.getOperator("RG"));
                appended.add(new COSFloat(sh.lineWidth()));
                appended.add(Operator.getOperator("w"));
                appended.add(new COSFloat(sh.charSpacing()));
                appended.add(Operator.getOperator("Tc"));
                appended.add(new COSFloat(sh.wordSpacing()));
                appended.add(Operator.getOperator("Tw"));
                appended.add(new COSFloat(sh.horizontalScaling()));
                appended.add(Operator.getOperator("Tz"));
                appended.add(new COSFloat(sh.rise()));
                appended.add(Operator.getOperator("Ts"));
                appended.add(org.apache.pdfbox.cos.COSInteger.get(sh.renderMode()));
                appended.add(Operator.getOperator("Tr"));
                for (float v : new float[] {m.getValue(0, 0), m.getValue(0, 1), m.getValue(1, 0), m.getValue(1, 1),
                    (float) (m.getTranslateX() + dx), (float) (m.getTranslateY() + dy)}) {
                    appended.add(new COSFloat(v));
                }
                appended.add(Operator.getOperator("Tm"));
                appended.add(arr);
                appended.add(Operator.getOperator("TJ"));
                appended.add(Operator.getOperator("ET"));
                appended.add(Operator.getOperator("Q"));
            }
            hideOperators(tokens, a, run);
            if (exact) {
                PageContentSnapshot.writeContent(doc, page, tokens, appended);
            } else {
                // font not resolvable at page level: redraw the text with a matching font instead
                TextRun moved = new TextRun(run.index(), run.text(), run.bounds().translate(dx, dy),
                        new double[] {run.baseline()[0] + dx, run.baseline()[1] + dy}, run.dir(), run.up(),
                        run.fontSize(), run.fontName(), run.bold(), run.italic(), run.rgb(), run.operators(),
                        run.renderMode(), run.horizontalScaling(), run.xs(), run.end(), run.underline(), run.strike());
                PageContentSnapshot.writeContent(doc, page, tokens, textTokens(doc, page, moved, run.text(), null));
            }
        }
    }

    @FunctionalInterface
    private interface RunEdit {
        void apply(PDDocument doc, PDPage page, Analysis a, TextRun run) throws IOException;
    }

    private static Command contentEdit(int pageIndex, int runIndex, String expectedText, String name, RunEdit edit) {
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
                Analysis a = analyse(doc, pageIndex);
                if (a.runs.isEmpty() || runIndex >= a.runs.size()) {
                    throw new IllegalStateException("This text cannot be edited (it may be part of a graphic)");
                }
                TextRun run = a.runs.get(runIndex);
                if (expectedText != null && !run.text().equals(expectedText)) {
                    throw new IllegalStateException("The page changed; please try again");
                }
                snapshot = PageContentSnapshot.begin(page);
                try {
                    edit.apply(doc, page, a, run);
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

    /** A change of the content tokens: [start, end] (inclusive) replaced by {@code with}; end < start inserts. */
    private record Edit(int start, int end, List<Object> with) {
    }

    /** Applies edits from the last to the first, so that earlier token indices stay valid. */
    private static void apply(List<Object> tokens, List<Edit> edits) {
        List<Edit> sorted = new ArrayList<>(edits);
        sorted.sort((x, y) -> x.start() != y.start() ? Integer.compare(y.start(), x.start())
                : Integer.compare(y.end(), x.end()));
        for (Edit e : sorted) {
            for (int k = e.end(); k >= e.start(); k--) {
                tokens.remove(k);
            }
            tokens.addAll(e.start(), e.with());
        }
    }

    /** Turns the run's show-text operators into invisible advances of the same width. */
    private static void hideOperators(List<Object> tokens, Analysis a, TextRun run) throws IOException {
        apply(tokens, hideEdits(tokens, a, run.operators()));
    }

    private static List<Edit> hideEdits(List<Object> tokens, Analysis a, List<Integer> ops) throws IOException {
        List<Edit> out = new ArrayList<>();
        for (int op : ops) {
            int ti = a.showTokenIndex.get(op);
            Shown sh = a.shown.get(op);
            Operator operator = (Operator) tokens.get(ti);
            String name = operator.getName();
            int operandCount = switch (name) {
                case "\"" -> 3;
                default -> 1;
            };
            int first = ti - operandCount;
            COSBase textOperand = (COSBase) tokens.get(ti - 1);
            float advance = advanceThousandths(textOperand, sh);
            COSArray gap = new COSArray();
            gap.add(new COSFloat(-advance));
            List<Object> replacement = new ArrayList<>();
            if ("\"".equals(name)) {
                // aw ac string "  ==  aw Tw ac Tc T* string Tj
                replacement.add(tokens.get(first));
                replacement.add(Operator.getOperator("Tw"));
                replacement.add(tokens.get(first + 1));
                replacement.add(Operator.getOperator("Tc"));
                replacement.add(Operator.getOperator("T*"));
            } else if ("'".equals(name)) {
                replacement.add(Operator.getOperator("T*"));
            }
            replacement.add(gap);
            replacement.add(Operator.getOperator("TJ"));
            out.add(new Edit(first, ti, replacement));
        }
        return out;
    }

    /**
     * Where new content can replace the runs in the content order: right after the text object (ET) of the
     * first run, or -1 if there is no safe place (then it is drawn on top of the page).
     */
    private static int insertionPoint(List<Object> tokens, Analysis a, List<Integer> ops) {
        int ti = a.showTokenIndex.get(java.util.Collections.min(ops));
        for (int i = ti + 1; i < tokens.size(); i++) {
            if (tokens.get(i) instanceof Operator op) {
                String n = op.getName();
                if ("ET".equals(n)) {
                    return i + 1;
                }
                if ("BT".equals(n) || "BI".equals(n)) {
                    return -1;
                }
            }
        }
        return -1;
    }

    /** New content inside q/Q, undoing the transformation that is in effect at the insertion point. */
    private static List<Object> wrap(List<Object> content, Matrix ctm) {
        List<Object> out = new ArrayList<>();
        out.add(Operator.getOperator("q"));
        if (ctm != null) {
            double a = ctm.getScaleX();
            double b = ctm.getShearY();
            double c = ctm.getShearX();
            double d = ctm.getScaleY();
            double e = ctm.getTranslateX();
            double f = ctm.getTranslateY();
            boolean identity = Math.abs(a - 1) < 1e-9 && Math.abs(b) < 1e-9 && Math.abs(c) < 1e-9
                    && Math.abs(d - 1) < 1e-9 && Math.abs(e) < 1e-9 && Math.abs(f) < 1e-9;
            double det = a * d - b * c;
            if (!identity && Math.abs(det) > 1e-12) {
                double ia = d / det;
                double ib = -b / det;
                double ic = -c / det;
                double id = a / det;
                double ie = (c * f - d * e) / det;
                double iff = (b * e - a * f) / det;
                for (double v : new double[] {ia, ib, ic, id, ie, iff}) {
                    out.add(new COSFloat((float) v));
                }
                out.add(Operator.getOperator("cm"));
            }
        }
        out.addAll(content);
        out.add(Operator.getOperator("Q"));
        return out;
    }

    /**
     * Width of a Tj string or TJ array in thousandths of text space, such that "[-w] TJ" advances the text
     * position exactly like the original operator (including character and word spacing).
     */
    private static float advanceThousandths(COSBase operand, Shown sh) throws IOException {
        PDFont font = sh.font;
        float size = sh.fontSize == 0 ? 1 : sh.fontSize;
        float total = 0;
        List<COSBase> parts = new ArrayList<>();
        if (operand instanceof COSArray arr) {
            for (int i = 0; i < arr.size(); i++) {
                parts.add(arr.getObject(i));
            }
        } else {
            parts.add(operand);
        }
        for (COSBase part : parts) {
            if (part instanceof COSNumber n) {
                total -= n.floatValue();
            } else if (part instanceof COSString str && font != null) {
                InputStream in = new ByteArrayInputStream(str.getBytes());
                while (in.available() > 0) {
                    int before = in.available();
                    int code = font.readCode(in);
                    int bytes = before - in.available();
                    // displacement honours the font matrix (Type 3 fonts are not in 1/1000 units)
                    total += font.getDisplacement(code).getX() * 1000f;
                    float extra = sh.charSpacing;
                    if (bytes == 1 && code == 32) {
                        extra += sh.wordSpacing;
                    }
                    total += extra * 1000f / size;
                }
            }
        }
        return total;
    }

    /** Content operators that draw {@code text} where {@code run} was, in the closest matching font. */
    private static List<Object> textTokens(PDDocument doc, PDPage page, TextRun run, String text, PDFont original)
            throws IOException {
        // the original font when it has every character (exact look); otherwise the closest installed font
        io.github.pdfx.core.content.DocFace same = original == null ? null
                : io.github.pdfx.core.content.DocumentFonts.faceOf(doc, original);
        PDFont font;
        byte[] encoded;
        if (same != null && same.canShow(text)) {
            font = original;
            encoded = same.encode(font, text);
        } else {
            io.github.pdfx.core.content.Face f = io.github.pdfx.core.content.Fonts.of(doc).face(
                    new io.github.pdfx.core.content.TextStyle(
                            io.github.pdfx.core.content.DocumentFonts.familyOf(run.fontName()), run.fontSize(),
                            run.rgb(), run.bold(), run.italic(), false, false));
            if (f.canShow(text) && !(f instanceof io.github.pdfx.core.content.DocFace)) {
                font = f.pdfFont(doc);
                encoded = f.encode(font, text);
                if (f.subsets()) {
                    PDFont ff = font;
                    text.codePoints().forEach(ff::addToSubset);
                }
            } else {
                font = FontMatcher.match(doc, run.fontName(), run.bold(), run.italic(), text);
                encoded = font.encode(text);
                PDFont ff = font;
                text.codePoints().forEach(ff::addToSubset);
            }
        }
        PDResources res = page.getResources();
        if (res == null) {
            res = new PDResources();
            page.setResources(res);
        }
        COSName fontName = res.add(font);
        List<Object> appended = new ArrayList<>();
        appended.add(Operator.getOperator("q"));
        appended.add(Operator.getOperator("BT"));
        appended.add(fontName);
        appended.add(new COSFloat((float) run.fontSize()));
        appended.add(Operator.getOperator("Tf"));
        for (int k = 0; k < 2; k++) {
            for (float c : run.rgb()) {
                appended.add(new COSFloat(c));
            }
            appended.add(Operator.getOperator(k == 0 ? "rg" : "RG"));
        }
        // keep how the original was drawn: invisible OCR text stays invisible, condensed text condensed
        appended.add(org.apache.pdfbox.cos.COSInteger.get(run.renderMode()));
        appended.add(Operator.getOperator("Tr"));
        // text state leaks from the page content (it is not saved by q at text level in many files)
        for (String op : new String[] {"Tc", "Tw", "Ts"}) {
            appended.add(org.apache.pdfbox.cos.COSInteger.ZERO);
            appended.add(Operator.getOperator(op));
        }
        appended.add(new COSFloat(run.horizontalScaling() > 0 ? run.horizontalScaling() : 100f));
        appended.add(Operator.getOperator("Tz"));
        double[] d = run.dir();
        double[] u = run.up();
        for (double v : new double[] {d[0], d[1], u[0], u[1], run.baseline()[0], run.baseline()[1]}) {
            appended.add(new COSFloat((float) v));
        }
        appended.add(Operator.getOperator("Tm"));
        appended.add(new org.apache.pdfbox.cos.COSString(encoded));
        appended.add(Operator.getOperator("Tj"));
        appended.add(Operator.getOperator("ET"));
        appended.add(Operator.getOperator("Q"));
        finishSubset(doc, font);
        return appended;
    }

    /**
     * Builds the embedded subset (and its ToUnicode map) right away instead of at save time, so the new
     * text is immediately searchable, selectable and editable again. The font is removed from the
     * document's pending-subset list first; if that is not possible, PDFBox subsets it on save as usual.
     */
    public static void finishSubset(PDDocument doc, PDFont font) {
        if (!(font instanceof PDType0Font t0) || !t0.willBeSubset()) {
            return;
        }
        try {
            java.lang.reflect.Method m = PDDocument.class.getDeclaredMethod("getFontsToSubset");
            m.setAccessible(true);
            @SuppressWarnings("unchecked")
            java.util.Set<PDFont> pending = (java.util.Set<PDFont>) m.invoke(doc);
            if (pending.remove(font)) {
                t0.subset();
            }
        } catch (ReflectiveOperationException | RuntimeException | IOException e) {
            // keep PDFBox's default behaviour (subset on save)
        }
    }

    /** True if the font chosen for this run can show {@code text} (used by the UI before committing). */
    public static boolean canEncode(PdfSession s, TextRun run, String text) {
        return FontMatcher.canShow(run.fontName(), run.bold(), run.italic(), text);
    }
}
