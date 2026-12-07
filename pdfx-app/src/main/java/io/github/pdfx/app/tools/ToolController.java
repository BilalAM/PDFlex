package io.github.pdfx.app.tools;

import io.github.pdfx.app.AppPrefs;
import io.github.pdfx.app.Fx;
import io.github.pdfx.app.I18n;
import io.github.pdfx.app.viewer.DocumentContext;
import io.github.pdfx.app.viewer.PageView;
import io.github.pdfx.app.viewer.PdfViewport;
import io.github.pdfx.core.annot.AnnotationInfo;
import io.github.pdfx.core.annot.AnnotationKind;
import io.github.pdfx.core.annot.AnnotationService;
import io.github.pdfx.core.annot.Style;
import io.github.pdfx.core.geom.Box;
import io.github.pdfx.core.nav.LinkInfo;
import io.github.pdfx.core.text.PageText;
import io.github.pdfx.core.undo.Command;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.geometry.Point2D;
import javafx.scene.Cursor;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Ellipse;
import javafx.scene.shape.Line;
import javafx.scene.shape.Polyline;
import javafx.scene.shape.Rectangle;

/**
 * Mouse and keyboard interaction on pages for all tools. Holds the text selection and the selected
 * annotation. FX-thread only.
 */
public final class ToolController {

    private static final double DRAG_THRESHOLD = 3;
    private static final Color[] SWATCHES = {Color.web("#ffeb3b"), Color.web("#8bc34a"), Color.web("#4fc3f7"),
        Color.web("#f48fb1"), Color.web("#ff9800"), Color.web("#e53935"), Color.web("#1e40af"), Color.BLACK};
    private static final String[] SWATCH_KEYS = {"color.yellow", "color.green", "color.blue", "color.pink",
        "color.orange", "color.red", "color.navy", "color.black"};

    private enum Drag { NONE, SELECT_TEXT, PAN, MOVE_ANNOTATION, INK, SHAPE, MOVE_CONTENT }

    private final PdfViewport viewport;
    private final DocumentContext ctx;
    private final ToolHost host;
    private final ObjectProperty<ToolKind> tool = new SimpleObjectProperty<>(ToolKind.SELECT);
    private final BooleanProperty hasTextSelection = new SimpleBooleanProperty(false);
    private final ObjectProperty<AnnotationInfo> selectedAnnotation = new SimpleObjectProperty<>();

    // text selection
    private int selPage = -1;
    private int selAnchor = -1;
    private int selFocus = -1;

    // drag state
    private Drag drag = Drag.NONE;
    private PageView dragPage;
    private Point2D pressLocal;
    private Point2D pressScene;
    private double panStartX;
    private double panStartY;
    private boolean moved;
    private LinkInfo pendingLink;
    private final List<Double> inkPoints = new ArrayList<>();
    private Polyline inkLine;
    private javafx.scene.shape.Shape rubber;
    private double moveDx;
    private double moveDy;
    private ContextMenu openMenu;
    private io.github.pdfx.core.edit.TextEditService.TextRun hoveredRun;
    private int hoveredRunPage = -1;
    private javafx.scene.control.TextField inlineEditor;
    /** PDFx content blocks: text boxes, shapes and images created in Edit mode. */
    private final BlockTool blocks;
    /** Prepare a form: placing and editing fields. */
    private final FormDesignTool forms;
    // Edit tool: content being dragged / selected image
    private io.github.pdfx.core.edit.TextEditService.TextRun dragRun;
    private io.github.pdfx.core.edit.PageObjectService.PageObject dragObject;
    private io.github.pdfx.core.edit.PageObjectService.PageObject selectedObject;
    private int selectedObjectPage = -1;
    private io.github.pdfx.core.edit.PageObjectService.PageObject hoveredObject;
    private Box reselectBounds;
    private int reselectPage = -1;

    public ToolController(PdfViewport viewport, DocumentContext ctx, ToolHost host) {
        this.viewport = viewport;
        this.ctx = ctx;
        this.host = host;
        this.blocks = new BlockTool(viewport, ctx, host);
        this.forms = new FormDesignTool(viewport, ctx, host, tool);
        tool.addListener((o, a, b) -> {
            ToolSettings.get().setCurrent(b);
            if (b.isEditMode()) {
                blocks.activate();
            } else {
                blocks.deactivate();
            }
            if (a.isFormDesign() != b.isFormDesign()) {
                forms.deactivate();
                viewport.rebuildForms(); // live controls off while designing, back on for filling in
            }
            closeInlineEditor(false);
            hoveredRun = null;
            hoveredObject = null;
            selectedObject = null;
            cancelDrag();
            if (b != ToolKind.SELECT && !b.isTextMarkup()) {
                clearTextSelection();
            }
            selectAnnotation(null);
            viewport.refreshOverlays(); // show or hide the Edit Text outlines
            if (b == ToolKind.EDIT_TEXT) {
                host.status(I18n.t("status.editTextHint"));
            }
        });
        // a text selection refers to glyph indices; they change when the page text changes (edit, undo)
        ctx.addDocumentListener(c -> {
            if (c == io.github.pdfx.core.document.PdfSession.Change.PAGE_TEXT
                    || c == io.github.pdfx.core.document.PdfSession.Change.PAGES
                    || c == io.github.pdfx.core.document.PdfSession.Change.RELOADED) {
                if (selPage >= 0) {
                    clearTextSelection();
                }
            }
        });
    }

    public ObjectProperty<ToolKind> toolProperty() {
        return tool;
    }

    /** Edit panel: adds a text box with a style preset (Title, Heading 1, ...). */
    public void addPresetText(io.github.pdfx.core.content.Paragraph.Preset p) {
        if (!tool.get().isEditMode()) {
            tool.set(ToolKind.EDIT_TEXT);
        }
        blocks.addPresetText(p);
    }

    /** Edit panel: delete, front/back and duplicate for the selected content block. */
    public void deleteSelectedBlock() {
        blocks.deleteSelected();
    }

    public void arrangeSelectedBlock(boolean front) {
        blocks.arrangeSelected(front);
    }

    public void duplicateSelectedBlock() {
        blocks.duplicateSelected();
    }

    /** Prepare a form: finds fill-in lines, boxes and check boxes on all pages and adds fields there. */
    public void detectFields() {
        if (!canEditContent()) {
            host.status(I18n.t("status.editNotAllowed"));
            return;
        }
        Fx.then(ctx.session().submit(io.github.pdfx.core.document.Priority.EDIT, s -> {
            List<io.github.pdfx.core.forms.FieldDetector.Proposal> all = new java.util.ArrayList<>();
            for (int i = 0; i < s.pageCount(); i++) {
                all.addAll(io.github.pdfx.core.forms.FieldDetector.detect(s, i));
            }
            return all;
        }), found -> {
            if (found.isEmpty()) {
                host.status(I18n.t("status.noFieldsFound"));
                return;
            }
            Fx.then(ctx.session().submit(io.github.pdfx.core.document.Priority.EDIT,
                    s -> io.github.pdfx.core.forms.FieldDetector.addAll(s, found)), c -> Fx.then(
                    ctx.session().execute(c), v -> {
                        tool.set(ToolKind.FORM_SELECT);
                        host.status(I18n.t("status.fieldsFound", found.size()));
                    }, I18n.t("forms.detect")), I18n.t("forms.detect"));
        }, I18n.t("forms.detect"));
    }

    public void setTabOrder(io.github.pdfx.core.forms.FieldDetector.TabOrder order) {
        Fx.then(ctx.session().execute(io.github.pdfx.core.forms.FieldDetector.tabOrder(order)),
                v -> host.status(I18n.t("status.tabOrder")), I18n.t("forms.tabOrder"));
    }

    /** Prepare form panel: properties / delete of the selected field. */
    public void selectedFieldProperties() {
        forms.propertiesOfSelected();
    }

    public void deleteSelectedField() {
        forms.deleteSelected();
    }

    public BooleanProperty hasTextSelectionProperty() {
        return hasTextSelection;
    }

    public ObjectProperty<AnnotationInfo> selectedAnnotationProperty() {
        return selectedAnnotation;
    }

    // ------------------------------------------------------------------ selection API

    public List<double[]> selectionQuads(int page) {
        if (page != selPage || selAnchor < 0 || selFocus < 0) {
            return List.of();
        }
        PageText t = ctx.text(page);
        return t == null ? List.of() : t.lineQuads(selAnchor, selFocus);
    }

    public String selectedText() {
        if (selPage < 0 || selAnchor < 0) {
            return "";
        }
        PageText t = ctx.text(selPage);
        return t == null ? "" : t.textBetween(selAnchor, selFocus);
    }

    public void copySelection() {
        String text = selectedText();
        if (text.isEmpty()) {
            return;
        }
        if (!ctx.session().permissions().canCopy()) {
            host.status(I18n.t("status.copyNotAllowed"));
            return;
        }
        ClipboardContent cc = new ClipboardContent();
        cc.putString(text);
        Clipboard.getSystemClipboard().setContent(cc);
        host.status(I18n.t("status.copied", text.length()));
    }

    /** Selects all text of the current page. */
    public void selectAll() {
        int page = viewport.currentPageProperty().get();
        ctx.withText(page, t -> {
            if (t.isEmpty()) {
                host.status(I18n.t("status.noText"));
                return;
            }
            setTextSelection(page, 0, t.glyphCount() - 1);
        });
    }

    public void clearTextSelection() {
        int old = selPage;
        selPage = -1;
        selAnchor = -1;
        selFocus = -1;
        hasTextSelection.set(false);
        refresh(old);
        host.selectionChanged();
    }

    private void setTextSelection(int page, int anchor, int focus) {
        int old = selPage;
        selPage = page;
        selAnchor = anchor;
        selFocus = focus;
        hasTextSelection.set(anchor >= 0 && focus >= 0);
        if (old != page) {
            refresh(old);
        }
        refresh(page);
        host.selectionChanged();
    }

    /** Selects a comment on the page (from the Comments panel); null clears the selection. */
    public void showSelectedAnnotation(AnnotationInfo a) {
        if (tool.get() != ToolKind.SELECT && a != null) {
            tool.set(ToolKind.SELECT);
        }
        selectAnnotation(a);
    }

    private void selectAnnotation(AnnotationInfo a) {
        AnnotationInfo old = selectedAnnotation.get();
        selectedAnnotation.set(a);
        if (old != null) {
            refresh(old.pageIndex());
        }
        if (a != null) {
            refresh(a.pageIndex());
        }
        host.selectionChanged();
    }

    private void refresh(int page) {
        if (page >= 0) {
            PageView pv = viewport.pageView(page);
            if (pv != null) {
                pv.refreshOverlays();
            }
        }
    }

    /** Draws the selection frame of the selected annotation. */
    public void decorate(PageView pv, Pane layer) {
        layer.getChildren().clear();
        if (tool.get().isEditMode()) {
            blocks.decorate(pv, layer);
            for (var l : ctx.links(pv.pageIndex())) {
                Box r = pv.toLocal(l.rect());
                Rectangle box = new Rectangle(r.x1(), r.y1(), r.width(), r.height());
                box.getStyleClass().add("edit-link");
                box.setMouseTransparent(true);
                layer.getChildren().add(box);
            }
        }
        if (tool.get().isFormDesign()) {
            forms.decorate(pv, layer);
            return;
        }
        if (tool.get() == ToolKind.EDIT_TEXT) {
            int pg = pv.pageIndex();
            List<io.github.pdfx.core.edit.PageObjectService.PageObject> objects = ctx.pageObjects(pg);
            if (reselectBounds != null && reselectPage == pg) {
                for (var o : objects) {
                    if (Math.abs(o.bounds().x1() - reselectBounds.x1()) < 0.5
                            && Math.abs(o.bounds().y1() - reselectBounds.y1()) < 0.5) {
                        selectedObject = o;
                        selectedObjectPage = pg;
                        reselectBounds = null;
                        break;
                    }
                }
            }
            for (var o : objects) {
                Box r = pv.toLocal(o.bounds()).inflate(1);
                Rectangle box = new Rectangle(r.x1(), r.y1(), r.width(), r.height());
                boolean selected = selectedObject != null && selectedObjectPage == pg && selectedObject.index() == o.index();
                boolean hovered = hoveredObject != null && hoveredObject.index() == o.index() && hoveredRunPage == pg;
                box.getStyleClass().add(selected ? "edit-object-selected" : hovered ? "edit-object-hover" : "edit-object");
                layer.getChildren().add(box);
            }
            if (drag == Drag.MOVE_CONTENT && dragPage == pv && moved) {
                Box src = dragRun != null ? dragRun.bounds() : dragObject != null ? dragObject.bounds() : null;
                if (src != null) {
                    Box r = pv.toLocal(src).inflate(2);
                    Rectangle ghost = new Rectangle(r.x1() + moveDx, r.y1() + moveDy, r.width(), r.height());
                    ghost.getStyleClass().add("edit-drag-preview");
                    layer.getChildren().add(ghost);
                }
            }
            // existing text as Acrobat shows it: one box per paragraph
            for (var g : io.github.pdfx.core.content.ParagraphService.group(ctx.textRuns(pv.pageIndex()))) {
                Box r = pv.toLocal(g.bounds()).inflate(2);
                Rectangle box = new Rectangle(r.x1(), r.y1(), r.width(), r.height());
                boolean hovered = hoveredRun != null && hoveredRunPage == pv.pageIndex()
                        && g.runs().contains(hoveredRun.index());
                box.getStyleClass().add(hovered ? "edit-run-hover" : "edit-run");
                box.setMouseTransparent(true);
                layer.getChildren().add(box);
            }
        }
        AnnotationInfo sel = current(selectedAnnotation.get());
        if (sel == null || sel.pageIndex() != pv.pageIndex()) {
            return;
        }
        Box r = pv.toLocal(sel.rect()).inflate(3);
        double dx = drag == Drag.MOVE_ANNOTATION && dragPage == pv ? moveDx : 0;
        double dy = drag == Drag.MOVE_ANNOTATION && dragPage == pv ? moveDy : 0;
        Rectangle frame = new Rectangle(r.x1() + dx, r.y1() + dy, r.width(), r.height());
        frame.getStyleClass().add("annotation-selection");
        layer.getChildren().add(frame);
        // no corner handles: a comment is moved by dragging it (handles would promise resizing)
    }

    /** Returns the up-to-date info for the same annotation (models are reloaded after edits). */
    private AnnotationInfo current(AnnotationInfo a) {
        if (a == null) {
            return null;
        }
        for (AnnotationInfo x : ctx.annotations(a.pageIndex())) {
            if (x.annotation().getCOSObject() == a.annotation().getCOSObject()) {
                return x;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ hit testing

    private AnnotationInfo annotationAt(int page, double x, double y, double tolerancePt) {
        AnnotationInfo best = null;
        double bestArea = Double.MAX_VALUE;
        for (AnnotationInfo a : ctx.annotations(page)) {
            if (a.isReply()) {
                continue; // replies are shown in the comments panel, not on the page
            }
            if (a.rect().inflate(tolerancePt).contains(x, y) && hitsStroke(a, x, y, tolerancePt)) {
                double area = a.rect().width() * a.rect().height();
                if (area < bestArea) {
                    bestArea = area;
                    best = a;
                }
            }
        }
        return best;
    }

    /**
     * Lines, drawings and unfilled shapes are hit on their strokes only (not anywhere in their box), so that
     * text and other comments inside them can still be clicked.
     */
    private static boolean hitsStroke(AnnotationInfo a, double x, double y, double tolerancePt) {
        if (a.kind() == null || a.annotation() == null) {
            return true;
        }
        var d = a.annotation().getCOSObject();
        double tol = Math.max(4, tolerancePt + 2);
        try {
            switch (a.kind()) {
                case SQUARE, CIRCLE -> {
                    if (d.getDictionaryObject(org.apache.pdfbox.cos.COSName.getPDFName("IC")) instanceof
                            org.apache.pdfbox.cos.COSArray ic && ic.size() > 0) {
                        return true; // filled
                    }
                    var inner = a.rect().inflate(-tol);
                    return inner.width() <= 0 || inner.height() <= 0 || !inner.contains(x, y);
                }
                case LINE -> {
                    var l = d.getCOSArray(org.apache.pdfbox.cos.COSName.L);
                    if (l == null || l.size() < 4) {
                        return true;
                    }
                    return segment(x, y, num(l, 0), num(l, 1), num(l, 2), num(l, 3)) <= tol;
                }
                case INK -> {
                    var list = d.getCOSArray(org.apache.pdfbox.cos.COSName.getPDFName("InkList"));
                    if (list == null) {
                        return true;
                    }
                    for (int i = 0; i < list.size(); i++) {
                        if (list.getObject(i) instanceof org.apache.pdfbox.cos.COSArray pts) {
                            for (int k = 0; k + 3 < pts.size(); k += 2) {
                                if (segment(x, y, num(pts, k), num(pts, k + 1), num(pts, k + 2), num(pts, k + 3)) <= tol) {
                                    return true;
                                }
                            }
                        }
                    }
                    return false;
                }
                default -> {
                    return true;
                }
            }
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static double num(org.apache.pdfbox.cos.COSArray a, int i) {
        return a.getObject(i) instanceof org.apache.pdfbox.cos.COSNumber n ? n.floatValue() : 0;
    }

    private static double segment(double px, double py, double ax, double ay, double bx, double by) {
        double dx = bx - ax;
        double dy = by - ay;
        double len = dx * dx + dy * dy;
        double t = len == 0 ? 0 : Math.max(0, Math.min(1, ((px - ax) * dx + (py - ay) * dy) / len));
        return Math.hypot(px - (ax + t * dx), py - (ay + t * dy));
    }

    private LinkInfo linkAt(int page, double x, double y) {
        for (LinkInfo l : ctx.links(page)) {
            if (l.rect().contains(x, y)) {
                return l;
            }
        }
        return null;
    }

    private int glyphAt(PageText t, double x, double y) {
        if (t == null) {
            return -1;
        }
        return t.glyphAt(x, y);
    }

    // ------------------------------------------------------------------ mouse

    /** True if the event comes from an interactive control on the page (inline editor, form field). */
    private static boolean fromControl(MouseEvent e) {
        Object t = e.getTarget();
        javafx.scene.Node n = t instanceof javafx.scene.Node node ? node : null;
        while (n != null && !(n instanceof PageView)) {
            if (n instanceof javafx.scene.control.Control) {
                return true;
            }
            n = n.getParent();
        }
        return false;
    }

    public void pressed(PageView pv, MouseEvent e) {
        if (fromControl(e)) {
            return; // let text fields keep focus and caret handling
        }
        if (inlineEditor != null) {
            closeInlineEditorCommit();
        }
        if (openMenu != null) {
            openMenu.hide();
            openMenu = null;
        }
        viewport.scrollPane().requestFocus();
        if (e.getButton() != MouseButton.PRIMARY) {
            return;
        }
        double[] pdf = pv.toPdf(e.getX(), e.getY());
        dragPage = pv;
        pressLocal = new Point2D(e.getX(), e.getY());
        pressScene = new Point2D(e.getSceneX(), e.getSceneY());
        moved = false;
        pendingLink = null;
        int page = pv.pageIndex();
        PageText text = ctx.text(page);
        ToolKind t = tool.get();
        double tolerance = 3 / pv.pxPerPt();
        if (t.isFormDesign()) {
            forms.pressed(pv, e);
            drag = Drag.NONE;
            e.consume();
            return;
        }
        if (t.isEditMode() && t != ToolKind.ADD_IMAGE && t != ToolKind.ADD_LINK && blocks.pressed(pv, e, t)) {
            drag = Drag.NONE;
            e.consume();
            return;
        }

        switch (t) {
            case SELECT -> {
                AnnotationInfo a = annotationAt(page, pdf[0], pdf[1], tolerance);
                if (a != null) {
                    clearTextSelection();
                    selectAnnotation(a);
                    if (e.getClickCount() == 2) {
                        Platform.runLater(() -> editComment(a));
                        drag = Drag.NONE;
                    } else {
                        // highlights and other text markups belong to their text: they are not dragged away
                        boolean anchored = a.kind() != null && a.kind().isTextMarkup();
                        drag = a.locked() || !canAnnotate() || anchored ? Drag.NONE : Drag.MOVE_ANNOTATION;
                        moveDx = 0;
                        moveDy = 0;
                    }
                    e.consume();
                    return;
                }
                selectAnnotation(null);
                pendingLink = linkAt(page, pdf[0], pdf[1]);
                int g = glyphAt(text, pdf[0], pdf[1]);
                if (g < 0 && text != null) {
                    // just beside the text (in the margin or between lines) also starts a selection
                    int n = text.nearestGlyph(pdf[0], pdf[1]);
                    if (n >= 0) {
                        Box b = text.glyphs().get(n).bounds();
                        double dx = Math.max(0, Math.max(b.x1() - pdf[0], pdf[0] - b.x2()));
                        double dy = Math.max(0, Math.max(b.y1() - pdf[1], pdf[1] - b.y2()));
                        if (Math.hypot(dx, dy) < 10) {
                            g = n;
                        }
                    }
                }
                if (g >= 0) {
                    startTextSelection(page, text, g, e.getClickCount());
                } else {
                    clearTextSelection();
                    startPan(e);
                }
            }
            case HAND -> {
                pendingLink = linkAt(page, pdf[0], pdf[1]);
                startPan(e);
            }
            case HIGHLIGHT, UNDERLINE, STRIKEOUT, SQUIGGLY -> {
                if (text == null) {
                    ctx.withText(page, x -> { });
                    return;
                }
                int g = text.glyphAt(pdf[0], pdf[1]);
                if (g < 0) {
                    g = text.nearestGlyph(pdf[0], pdf[1]);
                }
                if (g >= 0) {
                    startTextSelection(page, text, g, e.getClickCount());
                    if (e.getClickCount() >= 2 && hasTextSelection.get()) {
                        createMarkup(t); // double-click a word (triple-click a line) marks it, as in Acrobat
                    }
                } else {
                    host.status(I18n.t("status.noText"));
                }
            }
            case INK, SIGNATURE -> {
                if (t == ToolKind.INK && canAnnotate()) {
                    drag = Drag.INK;
                    inkPoints.clear();
                    inkPoints.add(pdf[0]);
                    inkPoints.add(pdf[1]);
                    inkLine = new Polyline(e.getX(), e.getY());
                    Color c = ToolSettings.get().colorProperty(t).get();
                    inkLine.setStroke(c);
                    inkLine.setStrokeWidth(ToolSettings.get().lineWidthProperty().get() * pv.pxPerPt());
                    inkLine.setStrokeLineCap(javafx.scene.shape.StrokeLineCap.ROUND);
                    inkLine.setStrokeLineJoin(javafx.scene.shape.StrokeLineJoin.ROUND);
                    pv.addInteraction(inkLine);
                }
            }
            case EDIT_TEXT -> {
                if (inlineEditor != null) {
                    return;
                }
                double tol = 2 / pv.pxPerPt();
                dragRun = runAt(page, pdf[0], pdf[1], tol);
                dragObject = dragRun == null ? objectAt(page, pdf[0], pdf[1]) : null;
                if (dragObject != null) {
                    selectedObject = dragObject;
                    selectedObjectPage = page;
                } else {
                    selectedObject = null;
                }
                drag = (dragRun != null || dragObject != null) && canEditContent() ? Drag.MOVE_CONTENT : Drag.NONE;
                moveDx = 0;
                moveDy = 0;
                pv.refreshOverlays();
            }
            case REDACT, ADD_LINK -> {
                drag = Drag.SHAPE;
                rubber = new Rectangle(e.getX(), e.getY(), 0, 0);
                rubber.getStyleClass().add(t == ToolKind.REDACT ? "redaction-rubber" : "link-rubber");
                pv.addInteraction(rubber);
            }
            case RECTANGLE, ELLIPSE, LINE, ARROW -> {
                if (canAnnotate()) {
                    drag = Drag.SHAPE;
                    rubber = switch (t) {
                        case RECTANGLE -> new Rectangle(e.getX(), e.getY(), 0, 0);
                        case ELLIPSE -> new Ellipse(e.getX(), e.getY(), 0, 0);
                        default -> new Line(e.getX(), e.getY(), e.getX(), e.getY());
                    };
                    rubber.setFill(null);
                    rubber.setStroke(ToolSettings.get().colorProperty(t).get());
                    rubber.setStrokeWidth(Math.max(1, ToolSettings.get().lineWidthProperty().get() * pv.pxPerPt()));
                    rubber.getStrokeDashArray().setAll(6.0, 4.0);
                    pv.addInteraction(rubber);
                }
            }
            default -> {
                // NOTE, FREE_TEXT, STAMP, EDIT_TEXT, ADD_IMAGE act on release
            }
        }
        e.consume();
    }

    // ------------------------------------------------------------------ Edit Text

    private io.github.pdfx.core.edit.TextEditService.TextRun runAt(int page, double x, double y, double tolPt) {
        io.github.pdfx.core.edit.TextEditService.TextRun best = null;
        double bestArea = Double.MAX_VALUE;
        for (var run : ctx.textRuns(page)) {
            Box b = run.bounds().inflate(tolPt);
            if (b.contains(x, y)) {
                double area = b.width() * b.height();
                if (area < bestArea) {
                    bestArea = area;
                    best = run;
                }
            }
        }
        return best;
    }

    private io.github.pdfx.core.edit.PageObjectService.PageObject objectAt(int page, double x, double y) {
        io.github.pdfx.core.edit.PageObjectService.PageObject best = null;
        double bestArea = Double.MAX_VALUE;
        for (var o : ctx.pageObjects(page)) {
            if (o.bounds().contains(x, y)) {
                double area = o.bounds().width() * o.bounds().height();
                if (area < bestArea) {
                    bestArea = area;
                    best = o;
                }
            }
        }
        return best;
    }

    private void deleteSelectedObject() {
        var o = selectedObject;
        int page = selectedObjectPage;
        if (o == null || !canEditContent()) {
            return;
        }
        selectedObject = null;
        Fx.then(ctx.session().execute(io.github.pdfx.core.edit.PageObjectService.delete(page, o.index(), o.bounds())),
                x -> host.status(I18n.t("status.objectDeleted")), I18n.t("error.editText"));
    }

    private void nudgeSelectedObject(double dxPx, double dyPx) {
        var o = selectedObject;
        int page = selectedObjectPage;
        PageView pv = viewport.pageView(page);
        if (o == null || pv == null || !canEditContent()) {
            return;
        }
        double[] v = pv.vectorToPdf(dxPx * pv.pxPerPt(), dyPx * pv.pxPerPt());
        reselectBounds = o.bounds().translate(v[0], v[1]);
        reselectPage = page;
        Fx.then(ctx.session().execute(io.github.pdfx.core.edit.PageObjectService.move(page, o.index(), o.bounds(),
                v[0], v[1])), null, I18n.t("error.editText"));
    }

    private boolean canEditContent() {
        var p = ctx.session().permissions();
        return !p.encrypted() || p.owner() || p.canModify();
    }

    private void addLink(int page, Box rect) {
        if (!canEditContent()) {
            host.status(I18n.t("status.editNotAllowed"));
            return;
        }
        io.github.pdfx.app.dialogs.Dialogs.link(null, -1, ctx.pages().size()).ifPresent(target -> Fx.then(
                ctx.session().execute(io.github.pdfx.core.nav.LinkService.add(page, rect, target)),
                v -> host.status(I18n.t("status.linkAdded")), I18n.t("tool.addLink")));
    }

    private io.github.pdfx.core.nav.LinkInfo linkAtPoint(int page, double x, double y) {
        for (var l : ctx.links(page)) {
            if (l.rect().inflate(1).contains(x, y)) {
                return l;
            }
        }
        return null;
    }

    /** The page's crop box in PDF space (for recognising centred lines), or null. */
    private io.github.pdfx.core.geom.Box cropBox(int page) {
        PageView pv = viewport.pageView(page);
        if (pv == null || pv.info() == null) {
            return null;
        }
        var i = pv.info();
        return new io.github.pdfx.core.geom.Box(i.cropX(), i.cropY(), i.cropX() + i.cropWidth(),
                i.cropY() + i.cropHeight());
    }

    /** The paragraph (group of lines) that contains a run. */
    private io.github.pdfx.core.content.ParagraphService.Group paragraphOf(int page,
            io.github.pdfx.core.edit.TextEditService.TextRun run) {
        for (var g : io.github.pdfx.core.content.ParagraphService.group(ctx.textRuns(page), cropBox(page))) {
            if (g.runs().contains(run.index())) {
                return g;
            }
        }
        return null;
    }

    /** Edits the paragraph around a run in the rich editor (reflows when changed). */
    private void editParagraph(PageView pv, io.github.pdfx.core.edit.TextEditService.TextRun run) {
        editParagraph(pv, run, null);
    }

    /** As {@link #editParagraph(PageView, io.github.pdfx.core.edit.TextEditService.TextRun)}, caret at a point. */
    private void editParagraph(PageView pv, io.github.pdfx.core.edit.TextEditService.TextRun run, double[] at) {
        if (!canEditContent()) {
            host.status(I18n.t("status.editNotAllowed"));
            return;
        }
        var g = paragraphOf(pv.pageIndex(), run);
        if (g != null) {
            blocks.openParagraphEditor(pv, g, at);
        } else {
            openInlineEditor(pv, run);
        }
    }

    /**
     * Finishes any text being typed (the block editor, the one-line editor) so that it becomes part of the
     * document before it is saved, printed, exported or closed.
     */
    public void commitPendingEdits() {
        closeInlineEditorCommit();
        blocks.commitEditor();
    }

    /** True while a text editor of the page has the keyboard (menu shortcuts are passed to it). */
    public boolean isEditingText() {
        return blocks.editorFocused() || inlineEditor != null;
    }

    /** Opens an in-place editor over a text run. Enter commits, Esc cancels, empty text deletes the run. */
    private void openInlineEditor(PageView pv, io.github.pdfx.core.edit.TextEditService.TextRun run) {
        closeInlineEditor(false);
        Box r = pv.toLocal(run.bounds());
        javafx.scene.control.TextField tf = new javafx.scene.control.TextField(run.text());
        tf.getStyleClass().add("inline-text-editor");
        double fontPx = Math.max(8, run.fontSize() * pv.pxPerPt() * 0.92);
        tf.setStyle(String.format(java.util.Locale.ROOT, "-fx-font-size: %.1fpx;%s", fontPx,
                run.bold() ? " -fx-font-weight: bold;" : ""));
        double height = Math.max(r.height() + 8, fontPx * 1.6);
        tf.setLayoutX(r.x1() - 4);
        tf.setLayoutY(r.y1() + r.height() / 2 - height / 2);
        tf.setPrefSize(Math.max(r.width() + 60, 160), height);
        tf.setMouseTransparent(false);
        int page = pv.pageIndex();
        Runnable commit = () -> {
            String text = tf.getText();
            closeInlineEditor(false);
            if (!text.equals(run.text())) {
                Fx.then(ctx.session().execute(io.github.pdfx.core.edit.TextEditService.replace(page, run.index(),
                        run.text(), text)), v -> host.status(text.isBlank() ? I18n.t("status.textDeleted")
                        : I18n.t("status.textEdited")), I18n.t("error.editText"));
            }
        };
        tf.setOnAction(e -> commit.run());
        tf.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                closeInlineEditor(false);
                e.consume();
            }
        });
        tf.focusedProperty().addListener((o, was, is) -> {
            if (!is && inlineEditor == tf) {
                commit.run();
            }
        });
        inlineEditor = tf;
        pv.interactionLayer().setMouseTransparent(false);
        pv.addInteraction(tf);
        Platform.runLater(() -> {
            tf.requestFocus();
            tf.selectAll();
        });
    }

    /** Clicking elsewhere on the page commits the edit (like leaving the field). */
    private void closeInlineEditorCommit() {
        javafx.scene.control.TextField tf = inlineEditor;
        if (tf != null) {
            tf.fireEvent(new javafx.event.ActionEvent());
        }
    }

    private void closeInlineEditor(boolean unused) {
        javafx.scene.control.TextField tf = inlineEditor;
        if (tf == null) {
            return;
        }
        inlineEditor = null;
        if (tf.getParent() instanceof Pane parent) {
            parent.getChildren().remove(tf);
            parent.setMouseTransparent(true);
        }
    }

    private void addImage(PageView pv, double localX, double localY) {
        javafx.stage.FileChooser fc = new javafx.stage.FileChooser();
        fc.setTitle(I18n.t("tool.addImage"));
        fc.getExtensionFilters().add(new javafx.stage.FileChooser.ExtensionFilter(I18n.t("filter.images"),
                "*.png", "*.jpg", "*.jpeg", "*.gif", "*.bmp"));
        fc.setInitialDirectory(AppPrefs.lastDirectory().toFile());
        java.io.File f = fc.showOpenDialog(Fx.owner());
        if (f == null) {
            return;
        }
        AppPrefs.setLastDirectory(f.toPath().getParent());
        try {
            byte[] bytes = java.nio.file.Files.readAllBytes(f.toPath());
            javafx.scene.image.Image probe = new javafx.scene.image.Image(new java.io.ByteArrayInputStream(bytes));
            if (probe.isError() || probe.getWidth() <= 0) {
                throw new java.io.IOException("Unsupported image: " + f.getName());
            }
            // natural size at 96 dpi, limited to 60% of the page width
            double maxW = io.github.pdfx.core.geom.PageGeometry.displayWidth(pv.info(), pv.viewRotation()) * 0.6;
            double wPt = Math.min(probe.getWidth() * 0.75, maxW);
            double hPt = wPt * probe.getHeight() / probe.getWidth();
            double[] a = pv.toPdf(localX, localY);
            double[] b = pv.toPdf(localX + wPt * pv.pxPerPt(), localY + hPt * pv.pxPerPt());
            // page content (as in Acrobat's Edit > Image), movable and resizable in Edit mode
            var geometry = io.github.pdfx.core.content.Block.image(io.github.pdfx.core.content.BlockService.newId(),
                    a[0], a[1], wPt, hPt, pv.info().rotation(), null);
            if (!canEditContent()) {
                host.status(I18n.t("status.editNotAllowed"));
                return;
            }
            Fx.then(ctx.session().execute(io.github.pdfx.core.content.BlockService.addImage(pv.pageIndex(), geometry,
                    bytes)), v -> { }, I18n.t("tool.addImage"));
            tool.set(ToolKind.EDIT_TEXT); // stay in Edit mode so the image can be placed and sized
            host.status(I18n.t("status.imageAdded"));
        } catch (java.io.IOException ex) {
            Fx.showError(I18n.t("tool.addImage"), ex);
        }
    }

    private void startTextSelection(int page, PageText text, int glyph, int clicks) {
        drag = Drag.SELECT_TEXT;
        if (clicks == 2) {
            int[] w = text.wordAround(glyph);
            setTextSelection(page, w[0], w[1]);
            drag = Drag.NONE;
        } else if (clicks >= 3) {
            int[] l = text.lineAround(glyph);
            setTextSelection(page, l[0], l[1]);
            drag = Drag.NONE;
        } else {
            setTextSelection(page, glyph, -1); // anchor only: nothing is selected until the mouse moves
        }
    }

    private void startPan(MouseEvent e) {
        drag = Drag.PAN;
        panStartX = viewport.scrollX();
        panStartY = viewport.scrollY();
        viewport.setCursor(Cursor.CLOSED_HAND);
    }

    public void dragged(PageView pv, MouseEvent e) {
        if (fromControl(e) || pressScene == null || pv != dragPage) {
            return;
        }
        if (tool.get().isEditMode() && blocks.dragged(pv, e)) {
            return;
        }
        if (tool.get().isFormDesign()) {
            forms.dragged(pv, e);
            return;
        }
        double dist = pressScene.distance(e.getSceneX(), e.getSceneY());
        if (dist > DRAG_THRESHOLD) {
            moved = true;
        }
        switch (drag) {
            case PAN -> {
                viewport.setScrollX(panStartX - (e.getSceneX() - pressScene.getX()));
                viewport.setScrollY(panStartY - (e.getSceneY() - pressScene.getY()));
            }
            case SELECT_TEXT -> {
                if (!moved) {
                    return;
                }
                PageText text = ctx.text(pv.pageIndex());
                if (text != null) {
                    double[] pdf = pv.toPdf(e.getX(), e.getY());
                    int g = text.nearestGlyph(pdf[0], pdf[1]);
                    if (g >= 0 && g != selFocus) {
                        selFocus = g;
                        hasTextSelection.set(true);
                        refresh(pv.pageIndex());
                        host.selectionChanged();
                    }
                }
                autoScroll(e);
            }
            case MOVE_ANNOTATION, MOVE_CONTENT -> {
                moveDx = e.getX() - pressLocal.getX();
                moveDy = e.getY() - pressLocal.getY();
                pv.refreshOverlays();
            }
            case INK -> {
                double[] pdf = pv.toPdf(e.getX(), e.getY());
                inkPoints.add(pdf[0]);
                inkPoints.add(pdf[1]);
                inkLine.getPoints().addAll(e.getX(), e.getY());
            }
            case SHAPE -> updateRubber(e);
            default -> {
                // nothing
            }
        }
        e.consume();
    }

    private void autoScroll(MouseEvent e) {
        Point2D p = viewport.scrollPane().sceneToLocal(e.getSceneX(), e.getSceneY());
        double h = viewport.scrollPane().getViewportBounds().getHeight();
        if (p.getY() < 20) {
            viewport.scrollBy(0, -20);
        } else if (p.getY() > h - 20) {
            viewport.scrollBy(0, 20);
        }
    }

    private void updateRubber(MouseEvent e) {
        double x0 = pressLocal.getX();
        double y0 = pressLocal.getY();
        double x1 = e.getX();
        double y1 = e.getY();
        if (rubber instanceof Rectangle r) {
            r.setX(Math.min(x0, x1));
            r.setY(Math.min(y0, y1));
            r.setWidth(Math.abs(x1 - x0));
            r.setHeight(Math.abs(y1 - y0));
        } else if (rubber instanceof Ellipse el) {
            el.setCenterX((x0 + x1) / 2);
            el.setCenterY((y0 + y1) / 2);
            el.setRadiusX(Math.abs(x1 - x0) / 2);
            el.setRadiusY(Math.abs(y1 - y0) / 2);
        } else if (rubber instanceof Line l) {
            if (e.isShiftDown()) {
                // constrain to 45 degree steps
                double ang = Math.round(Math.atan2(y1 - y0, x1 - x0) / (Math.PI / 4)) * (Math.PI / 4);
                double len = Math.hypot(x1 - x0, y1 - y0);
                x1 = x0 + Math.cos(ang) * len;
                y1 = y0 + Math.sin(ang) * len;
            }
            l.setEndX(x1);
            l.setEndY(y1);
        }
    }

    public void released(PageView pv, MouseEvent e) {
        if (fromControl(e) || pressScene == null) {
            return;
        }
        if (tool.get().isEditMode() && blocks.released(pv, e)) {
            pressScene = null;
            return;
        }
        if (tool.get().isFormDesign()) {
            forms.released(pv, e);
            pressScene = null;
            return;
        }
        Drag d = drag;
        drag = Drag.NONE;
        viewport.setCursor(Cursor.DEFAULT);
        ToolKind t = tool.get();
        int page = pv.pageIndex();
        double[] pdf = pv.toPdf(e.getX(), e.getY());
        try {
            if (!moved && pendingLink != null && (t == ToolKind.SELECT || t == ToolKind.HAND)) {
                clearTextSelection();
                follow(pendingLink);
                return;
            }
            switch (d) {
                case SELECT_TEXT -> {
                    if (!moved && hasTextSelection.get() && e.getClickCount() < 2) {
                        clearTextSelection();
                    }
                    if (t.isTextMarkup() && hasTextSelection.get()) {
                        createMarkup(t);
                    }
                }
                case MOVE_ANNOTATION -> {
                    AnnotationInfo a = current(selectedAnnotation.get());
                    if (moved && a != null) {
                        double[] v = pv.vectorToPdf(moveDx, moveDy);
                        moveDx = 0;
                        moveDy = 0;
                        run(AnnotationService.move(a, v[0], v[1]));
                    }
                    moveDx = 0;
                    moveDy = 0;
                    pv.refreshOverlays();
                }
                case MOVE_CONTENT -> {
                    if (moved) {
                        double[] v = pv.vectorToPdf(moveDx, moveDy);
                        if (dragRun != null) {
                            // the whole paragraph moves, as in Acrobat (not just the line under the mouse)
                            var g = paragraphOf(page, dragRun);
                            var cmd = g != null && g.runs().size() > 1
                                    ? io.github.pdfx.core.edit.TextEditService.moveRuns(page, g.runs(), g.texts(),
                                    v[0], v[1])
                                    : io.github.pdfx.core.edit.TextEditService.move(page, dragRun.index(),
                                    dragRun.text(), v[0], v[1]);
                            Fx.then(ctx.session().execute(cmd),
                                    x -> host.status(I18n.t("status.contentMoved")), I18n.t("error.editText"));
                        } else if (dragObject != null) {
                            reselectBounds = dragObject.bounds().translate(v[0], v[1]);
                            reselectPage = page;
                            Fx.then(ctx.session().execute(io.github.pdfx.core.edit.PageObjectService.move(page,
                                    dragObject.index(), dragObject.bounds(), v[0], v[1])),
                                    x -> host.status(I18n.t("status.contentMoved")), I18n.t("error.editText"));
                        }
                    } else if (dragRun != null) {
                        editParagraph(pv, dragRun, pdf); // as in Acrobat: click in text to edit it, caret there
                    } else if (dragObject != null) {
                        host.status(I18n.t("status.objectSelected"));
                    }
                    moveDx = 0;
                    moveDy = 0;
                    dragRun = null;
                    dragObject = null;
                    pv.refreshOverlays();
                }
                case INK -> {
                    pv.clearInteraction();
                    if (inkPoints.size() >= 4) {
                        double[] pts = new double[inkPoints.size()];
                        for (int i = 0; i < pts.length; i++) {
                            pts[i] = inkPoints.get(i);
                        }
                        run(AnnotationService.createInk(page, List.of(pts), style(t), author()));
                    }
                    inkPoints.clear();
                }
                case SHAPE -> {
                    pv.clearInteraction();
                    if (t == ToolKind.REDACT) {
                        double[] a = pv.toPdf(pressLocal.getX(), pressLocal.getY());
                        if (moved) {
                            ctx.addRedaction(page, new Box(a[0], a[1], pdf[0], pdf[1]));
                            host.status(I18n.t("status.redactionMarked", ctx.redactionCount() + 1));
                        } else {
                            // a click on a mark does not delete it by accident: it says how to remove it
                            for (Box b : List.copyOf(ctx.redactions(page))) {
                                if (b.contains(pdf[0], pdf[1])) {
                                    host.status(I18n.t("status.redactionRemoveHint"));
                                    break;
                                }
                            }
                        }
                    } else if (t == ToolKind.ADD_LINK) {
                        double[] a = pv.toPdf(pressLocal.getX(), pressLocal.getY());
                        Box r = moved ? new Box(a[0], a[1], pdf[0], pdf[1])
                                : new Box(pdf[0] - 40, pdf[1] - 8, pdf[0] + 40, pdf[1] + 8);
                        Platform.runLater(() -> addLink(page, r));
                    } else if (moved) {
                        createShape(pv, t, e);
                    }
                }
                default -> {
                    if (!moved) {
                        click(pv, t, pdf, e);
                    }
                }
            }
        } finally {
            pressScene = null;
            rubber = null;
            inkLine = null;
        }
        e.consume();
    }

    private void click(PageView pv, ToolKind t, double[] pdf, MouseEvent e) {
        if (t == ToolKind.EDIT_TEXT) {
            if (!canEditContent()) {
                host.status(I18n.t("status.editNotAllowed"));
                return;
            }
            var run = runAt(pv.pageIndex(), pdf[0], pdf[1], 2 / pv.pxPerPt());
            if (run != null) {
                editParagraph(pv, run, pdf);
            } else {
                host.status(I18n.t("status.noEditableText"));
            }
            return;
        }
        if (t == ToolKind.ADD_IMAGE) {
            if (canAnnotate()) {
                double lx = e.getX();
                double ly = e.getY();
                Platform.runLater(() -> addImage(pv, lx, ly));
            }
            return;
        }
        if (!canAnnotate() && t.creates() != null) {
            host.status(I18n.t("status.annotateNotAllowed"));
            return;
        }
        int page = pv.pageIndex();
        switch (t) {
            case NOTE -> Platform.runLater(() -> host.promptText(I18n.t("tool.note"), I18n.t("prompt.note"), "", true)
                    .filter(s -> !s.isBlank())
                    .ifPresent(s -> run(AnnotationService.createNote(page, pdf[0], pdf[1], s, style(t), author()))));
            case FREE_TEXT -> Platform.runLater(() -> host.promptText(I18n.t("tool.freetext"), I18n.t("prompt.freetext"),
                            "", true)
                    .filter(s -> !s.isBlank())
                    .ifPresent(s -> run(AnnotationService.createFreeText(page, pdf[0], pdf[1], s, style(t), author()))));
            case STAMP -> run(AnnotationService.createStamp(page, pdf[0], pdf[1],
                    ToolSettings.get().stampProperty().get(), author()));
            case SIGNATURE -> {
                double lx = e.getX();
                double ly = e.getY();
                Platform.runLater(() -> host.signature(false).ifPresent(sig -> placeSignature(pv, sig, lx, ly)));
            }
            default -> {
                // nothing
            }
        }
    }

    private void placeSignature(PageView pv, SignatureCodec.Signature sig, double lx, double ly) {
        double widthPx = 150 * pv.pxPerPt();
        List<double[]> strokes = new ArrayList<>();
        for (double[] s : sig.strokes()) {
            double[] out = new double[s.length];
            for (int i = 0; i + 1 < s.length; i += 2) {
                double[] p = pv.toPdf(lx + s[i] * widthPx, ly + s[i + 1] * widthPx);
                out[i] = p[0];
                out[i + 1] = p[1];
            }
            strokes.add(out);
        }
        if (!strokes.isEmpty()) {
            Style st = ToolSettings.get().styleFor(ToolKind.SIGNATURE);
            Style signatureStyle = new Style(st.rgb(), null, 1f, 1.6f, st.fontSize());
            run(AnnotationService.createInk(pv.pageIndex(), strokes, signatureStyle, author()));
            tool.set(ToolKind.SELECT);
        }
    }

    private void createShape(PageView pv, ToolKind t, MouseEvent e) {
        double[] a = pv.toPdf(pressLocal.getX(), pressLocal.getY());
        double ex = e.getX();
        double ey = e.getY();
        if (rubber instanceof Line l) {
            ex = l.getEndX();
            ey = l.getEndY();
        }
        double[] b = pv.toPdf(ex, ey);
        Style st = style(t);
        Command c = switch (t) {
            case RECTANGLE -> AnnotationService.createShape(pv.pageIndex(), AnnotationKind.SQUARE,
                    new Box(a[0], a[1], b[0], b[1]), st, author());
            case ELLIPSE -> AnnotationService.createShape(pv.pageIndex(), AnnotationKind.CIRCLE,
                    new Box(a[0], a[1], b[0], b[1]), st, author());
            case LINE -> AnnotationService.createLine(pv.pageIndex(), a[0], a[1], b[0], b[1], false, st, author());
            default -> AnnotationService.createLine(pv.pageIndex(), a[0], a[1], b[0], b[1], true, st, author());
        };
        run(c);
    }

    private void createMarkup(ToolKind t) {
        createMarkup(t.creates(), style(t));
    }

    /** Creates a text markup over the current text selection. */
    public void createMarkup(AnnotationKind kind, Style style) {
        if (!canAnnotate()) {
            host.status(I18n.t("status.annotateNotAllowed"));
            return;
        }
        List<double[]> quads = selectionQuads(selPage);
        if (quads.isEmpty()) {
            return;
        }
        String text = selectedText();
        int page = selPage;
        clearTextSelection();
        run(AnnotationService.createTextMarkup(page, kind, quads, style, author(), text));
    }

    public void createMarkupFromSelection(ToolKind t) {
        createMarkup(t.creates(), style(t));
    }

    public void moved(PageView pv, MouseEvent e) {
        double[] pdf = pv.toPdf(e.getX(), e.getY());
        int page = pv.pageIndex();
        ToolKind t = tool.get();
        if (t.isEditMode() && blocks.moved(pv, e)) {
            return; // over a block or a handle
        }
        if (t.isFormDesign()) {
            forms.moved(pv, e);
            return;
        }
        if (t == ToolKind.EDIT_TEXT) {
            var run = runAt(page, pdf[0], pdf[1], 2 / pv.pxPerPt());
            var obj = run == null ? objectAt(page, pdf[0], pdf[1]) : null;
            boolean changed = (run == null ? hoveredRun != null
                    : hoveredRun == null || hoveredRun.index() != run.index() || hoveredRunPage != page)
                    || (obj == null ? hoveredObject != null : hoveredObject == null || hoveredObject.index() != obj.index());
            hoveredRun = run;
            hoveredObject = obj;
            hoveredRunPage = run != null || obj != null ? page : -1;
            if (changed) {
                pv.refreshOverlays();
            }
            pv.setCursor(run != null ? Cursor.TEXT : obj != null ? Cursor.MOVE : Cursor.DEFAULT);
            host.status(run != null ? I18n.t("status.clickToEdit", run.text())
                    : obj != null ? I18n.t("status.dragObject") : null);
            return;
        }
        if (t == ToolKind.ADD_IMAGE) {
            pv.setCursor(Cursor.CROSSHAIR);
            return;
        }
        LinkInfo link = linkAt(page, pdf[0], pdf[1]);
        Cursor c = Cursor.DEFAULT;
        String status = null;
        if (link != null && (t == ToolKind.SELECT || t == ToolKind.HAND)) {
            c = Cursor.HAND;
            status = link.describe();
        } else if (t == ToolKind.HAND) {
            c = Cursor.OPEN_HAND;
        } else if (t == ToolKind.SELECT) {
            AnnotationInfo a = annotationAt(page, pdf[0], pdf[1], 3 / pv.pxPerPt());
            if (a != null) {
                c = a.locked() ? Cursor.DEFAULT : Cursor.MOVE;
                status = a.displayType() + (a.contents() != null && !a.contents().isBlank()
                        ? ": " + abbreviate(a.contents()) : "");
            } else if (glyphAt(ctx.text(page), pdf[0], pdf[1]) >= 0) {
                c = Cursor.TEXT;
            }
        } else if (t.isTextMarkup()) {
            c = Cursor.TEXT;
        } else if (t.creates() != null || t == ToolKind.REDACT || t == ToolKind.ADD_LINK) {
            c = Cursor.CROSSHAIR;
        }
        pv.setCursor(c);
        host.status(status);
    }

    public void exited(PageView pv, MouseEvent e) {
        host.status(null);
    }

    private static String abbreviate(String s) {
        String one = s.replace('\n', ' ').strip();
        return one.length() > 80 ? one.substring(0, 77) + "…" : one;
    }

    private void follow(LinkInfo link) {
        if (link.destination() != null) {
            viewport.goTo(link.destination());
        } else if (link.uri() != null) {
            host.openExternal(link.uri());
        } else if (link.namedAction() != null) {
            switch (link.namedAction()) {
                case "NextPage" -> viewport.nextPage();
                case "PrevPage" -> viewport.previousPage();
                case "FirstPage" -> viewport.firstPage();
                case "LastPage" -> viewport.lastPage();
                default -> host.status(I18n.t("status.unsupportedAction", link.namedAction()));
            }
        }
    }

    private void cancelDrag() {
        if (dragPage != null) {
            dragPage.clearInteraction();
        }
        drag = Drag.NONE;
        pressScene = null;
        inkPoints.clear();
    }

    // ------------------------------------------------------------------ keyboard

    public boolean keyPressed(KeyEvent e) {
        if (tool.get().isEditMode() && blocks.keyPressed(e)) {
            return true;
        }
        if (tool.get().isFormDesign() && forms.keyPressed(e)) {
            return true;
        }
        if (e.getCode() == KeyCode.ESCAPE) {
            cancelDrag();
            clearTextSelection();
            selectAnnotation(null);
            tool.set(ToolKind.SELECT);
            return true;
        }
        if (tool.get() == ToolKind.EDIT_TEXT && selectedObject != null) {
            double step = e.isShiftDown() ? 10 : 1;
            switch (e.getCode()) {
                case DELETE, BACK_SPACE -> {
                    deleteSelectedObject();
                    return true;
                }
                case LEFT -> {
                    nudgeSelectedObject(-step, 0);
                    return true;
                }
                case RIGHT -> {
                    nudgeSelectedObject(step, 0);
                    return true;
                }
                case UP -> {
                    nudgeSelectedObject(0, -step);
                    return true;
                }
                case DOWN -> {
                    nudgeSelectedObject(0, step);
                    return true;
                }
                default -> {
                    // fall through to the general shortcuts
                }
            }
        }
        if ((e.getCode() == KeyCode.DELETE || e.getCode() == KeyCode.BACK_SPACE) && selectedAnnotation.get() != null) {
            deleteSelectedAnnotation();
            return true;
        }
        return false;
    }

    public void deleteSelectedAnnotation() {
        AnnotationInfo a = current(selectedAnnotation.get());
        if (a != null && !a.locked() && canAnnotate()) {
            selectAnnotation(null);
            run(AnnotationService.delete(a));
        }
    }

    // ------------------------------------------------------------------ context menu

    public void contextMenu(PageView pv, ContextMenuEvent e) {
        double[] pdf = pv.toPdf(e.getX(), e.getY());
        int page = pv.pageIndex();
        ContextMenu menu = new ContextMenu();
        var link = linkAtPoint(page, pdf[0], pdf[1]);
        if (link != null && canEditContent()) {
            MenuItem editLink = new MenuItem(I18n.t("ctx.editLink"));
            editLink.setOnAction(x -> io.github.pdfx.app.dialogs.Dialogs.link(link.uri(),
                    link.destination() == null ? -1 : link.destination().pageIndex(), ctx.pages().size())
                    .ifPresent(target -> Fx.then(ctx.session().execute(io.github.pdfx.core.nav.LinkService.update(page,
                            link.rect(), target)), null, I18n.t("ctx.editLink"))));
            MenuItem removeLink = new MenuItem(I18n.t("ctx.removeLink"));
            removeLink.setOnAction(x -> Fx.then(ctx.session().execute(io.github.pdfx.core.nav.LinkService.remove(page,
                    link.rect())), v -> host.status(I18n.t("status.linkRemoved")), I18n.t("ctx.removeLink")));
            menu.getItems().addAll(editLink, removeLink, new javafx.scene.control.SeparatorMenuItem());
        }
        if (tool.get() == ToolKind.EDIT_TEXT) {
            var run = runAt(page, pdf[0], pdf[1], 2 / pv.pxPerPt());
            var obj = run == null ? objectAt(page, pdf[0], pdf[1]) : null;
            if (run != null) {
                MenuItem paragraph = new MenuItem(I18n.t("ctx.editParagraph"));
                paragraph.setOnAction(x -> editParagraph(pv, run));
                menu.getItems().add(paragraph);
                MenuItem edit = new MenuItem(I18n.t("ctx.editLine"));
                edit.setOnAction(x -> openInlineEditor(pv, run));
                MenuItem del = new MenuItem(I18n.t("ctx.deleteText"));
                del.setOnAction(x -> Fx.then(ctx.session().execute(io.github.pdfx.core.edit.TextEditService.replace(
                        page, run.index(), run.text(), "")), null, I18n.t("error.editText")));
                menu.getItems().addAll(edit, del);
            } else if (obj != null) {
                selectedObject = obj;
                selectedObjectPage = page;
                pv.refreshOverlays();
                MenuItem del = new MenuItem(I18n.t("ctx.deleteImage"));
                del.setOnAction(x -> deleteSelectedObject());
                menu.getItems().add(del);
            }
            if (!menu.getItems().isEmpty()) {
                menu.getItems().forEach(i -> i.setDisable(!canEditContent()));
                openMenu = menu;
                menu.show(pv, e.getScreenX(), e.getScreenY());
            }
            e.consume();
            return;
        }
        AnnotationInfo a = annotationAt(page, pdf[0], pdf[1], 3 / pv.pxPerPt());
        if (a != null) {
            selectAnnotation(a);
            MenuItem edit = new MenuItem(I18n.t("ctx.editComment"));
            edit.setOnAction(x -> editComment(a));
            Menu color = new Menu(I18n.t("ctx.color"));
            for (int i = 0; i < SWATCHES.length; i++) {
                Color c = SWATCHES[i];
                MenuItem item = new MenuItem(I18n.t(SWATCH_KEYS[i]));
                Rectangle sw = new Rectangle(12, 12, c);
                sw.setStroke(Color.GRAY);
                item.setGraphic(sw);
                item.setOnAction(x -> run(AnnotationService.update(a, null, ToolSettings.rgb(c))));
                color.getItems().add(item);
            }
            color.setDisable(a.kind() == null || !a.kind().hasAppearanceHandler());
            MenuItem reply = new MenuItem(I18n.t("ctx.reply"));
            reply.setOnAction(x -> replyTo(a));
            reply.setDisable(a.locked() || !canAnnotate());
            menu.getItems().add(reply);
            MenuItem del = new MenuItem(I18n.t("ctx.delete"));
            del.setOnAction(x -> deleteSelectedAnnotation());
            boolean editable = !a.locked() && canAnnotate();
            edit.setDisable(!editable);
            color.setDisable(color.isDisable() || !editable);
            del.setDisable(!editable);
            menu.getItems().addAll(edit, color, del);
        } else if (hasTextSelection.get() && page == selPage) {
            MenuItem copy = new MenuItem(I18n.t("ctx.copy"));
            copy.setOnAction(x -> copySelection());
            copy.setDisable(!ctx.session().permissions().canCopy());
            menu.getItems().add(copy);
            for (ToolKind t : new ToolKind[] {ToolKind.HIGHLIGHT, ToolKind.UNDERLINE, ToolKind.STRIKEOUT,
                ToolKind.SQUIGGLY}) {
                MenuItem m = new MenuItem(I18n.t("ctx." + t.name().toLowerCase(java.util.Locale.ROOT)));
                m.setDisable(!canAnnotate());
                m.setOnAction(x -> createMarkupFromSelection(t));
                menu.getItems().add(m);
            }
            MenuItem redact = new MenuItem(I18n.t("ctx.markRedaction"));
            redact.setOnAction(x -> markSelectionForRedaction());
            menu.getItems().addAll(new SeparatorMenuItem(), redact);
        } else {
            MenuItem note = new MenuItem(I18n.t("ctx.addNote"));
            note.setDisable(!canAnnotate());
            note.setOnAction(x -> host.promptText(I18n.t("tool.note"), I18n.t("prompt.note"), "", true)
                    .filter(s -> !s.isBlank())
                    .ifPresent(s -> run(AnnotationService.createNote(page, pdf[0], pdf[1], s,
                            style(ToolKind.NOTE), author()))));
            MenuItem selectAll = new MenuItem(I18n.t("ctx.selectAll"));
            selectAll.setOnAction(x -> {
                int p = page;
                ctx.withText(p, t -> {
                    if (!t.isEmpty()) {
                        setTextSelection(p, 0, t.glyphCount() - 1);
                    }
                });
            });
            MenuItem rotCw = new MenuItem(I18n.t("ctx.rotatePageCw"));
            rotCw.setOnAction(x -> host.rotatePage(page, 90));
            MenuItem rotCcw = new MenuItem(I18n.t("ctx.rotatePageCcw"));
            rotCcw.setOnAction(x -> host.rotatePage(page, -90));
            boolean canAssemble = ctx.session().permissions().canAssemble() || !ctx.session().permissions().encrypted();
            rotCw.setDisable(!canAssemble);
            rotCcw.setDisable(!canAssemble);
            menu.getItems().addAll(note, selectAll, new SeparatorMenuItem(), rotCw, rotCcw);
        }
        openMenu = menu;
        menu.show(pv, e.getScreenX(), e.getScreenY());
        e.consume();
    }

    /** Marks the current text selection for redaction. */
    public void markSelectionForRedaction() {
        int page = selPage;
        List<double[]> quads = selectionQuads(page);
        for (double[] q : quads) {
            ctx.addRedaction(page, Box.ofPoints(q).inflate(0.5));
        }
        clearTextSelection();
        host.status(I18n.t("status.redactionMarked", ctx.redactionCount()));
    }

    public void replyTo(AnnotationInfo a) {
        AnnotationInfo cur = current(a);
        if (cur == null || !canAnnotate()) {
            return;
        }
        host.promptText(I18n.t("ctx.reply"), I18n.t("prompt.reply", cur.displayType()), "", true)
                .filter(t -> !t.isBlank())
                .ifPresent(t -> run(AnnotationService.reply(cur, t.strip(), author())));
    }

    public void editComment(AnnotationInfo a) {
        AnnotationInfo cur = current(a);
        if (cur == null || cur.locked() || !canAnnotate()) {
            return;
        }
        if (cur.annotation() instanceof org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationFreeText) {
            // text boxes: text, size and colour
            float[] c = AnnotationService.textBoxColor(cur);
            io.github.pdfx.app.dialogs.Dialogs.textBox(cur.contents() == null ? "" : cur.contents(),
                    AnnotationService.textBoxSize(cur), c).ifPresent(r -> run(AnnotationService.update(cur, r.text(),
                    r.color(), r.size())));
            return;
        }
        Optional<String> text = host.promptText(cur.displayType(), I18n.t("prompt.editComment"),
                cur.contents() == null ? "" : cur.contents(), true);
        text.ifPresent(s -> run(AnnotationService.update(cur, s, null)));
    }

    // ------------------------------------------------------------------ helpers

    private boolean canAnnotate() {
        var p = ctx.session().permissions();
        return !p.encrypted() || p.owner() || p.canAnnotate();
    }

    private Style style(ToolKind t) {
        return ToolSettings.get().styleFor(t);
    }

    private static String author() {
        return AppPrefs.author();
    }

    private void run(Command c) {
        Fx.then(ctx.session().execute(c), null, I18n.t("error.edit"));
    }
}
