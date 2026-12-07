package io.github.pdfx.app.tools;

import io.github.pdfx.app.Fx;
import io.github.pdfx.app.I18n;
import io.github.pdfx.app.viewer.DocumentContext;
import io.github.pdfx.app.viewer.PageView;
import io.github.pdfx.app.viewer.PdfViewport;
import io.github.pdfx.core.content.Block;
import io.github.pdfx.core.content.BlockGeometry;
import io.github.pdfx.core.content.BlockService;
import io.github.pdfx.core.edit.TextEditService;
import io.github.pdfx.core.content.Paragraph;
import io.github.pdfx.core.content.TextStyle;
import io.github.pdfx.core.geom.Box;
import io.github.pdfx.core.undo.Command;
import java.util.ArrayList;
import java.util.List;
import javafx.application.Platform;
import javafx.scene.Cursor;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Line;
import javafx.scene.shape.Rectangle;
import javafx.scene.text.Font;
import javafx.scene.text.FontPosture;
import javafx.scene.text.FontWeight;

/**
 * Creating and editing PDFx content blocks on the page, as in Acrobat's Edit mode: every block gets an
 * outline; a click selects it (blue frame with handles), dragging moves it, handles resize it, a double
 * click (or Enter) edits its text in place; the Edit panel's format controls change the selection.
 * "Add text" places a new text box where the user clicks; the shape tools draw lines, arrows, rectangles
 * and ellipses as page content.
 */
final class BlockTool implements EditStyle.Target {

    private enum Mode { NONE, MOVE, RESIZE, DRAW, ROTATE }

    private final PdfViewport viewport;
    private final DocumentContext ctx;
    private final ToolHost host;
    private Block selected;
    private int selectedPage = -1;
    private Block hovered;
    private int hoveredPage = -1;
    private Mode mode = Mode.NONE;
    private int handle = -1; // 0..7 clockwise from top-left
    private PageView dragPage;
    private double pressX;
    private double pressY;
    private double dx;
    private double dy;
    private Rectangle rubber;
    private Line rubberLine;
    private ToolKind drawing;
    // rotation: centre (local px), angle of the block and of the mouse when the drag started
    private double rotCx;
    private double rotCy;
    private double rotStart;
    private double rotPress;
    private boolean rotSnap;
    // in-place text editing
    private RichTextEditor editor;
    private Block editing;
    private int editingPage = -1;
    private boolean creating;
    /** Editing an existing paragraph of the page (not a PDFx block): its lines are replaced on commit. */
    private io.github.pdfx.core.content.ParagraphService.Group replacing;

    BlockTool(PdfViewport viewport, DocumentContext ctx, ToolHost host) {
        this.viewport = viewport;
        this.ctx = ctx;
        this.host = host;
        // the editor is laid out for one zoom and rotation: zooming or turning the view finishes it, and it
        // opens again at the new size (nothing typed is lost)
        javafx.beans.value.ChangeListener<Object> relayout = (o, a, b) -> reopenEditorAtNewScale();
        viewport.zoomProperty().addListener(relayout);
        viewport.viewRotationProperty().addListener(relayout);
    }

    private boolean reopening;

    private void reopenEditorAtNewScale() {
        RichTextEditor ed = editor;
        if (ed == null || reopening) {
            return;
        }
        reopening = true;
        Platform.runLater(() -> {
            reopening = false;
            RichTextEditor current = editor;
            if (current == null) {
                return;
            }
            Block b = current.toBlock();
            boolean isNew = creating;
            var group = replacing;
            int page = editingPage;
            Block original = editing;
            // keep editing the same text: detach the old editor without committing
            editor = null;
            editing = null;
            replacing = null;
            editingPage = -1;
            current.dispose();
            if (current.getParent() instanceof Pane p) {
                p.getChildren().remove(current);
            }
            PageView pv = viewport.pageView(page);
            if (pv == null) {
                return;
            }
            openEditor(pv, b, isNew, group);
            if (editor != null) {
                editing = original; // what the edit is compared with when it is finished
            }
        });
    }

    // ------------------------------------------------------------------ state

    boolean hasSelection() {
        return selected != null;
    }

    boolean isEditing() {
        return editor != null;
    }

    void activate() {
        EditStyle.get().setTarget(this);
    }

    void deactivate() {
        commitEditor();
        select(null, -1);
        if (EditStyle.get().target() == this) {
            EditStyle.get().setTarget(null);
        }
    }

    private void select(Block b, int page) {
        int old = selectedPage;
        selected = b;
        selectedPage = b == null ? -1 : page;
        if (b != null) {
            if (b.kind() == Block.Kind.TEXT && !b.paragraphs().isEmpty()) {
                EditStyle.get().load(b.paragraphs().get(0));
            } else if (b.kind() == Block.Kind.SHAPE) {
                EditStyle.get().load(b.shape());
            }
        }
        refresh(old);
        refresh(selectedPage);
    }

    private void refresh(int page) {
        if (page >= 0) {
            PageView pv = viewport.pageView(page);
            if (pv != null) {
                pv.refreshOverlays();
            }
        }
    }

    /** The up-to-date copy of a block (the page model reloads after every edit). */
    private Block current(Block b, int page) {
        if (b == null) {
            return null;
        }
        for (Block x : ctx.blocks(page)) {
            if (x.id().equals(b.id())) {
                return x;
            }
        }
        return b;
    }

    private Block blockAt(int page, double x, double y) {
        List<Block> blocks = ctx.blocks(page);
        for (int i = blocks.size() - 1; i >= 0; i--) { // topmost first
            Block b = blocks.get(i);
            Box r = b.bounds().inflate(2);
            if (x >= r.x1() && x <= r.x2() && y >= r.y1() && y <= r.y2() && hitsShape(b, x, y)) {
                return b;
            }
        }
        return null;
    }

    /**
     * Lines and unfilled shapes are hit on their stroke only, so that text inside a frame or under a line
     * can still be clicked.
     */
    private static boolean hitsShape(Block b, double x, double y) {
        if (b.kind() != Block.Kind.SHAPE || b.shape() == null || Math.abs(b.angle()) > 1e-9) {
            return true;
        }
        Block.Shape s = b.shape();
        double tol = 4 + s.lineWidth() / 2;
        Box r = b.bounds();
        switch (s.type()) {
            case LINE, ARROW -> {
                double[] p1 = {r.x1(), r.y1()};
                double[] p2 = {r.x2(), r.y2()};
                // the segment's ends: one of the two diagonals of the box
                double best = Math.min(distance(x, y, r.x1(), r.y1(), r.x2(), r.y2()),
                        distance(x, y, r.x1(), r.y2(), r.x2(), r.y1()));
                if (r.width() < 1 || r.height() < 1) {
                    best = Math.min(best, distance(x, y, p1[0], p1[1], p2[0], p2[1]));
                }
                return best <= tol;
            }
            default -> {
                if (s.fill() != null) {
                    return true;
                }
                Box inner = r.inflate(-tol);
                boolean inside = inner.width() > 0 && inner.height() > 0 && x > inner.x1() && x < inner.x2()
                        && y > inner.y1() && y < inner.y2();
                return !inside;
            }
        }
    }

    private static double distance(double px, double py, double ax, double ay, double bx, double by) {
        double dx = bx - ax;
        double dy = by - ay;
        double len = dx * dx + dy * dy;
        double t = len == 0 ? 0 : Math.max(0, Math.min(1, ((px - ax) * dx + (py - ay) * dy) / len));
        return Math.hypot(px - (ax + t * dx), py - (ay + t * dy));
    }

    private boolean canEdit() {
        var p = ctx.session().permissions();
        return !p.encrypted() || p.owner() || p.canModify();
    }

    private void run(int page, Command c, Runnable then) {
        run(page, c, then, null);
    }

    /** Runs a change; {@code onFailure} after an error (e.g. to give the typed text back to the user). */
    private void run(int page, Command c, Runnable then, Runnable onFailure) {
        if (!canEdit()) {
            host.status(I18n.t("status.editNotAllowed"));
            if (onFailure != null) {
                onFailure.run();
            }
            return;
        }
        Fx.then(ctx.session().execute(c), v -> {
            if (then != null) {
                then.run();
            }
        }, I18n.t("error.editText"), onFailure);
    }

    // ------------------------------------------------------------------ mouse

    /** @return true if the event was handled (a block, a handle, or a creation tool) */
    boolean pressed(PageView pv, MouseEvent e, ToolKind tool) {
        int page = pv.pageIndex();
        double[] pdf = pv.toPdf(e.getX(), e.getY());
        if (editor != null) {
            commitEditor();
            if (tool == ToolKind.ADD_TEXT) {
                return true; // a click outside the box finishes it (as in Acrobat)
            }
        }
        dragPage = pv;
        pressX = e.getX();
        pressY = e.getY();
        dx = 0;
        dy = 0;
        if (isShapeTool(tool)) {
            mode = Mode.DRAW;
            drawing = tool;
            startRubber(pv, e, tool);
            return true;
        }
        // handles of the selected block
        Block sel = current(selected, selectedPage);
        if (sel != null && selectedPage == page && nearRotationHandle(pv, sel, e.getX(), e.getY())) {
            mode = canEdit() ? Mode.ROTATE : Mode.NONE;
            Box c = pv.toLocal(sel.baseBounds());
            rotCx = (c.x1() + c.x2()) / 2;
            rotCy = (c.y1() + c.y2()) / 2;
            rotStart = sel.angle();
            rotPress = Math.atan2(e.getY() - rotCy, e.getX() - rotCx);
            return true;
        }
        if (sel != null && selectedPage == page && Math.abs(sel.angle()) < 1e-9) {
            int h = handleAt(pv, sel, e.getX(), e.getY());
            if (h >= 0) {
                mode = Mode.RESIZE;
                handle = h;
                return true;
            }
        }
        Block hit = blockAt(page, pdf[0], pdf[1]);
        if (hit != null) {
            select(hit, page);
            if (e.getClickCount() >= 2 && hit.kind() == Block.Kind.TEXT) {
                mode = Mode.NONE;
                Platform.runLater(() -> openEditor(pv, hit, false));
            } else {
                mode = canEdit() ? Mode.MOVE : Mode.NONE;
            }
            return true;
        }
        select(null, -1);
        if (tool == ToolKind.ADD_TEXT) {
            mode = Mode.NONE;
            createTextAt(pv, pdf);
            return true;
        }
        return false;
    }

    boolean dragged(PageView pv, MouseEvent e) {
        if (mode == Mode.NONE || pv != dragPage) {
            return false;
        }
        dx = e.getX() - pressX;
        dy = e.getY() - pressY;
        rotSnap = e.isShiftDown();
        if (mode == Mode.DRAW) {
            updateRubber(e);
        } else {
            pv.refreshOverlays();
        }
        return true;
    }

    boolean released(PageView pv, MouseEvent e) {
        if (mode == Mode.NONE) {
            return false;
        }
        Mode m = mode;
        mode = Mode.NONE;
        int page = pv.pageIndex();
        if (m == Mode.DRAW) {
            finishShape(pv, e);
            return true;
        }
        Block b = current(selected, page);
        if (b == null || Math.hypot(dx, dy) < 2) {
            pv.refreshOverlays();
            return true;
        }
        Block changed = m == Mode.ROTATE ? b.withAngle(dragAngle(e.getX(), e.getY()))
                : m == Mode.MOVE ? moved(pv, b, dx, dy) : resized(pv, b, handle, dx, dy);
        dx = 0;
        dy = 0;
        select(changed, page);
        run(page, BlockService.update(page, b.id(), changed), null);
        return true;
    }

    /** Hover outline and resize cursors. */
    boolean moved(PageView pv, MouseEvent e) {
        int page = pv.pageIndex();
        double[] pdf = pv.toPdf(e.getX(), e.getY());
        Block sel = current(selected, selectedPage);
        if (sel != null && selectedPage == page && nearRotationHandle(pv, sel, e.getX(), e.getY())) {
            pv.setCursor(Cursor.CROSSHAIR);
            return true;
        }
        int h = sel != null && selectedPage == page && Math.abs(sel.angle()) < 1e-9
                ? handleAt(pv, sel, e.getX(), e.getY()) : -1;
        Block hit = h >= 0 ? null : blockAt(page, pdf[0], pdf[1]);
        if (hit != hovered || (hit != null && page != hoveredPage)) {
            int old = hoveredPage;
            hovered = hit;
            hoveredPage = hit == null ? -1 : page;
            refresh(old);
            refresh(page);
        }
        pv.setCursor(h >= 0 ? handleCursor(h) : hit != null ? Cursor.MOVE : null);
        return h >= 0 || hit != null;
    }

    /** The angle the block would get with the mouse at (x, y) during a rotation drag. */
    private double dragAngle(double x, double y) {
        double now = Math.atan2(y - rotCy, x - rotCx);
        // the screen's y axis points down: turning the mouse clockwise turns the block clockwise
        double a = rotStart - Math.toDegrees(now - rotPress);
        if (rotSnap) {
            a = Math.round(a / 15) * 15;
        }
        return a;
    }

    private static double[] rotationHandle(PageView pv, Block b) {
        Box r = pv.toLocal(b.bounds());
        return new double[] {(r.x1() + r.x2()) / 2, r.y1() - 22};
    }

    private boolean nearRotationHandle(PageView pv, Block b, double x, double y) {
        double[] h = rotationHandle(pv, b);
        return Math.hypot(x - h[0], y - h[1]) <= 8;
    }

    private static Cursor handleCursor(int h) {
        return switch (h) {
            case 0, 4 -> Cursor.NW_RESIZE;
            case 2, 6 -> Cursor.NE_RESIZE;
            case 1, 5 -> Cursor.V_RESIZE;
            default -> Cursor.H_RESIZE;
        };
    }

    // ------------------------------------------------------------------ geometry of moves and resizes

    private Block moved(PageView pv, Block b, double dxPx, double dyPx) {
        double[] v = pv.vectorToPdf(dxPx, dyPx);
        return b.translate(v[0], v[1]);
    }

    /** Resizing works on the displayed box; text blocks only change width (their height follows the text). */
    private Block resized(PageView pv, Block b, int h, double dxPx, double dyPx) {
        Box local = pv.toLocal(b.bounds());
        double x1 = local.x1(), y1 = local.y1(), x2 = local.x2(), y2 = local.y2();
        if (h == 0 || h == 6 || h == 7) {
            x1 += dxPx;
        }
        if (h == 2 || h == 3 || h == 4) {
            x2 += dxPx;
        }
        if (b.kind() != Block.Kind.TEXT) {
            if (h == 0 || h == 1 || h == 2) {
                y1 += dyPx;
            }
            if (h == 4 || h == 5 || h == 6) {
                y2 += dyPx;
            }
        }
        double minPx = 8;
        if (x2 - x1 < minPx) {
            x2 = x1 + minPx;
        }
        if (y2 - y1 < minPx) {
            y2 = y1 + minPx;
        }
        double[] tl = pv.toPdf(x1, y1);
        double[] br = pv.toPdf(x2, y2);
        Box pdf = new Box(Math.min(tl[0], br[0]), Math.min(tl[1], br[1]), Math.max(tl[0], br[0]),
                Math.max(tl[1], br[1]));
        double wPt = (x2 - x1) / pv.pxPerPt();
        double hPt = (y2 - y1) / pv.pxPerPt();
        return switch (b.kind()) {
            case SHAPE -> {
                Block.Shape s = b.shape();
                Box old = b.bounds();
                // map the old points into the new box (keeps the direction of lines)
                double sx = old.width() < 1e-6 ? 1 : pdf.width() / old.width();
                double sy = old.height() < 1e-6 ? 1 : pdf.height() / old.height();
                yield b.withShape(new Block.Shape(s.type(), pdf.x1() + (s.x1() - old.x1()) * sx,
                        pdf.y1() + (s.y1() - old.y1()) * sy, pdf.x1() + (s.x2() - old.x1()) * sx,
                        pdf.y1() + (s.y2() - old.y1()) * sy, s.stroke(), s.fill(), s.lineWidth(), s.dashed(),
                        s.opacity()));
            }
            case IMAGE -> {
                double[] p = BlockGeometry.topLeft(b.rotation(), pdf);
                yield new Block(b.id(), b.kind(), p[0], p[1], wPt, hPt, b.rotation(), b.paragraphs(), null,
                        b.imageName());
            }
            case TEXT -> {
                double[] p = BlockGeometry.topLeft(b.rotation(), pdf);
                yield new Block(b.id(), b.kind(), p[0], p[1], wPt, b.height(), b.rotation(), b.paragraphs(), null,
                        null);
            }
        };
    }

    /** Handle under the mouse: 0 TL, 1 T, 2 TR, 3 R, 4 BR, 5 B, 6 BL, 7 L (text: only 3 and 7). */
    private int handleAt(PageView pv, Block b, double x, double y) {
        double[][] hs = handles(pv, b);
        for (int i = 0; i < hs.length; i++) {
            if (hs[i] != null && Math.abs(x - hs[i][0]) <= 5 && Math.abs(y - hs[i][1]) <= 5) {
                return i;
            }
        }
        return -1;
    }

    private double[][] handles(PageView pv, Block b) {
        Box r = pv.toLocal(b.bounds());
        double mx = (r.x1() + r.x2()) / 2;
        double my = (r.y1() + r.y2()) / 2;
        double[][] all = {{r.x1(), r.y1()}, {mx, r.y1()}, {r.x2(), r.y1()}, {r.x2(), my}, {r.x2(), r.y2()},
            {mx, r.y2()}, {r.x1(), r.y2()}, {r.x1(), my}};
        if (b.kind() == Block.Kind.TEXT) {
            for (int i = 0; i < all.length; i++) {
                if (i != 3 && i != 7) {
                    all[i] = null;
                }
            }
        }
        return all;
    }

    // ------------------------------------------------------------------ drawing

    void decorate(PageView pv, Pane layer) {
        int page = pv.pageIndex();
        for (Block b : ctx.blocks(page)) {
            boolean isSel = selected != null && selectedPage == page && b.id().equals(selected.id());
            boolean isHover = hovered != null && hoveredPage == page && b.id().equals(hovered.id());
            if (editing != null && editingPage == page && b.id().equals(editing.id())) {
                continue; // the editor is shown instead
            }
            Box r = pv.toLocal(b.bounds()).inflate(2);
            double ox = 0;
            double oy = 0;
            Box shown = r;
            if (isSel && dragPage == pv && (dx != 0 || dy != 0)) {
                if (mode == Mode.MOVE) {
                    ox = dx;
                    oy = dy;
                } else if (mode == Mode.RESIZE) {
                    shown = pv.toLocal(resized(pv, b, handle, dx, dy).bounds()).inflate(2);
                }
            }
            Block outlineOf = isSel && mode == Mode.ROTATE && dragPage == pv ? b.withAngle(dragAngle(pressX + dx,
                    pressY + dy)) : b;
            javafx.scene.Node box;
            if (Math.abs(outlineOf.angle()) > 1e-9 && mode != Mode.RESIZE) {
                double[] c = outlineOf.corners();
                javafx.scene.shape.Polygon poly = new javafx.scene.shape.Polygon();
                for (int k = 0; k < 8; k += 2) {
                    double[] l = pv.toLocal(c[k], c[k + 1]);
                    poly.getPoints().addAll(l[0] + ox, l[1] + oy);
                }
                box = poly;
            } else {
                box = new Rectangle(shown.x1() + ox, shown.y1() + oy, shown.width(), shown.height());
            }
            box.getStyleClass().add(isSel ? "block-selected" : isHover ? "block-hover" : "block-outline");
            box.setMouseTransparent(true);
            layer.getChildren().add(box);
            if (isSel && mode != Mode.MOVE) {
                // rotation handle above the block (as in Acrobat)
                double[] rh = rotationHandle(pv, b);
                Line stem = new Line(rh[0], rh[1] + 6, rh[0], pv.toLocal(b.bounds()).y1());
                stem.getStyleClass().add("block-rotate-stem");
                stem.setMouseTransparent(true);
                javafx.scene.shape.Circle knob = new javafx.scene.shape.Circle(rh[0], rh[1], 6);
                knob.getStyleClass().add("block-rotate-handle");
                knob.setMouseTransparent(true);
                layer.getChildren().addAll(stem, knob);
            }
            if (isSel && mode != Mode.MOVE && Math.abs(b.angle()) < 1e-9) {
                double[][] hs = handles(pv, b);
                for (double[] h : hs) {
                    if (h != null) {
                        Rectangle hr = new Rectangle(h[0] - 4, h[1] - 4, 8, 8);
                        hr.getStyleClass().add("block-handle");
                        hr.setMouseTransparent(true);
                        layer.getChildren().add(hr);
                    }
                }
            }
        }
    }

    private static boolean isShapeTool(ToolKind t) {
        return t == ToolKind.DRAW_LINE || t == ToolKind.DRAW_ARROW || t == ToolKind.DRAW_RECT
                || t == ToolKind.DRAW_ELLIPSE;
    }

    private void startRubber(PageView pv, MouseEvent e, ToolKind t) {
        Color c = EditStyle.get().stroke.get();
        if (t == ToolKind.DRAW_LINE || t == ToolKind.DRAW_ARROW) {
            rubberLine = new Line(e.getX(), e.getY(), e.getX(), e.getY());
            rubberLine.setStroke(c);
            rubberLine.setStrokeWidth(Math.max(1, EditStyle.get().lineWidth.get() * pv.pxPerPt()));
            pv.addInteraction(rubberLine);
        } else {
            rubber = new Rectangle(e.getX(), e.getY(), 0, 0);
            rubber.setStroke(c);
            rubber.setFill(EditStyle.get().fill.get() == null ? Color.TRANSPARENT
                    : EditStyle.get().fill.get().deriveColor(0, 1, 1, 0.6));
            rubber.setStrokeWidth(Math.max(1, EditStyle.get().lineWidth.get() * pv.pxPerPt()));
            pv.addInteraction(rubber);
        }
    }

    private void updateRubber(MouseEvent e) {
        double x = e.getX();
        double y = e.getY();
        if (e.isShiftDown()) {
            // Shift: straight lines (multiples of 45 degrees) and squares / circles
            double w = x - pressX;
            double h = y - pressY;
            if (rubberLine != null) {
                double ang = Math.round(Math.atan2(h, w) / (Math.PI / 4)) * (Math.PI / 4);
                double len = Math.hypot(w, h);
                x = pressX + len * Math.cos(ang);
                y = pressY + len * Math.sin(ang);
            } else {
                double side = Math.max(Math.abs(w), Math.abs(h));
                x = pressX + Math.signum(w) * side;
                y = pressY + Math.signum(h) * side;
            }
        }
        if (rubberLine != null) {
            rubberLine.setEndX(x);
            rubberLine.setEndY(y);
        } else if (rubber != null) {
            rubber.setX(Math.min(pressX, x));
            rubber.setY(Math.min(pressY, y));
            rubber.setWidth(Math.abs(x - pressX));
            rubber.setHeight(Math.abs(y - pressY));
        }
    }

    private void finishShape(PageView pv, MouseEvent e) {
        double ex;
        double ey;
        if (rubberLine != null) {
            ex = rubberLine.getEndX();
            ey = rubberLine.getEndY();
        } else if (rubber != null) {
            boolean left = rubber.getX() < pressX;
            boolean up = rubber.getY() < pressY;
            ex = left ? rubber.getX() : rubber.getX() + rubber.getWidth();
            ey = up ? rubber.getY() : rubber.getY() + rubber.getHeight();
        } else {
            return;
        }
        pv.clearInteraction();
        rubber = null;
        rubberLine = null;
        if (Math.hypot(ex - pressX, ey - pressY) < 4) {
            return; // a click, not a drag
        }
        double[] a = pv.toPdf(pressX, pressY);
        double[] b = pv.toPdf(ex, ey);
        EditStyle st = EditStyle.get();
        Block.Shape.Type type = switch (drawing) {
            case DRAW_ARROW -> Block.Shape.Type.ARROW;
            case DRAW_RECT -> Block.Shape.Type.RECTANGLE;
            case DRAW_ELLIPSE -> Block.Shape.Type.ELLIPSE;
            default -> Block.Shape.Type.LINE;
        };
        boolean filled = type == Block.Shape.Type.RECTANGLE || type == Block.Shape.Type.ELLIPSE;
        Block.Shape shape = new Block.Shape(type, a[0], a[1], b[0], b[1], EditStyle.rgb(st.stroke.get()),
                filled ? EditStyle.rgb(st.fill.get()) : null, st.lineWidth.get(), st.dashed.get(), 1);
        Block block = Block.shape(BlockService.newId(), shape);
        int page = pv.pageIndex();
        run(page, BlockService.add(page, block), () -> select(block, page));
    }

    // ------------------------------------------------------------------ text editing

    private void createTextAt(PageView pv, double[] pdf) {
        if (!canEdit()) {
            host.status(I18n.t("status.editNotAllowed"));
            return;
        }
        int rot = pv.info().rotation();
        EditStyle st = EditStyle.get();
        Paragraph p = new Paragraph("", st.textStyle(), st.align.get(), st.lineSpacing.get(),
                st.textStyle().size() * 0.4, st.list.get());
        // width: up to the right margin as displayed (at least 120 pt)
        double maxW = io.github.pdfx.core.geom.PageGeometry.displayWidth(pv.info(), 0);
        double[] d = pv.toLocal(pdf[0], pdf[1]);
        double leftPt = d[0] / pv.pxPerPt();
        double w = Math.max(120, Math.min(320, maxW - leftPt - 36));
        Block b = Block.text(BlockService.newId(), pdf[0], pdf[1], w, rot, List.of(p));
        openEditor(pv, b, true);
    }

    /** Opens the in-place editor over a text block. */
    void openEditor(PageView pv, Block b, boolean isNew) {
        openEditor(pv, b, isNew, null);
    }

    /** Edits an existing paragraph of the page; it is replaced by a block only if the text is changed. */
    void openParagraphEditor(PageView pv, io.github.pdfx.core.content.ParagraphService.Group g, double[] at) {
        var faces = faces();
        Block b = io.github.pdfx.core.content.ParagraphService.toBlock(g, pv.info().rotation(), BlockService.newId(),
                faces);
        openEditor(pv, b, false, g, at);
    }

    /** Fonts for the document: its own embedded fonts first (edited text keeps the original look). */
    private io.github.pdfx.core.content.Fonts faces() {
        return ctx.session().fonts();
    }

    private void openEditor(PageView pv, Block b, boolean isNew, io.github.pdfx.core.content.ParagraphService.Group g) {
        openEditor(pv, b, isNew, g, null);
    }

    private void openEditor(PageView pv, Block b, boolean isNew, io.github.pdfx.core.content.ParagraphService.Group g,
                            double[] at) {
        commitEditor();
        if (!canEdit()) {
            host.status(I18n.t("status.editNotAllowed"));
            return;
        }
        if (!isNew && ctx.session().signedHint() && !host.confirmSignedEdit()) {
            return;
        }
        editing = b;
        editingPage = pv.pageIndex();
        creating = isNew;
        replacing = g;
        RichTextEditor ed = new RichTextEditor(b, pv.pxPerPt(), faces(), this::commitEditor);
        double[] tl = pv.toLocal(b.x(), b.y());
        ed.relocate(tl[0], tl[1]);
        if (g != null) {
            // hide the original lines (they are part of the page image) under the editor
            var bx = g.bounds().inflate(1.5);
            double[] c1 = pv.toLocal(bx.x1(), bx.y1());
            double[] c2 = pv.toLocal(bx.x2(), bx.y2());
            double x = Math.min(c1[0], c2[0]) - tl[0];
            double y = Math.min(c1[1], c2[1]) - tl[1];
            ed.addMask(x, y, Math.abs(c2[0] - c1[0]), Math.abs(c2[1] - c1[1]));
        }
        ed.setOnCaretStyle(p -> EditStyle.get().load(p));
        editor = ed;
        pv.interactionLayer().getChildren().add(ed);
        pv.refreshOverlays();
        if (at != null) {
            double[] local = pv.toLocal(at[0], at[1]);
            ed.applyCss();
            ed.layout();
            ed.placeCaret(local[0] - tl[0], local[1] - tl[1]);
        }
        Platform.runLater(ed::requestFocus);
        host.status(I18n.t(g != null ? "status.paragraphEditing" : "status.blockEditing"));
    }

    void commitEditor() {
        RichTextEditor ed = editor;
        if (ed == null) {
            return;
        }
        Block b = ed.toBlock();
        boolean isNew = creating;
        int page = editingPage;
        Block orig = editing;
        var group = replacing;
        editor = null;
        editing = null;
        editingPage = -1;
        replacing = null;
        ed.dispose();
        if (ed.getParent() instanceof Pane p) {
            p.getChildren().remove(ed);
        }
        viewport.scrollPane().requestFocus();
        boolean empty = b.plainText().isBlank();
        boolean unchanged = b.paragraphs().equals(orig.paragraphs());
        // if the change cannot be made, the typed text is not lost: the editor opens again with it
        Runnable reopen = () -> {
            PageView pv = viewport.pageView(page);
            if (pv != null && editor == null) {
                openEditor(pv, b, isNew || group != null, null);
                if (group != null) {
                    host.status(I18n.t("status.editKept"));
                }
            }
        };
        if (group != null) {
            if (!unchanged) {
                // the paragraph becomes a PDFx block (or disappears when emptied)
                Command c = empty ? TextEditService.replaceRuns(page, group.runs(), group.texts(), "Delete Text",
                        (doc, pg) -> List.of())
                        : io.github.pdfx.core.content.ParagraphService.replace(page, group, b);
                run(page, c, () -> {
                    if (!empty) {
                        select(b, page);
                    }
                }, empty ? null : reopen);
            } else {
                refresh(page);
            }
        } else if (isNew) {
            if (!empty) {
                run(page, BlockService.add(page, b), () -> select(b, page), reopen);
            }
        } else if (empty) {
            run(page, BlockService.delete(page, orig.id()), null);
        } else if (!unchanged) {
            run(page, BlockService.update(page, orig.id(), b), () -> select(b, page), reopen);
        } else {
            refresh(page);
        }
    }

    /** True while the rich editor has keyboard focus (menu shortcuts then go to it). */
    boolean editorFocused() {
        return editor != null && editor.isFocused();
    }

    // ------------------------------------------------------------------ format changes from the Edit panel

    @Override
    public void formatChanged(EditStyle.Change change) {
        EditStyle st = EditStyle.get();
        if (editor != null) {
            // while typing: the selected characters (or the paragraphs, for paragraph settings)
            switch (change) {
                case ALIGN, LIST, LINE_SPACING, PRESET -> editor.applyParagraph(p -> restyle(p, change, st));
                default -> editor.applyStyle(s -> restyleStyle(s, change, st));
            }
            // back to typing after a one-click change (Bold, alignment ...); never while the user is typing in
            // a format box (font name, size): taking focus from it would make it commit and change again
            RichTextEditor ed = editor;
            Platform.runLater(() -> {
                var scene = ed.getScene();
                var fo = scene == null ? null : scene.getFocusOwner();
                if (editor == ed && !(fo instanceof javafx.scene.control.TextInputControl)
                        && !(fo instanceof javafx.scene.control.ComboBoxBase<?>)
                        && !(fo instanceof javafx.scene.control.Spinner<?>)) {
                    ed.requestFocus();
                }
            });
            return;
        }
        Block b = current(selected, selectedPage);
        if (b == null) {
            return; // only the defaults for new content change
        }
        Block changed;
        if (b.kind() == Block.Kind.TEXT) {
            List<Paragraph> ps = new ArrayList<>();
            for (Paragraph p : b.paragraphs()) {
                ps.add(restyle(p, change, st));
            }
            changed = b.withParagraphs(ps);
        } else if (b.kind() == Block.Kind.SHAPE) {
            Block.Shape s = b.shape();
            changed = switch (change) {
                case STROKE -> b.withShape(s.withStroke(EditStyle.rgb(st.stroke.get())));
                case FILL -> b.withShape(s.withFill(EditStyle.rgb(st.fill.get())));
                case LINE_WIDTH -> b.withShape(s.withLineWidth(st.lineWidth.get()));
                case DASH -> b.withShape(new Block.Shape(s.type(), s.x1(), s.y1(), s.x2(), s.y2(), s.stroke(),
                        s.fill(), s.lineWidth(), st.dashed.get(), s.opacity()));
                default -> b;
            };
        } else {
            return;
        }
        if (changed != b) {
            int page = selectedPage;
            select(changed, page);
            run(page, BlockService.update(page, b.id(), changed), null);
        }
    }

    /** One character style changed the way a format control says. */
    private static TextStyle restyleStyle(TextStyle s, EditStyle.Change change, EditStyle st) {
        return switch (change) {
            case FONT -> s.withFamily(st.family.get());
            case SIZE -> s.withSize(st.size.get());
            case COLOR -> s.withColor(EditStyle.rgb(st.color.get()));
            case BOLD -> s.withBold(st.bold.get());
            case ITALIC -> s.withItalic(st.italic.get());
            case UNDERLINE -> s.withUnderline(st.underline.get());
            case STRIKE -> s.withStrike(st.strike.get());
            default -> s;
        };
    }

    private static Paragraph restyle(Paragraph p, EditStyle.Change change, EditStyle st) {
        return switch (change) {
            case FONT, SIZE, COLOR, BOLD, ITALIC, UNDERLINE, STRIKE -> p.restyleAll(s -> restyleStyle(s, change, st));
            case ALIGN -> p.withAlign(st.align.get());
            case LIST -> p.withList(st.list.get());
            case LINE_SPACING -> p.withLineSpacing(st.lineSpacing.get());
            case PRESET -> st.preset.get().apply(p);
            default -> p;
        };
    }

    // ------------------------------------------------------------------ keyboard and commands

    boolean keyPressed(KeyEvent e) {
        Block b = current(selected, selectedPage);
        if (b == null || editor != null) {
            return false;
        }
        double step = e.isShiftDown() ? 10 : 1;
        PageView pv = viewport.pageView(selectedPage);
        switch (e.getCode()) {
            case DELETE, BACK_SPACE -> {
                deleteSelected();
                return true;
            }
            case ENTER -> {
                if (b.kind() == Block.Kind.TEXT && pv != null) {
                    openEditor(pv, b, false);
                    return true;
                }
                return false;
            }
            case ESCAPE -> {
                select(null, -1);
                return true;
            }
            case LEFT, RIGHT, UP, DOWN -> {
                if (pv == null) {
                    return false;
                }
                double x = e.getCode() == KeyCode.LEFT ? -step : e.getCode() == KeyCode.RIGHT ? step : 0;
                double y = e.getCode() == KeyCode.UP ? -step : e.getCode() == KeyCode.DOWN ? step : 0;
                Block changed = moved(pv, b, x * pv.pxPerPt(), y * pv.pxPerPt());
                int page = selectedPage;
                select(changed, page);
                run(page, BlockService.update(page, b.id(), changed), null);
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    void deleteSelected() {
        Block b = current(selected, selectedPage);
        if (b == null) {
            return;
        }
        int page = selectedPage;
        select(null, -1);
        run(page, BlockService.delete(page, b.id()), () -> host.status(I18n.t("status.objectDeleted")));
    }

    void arrangeSelected(boolean front) {
        Block b = current(selected, selectedPage);
        if (b != null) {
            run(selectedPage, BlockService.arrange(selectedPage, b.id(), front), null);
        }
    }

    /** Copy of the selected block, slightly offset (Edit > Duplicate). */
    void duplicateSelected() {
        Block b = current(selected, selectedPage);
        PageView pv = viewport.pageView(selectedPage);
        if (b == null || pv == null || b.kind() == Block.Kind.IMAGE) {
            return;
        }
        Block copy = moved(pv, b, 12 * pv.pxPerPt(), 12 * pv.pxPerPt());
        copy = copy.withId(BlockService.newId());
        int page = selectedPage;
        Block fin = copy;
        run(page, BlockService.add(page, copy), () -> select(fin, page));
    }

    /** Adds a text block with a preset (Title, Heading, ...) near the top-left of the visible page. */
    void addPresetText(Paragraph.Preset preset) {
        int page = viewport.currentPageProperty().get();
        PageView pv = viewport.pageView(page);
        if (pv == null) {
            return;
        }
        // finish and deselect first: the preset is for the new box, not for what was selected or edited
        commitEditor();
        select(null, -1);
        EditStyle.get().applyPreset(preset);
        var b = viewport.scrollPane().getViewportBounds();
        // a point near the top-left of what is visible of the page
        javafx.geometry.Point2D p = pv.sceneToLocal(viewport.scrollPane().localToScene(b.getWidth() * 0.2,
                b.getHeight() * 0.2));
        double lx = Math.max(36 * pv.pxPerPt(), Math.min(p.getX(), pv.getWidth() * 0.6));
        double ly = Math.max(36 * pv.pxPerPt(), Math.min(p.getY(), pv.getHeight() - 60));
        double[] pdf = pv.toPdf(lx, ly);
        createTextAt(pv, pdf);
    }
}
