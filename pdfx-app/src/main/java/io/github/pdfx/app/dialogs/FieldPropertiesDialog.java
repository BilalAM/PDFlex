package io.github.pdfx.app.dialogs;

import io.github.pdfx.app.Fx;
import io.github.pdfx.app.I18n;
import io.github.pdfx.app.tools.EditStyle;
import io.github.pdfx.core.forms.FormDesignService;
import io.github.pdfx.core.forms.FormDesignService.Props;
import io.github.pdfx.core.forms.FormDesignService.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.Spinner;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;

/** Field properties (Prepare a form), with General, Appearance and Options tabs as in Acrobat. */
public final class FieldPropertiesDialog {

    private FieldPropertiesDialog() {
    }

    private static GridPane grid() {
        GridPane g = new GridPane();
        g.setHgap(10);
        g.setVgap(8);
        g.setPadding(new Insets(12));
        ColumnConstraints c0 = new ColumnConstraints();
        c0.setMinWidth(Region.USE_PREF_SIZE);
        ColumnConstraints c1 = new ColumnConstraints();
        c1.setHgrow(Priority.ALWAYS);
        c1.setMinWidth(260);
        g.getColumnConstraints().addAll(c0, c1);
        return g;
    }

    private static Color fx(float[] c) {
        return c == null ? Color.TRANSPARENT : Color.color(c[0], c[1], c[2]);
    }

    /** A colour picker with "none". */
    private static final class OptionalColor {
        final CheckBox use;
        final ColorPicker picker;
        final HBox node;

        OptionalColor(String key, float[] value, Color fallback) {
            use = new CheckBox(I18n.t(key));
            use.setSelected(value != null);
            picker = new ColorPicker(value == null ? fallback : fx(value));
            picker.disableProperty().bind(use.selectedProperty().not());
            node = new HBox(8, use, picker);
        }

        float[] value() {
            return use.isSelected() ? EditStyle.rgb(picker.getValue()) : null;
        }
    }

    public static Optional<Props> show(FormDesignService.DesignWidget w) {
        Props p = w.props();
        Type type = w.type();
        Dialog<Props> d = new Dialog<>();
        d.initOwner(Fx.owner());
        d.setTitle(I18n.t("field.props.title"));
        d.setHeaderText(I18n.t("field.type." + type.name()) + " · " + p.name());
        d.setResizable(true);
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);

        // general
        GridPane general = grid();
        TextField name = new TextField(p.name());
        TextField tooltip = new TextField(p.tooltip());
        CheckBox required = new CheckBox(I18n.t("field.required"));
        required.setSelected(p.required());
        CheckBox readOnly = new CheckBox(I18n.t("field.readOnly"));
        readOnly.setSelected(p.readOnly());
        general.addRow(0, new Label(I18n.t(type == Type.RADIO ? "field.groupName" : "field.name")), name);
        general.addRow(1, new Label(I18n.t("field.tooltip")), tooltip);
        general.add(required, 1, 2);
        general.add(readOnly, 1, 3);

        // appearance
        GridPane look = grid();
        Spinner<Double> size = new Spinner<>(0, 72, p.fontSize(), 1);
        size.setEditable(true);
        Label auto = new Label(I18n.t("field.sizeAuto"));
        auto.getStyleClass().add("text-muted");
        ColorPicker text = new ColorPicker(p.textColor() == null ? Color.BLACK : fx(p.textColor()));
        OptionalColor border = new OptionalColor("field.border", p.borderColor(), Color.web("#8c8c99"));
        OptionalColor fill = new OptionalColor("field.fill", p.fillColor(), Color.web("#eef3fb"));
        look.addRow(0, new Label(I18n.t("field.fontSize")), new HBox(8, size, auto));
        look.addRow(1, new Label(I18n.t("field.textColor")), text);
        look.addRow(2, new Label(I18n.t("field.borderColor")), border.node);
        look.addRow(3, new Label(I18n.t("field.fillColor")), fill.node);

        // options (by type)
        GridPane opts = grid();
        TextField def = new TextField(p.defaultValue());
        CheckBox multiline = new CheckBox(I18n.t("field.multiline"));
        multiline.setSelected(p.multiline());
        Spinner<Integer> max = new Spinner<>(0, 10000, p.maxLength(), 1);
        max.setEditable(true);
        CheckBox comb = new CheckBox(I18n.t("field.comb"));
        comb.setSelected(p.comb());
        CheckBox password = new CheckBox(I18n.t("field.password"));
        password.setSelected(p.password());
        TextArea items = new TextArea(String.join("\n", p.items()));
        items.setPrefRowCount(6);
        CheckBox editable = new CheckBox(I18n.t("field.editable"));
        editable.setSelected(p.editable());
        CheckBox multi = new CheckBox(I18n.t("field.multiSelect"));
        multi.setSelected(p.multiSelect());
        TextField export = new TextField(p.exportValue() == null ? "" : p.exportValue());
        TextField label = new TextField(p.label());
        ComboBox<String> dateFormat = new ComboBox<>(FXCollections.observableArrayList("dd.mm.yyyy", "dd/mm/yyyy",
                "mm/dd/yyyy", "yyyy-mm-dd", "d mmm yyyy", "mmmm d, yyyy"));
        dateFormat.setEditable(true);
        dateFormat.setValue(p.dateFormat() == null ? "dd.mm.yyyy" : p.dateFormat());
        int r = 0;
        switch (type) {
            case TEXT -> {
                opts.addRow(r++, new Label(I18n.t("field.default")), def);
                opts.add(multiline, 1, r++);
                opts.addRow(r++, new Label(I18n.t("field.maxLength")), new HBox(8, max,
                        mutedLabel("field.maxLengthHint")));
                opts.add(comb, 1, r++);
                opts.add(password, 1, r);
            }
            case DATE -> {
                opts.addRow(r++, new Label(I18n.t("field.dateFormat")), dateFormat);
                opts.addRow(r, new Label(I18n.t("field.default")), def);
            }
            case DROPDOWN, LIST -> {
                opts.addRow(r++, new Label(I18n.t("field.items")), items);
                opts.add(mutedLabel("field.itemsHint"), 1, r++);
                opts.addRow(r++, new Label(I18n.t("field.default")), def);
                opts.add(type == Type.DROPDOWN ? editable : multi, 1, r);
            }
            case CHECKBOX -> opts.addRow(r, new Label(I18n.t("field.exportValue")), export);
            case RADIO -> {
                opts.addRow(r++, new Label(I18n.t("field.radioValue")), export);
                opts.add(mutedLabel("field.radioHint"), 1, r);
            }
            case BUTTON -> opts.addRow(r, new Label(I18n.t("field.label")), label);
            case SIGNATURE -> opts.add(mutedLabel("field.signatureHint"), 0, 0, 2, 1);
        }
        TabPane tabs = new TabPane(new Tab(I18n.t("field.tab.general"), general),
                new Tab(I18n.t("field.tab.appearance"), look), new Tab(I18n.t("field.tab.options"), opts));
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        Label error = new Label();
        error.getStyleClass().add("danger");
        javafx.scene.layout.VBox content = new javafx.scene.layout.VBox(8, tabs, error);
        content.setPrefWidth(520);
        d.getDialogPane().setContent(content);
        Node ok = d.getDialogPane().lookupButton(ButtonType.OK);
        ok.addEventFilter(javafx.event.ActionEvent.ACTION, e -> {
            if (name.getText().isBlank() || name.getText().contains(".")) {
                error.setText(I18n.t("field.badName"));
                e.consume();
            } else if ((type == Type.DROPDOWN || type == Type.LIST) && items.getText().isBlank()) {
                error.setText(I18n.t("field.noItems"));
                e.consume();
            }
        });
        d.setResultConverter(b -> {
            if (b != ButtonType.OK) {
                return null;
            }
            List<String> list = new ArrayList<>();
            for (String line : items.getText().split("\n")) {
                if (!line.isBlank()) {
                    list.add(line.strip());
                }
            }
            return new Props(name.getText().strip(), tooltip.getText(), required.isSelected(), readOnly.isSelected(),
                    size.getValue(), EditStyle.rgb(text.getValue()), border.value(), fill.value(), list,
                    def.getText(), multiline.isSelected(), max.getValue(), comb.isSelected(), password.isSelected(),
                    editable.isSelected(), multi.isSelected(), export.getText() == null || export.getText().isBlank() ? p.exportValue()
                    : export.getText().strip(), label.getText(), type == Type.DATE ? dateFormat.getValue() : null);
        });
        return d.showAndWait();
    }

    private static Label mutedLabel(String key) {
        Label l = new Label(I18n.t(key));
        l.getStyleClass().add("text-muted");
        l.setWrapText(true);
        return l;
    }
}
