package io.github.pdfx.app;

import io.github.pdfx.app.tools.EditStyle;
import io.github.pdfx.app.tools.ToolController;
import io.github.pdfx.app.tools.ToolKind;
import io.github.pdfx.core.content.FontCatalog;
import io.github.pdfx.core.content.Paragraph;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.geometry.Side;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.MenuItem;
import javafx.scene.control.Spinner;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.text.Font;

/**
 * The Edit panel of the tools pane, laid out like Acrobat's: ADD CONTENT (text, image, shapes, headings),
 * FORMAT TEXT (font, size, colour, bold/italic/underline/strikethrough, alignment, lists, line spacing),
 * SHAPE (line and fill), ADJUST OBJECTS and PAGE DESIGN. The format controls show the selected block's
 * formatting and change it (see {@link EditStyle}).
 */
final class EditPanel {

    private EditPanel() {
    }

    /**
     * @param tools   the current document's tool controller (null without a document)
     * @param actions page-design actions by key (header/footer, watermark, ...)
     */
    static Node build(Supplier<ToolController> tools, Consumer<String> runAction) {
        EditStyle st = EditStyle.get();
        // true while the controls are updated from the formatting state: their own listeners must then not
        // write back (that would ping-pong between a control and the state)
        boolean[] syncing = {false};
        VBox box = new VBox(4);
        box.getStyleClass().add("edit-panel");

        // ---------------------------------------------------------------- add content
        box.getChildren().add(ToolsPane.sectionTitle("edit.addContent"));
        GridPane add = new GridPane();
        add.setHgap(6);
        add.setVgap(6);
        Button text = ToolsPane.bigButton(Icons.TEXT_ADD, "cat.edit", "edit.text", "desc.tool.addText",
                () -> setTool(tools, ToolKind.ADD_TEXT));
        Button image = ToolsPane.bigButton(Icons.IMAGE, "cat.edit", "edit.image", "desc.tool.addImage",
                () -> setTool(tools, ToolKind.ADD_IMAGE));
        Button shapes = ToolsPane.bigButton(Icons.SHAPES, "cat.edit", "edit.shapes", "edit.shapesTip", () -> { });
        shapes.setOnAction(e -> {
            ContextMenu m = new ContextMenu();
            for (ToolKind k : List.of(ToolKind.DRAW_LINE, ToolKind.DRAW_ARROW, ToolKind.DRAW_RECT,
                    ToolKind.DRAW_ELLIPSE)) {
                MenuItem i = new MenuItem(I18n.t(k.textKey()), Icons.icon(k.icon(), 16));
                i.setOnAction(x -> setTool(tools, k));
                m.getItems().add(i);
            }
            m.show(shapes, Side.BOTTOM, 0, 2);
        });
        Button link = ToolsPane.bigButton(Icons.LINK, "cat.edit", "edit.link", "desc.tool.addLink",
                () -> setTool(tools, ToolKind.ADD_LINK));
        Button editExisting = ToolsPane.bigButton(Icons.EDIT_TEXT, "cat.edit", "edit.editExisting",
                "desc.tool.editText", () -> setTool(tools, ToolKind.EDIT_TEXT));
        add.add(text, 0, 0);
        add.add(image, 1, 0);
        add.add(shapes, 2, 0);
        add.add(link, 0, 1);
        add.add(editExisting, 1, 1, 2, 1);
        for (Node n : add.getChildren()) {
            GridPane.setHgrow(n, Priority.ALWAYS);
            GridPane.setFillWidth(n, true);
        }
        editExisting.setContentDisplay(javafx.scene.control.ContentDisplay.LEFT);
        box.getChildren().add(add);

        // headings: one click adds a text box with that style
        HBox presets = new HBox(4);
        for (Paragraph.Preset p : List.of(Paragraph.Preset.TITLE, Paragraph.Preset.HEADING_1, Paragraph.Preset.HEADING_2,
                Paragraph.Preset.HEADING_3, Paragraph.Preset.BODY)) {
            Button b = new Button(I18n.t("preset.short." + p.name()));
            b.getStyleClass().addAll("flat", "preset-button");
            b.setTooltip(new Tooltip(I18n.t("preset." + p.name())));
            b.setCursor(Cursor.HAND);
            b.setOnAction(e -> {
                ToolController tc = tools.get();
                if (tc != null) {
                    tc.addPresetText(p);
                }
            });
            presets.getChildren().add(b);
        }
        box.getChildren().addAll(sub("edit.headings"), presets);

        // ---------------------------------------------------------------- format text
        box.getChildren().add(ToolsPane.sectionTitle("edit.formatText"));
        ComboBox<Paragraph.Preset> preset = new ComboBox<>(FXCollections.observableArrayList(Paragraph.Preset.values()));
        preset.setMaxWidth(Double.MAX_VALUE);
        preset.setPromptText(I18n.t("edit.style"));
        preset.setConverter(new javafx.util.StringConverter<>() {
            @Override
            public String toString(Paragraph.Preset p) {
                return p == null ? "" : I18n.t("preset." + p.name());
            }

            @Override
            public Paragraph.Preset fromString(String s) {
                return null;
            }
        });
        preset.setOnAction(e -> {
            if (preset.getValue() != null) {
                st.applyPreset(preset.getValue());
            }
        });
        box.getChildren().add(preset);

        ComboBox<String> family = new ComboBox<>();
        family.setEditable(true);
        family.setMaxWidth(Double.MAX_VALUE);
        family.setTooltip(new Tooltip(I18n.t("edit.font")));
        family.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(String f, boolean empty) {
                super.updateItem(f, empty);
                setText(empty ? null : f);
                // each family shown in its own font
                setFont(empty || f == null ? Font.getDefault() : Font.font(f, 13));
            }
        });
        family.setValue(st.family.get());
        FontCatalog.load().thenAccept(m -> Platform.runLater(() ->
                family.setItems(FXCollections.observableArrayList(FontCatalog.familyNames()))));
        family.valueProperty().addListener((o, a, b) -> {
            if (!syncing[0] && b != null && !b.isBlank() && !b.equals(st.family.get())) {
                st.family.set(b);
            }
        });
        st.family.addListener((o, a, b) -> sync(syncing, () -> {
            if (b != null && !b.isBlank() && !family.getItems().contains(b)) {
                // a font of the document that is not installed: offered at the top of the list
                family.getItems().add(0, b);
            }
            family.setValue(b);
        }));

        Spinner<Double> size = new Spinner<>(4, 200, st.size.get(), 1);
        size.setEditable(true);
        size.setPrefWidth(84);
        size.setTooltip(new Tooltip(I18n.t("edit.size")));
        size.valueProperty().addListener((o, a, b) -> {
            if (!syncing[0] && b != null && b.doubleValue() != st.size.get()) {
                st.size.set(b);
            }
        });
        st.size.addListener((o, a, b) -> sync(syncing, () -> size.getValueFactory().setValue(b.doubleValue())));
        ColorPicker color = new ColorPicker(st.color.get());
        color.getStyleClass().add("edit-color");
        color.setTooltip(new Tooltip(I18n.t("edit.color")));
        color.valueProperty().bindBidirectional(st.color);
        HBox sizeRow = new HBox(6, size, color);
        sizeRow.setAlignment(Pos.CENTER_LEFT);
        box.getChildren().addAll(family, sizeRow);

        HBox styles = new HBox(2, toggle("mdi2f-format-bold", "edit.bold", st.bold),
                toggle("mdi2f-format-italic", "edit.italic", st.italic),
                toggle(Icons.UNDERLINE, "edit.underline", st.underline),
                toggle(Icons.STRIKEOUT, "edit.strike", st.strike));
        styles.getStyleClass().add("format-row");
        ToggleGroup alignGroup = new ToggleGroup();
        HBox aligns = new HBox(2);
        for (Paragraph.Align a : Paragraph.Align.values()) {
            String icon = switch (a) {
                case LEFT -> "mdi2f-format-align-left";
                case CENTER -> "mdi2f-format-align-center";
                case RIGHT -> "mdi2f-format-align-right";
                case JUSTIFY -> "mdi2f-format-align-justify";
            };
            ToggleButton b = new ToggleButton(null, Icons.icon(icon, 18));
            b.getStyleClass().add("format-toggle");
            b.setTooltip(new Tooltip(I18n.t("edit.align." + a.name())));
            b.setToggleGroup(alignGroup);
            b.setUserData(a);
            b.setSelected(st.align.get() == a);
            Fx.keyboardOnlyFocus(b);
            aligns.getChildren().add(b);
        }
        alignGroup.selectedToggleProperty().addListener((o, a, b) -> {
            if (!syncing[0] && b != null && b.getUserData() != st.align.get()) {
                st.align.set((Paragraph.Align) b.getUserData());
            }
        });
        st.align.addListener((o, a, b) -> sync(syncing,
                () -> alignGroup.getToggles().forEach(t -> t.setSelected(t.getUserData() == b))));
        box.getChildren().addAll(styles, aligns);

        ToggleButton bullets = new ToggleButton(null, Icons.icon("mdi2f-format-list-bulleted", 18));
        ToggleButton numbers = new ToggleButton(null, Icons.icon("mdi2f-format-list-numbered", 18));
        for (ToggleButton b : List.of(bullets, numbers)) {
            b.getStyleClass().add("format-toggle");
            Fx.keyboardOnlyFocus(b);
        }
        bullets.setTooltip(new Tooltip(I18n.t("edit.bullets")));
        numbers.setTooltip(new Tooltip(I18n.t("edit.numbers")));
        bullets.setSelected(st.list.get() == Paragraph.ListType.BULLET);
        numbers.setSelected(st.list.get() == Paragraph.ListType.NUMBER);
        bullets.setOnAction(e -> st.list.set(bullets.isSelected() ? Paragraph.ListType.BULLET : Paragraph.ListType.NONE));
        numbers.setOnAction(e -> st.list.set(numbers.isSelected() ? Paragraph.ListType.NUMBER : Paragraph.ListType.NONE));
        st.list.addListener((o, a, b) -> {
            bullets.setSelected(b == Paragraph.ListType.BULLET);
            numbers.setSelected(b == Paragraph.ListType.NUMBER);
        });
        ComboBox<Double> spacing = new ComboBox<>(FXCollections.observableArrayList(1.0, 1.15, 1.25, 1.5, 2.0, 2.5,
                3.0));
        spacing.setEditable(true); // any value, also the one a document's text has (e.g. 2.33)
        spacing.setConverter(new javafx.util.StringConverter<>() {
            @Override
            public String toString(Double d) {
                return d == null ? "" : String.format(java.util.Locale.ROOT, "%.2f", d).replaceAll("0$", "");
            }

            @Override
            public Double fromString(String s) {
                try {
                    double v = s == null || s.isBlank() ? 0 : Double.parseDouble(s.strip().replace(',', '.'));
                    return v >= 0.5 && v <= 4 ? v : null;
                } catch (NumberFormatException e) {
                    return null;
                }
            }
        });
        spacing.setValue(Math.round(st.lineSpacing.get() * 100) / 100.0);
        spacing.setTooltip(new Tooltip(I18n.t("edit.lineSpacing")));
        spacing.setPrefWidth(90);
        spacing.setOnAction(e -> {
            if (!syncing[0] && spacing.getValue() != null) {
                st.lineSpacing.set(spacing.getValue());
            }
        });
        st.lineSpacing.addListener((o, a, b) -> sync(syncing,
                () -> spacing.setValue(Math.round(b.doubleValue() * 100) / 100.0)));
        Label spacingIcon = new Label(null, Icons.icon("mdi2f-format-line-spacing", 18));
        HBox lists = new HBox(2, bullets, numbers, new javafx.scene.layout.Region(), spacingIcon, spacing);
        HBox.setHgrow(lists.getChildren().get(2), Priority.ALWAYS);
        lists.setAlignment(Pos.CENTER_LEFT);
        box.getChildren().add(lists);

        // ---------------------------------------------------------------- shapes
        box.getChildren().add(ToolsPane.sectionTitle("edit.shape"));
        ColorPicker stroke = new ColorPicker(st.stroke.get());
        stroke.getStyleClass().add("edit-color");
        stroke.setTooltip(new Tooltip(I18n.t("edit.stroke")));
        stroke.valueProperty().bindBidirectional(st.stroke);
        ColorPicker fill = new ColorPicker(st.fill.get() == null ? javafx.scene.paint.Color.WHITE : st.fill.get());
        fill.getStyleClass().add("edit-color");
        fill.setTooltip(new Tooltip(I18n.t("edit.fill")));
        CheckBox hasFill = new CheckBox(I18n.t("edit.fill"));
        hasFill.setSelected(st.fill.get() != null);
        fill.setDisable(!hasFill.isSelected());
        hasFill.setOnAction(e -> {
            fill.setDisable(!hasFill.isSelected());
            st.fill.set(hasFill.isSelected() ? fill.getValue() : null);
        });
        fill.setOnAction(e -> {
            if (!syncing[0]) {
                st.fill.set(fill.getValue());
            }
        });
        st.fill.addListener((o, a, b) -> sync(syncing, () -> {
            hasFill.setSelected(b != null);
            fill.setDisable(b == null);
            if (b != null) {
                fill.setValue(b);
            }
        }));
        Spinner<Double> width = new Spinner<>(0.25, 24, st.lineWidth.get(), 0.5);
        width.setEditable(true);
        width.setPrefWidth(80);
        width.setTooltip(new Tooltip(I18n.t("edit.lineWidth")));
        width.valueProperty().addListener((o, a, b) -> {
            if (!syncing[0] && b != null && b.doubleValue() != st.lineWidth.get()) {
                st.lineWidth.set(b);
            }
        });
        st.lineWidth.addListener((o, a, b) -> sync(syncing, () -> width.getValueFactory().setValue(b.doubleValue())));
        CheckBox dashed = new CheckBox(I18n.t("edit.dashed"));
        dashed.selectedProperty().bindBidirectional(st.dashed);
        HBox strokeRow = new HBox(6, label("edit.stroke"), stroke, width);
        strokeRow.setAlignment(Pos.CENTER_LEFT);
        HBox fillRow = new HBox(6, hasFill, fill, dashed);
        fillRow.setAlignment(Pos.CENTER_LEFT);
        box.getChildren().addAll(strokeRow, fillRow);

        // ---------------------------------------------------------------- adjust objects
        box.getChildren().add(ToolsPane.sectionTitle("edit.adjust"));
        HBox adjust = new HBox(2, iconButton("mdi2a-arrange-bring-to-front", "edit.front",
                () -> with(tools, tc -> tc.arrangeSelectedBlock(true))),
                iconButton("mdi2a-arrange-send-to-back", "edit.back",
                        () -> with(tools, tc -> tc.arrangeSelectedBlock(false))),
                iconButton(Icons.COPY, "edit.duplicate", () -> with(tools, ToolController::duplicateSelectedBlock)),
                iconButton(Icons.DELETE, "edit.delete", () -> with(tools, ToolController::deleteSelectedBlock)));
        box.getChildren().add(adjust);
        Label hint = new Label(I18n.t("edit.adjustHint"));
        hint.getStyleClass().add("tools-group-hint");
        hint.setWrapText(true);
        box.getChildren().add(hint);

        // ---------------------------------------------------------------- page design
        box.getChildren().add(ToolsPane.sectionTitle("edit.pageDesign"));
        for (String[] a : new String[][] {{"menu.pages.headerFooter", Icons.HEADER_FOOTER},
            {"menu.pages.watermark", Icons.WATERMARK}, {"menu.pages.background", Icons.BACKGROUND},
            {"menu.pages.pageNumbers", Icons.NUMBERS}, {"menu.pages.crop", Icons.CROP}}) {
            Button b = new Button(I18n.t(a[0]).replace("…", ""), Icons.tile(a[1], "cat.edit", 24));
            b.getStyleClass().addAll("flat", "tools-entry");
            b.setGraphicTextGap(10);
            b.setMaxWidth(Double.MAX_VALUE);
            b.setAlignment(Pos.CENTER_LEFT);
            b.setCursor(Cursor.HAND);
            b.setOnAction(e -> runAction.accept(a[0]));
            box.getChildren().add(b);
        }
        box.setPadding(new Insets(0, 4, 12, 4));
        return box;
    }

    private static void sync(boolean[] syncing, Runnable update) {
        if (syncing[0]) {
            return;
        }
        syncing[0] = true;
        try {
            update.run();
        } finally {
            syncing[0] = false;
        }
    }

    private static void setTool(Supplier<ToolController> tools, ToolKind k) {
        with(tools, tc -> tc.toolProperty().set(k));
    }

    private static void with(Supplier<ToolController> tools, Consumer<ToolController> c) {
        ToolController tc = tools.get();
        if (tc != null) {
            c.accept(tc);
        }
    }

    private static Label sub(String key) {
        Label l = new Label(I18n.t(key));
        l.getStyleClass().add("tools-group-hint");
        l.setPadding(new Insets(6, 2, 0, 2));
        return l;
    }

    private static Label label(String key) {
        Label l = new Label(I18n.t(key));
        l.getStyleClass().add("text-muted");
        return l;
    }

    private static ToggleButton toggle(String icon, String tipKey, javafx.beans.property.BooleanProperty p) {
        ToggleButton b = new ToggleButton(null, Icons.icon(icon, 18));
        b.getStyleClass().add("format-toggle");
        b.setTooltip(new Tooltip(I18n.t(tipKey)));
        Fx.keyboardOnlyFocus(b);
        b.selectedProperty().bindBidirectional(p);
        return b;
    }

    private static Button iconButton(String icon, String tipKey, Runnable r) {
        Button b = new Button(null, Icons.icon(icon, 18));
        b.getStyleClass().addAll("flat", "format-toggle");
        b.setTooltip(new Tooltip(I18n.t(tipKey)));
        Fx.keyboardOnlyFocus(b);
        b.setCursor(Cursor.HAND);
        b.setOnAction(e -> r.run());
        return b;
    }
}
