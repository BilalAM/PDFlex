package io.github.pdfx.app;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/**
 * The docked Tools panel: task tools grouped in collapsible sections (open/closed state is remembered).
 * Basic commands (zoom, save, navigation) are not listed — they live in the menus, toolbar and command
 * palette — but searching finds every command.
 */
public final class ToolCatalogView extends BorderPane {

    /** Every category, used when searching and by the command palette. */
    public static final List<String> CATEGORIES = List.of("cat.edit", "cat.comment", "cat.organize", "cat.combine",
            "cat.sign", "cat.forms", "cat.protect", "cat.convert", "cat.file", "cat.view", "cat.navigate");

    /** Categories shown as task sections when not searching. */
    public static final List<String> TASK_CATEGORIES = List.of("cat.edit", "cat.comment", "cat.organize",
            "cat.combine", "cat.sign", "cat.forms", "cat.protect", "cat.convert");

    /** Basic editing commands that stay out of the task sections (menus / shortcuts). */
    private static final Set<String> BASIC_IN_EDIT = Set.of("menu.edit.undo", "menu.edit.redo", "menu.edit.copy",
            "menu.edit.selectAll", "menu.edit.deleteAnnotation", "menu.edit.find", "menu.edit.findNext",
            "menu.edit.findPrevious", "menu.edit.advancedSearch", "menu.edit.preferences");

    private final List<AppAction> actions;
    private final VBox content = new VBox(2);
    private final TextField search = new TextField();
    private final Set<String> expanded;

    public ToolCatalogView(List<AppAction> actions, Runnable openPalette) {
        this.actions = actions;
        this.expanded = new LinkedHashSet<>(AppPrefs.expandedToolSections());
        getStyleClass().add("tool-catalog");
        Label title = new Label(I18n.t("toolsPanel.title"));
        title.getStyleClass().add("catalog-title");
        search.setPromptText(I18n.t("catalog.searchAll"));
        search.textProperty().addListener((o, a, b) -> rebuild());
        VBox top = new VBox(8, title, search);
        top.setPadding(new Insets(10, 10, 8, 10));
        setTop(top);
        content.setPadding(new Insets(0, 6, 8, 6));
        ScrollPane sp = new ScrollPane(content);
        sp.setFitToWidth(true);
        sp.getStyleClass().add("catalog-scroll");
        setCenter(sp);
        if (openPalette != null) {
            Hyperlink all = new Hyperlink(I18n.t("toolsPanel.allCommands"));
            all.setOnAction(e -> openPalette.run());
            HBox footer = new HBox(all);
            footer.setPadding(new Insets(6, 10, 8, 10));
            footer.getStyleClass().add("catalog-footer");
            setBottom(footer);
        }
        setPrefWidth(250);
        setMinWidth(200);
        rebuild();
    }

    public void focusSearch() {
        search.requestFocus();
        search.selectAll();
    }

    /** Re-reads enabled state (called when the current document changes). */
    public void refresh() {
        rebuild();
    }

    private void rebuild() {
        content.getChildren().clear();
        String q = search.getText() == null ? "" : search.getText().strip().toLowerCase(Locale.ROOT);
        boolean searching = !q.isEmpty();
        Map<String, List<AppAction>> byCategory = new LinkedHashMap<>();
        for (String c : searching ? CATEGORIES : TASK_CATEGORIES) {
            byCategory.put(c, new ArrayList<>());
        }
        for (AppAction a : actions) {
            String cat = a.category();
            if (cat == null || !byCategory.containsKey(cat)) {
                continue;
            }
            if (!searching && BASIC_IN_EDIT.contains(a.key())) {
                continue;
            }
            if (searching && !matches(a, q)) {
                continue;
            }
            byCategory.get(cat).add(a);
        }
        for (Map.Entry<String, List<AppAction>> e : byCategory.entrySet()) {
            if (e.getValue().isEmpty()) {
                continue;
            }
            boolean open = searching || expanded.contains(e.getKey());
            content.getChildren().add(sectionHeader(e.getKey(), e.getValue().size(), open, !searching));
            if (open) {
                for (AppAction a : e.getValue()) {
                    content.getChildren().add(entry(a));
                }
            }
        }
        if (content.getChildren().isEmpty()) {
            Label none = new Label(I18n.t("catalog.none"));
            none.getStyleClass().add("text-muted");
            none.setPadding(new Insets(8));
            content.getChildren().add(none);
        }
    }

    private Button sectionHeader(String category, int count, boolean open, boolean toggleable) {
        javafx.scene.shape.Circle dot = new javafx.scene.shape.Circle(4);
        dot.getStyleClass().addAll("category-dot", Icons.categoryClass(category));
        Label name = new Label(I18n.t(category));
        name.getStyleClass().add("catalog-section-name");
        Label n = new Label(String.valueOf(count));
        n.getStyleClass().add("catalog-section-count");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox row = new HBox(10, dot, name, spacer, n);
        row.setAlignment(Pos.CENTER_LEFT);
        if (toggleable) {
            row.getChildren().add(Icons.icon(open ? Icons.CHEVRON_DOWN : Icons.CHEVRON_RIGHT, 16));
        }
        Button b = new Button(null, row);
        b.getStyleClass().addAll("flat", "catalog-section");
        b.setMaxWidth(Double.MAX_VALUE);
        b.setContentDisplay(javafx.scene.control.ContentDisplay.GRAPHIC_ONLY);
        row.prefWidthProperty().bind(b.widthProperty().subtract(20));
        Fx.keyboardOnlyFocus(b);
        if (toggleable) {
            b.setCursor(Cursor.HAND);
            b.setOnAction(e -> {
                if (!expanded.remove(category)) {
                    expanded.add(category);
                }
                AppPrefs.setExpandedToolSections(expanded);
                rebuild();
            });
        }
        return b;
    }

    /** Basic commands (undo, copy, find, ...) that are not listed in tool panels. */
    static boolean isBasic(String key) {
        return BASIC_IN_EDIT.contains(key);
    }

    static boolean matches(AppAction a, String q) {
        String hay = (a.text() + " " + a.description() + " " + I18n.t(a.category() == null ? "" : a.category()))
                .toLowerCase(Locale.ROOT);
        for (String word : q.split("\\s+")) {
            if (!hay.contains(word)) {
                return false;
            }
        }
        return true;
    }

    private Button entry(AppAction a) {
        Label name = new Label(a.text().replace("…", ""));
        name.getStyleClass().add("catalog-entry-name");
        name.setMinWidth(0);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox row = new HBox(10, Icons.tile(a.icon(), a.category(), 26), name, spacer);
        row.setAlignment(Pos.CENTER_LEFT);
        if (a.planned()) {
            Label badge = new Label(I18n.t("catalog.planned"));
            badge.getStyleClass().add("catalog-badge");
            row.getChildren().add(badge);
        } else if (!a.acceleratorText().isEmpty()) {
            Label acc = new Label(a.acceleratorText());
            acc.getStyleClass().add("catalog-accel");
            row.getChildren().add(acc);
        }
        row.setMinWidth(0);
        Button b = new Button(null, row);
        b.getStyleClass().addAll("flat", "catalog-entry", Icons.categoryClass(a.category()));
        b.setMaxWidth(Double.MAX_VALUE);
        b.setMinWidth(0);
        b.setContentDisplay(javafx.scene.control.ContentDisplay.GRAPHIC_ONLY);
        row.prefWidthProperty().bind(b.widthProperty().subtract(18));
        b.setCursor(Cursor.HAND);
        b.disableProperty().bind(a.disabledProperty());
        String tip = a.planned() ? I18n.t("catalog.plannedTip") : a.description();
        if (!tip.isEmpty()) {
            b.setTooltip(new Tooltip(tip));
        }
        b.setOnAction(e -> a.run());
        return b;
    }
}
