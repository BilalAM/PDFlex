package io.github.pdfx.app.tools;

import io.github.pdfx.app.Fx;
import io.github.pdfx.app.I18n;
import io.github.pdfx.app.dialogs.FieldPropertiesDialog;
import io.github.pdfx.app.viewer.DocumentContext;
import io.github.pdfx.app.viewer.PageView;
import io.github.pdfx.app.viewer.PdfViewport;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.forms.FormDesignService;
import io.github.pdfx.core.forms.FormDesignService.DesignWidget;
import io.github.pdfx.core.forms.FormDesignService.Props;
import io.github.pdfx.core.forms.FormDesignService.Type;
import io.github.pdfx.core.geom.Box;
import io.github.pdfx.core.undo.Command;
import java.util.List;
import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.scene.Cursor;
import javafx.scene.control.Label;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Pane;
import javafx.scene.shape.Rectangle;

/**
 * "Prepare a form": placing new fields (click for a default size, or drag), selecting, moving, resizing and
 * deleting fields, and their properties (double click). Fields are drawn as labelled boxes.
 */
final class FormDesignTool {

    private enum Mode { NONE, CREATE, MOVE, RESIZE }

    private final PdfViewport viewport;
    private final DocumentContext ctx;
    private final ToolHost host;
    private final ObjectProperty<ToolKind> tool;
    private DesignWidget selected;
    private Mode mode = Mode.NONE;
    private int handle = -1;
    private PageView dragPage;
    private double pressX;
    private double pressY;
    private double dx;
    private double dy;
    private Rectangle rubber;
    private ToolKind creating;

    FormDesignTool(PdfViewport viewport, DocumentContext ctx, ToolHost host, ObjectProperty<ToolKind> tool) {
        this.viewport = viewport;
        this.ctx = ctx;
        this.host = host;
        this.tool = tool;
    }

    static Type typeOf(ToolKind k) {
        return switch (k) {
            case FORM_CHECKBOX -> Type.CHECKBOX;
            case FORM_RADIO -> Type.RADIO;
            case FORM_DROPDOWN -> Type.DROPDOWN;
            case FORM_LIST -> Type.LIST;
            case FORM_BUTTON -> Type.BUTTON;
            case FORM_SIGNATURE -> Type.SIGNATURE;
            case FORM_DATE -> Type.DATE;
            default -> Type.TEXT;
        };
    }

    /** Default size (points) of a field placed with a click. */
    private static double[] defaultSize(Type t) {
        return switch (t) {
            case CHECKBOX, RADIO -> new double[] {14, 14};
            case LIST -> new double[] {150, 60};
            case BUTTON -> new double[] {90, 24};
            case SIGNATURE -> new double[] {180, 42};
            case DATE -> new double[] {110, 22};
            default -> new double[] {160, 22};
        };
    }

    void deactivate() {
        selected = null;
    }

    private boolean canEdit() {
        var p = ctx.session().permissions();
        return !p.encrypted() || p.owner() || p.canModify();
    }

    private void run(Command c, Runnable then) {
        if (!canEdit()) {
            host.status(I18n.t("status.editNotAllowed"));
            return;
        }
        Fx.then(ctx.session().execute(c), v -> {
            if (then != null) {
                then.run();
            }
        }, I18n.t("error.edit"));
    }

    private DesignWidget current(DesignWidget w) {
        if (w == null) {
            return null;
        }
        for (DesignWidget x : ctx.designWidgets(w.pageIndex())) {
            if (x.fieldName().equals(w.fieldName()) && x.widgetIndex() == w.widgetIndex()) {
                return x;
            }
        }
        return null;
    }

    private DesignWidget widgetAt(int page, double x, double y) {
        List<DesignWidget> ws = ctx.designWidgets(page);
        for (int i = ws.size() - 1; i >= 0; i--) {
            Box r = ws.get(i).rect().inflate(2);
            if (x >= r.x1() && x <= r.x2() && y >= r.y1() && y <= r.y2()) {
                return ws.get(i);
            }
        }
        return null;
    }

    private void select(DesignWidget w) {
        int old = selected == null ? -1 : selected.pageIndex();
        selected = w;
        refresh(old);
        if (w != null) {
            refresh(w.pageIndex());
        }
    }

    private void refresh(int page) {
        if (page >= 0) {
            PageView pv = viewport.pageView(page);
            if (pv != null) {
                pv.refreshOverlays();
            }
        }
    }

    // ------------------------------------------------------------------ mouse

    void pressed(PageView pv, MouseEvent e) {
        int page = pv.pageIndex();
        double[] pdf = pv.toPdf(e.getX(), e.getY());
        dragPage = pv;
        pressX = e.getX();
        pressY = e.getY();
        dx = 0;
        dy = 0;
        ToolKind t = tool.get();
        if (t != ToolKind.FORM_SELECT) {
            mode = Mode.CREATE;
            creating = t;
            rubber = new Rectangle(e.getX(), e.getY(), 0, 0);
            rubber.getStyleClass().add("field-rubber");
            pv.addInteraction(rubber);
            return;
        }
        DesignWidget sel = current(selected);
        if (sel != null && sel.pageIndex() == page) {
            int h = handleAt(pv, sel, e.getX(), e.getY());
            if (h >= 0) {
                mode = Mode.RESIZE;
                handle = h;
                return;
            }
        }
        DesignWidget hit = widgetAt(page, pdf[0], pdf[1]);
        select(hit);
        if (hit != null && e.getClickCount() >= 2) {
            mode = Mode.NONE;
            Platform.runLater(() -> properties(hit));
            return;
        }
        mode = hit != null && canEdit() ? Mode.MOVE : Mode.NONE;
    }

    void dragged(PageView pv, MouseEvent e) {
        if (pv != dragPage || mode == Mode.NONE) {
            return;
        }
        dx = e.getX() - pressX;
        dy = e.getY() - pressY;
        if (mode == Mode.CREATE && rubber != null) {
            rubber.setX(Math.min(pressX, e.getX()));
            rubber.setY(Math.min(pressY, e.getY()));
            rubber.setWidth(Math.abs(dx));
            rubber.setHeight(Math.abs(dy));
        } else {
            pv.refreshOverlays();
        }
    }

    void released(PageView pv, MouseEvent e) {
        Mode m = mode;
        mode = Mode.NONE;
        if (m == Mode.CREATE) {
            pv.clearInteraction();
            rubber = null;
            create(pv, e);
            return;
        }
        DesignWidget w = current(selected);
        if (w == null || Math.hypot(dx, dy) < 2 || (m != Mode.MOVE && m != Mode.RESIZE)) {
            pv.refreshOverlays();
            return;
        }
        Box r = m == Mode.MOVE ? movedRect(pv, w.rect(), dx, dy) : resizedRect(pv, w.rect(), handle, dx, dy);
        dx = 0;
        dy = 0;
        run(FormDesignService.setRect(w.pageIndex(), w.fieldName(), w.widgetIndex(), r), null);
    }

    void moved(PageView pv, MouseEvent e) {
        DesignWidget sel = current(selected);
        int h = sel != null && sel.pageIndex() == pv.pageIndex() ? handleAt(pv, sel, e.getX(), e.getY()) : -1;
        if (h >= 0) {
            pv.setCursor(h == 0 || h == 4 ? Cursor.NW_RESIZE : h == 2 || h == 6 ? Cursor.NE_RESIZE
                    : h == 1 || h == 5 ? Cursor.V_RESIZE : Cursor.H_RESIZE);
            return;
        }
        double[] pdf = pv.toPdf(e.getX(), e.getY());
        boolean over = tool.get() == ToolKind.FORM_SELECT && widgetAt(pv.pageIndex(), pdf[0], pdf[1]) != null;
        pv.setCursor(tool.get() != ToolKind.FORM_SELECT ? Cursor.CROSSHAIR : over ? Cursor.MOVE : Cursor.DEFAULT);
    }

    private void create(PageView pv, MouseEvent e) {
        Type type = typeOf(creating);
        double[] a = pv.toPdf(pressX, pressY);
        Box rect;
        if (Math.hypot(e.getX() - pressX, e.getY() - pressY) < 6) {
            double[] size = defaultSize(type);
            double[] d = pv.vectorToPdf(size[0] * pv.pxPerPt(), size[1] * pv.pxPerPt());
            rect = new Box(Math.min(a[0], a[0] + d[0]), Math.min(a[1], a[1] + d[1]), Math.max(a[0], a[0] + d[0]),
                    Math.max(a[1], a[1] + d[1]));
        } else {
            double[] b = pv.toPdf(e.getX(), e.getY());
            rect = new Box(Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.max(a[0], b[0]), Math.max(a[1], b[1]));
        }
        int page = pv.pageIndex();
        DesignWidget sel = current(selected);
        ctx.session().submit(Priority.UI_QUERY, s -> {
            // a radio button placed while a radio button is selected joins its group
            if (type == Type.RADIO && sel != null && sel.type() == Type.RADIO) {
                // a value no other button of the group has (on any page), or two buttons would toggle together
                return Props.defaults(type, sel.fieldName())
                        .withExportValue(FormDesignService.nextRadioValue(s, sel.fieldName()));
            }
            return Props.defaults(type, FormDesignService.uniqueName(s, type));
        }).thenAccept(props -> Platform.runLater(() -> run(FormDesignService.add(page, type, rect, props), () -> {
            selected = new DesignWidget(props.name(), type, page, rect, lastWidgetIndex(props.name(), page), props);
            // keep the tool for placing more fields of the same kind (as in Acrobat); show where it went
            host.status(I18n.t("status.fieldAdded", props.name()));
            refresh(page);
        })));
    }

    /** The index of the newest widget of a field (the one just added). */
    private int lastWidgetIndex(String field, int page) {
        try {
            return ctx.session().submit(Priority.UI_QUERY, s -> {
                int n = -1;
                for (DesignWidget w : FormDesignService.widgets(s, page)) {
                    if (w.fieldName().equals(field)) {
                        n = Math.max(n, w.widgetIndex());
                    }
                }
                return Math.max(0, n);
            }).get(2, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception e) {
            return 0;
        }
    }

    // ------------------------------------------------------------------ geometry

    private static Box movedRect(PageView pv, Box r, double dxPx, double dyPx) {
        double[] v = pv.vectorToPdf(dxPx, dyPx);
        return r.translate(v[0], v[1]);
    }

    private static Box resizedRect(PageView pv, Box r, int h, double dxPx, double dyPx) {
        Box l = pv.toLocal(r);
        double x1 = l.x1(), y1 = l.y1(), x2 = l.x2(), y2 = l.y2();
        if (h == 0 || h == 6 || h == 7) {
            x1 += dxPx;
        }
        if (h == 2 || h == 3 || h == 4) {
            x2 += dxPx;
        }
        if (h == 0 || h == 1 || h == 2) {
            y1 += dyPx;
        }
        if (h == 4 || h == 5 || h == 6) {
            y2 += dyPx;
        }
        if (x2 - x1 < 6) {
            x2 = x1 + 6;
        }
        if (y2 - y1 < 6) {
            y2 = y1 + 6;
        }
        double[] a = pv.toPdf(x1, y1);
        double[] b = pv.toPdf(x2, y2);
        return new Box(Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.max(a[0], b[0]), Math.max(a[1], b[1]));
    }

    private static double[][] handles(PageView pv, Box rect) {
        Box r = pv.toLocal(rect);
        double mx = (r.x1() + r.x2()) / 2;
        double my = (r.y1() + r.y2()) / 2;
        return new double[][] {{r.x1(), r.y1()}, {mx, r.y1()}, {r.x2(), r.y1()}, {r.x2(), my}, {r.x2(), r.y2()},
            {mx, r.y2()}, {r.x1(), r.y2()}, {r.x1(), my}};
    }

    private static int handleAt(PageView pv, DesignWidget w, double x, double y) {
        double[][] hs = handles(pv, w.rect());
        for (int i = 0; i < hs.length; i++) {
            if (Math.abs(x - hs[i][0]) <= 5 && Math.abs(y - hs[i][1]) <= 5) {
                return i;
            }
        }
        return -1;
    }

    // ------------------------------------------------------------------ drawing

    void decorate(PageView pv, Pane layer) {
        DesignWidget sel = current(selected);
        for (DesignWidget w : ctx.designWidgets(pv.pageIndex())) {
            boolean isSel = sel != null && sel.fieldName().equals(w.fieldName()) && sel.widgetIndex() == w.widgetIndex()
                    && sel.pageIndex() == w.pageIndex();
            Box r = pv.toLocal(isSel && dragPage == pv && (dx != 0 || dy != 0)
                    ? mode == Mode.MOVE ? movedRect(pv, w.rect(), dx, dy)
                    : mode == Mode.RESIZE ? resizedRect(pv, w.rect(), handle, dx, dy) : w.rect() : w.rect());
            Rectangle box = new Rectangle(r.x1(), r.y1(), r.width(), r.height());
            box.getStyleClass().add(isSel ? "field-design-selected" : "field-design");
            box.setMouseTransparent(true);
            layer.getChildren().add(box);
            Label name = new Label(w.type() == Type.RADIO ? w.fieldName() + " · " + w.props().exportValue()
                    : w.fieldName());
            name.getStyleClass().add("field-design-name");
            name.setMouseTransparent(true);
            name.setLayoutX(r.x1() + 2);
            name.setLayoutY(r.y1() + 1);
            name.setMaxWidth(Math.max(40, r.width() - 4));
            layer.getChildren().add(name);
            if (isSel) {
                for (double[] h : handles(pv, w.rect())) {
                    if (mode == Mode.MOVE) {
                        break;
                    }
                    Rectangle hr = new Rectangle(h[0] - 4, h[1] - 4, 8, 8);
                    hr.getStyleClass().add("block-handle");
                    hr.setMouseTransparent(true);
                    layer.getChildren().add(hr);
                }
            }
        }
    }

    // ------------------------------------------------------------------ keyboard, properties

    boolean keyPressed(KeyEvent e) {
        DesignWidget w = current(selected);
        if (w == null) {
            return false;
        }
        PageView pv = viewport.pageView(w.pageIndex());
        double step = e.isShiftDown() ? 10 : 1;
        switch (e.getCode()) {
            case DELETE, BACK_SPACE -> {
                deleteSelected();
                return true;
            }
            case ENTER -> {
                properties(w);
                return true;
            }
            case ESCAPE -> {
                select(null);
                return true;
            }
            case LEFT, RIGHT, UP, DOWN -> {
                if (pv == null) {
                    return false;
                }
                double x = switch (e.getCode()) {
                    case LEFT -> -step;
                    case RIGHT -> step;
                    default -> 0;
                };
                double y = switch (e.getCode()) {
                    case UP -> -step;
                    case DOWN -> step;
                    default -> 0;
                };
                Box r = movedRect(pv, w.rect(), x * pv.pxPerPt(), y * pv.pxPerPt());
                run(FormDesignService.setRect(w.pageIndex(), w.fieldName(), w.widgetIndex(), r), null);
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    void deleteSelected() {
        DesignWidget w = current(selected);
        if (w != null) {
            selected = null;
            run(FormDesignService.delete(w.pageIndex(), w.fieldName(), w.widgetIndex()),
                    () -> host.status(I18n.t("status.fieldDeleted", w.fieldName())));
        }
    }

    void properties(DesignWidget w) {
        FieldPropertiesDialog.show(w).ifPresent(p -> run(FormDesignService.update(w.pageIndex(), w.fieldName(), p),
                () -> selected = new DesignWidget(p.name(), w.type(), w.pageIndex(), w.rect(), w.widgetIndex(), p)));
    }

    /** Properties of the selected field (Prepare form panel). */
    void propertiesOfSelected() {
        DesignWidget w = current(selected);
        if (w != null) {
            properties(w);
        } else {
            host.status(I18n.t("status.selectField"));
        }
    }
}
