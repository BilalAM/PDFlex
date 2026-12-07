package io.github.pdfx.app.viewer;

import io.github.pdfx.app.AppPrefs;
import io.github.pdfx.app.Fx;
import io.github.pdfx.core.forms.FieldInfo;
import io.github.pdfx.core.forms.FieldKind;
import io.github.pdfx.core.forms.FormService;
import io.github.pdfx.core.geom.Box;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.PasswordField;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.Pane;
import javafx.scene.layout.StackPane;

/**
 * Interactive AcroForm controls laid over the page. Widgets drawn here are excluded from the page
 * bitmap (see {@code PdfSession#hiddenAnnotations}). Values are committed as undoable commands.
 */
final class FormLayer extends Pane {

    private final PageView page;
    private final DocumentContext ctx;
    private final Map<String, Node> controls = new HashMap<>();
    private final Map<String, FieldInfo> infos = new HashMap<>();
    private static boolean highlight = AppPrefs.highlightFields();

    FormLayer(PageView page, DocumentContext ctx) {
        this.page = page;
        this.ctx = ctx;
        setPickOnBounds(false); // clicks between fields go to the page (text selection, tools)
        getStyleClass().add("form-layer");
        // Tab after the last field of a page goes on to the first field of the next page (Shift+Tab back)
        addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() != javafx.scene.input.KeyCode.TAB || e.isControlDown() || e.isMetaDown()
                    || controls.isEmpty()) {
                return;
            }
            List<Node> order = new java.util.ArrayList<>(getChildren());
            javafx.scene.Node focus = getScene() == null ? null : getScene().getFocusOwner();
            int at = -1;
            for (int i = 0; i < order.size(); i++) {
                for (javafx.scene.Node n = focus; n != null; n = n.getParent()) {
                    if (n == order.get(i)) {
                        at = i;
                    }
                }
            }
            if (at < 0) {
                return;
            }
            boolean back = e.isShiftDown();
            if ((back && at == 0) || (!back && at == order.size() - 1)) {
                if (page.viewport().focusFieldOnPage(page.pageIndex() + (back ? -1 : 1), !back)) {
                    e.consume();
                }
            } else if (!(focus instanceof javafx.scene.control.TextArea)) {
                // in field order (the page's tab order), not in the order JavaFX would guess
                focusField(order.get(at + (back ? -1 : 1)));
                e.consume();
            }
        });
    }

    private static void focusField(Node n) {
        if (n instanceof javafx.scene.layout.Pane pane && !pane.getChildren().isEmpty()) {
            for (Node c : pane.getChildren()) {
                if (c.isFocusTraversable()) {
                    c.requestFocus();
                    return;
                }
            }
        }
        n.requestFocus();
    }

    /** Puts the keyboard in the first (or last) field of this page; false if it has none. */
    boolean focusFirst(boolean first) {
        if (getChildren().isEmpty()) {
            return false;
        }
        focusField(getChildren().get(first ? 0 : getChildren().size() - 1));
        return true;
    }

    static void setHighlight(boolean on) {
        highlight = on;
    }

    static boolean isHighlight() {
        return highlight;
    }

    void dispose() {
        getChildren().clear();
        controls.clear();
        infos.clear();
    }

    /** Recreates all controls (geometry changed or fields loaded for the first time). */
    void rebuild() {
        getChildren().clear();
        controls.clear();
        infos.clear();
        if (page.info() == null) {
            return;
        }
        if (page.viewport().tools() != null && page.viewport().tools().toolProperty().get().isFormDesign()) {
            return; // Prepare a form: fields are shown as design boxes instead of live controls
        }
        boolean canFill = ctx.session().permissions().canFillForms() || ctx.session().permissions().owner()
                || !ctx.session().permissions().encrypted();
        for (FieldInfo f : ctx.fields(page.pageIndex())) {
            if (!f.kind().isInteractive()) {
                continue;
            }
            Node n = create(f, canFill && !f.readOnly());
            if (n == null) {
                continue;
            }
            Box r = page.toLocal(f.rect());
            n.relocate(r.x1(), r.y1());
            if (n instanceof javafx.scene.layout.Region region) {
                region.setPrefSize(r.width(), r.height());
                region.setMinSize(r.width(), r.height());
                region.setMaxSize(r.width(), r.height());
            }
            n.getStyleClass().add("pdf-field");
            if (highlight) {
                n.getStyleClass().add("pdf-field-highlight");
            }
            if (f.required()) {
                n.getStyleClass().add("pdf-field-required");
            }
            if (f.tooltip() != null && !f.tooltip().isBlank()) {
                Tooltip.install(n, new Tooltip(f.tooltip()));
            }
            controls.put(f.id(), n);
            infos.put(f.id(), f);
            getChildren().add(n);
        }
    }

    /** Updates values of existing controls after the model changed (keeps focus while typing). */
    void refreshValues() {
        List<FieldInfo> fresh = ctx.fields(page.pageIndex());
        if (fresh.size() != infos.size() && !fresh.isEmpty()) {
            rebuild();
            return;
        }
        for (FieldInfo f : fresh) {
            Node n = controls.get(f.id());
            if (n == null) {
                continue;
            }
            infos.put(f.id(), f);
            if (n.isFocused() || (n instanceof Pane p && p.getChildren().stream().anyMatch(Node::isFocused))) {
                continue;
            }
            setControlValue(n, f);
        }
    }

    private double fontPx(FieldInfo f) {
        double pt = f.fontSize();
        if (pt <= 0) {
            double hPt = f.rect().height();
            pt = f.multiline() ? 10 : Fx.clamp(hPt * 0.62, 6, 14);
        }
        return pt * page.pxPerPt();
    }

    private Node create(FieldInfo f, boolean editable) {
        String fontStyle = String.format(java.util.Locale.ROOT, "-fx-font-size: %.1fpx;", fontPx(f));
        switch (f.kind()) {
            case TEXT -> {
                if (f.dateFormat() != null && !f.multiline()) {
                    return datePicker(f, editable, fontStyle);
                }
                TextInputControl t = f.multiline() ? new TextArea() : f.password() ? new PasswordField() : new TextField();
                t.setText(f.value());
                t.setStyle(fontStyle + " -fx-padding: 0 2 0 2;");
                t.setEditable(editable);
                t.setFocusTraversable(editable);
                if (t instanceof TextArea ta) {
                    ta.setWrapText(true);
                }
                if (t instanceof TextField tf) {
                    tf.setAlignment(f.alignment() == 1 ? Pos.CENTER : f.alignment() == 2 ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
                    tf.setOnAction(e -> commit(f.id(), tf.getText()));
                }
                if (f.maxLength() > 0) {
                    t.setTextFormatter(new TextFormatter<String>(c -> {
                        int over = c.getControlNewText().length() - f.maxLength();
                        if (over > 0 && c.isContentChange()) {
                            // truncate a paste instead of rejecting it
                            String add = c.getText();
                            if (over > add.length()) {
                                return null;
                            }
                            c.setText(add.substring(0, add.length() - over));
                            c.setCaretPosition(Math.min(c.getCaretPosition(), c.getControlNewText().length()));
                            c.setAnchor(c.getCaretPosition());
                        }
                        return c;
                    }));
                }
                t.focusedProperty().addListener((obs, was, is) -> {
                    if (!is) {
                        commit(f.id(), t.getText());
                    }
                });
                return t;
            }
            case CHECKBOX, RADIO -> {
                StackPane box = new StackPane();
                Label mark = new Label(f.kind() == FieldKind.RADIO ? "●" : "✔");
                mark.setStyle(String.format(java.util.Locale.ROOT, "-fx-font-size: %.1fpx;",
                        Math.max(6, Math.min(page.toLocal(f.rect()).height(), page.toLocal(f.rect()).width()) * 0.8)));
                mark.getStyleClass().add("pdf-check-mark");
                mark.setMouseTransparent(true);
                box.getChildren().add(mark);
                box.getStyleClass().add(f.kind() == FieldKind.RADIO ? "pdf-radio" : "pdf-checkbox");
                box.setFocusTraversable(editable);
                mark.setVisible(f.isChecked());
                if (editable) {
                    Runnable toggle = () -> {
                        FieldInfo cur = infos.get(f.id());
                        boolean checked = cur != null && cur.isChecked();
                        String value;
                        if (f.kind() == FieldKind.RADIO) {
                            if (checked) {
                                return; // radio buttons cannot be turned off by clicking again
                            }
                            value = f.onValue();
                        } else {
                            value = checked ? "Off" : f.onValue();
                        }
                        mark.setVisible(!"Off".equals(value));
                        commit(f.id(), value);
                    };
                    box.setOnMouseClicked(e -> {
                        box.requestFocus();
                        toggle.run();
                        e.consume();
                    });
                    box.setOnKeyPressed(e -> {
                        if (e.getCode() == javafx.scene.input.KeyCode.SPACE) {
                            toggle.run();
                            e.consume();
                        }
                    });
                    box.setOnMousePressed(javafx.event.Event::consume);
                }
                return box;
            }
            case COMBO -> {
                ComboBox<String> cb = new ComboBox<>(FXCollections.observableArrayList(f.options()));
                cb.setEditable(f.editableCombo() && editable);
                cb.setStyle(fontStyle);
                cb.setDisable(!editable);
                selectChoice(cb, f);
                cb.setOnAction(e -> {
                    String display = cb.isEditable() ? cb.getEditor().getText() : cb.getValue();
                    if (display == null) {
                        return;
                    }
                    int idx = f.options().indexOf(display);
                    String export = idx >= 0 && idx < f.exportValues().size() ? f.exportValues().get(idx) : display;
                    commit(f.id(), export);
                });
                if (cb.isEditable()) {
                    // typed values are kept when the user clicks elsewhere, not only on Enter
                    cb.getEditor().focusedProperty().addListener((obs, was, is) -> {
                        if (!is) {
                            String display = cb.getEditor().getText();
                            int idx = f.options().indexOf(display);
                            commit(f.id(), idx >= 0 && idx < f.exportValues().size() ? f.exportValues().get(idx) : display);
                        }
                    });
                }
                return cb;
            }
            case LIST -> {
                ListView<String> lv = new ListView<>(FXCollections.observableArrayList(f.options()));
                lv.setStyle(fontStyle);
                lv.setDisable(!editable);
                lv.getSelectionModel().setSelectionMode(f.multiSelect() ? SelectionMode.MULTIPLE : SelectionMode.SINGLE);
                selectList(lv, f);
                lv.getSelectionModel().getSelectedIndices().addListener(
                        (javafx.collections.ListChangeListener<Integer>) c -> {
                            if (lv.isFocused()) {
                                List<String> values = new ArrayList<>();
                                for (int i : lv.getSelectionModel().getSelectedIndices()) {
                                    values.add(i < f.exportValues().size() ? f.exportValues().get(i) : f.options().get(i));
                                }
                                commit(f.id(), String.join("\n", values));
                            }
                        });
                return lv;
            }
            default -> {
                return null;
            }
        }
    }

    private void setControlValue(Node n, FieldInfo f) {
        if (n instanceof TextInputControl t) {
            if (!t.getText().equals(f.value())) {
                t.setText(f.value());
            }
        } else if (n instanceof StackPane box && !box.getChildren().isEmpty()) {
            box.getChildren().get(0).setVisible(f.isChecked());
        } else if (n instanceof ComboBox<?> cb) {
            @SuppressWarnings("unchecked")
            ComboBox<String> c = (ComboBox<String>) cb;
            selectChoice(c, f);
        } else if (n instanceof ListView<?> lv) {
            @SuppressWarnings("unchecked")
            ListView<String> l = (ListView<String>) lv;
            selectList(l, f);
        }
    }

    private static void selectChoice(ComboBox<String> cb, FieldInfo f) {
        int idx = f.exportValues().indexOf(f.value());
        if (idx < 0) {
            idx = f.options().indexOf(f.value());
        }
        if (idx >= 0 && idx < f.options().size()) {
            cb.getSelectionModel().select(idx);
        } else if (cb.isEditable()) {
            cb.getEditor().setText(f.value());
        } else {
            cb.getSelectionModel().clearSelection();
        }
    }

    private static void selectList(ListView<String> lv, FieldInfo f) {
        lv.getSelectionModel().clearSelection();
        if (f.value().isEmpty()) {
            return;
        }
        for (String v : Arrays.asList(f.value().split("\n"))) {
            int idx = f.exportValues().indexOf(v);
            if (idx < 0) {
                idx = f.options().indexOf(v);
            }
            if (idx >= 0) {
                lv.getSelectionModel().select(idx);
            }
        }
    }

    /** A date field: a text box with a calendar button; the value is written in the field's format. */
    private Node datePicker(FieldInfo f, boolean editable, String fontStyle) {
        java.time.format.DateTimeFormatter fmt;
        try {
            fmt = java.time.format.DateTimeFormatter.ofPattern(javaPattern(f.dateFormat()));
        } catch (IllegalArgumentException e) {
            fmt = java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy");
        }
        java.time.format.DateTimeFormatter format = fmt;
        javafx.scene.control.DatePicker dp = new javafx.scene.control.DatePicker();
        dp.setConverter(new javafx.util.StringConverter<>() {
            @Override
            public String toString(java.time.LocalDate d) {
                return d == null ? "" : format.format(d);
            }

            @Override
            public java.time.LocalDate fromString(String s) {
                try {
                    return s == null || s.isBlank() ? null : java.time.LocalDate.parse(s.strip(), format);
                } catch (java.time.format.DateTimeParseException e) {
                    return null;
                }
            }
        });
        try {
            if (f.value() != null && !f.value().isBlank()) {
                dp.setValue(java.time.LocalDate.parse(f.value().strip(), format));
            }
        } catch (java.time.format.DateTimeParseException e) {
            dp.getEditor().setText(f.value());
        }
        dp.setEditable(editable);
        dp.setDisable(!editable);
        dp.setStyle(fontStyle);
        dp.setPromptText(f.dateFormat());
        dp.valueProperty().addListener((o, a, b) -> commit(f.id(), b == null ? "" : format.format(b)));
        dp.getEditor().focusedProperty().addListener((o, was, is) -> {
            if (!is) {
                java.time.LocalDate d = dp.getConverter().fromString(dp.getEditor().getText());
                commit(f.id(), d == null ? dp.getEditor().getText() : format.format(d));
            }
        });
        return dp;
    }

    /** Acrobat date patterns (d, dd, mm, mmm, yy, yyyy, HH, MM, tt) to java.time patterns. */
    static String javaPattern(String acrobat) {
        StringBuilder out = new StringBuilder();
        String s = acrobat == null ? "dd.mm.yyyy" : acrobat;
        for (int i = 0; i < s.length(); ) {
            char c = s.charAt(i);
            int n = 1;
            while (i + n < s.length() && s.charAt(i + n) == c) {
                n++;
            }
            String run = s.substring(i, i + n);
            out.append(switch (c) {
                case 'm' -> run.replace('m', 'M'); // month
                case 'M' -> run.replace('M', 'm'); // minutes
                case 't' -> "a";
                case 'd', 'y', 'H', 'h', 's' -> run;
                default -> Character.isLetter(c) ? "'" + run + "'" : run;
            });
            i += n;
        }
        return out.toString();
    }

    private void commit(String id, String value) {
        FieldInfo f = infos.get(id);
        if (f == null || value == null || value.equals(f.value())) {
            return;
        }
        // optimistic local update so a second commit with the same value is ignored
        infos.put(id, new FieldInfo(f.id(), f.fullName(), f.kind(), f.pageIndex(), f.rect(), value, f.onValue(),
                f.options(), f.exportValues(), f.readOnly(), f.required(), f.multiline(), f.password(), f.maxLength(),
                f.comb(), f.editableCombo(), f.multiSelect(), f.fontSize(), f.tooltip(), f.alignment(), f.dateFormat()));
        Fx.then(ctx.session().execute(FormService.setValue(id, value)), null, io.github.pdfx.app.I18n.t("error.fieldValue"));
    }
}
