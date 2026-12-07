package io.github.pdfx.app;

import io.github.pdfx.app.tools.ToolController;
import io.github.pdfx.app.tools.ToolKind;
import java.util.List;
import java.util.function.Supplier;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * The "Prepare a form" panel: one button per field type (text field, check box, radio button, dropdown,
 * list box, button, signature, date), selecting and editing fields, preview, and the form commands
 * (reset, import/export data, flatten).
 */
final class FormsPanel {

    private FormsPanel() {
    }

    static Node build(Supplier<ToolController> tools, List<AppAction> formActions) {
        VBox box = new VBox(4);
        box.getChildren().add(ToolsPane.sectionTitle("forms.addField"));
        GridPane grid = new GridPane();
        grid.setHgap(6);
        grid.setVgap(6);
        List<ToolKind> kinds = List.of(ToolKind.FORM_TEXT, ToolKind.FORM_CHECKBOX, ToolKind.FORM_RADIO,
                ToolKind.FORM_DROPDOWN, ToolKind.FORM_LIST, ToolKind.FORM_DATE, ToolKind.FORM_BUTTON,
                ToolKind.FORM_SIGNATURE);
        for (int i = 0; i < kinds.size(); i++) {
            ToolKind k = kinds.get(i);
            Button b = ToolsPane.bigButton(k.icon(), "cat.forms", k.textKey(), "desc." + k.textKey(), () -> {
                ToolController tc = tools.get();
                if (tc != null) {
                    tc.toolProperty().set(k);
                }
            });
            GridPane.setHgrow(b, Priority.ALWAYS);
            GridPane.setFillWidth(b, true);
            grid.add(b, i % 3, i / 3);
        }
        box.getChildren().add(grid);
        Label hint = new Label(I18n.t("forms.addHint"));
        hint.getStyleClass().add("tools-group-hint");
        hint.setWrapText(true);
        box.getChildren().add(hint);

        box.getChildren().add(row(Icons.FORM, "forms.detect", () -> with(tools, ToolController::detectFields)));
        box.getChildren().add(ToolsPane.sectionTitle("forms.fields"));
        box.getChildren().addAll(
                row(Icons.SELECT_ALL, "forms.select", () -> with(tools, tc -> tc.toolProperty().set(ToolKind.FORM_SELECT))),
                row(Icons.PROPERTIES, "forms.properties", () -> with(tools, ToolController::selectedFieldProperties)),
                row(Icons.DELETE, "forms.delete", () -> with(tools, ToolController::deleteSelectedField)),
                row(Icons.EYE, "forms.preview", () -> with(tools, tc -> tc.toolProperty().set(ToolKind.SELECT))));
        Button tab = row("mdi2k-keyboard-tab", "forms.tabOrder", () -> { });
        tab.setOnAction(e -> {
            javafx.scene.control.ContextMenu m = new javafx.scene.control.ContextMenu();
            for (var o : io.github.pdfx.core.forms.FieldDetector.TabOrder.values()) {
                javafx.scene.control.MenuItem i = new javafx.scene.control.MenuItem(I18n.t("forms.tab." + o.name()));
                i.setOnAction(x -> with(tools, tc -> tc.setTabOrder(o)));
                m.getItems().add(i);
            }
            m.show(tab, javafx.geometry.Side.BOTTOM, 0, 2);
        });
        box.getChildren().add(tab);

        box.getChildren().add(ToolsPane.sectionTitle("forms.data"));
        for (AppAction a : formActions) {
            box.getChildren().add(ToolsPane.entry(a, false));
        }
        box.setPadding(new Insets(0, 4, 12, 4));
        return box;
    }

    private static Button row(String icon, String key, Runnable r) {
        Button b = new Button(I18n.t(key), Icons.tile(icon, "cat.forms", 24));
        b.getStyleClass().addAll("flat", "tools-entry");
        b.setGraphicTextGap(10);
        b.setMaxWidth(Double.MAX_VALUE);
        b.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        b.setCursor(javafx.scene.Cursor.HAND);
        b.setOnAction(e -> r.run());
        return b;
    }

    private static void with(Supplier<ToolController> tools, java.util.function.Consumer<ToolController> c) {
        ToolController tc = tools.get();
        if (tc != null) {
            c.accept(tc);
        }
    }
}
