package io.github.pdfx.app;

import io.github.pdfx.app.tools.ToolKind;
import io.github.pdfx.app.tools.ToolSettings;
import io.github.pdfx.core.annot.AnnotationService;
import javafx.beans.property.ObjectProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.control.Button;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.control.Spinner;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;

/**
 * Appears above the page while a tool other than Select is active: what the tool does, the settings that
 * matter for it (color swatches, thickness, opacity, stamp, text size) and a Done button.
 */
public final class ToolOptionsBar extends HBox {

    /** A readable name for a swatch colour (instead of 0xffd400ff). */
    static String colorName(Color c) {
        String[][] names = {{"#ffd400", "yellow"}, {"#ffeb3b", "yellow"}, {"#4caf50", "green"}, {"#66bb6a", "green"},
            {"#2196f3", "blue"}, {"#1473e6", "blue"}, {"#e91e63", "pink"}, {"#f44336", "red"}, {"#d32f2f", "red"},
            {"#ff9800", "orange"}, {"#9c27b0", "purple"}, {"#000000", "black"}, {"#ffffff", "white"}};
        double best = Double.MAX_VALUE;
        String name = "";
        for (String[] n : names) {
            Color k = Color.web(n[0]);
            double d = Math.pow(k.getRed() - c.getRed(), 2) + Math.pow(k.getGreen() - c.getGreen(), 2)
                    + Math.pow(k.getBlue() - c.getBlue(), 2);
            if (d < best) {
                best = d;
                name = n[1];
            }
        }
        return I18n.has("color." + name) ? I18n.t("color." + name) : name;
    }

    private static final Color[] SWATCHES = {Color.web("#ffd400"), Color.web("#7bd148"), Color.web("#46b6f0"),
        Color.web("#f472b6"), Color.web("#ff8a1f"), Color.web("#e53935"), Color.web("#1e40af"), Color.BLACK};

    private final ObjectProperty<ToolKind> tool;
    private final ColorPicker picker = new ColorPicker();
    private ObjectProperty<Color> bound;

    public ToolOptionsBar(ObjectProperty<ToolKind> tool) {
        super(12);
        this.tool = tool;
        getStyleClass().add("tool-options-bar");
        setAlignment(Pos.CENTER_LEFT);
        picker.getStyleClass().addAll("button", "tool-color-picker");
        picker.setTooltip(new Tooltip(I18n.t("toolbar.moreColors")));
        tool.addListener((o, a, b) -> rebuild(b));
        rebuild(tool.get());
    }

    private void rebuild(ToolKind k) {
        getChildren().clear();
        if (bound != null) {
            picker.valueProperty().unbindBidirectional(bound);
            bound = null;
        }
        boolean show = k != ToolKind.SELECT && k != ToolKind.HAND;
        setVisible(show);
        setManaged(show);
        if (!show) {
            return;
        }
        Label name = new Label(I18n.t(k.textKey()), Icons.tile(k.icon(), categoryOf(k), 24));
        name.setGraphicTextGap(8);
        name.getStyleClass().add("tool-options-name");
        name.setMinWidth(Region.USE_PREF_SIZE);
        Label hint = new Label(I18n.t("hint." + k.name()));
        hint.getStyleClass().add("tool-options-hint");
        hint.setMinWidth(0);
        HBox.setHgrow(hint, Priority.SOMETIMES);
        getChildren().addAll(name, hint);

        if (k.hasColor()) {
            bound = ToolSettings.get().colorProperty(k);
            picker.setValue(bound.get());
            picker.valueProperty().bindBidirectional(bound);
            HBox swatches = new HBox(5);
            swatches.setAlignment(Pos.CENTER_LEFT);
            for (Color c : SWATCHES) {
                Circle dot = new Circle(8, c);
                dot.getStyleClass().add("color-swatch");
                dot.setCursor(Cursor.HAND);
                Tooltip.install(dot, new Tooltip(colorName(c)));
                dot.setOnMouseClicked(e -> bound.set(c));
                swatches.getChildren().add(dot);
            }
            getChildren().addAll(sep(), label("toolbar.color"), swatches, picker);
        }
        if (k.hasLineWidth()) {
            Spinner<Double> width = new Spinner<>(0.5, 12, ToolSettings.get().lineWidthProperty(k).get(), 0.5);
            width.setPrefWidth(76);
            width.setEditable(true);
            width.valueProperty().addListener((o, a, b) -> ToolSettings.get().lineWidthProperty(k).set(b));
            getChildren().addAll(sep(), label("toolbar.lineWidth"), width);
        }
        if (k == ToolKind.RECTANGLE || k == ToolKind.ELLIPSE) {
            // fill: none, or a colour
            javafx.scene.control.CheckBox filled = new javafx.scene.control.CheckBox(I18n.t("toolbar.fill"));
            ColorPicker fillPicker = new ColorPicker();
            var fillProp = ToolSettings.get().fillProperty(k);
            filled.setSelected(fillProp.get() != null);
            fillPicker.setValue(fillProp.get() != null ? fillProp.get() : Color.web("#fff59d"));
            fillPicker.disableProperty().bind(filled.selectedProperty().not());
            filled.selectedProperty().addListener((o, a, b) -> fillProp.set(b ? fillPicker.getValue() : null));
            fillPicker.valueProperty().addListener((o, a, b) -> {
                if (filled.isSelected()) {
                    fillProp.set(b);
                }
            });
            getChildren().addAll(sep(), filled, fillPicker);
        }
        if (k.creates() != null && k != ToolKind.STAMP) {
            // every comment tool has its own opacity (shown for each tool that uses it)
            Slider opacity = new Slider(0.1, 1, ToolSettings.get().opacityProperty(k).get());
            opacity.setPrefWidth(90);
            opacity.valueProperty().addListener((o, a, b) -> ToolSettings.get().opacityProperty(k).set(b.doubleValue()));
            getChildren().addAll(sep(), label("toolbar.opacity"), opacity);
        }
        if (k == ToolKind.STAMP) {
            ComboBox<AnnotationService.StampType> stamp = new ComboBox<>(FXCollections.observableArrayList(
                    AnnotationService.StampType.values()));
            stamp.setValue(ToolSettings.get().stampProperty().get());
            stamp.setConverter(new javafx.util.StringConverter<>() {
                @Override
                public String toString(AnnotationService.StampType t) {
                    return t == null ? "" : t.text();
                }

                @Override
                public AnnotationService.StampType fromString(String s) {
                    return null;
                }
            });
            stamp.valueProperty().addListener((o, a, b) -> ToolSettings.get().stampProperty().set(b));
            getChildren().addAll(sep(), label("toolbar.stamp"), stamp);
        }
        if (k == ToolKind.FREE_TEXT) {
            Spinner<Double> size = new Spinner<>(6, 72, ToolSettings.get().fontSizeProperty().get(), 1);
            size.setPrefWidth(76);
            size.setEditable(true);
            size.valueProperty().addListener((o, a, b) -> ToolSettings.get().fontSizeProperty().set(b));
            getChildren().addAll(sep(), label("toolbar.fontSize"), size);
        }
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        spacer.setMinWidth(0);
        Button done = new Button(I18n.t("toolbar.done"));
        done.getStyleClass().add("accent");
        done.setCursor(Cursor.HAND);
        done.setTooltip(new Tooltip(I18n.t("toolbar.doneTip")));
        done.setOnAction(e -> tool.set(ToolKind.SELECT));
        done.setMinWidth(Region.USE_PREF_SIZE);
        for (javafx.scene.Node n : getChildren()) {
            if (n instanceof Region r && n != hint) {
                r.setMinWidth(Region.USE_PREF_SIZE); // only the hint may shrink
            }
        }
        getChildren().addAll(spacer, done);
    }

    private static Label label(String key) {
        Label l = new Label(I18n.t(key));
        l.getStyleClass().add("text-muted");
        return l;
    }

    private static Region sep() {
        Region r = new Region();
        r.getStyleClass().add("tool-options-sep");
        r.setPrefSize(1, 22);
        r.setMinWidth(1);
        return r;
    }

    static String categoryOf(ToolKind k) {
        return switch (k) {
            case SIGNATURE -> "cat.sign";
            case REDACT -> "cat.protect";
            case EDIT_TEXT, ADD_IMAGE, ADD_TEXT, ADD_LINK, DRAW_LINE, DRAW_ARROW, DRAW_RECT, DRAW_ELLIPSE -> "cat.edit";
            case FORM_SELECT, FORM_TEXT, FORM_CHECKBOX, FORM_RADIO, FORM_DROPDOWN, FORM_LIST, FORM_BUTTON,
                 FORM_SIGNATURE, FORM_DATE -> "cat.forms";
            default -> "cat.comment";
        };
    }
}
