package io.github.pdfx.app;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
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
 * The left pane, as in Acrobat: "All tools" lists the tool groups; choosing one turns the pane into that
 * tool's panel (with a back arrow to All tools). Searching lists matching commands from every group.
 * A tool panel can be replaced by a custom one (e.g. the Edit panel with formatting controls).
 */
public final class ToolsPane extends BorderPane {

    /** Tool groups in the order Acrobat lists them. */
    public static final List<String> GROUPS = List.of("cat.edit", "cat.create", "cat.comment", "cat.organize",
            "cat.combine", "cat.sign", "cat.forms", "cat.protect", "cat.convert", "cat.scan");

    private static final Map<String, String> GROUP_ICONS = Map.of("cat.edit", Icons.EDIT_TEXT,
            "cat.comment", Icons.COMMENTS, "cat.organize", Icons.ORGANIZE, "cat.combine", Icons.MERGE,
            "cat.sign", Icons.SIGNATURE, "cat.forms", Icons.FORM, "cat.protect", Icons.LOCK_PRIVACY,
            "cat.convert", Icons.CONVERT, "cat.create", Icons.CREATE, "cat.scan", Icons.OCR);

    private final List<AppAction> actions;
    private final Map<String, Function<String, Node>> customPanels = new LinkedHashMap<>();
    private final TextField search = new TextField();
    private final VBox body = new VBox(2);
    private final ScrollPane scroll = new ScrollPane(body);
    private String group; // null = All tools
    private Runnable onGroupChanged = () -> { };

    public ToolsPane(List<AppAction> actions) {
        this.actions = actions;
        getStyleClass().add("tools-pane");
        search.setPromptText(I18n.t("tools.search"));
        search.getStyleClass().add("tools-search");
        search.textProperty().addListener((o, a, b) -> rebuild());
        body.getStyleClass().add("tools-body");
        body.setPadding(new Insets(4, 8, 12, 8));
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("tools-scroll");
        setCenter(scroll);
        setMinWidth(0);
        rebuild();
    }

    /** A panel builder for a group, replacing the plain list of its commands. */
    public void setCustomPanel(String group, Function<String, Node> builder) {
        customPanels.put(group, builder);
        if (group.equals(this.group)) {
            rebuild();
        }
    }

    public void setOnGroupChanged(Runnable r) {
        this.onGroupChanged = r;
    }

    public String group() {
        return group;
    }

    public void showAllTools() {
        showGroup(null);
    }

    public void showGroup(String g) {
        this.group = g;
        search.clear();
        rebuild();
        scroll.setVvalue(0);
        onGroupChanged.run();
    }

    public void focusSearch() {
        showGroup(null);
        search.requestFocus();
    }

    /** Re-reads enabled states (call when the document changes). */
    public void refresh() {
        rebuild();
    }

    public static String iconOf(String group) {
        return GROUP_ICONS.getOrDefault(group, Icons.TOOLS);
    }

    private void rebuild() {
        body.getChildren().clear();
        String q = search.getText() == null ? "" : search.getText().strip().toLowerCase(Locale.ROOT);
        if (group == null) {
            setTop(allToolsHeader());
            if (q.isEmpty()) {
                buildGroups();
            } else {
                buildSearch(q);
            }
        } else {
            setTop(groupHeader(group));
            Function<String, Node> custom = customPanels.get(group);
            if (custom != null) {
                body.getChildren().add(custom.apply(group));
            } else {
                buildGroupActions(group);
            }
        }
    }

    private Node allToolsHeader() {
        Label title = new Label(I18n.t("tools.allTools"));
        title.getStyleClass().add("tools-title");
        VBox top = new VBox(8, title, search);
        top.setPadding(new Insets(14, 12, 8, 12));
        top.getStyleClass().add("tools-header");
        return top;
    }

    private Node groupHeader(String g) {
        Button back = new Button(I18n.t("tools.allTools"), Icons.icon(Icons.BACK, 16));
        back.getStyleClass().addAll("flat", "tools-back");
        back.setCursor(Cursor.HAND);
        back.setOnAction(e -> showAllTools());
        Label title = new Label(I18n.t("tools.group." + g), Icons.tile(iconOf(g), g, 28));
        title.setGraphicTextGap(10);
        title.getStyleClass().add("tools-title");
        VBox top = new VBox(6, back, title);
        top.setPadding(new Insets(10, 12, 10, 8));
        top.getStyleClass().add("tools-header");
        return top;
    }

    /** All tools: one row per group with its coloured icon and a short description. */
    private void buildGroups() {
        for (String g : GROUPS) {
            Label name = new Label(I18n.t("tools.group." + g));
            name.getStyleClass().add("tools-group-name");
            Label hint = new Label(I18n.t("tools.groupHint." + g));
            hint.getStyleClass().add("tools-group-hint");
            hint.setMinWidth(0); // one line, cut with "…" (wrapping makes the row height unpredictable)
            name.setMinWidth(0);
            VBox text = new VBox(1, name, hint);
            text.setMinWidth(0);
            HBox.setHgrow(text, Priority.ALWAYS);
            HBox row = new HBox(12, Icons.tile(iconOf(g), g, 34), text, Icons.icon(Icons.CHEVRON_RIGHT, 16));
            row.setAlignment(Pos.CENTER_LEFT);
            Button b = new Button(null, row);
            b.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            b.getStyleClass().addAll("flat", "tools-group", Icons.categoryClass(g));
            b.setMaxWidth(Double.MAX_VALUE);
            row.prefWidthProperty().bind(b.widthProperty().subtract(20));
            b.setCursor(Cursor.HAND);
            b.setFocusTraversable(true);
            b.setOnAction(e -> showGroup(g));
            body.getChildren().add(b);
        }
    }

    private void buildSearch(String q) {
        int n = 0;
        for (AppAction a : actions) {
            if (a.category() != null && ToolCatalogView.matches(a, q)) {
                body.getChildren().add(entry(a, true));
                n++;
            }
        }
        if (n == 0) {
            Label none = new Label(I18n.t("catalog.none"));
            none.getStyleClass().add("text-muted");
            none.setPadding(new Insets(10));
            body.getChildren().add(none);
        }
    }

    /** The plain panel of a group: its commands, in sections where the group defines them. */
    private void buildGroupActions(String g) {
        for (AppAction a : groupActions(g)) {
            body.getChildren().add(entry(a, false));
        }
    }

    public List<AppAction> groupActions(String g) {
        List<AppAction> out = new ArrayList<>();
        for (AppAction a : actions) {
            if (g.equals(a.category()) && !ToolCatalogView.isBasic(a.key())) {
                out.add(a);
            }
        }
        return out;
    }

    /** A section title inside a tool panel ("ADD CONTENT", "FORMAT TEXT", ...). */
    public static Label sectionTitle(String key) {
        Label l = new Label(I18n.t(key).toUpperCase(Locale.ROOT));
        l.getStyleClass().add("tools-section");
        l.setMaxWidth(Double.MAX_VALUE);
        return l;
    }

    /** A command row: icon, name, shortcut or "Planned" badge. */
    public static Button entry(AppAction a, boolean showGroup) {
        Label name = new Label(a.text().replace("…", ""));
        name.getStyleClass().add("tools-entry-name");
        name.setMinWidth(0);
        Node text = name;
        if (showGroup && a.category() != null) {
            Label grp = new Label(I18n.t("tools.group." + a.category()));
            grp.getStyleClass().add("tools-entry-group");
            text = new VBox(0, name, grp);
        }
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox row = new HBox(10, Icons.tile(a.icon(), a.category(), 26), text, spacer);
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
        b.getStyleClass().addAll("flat", "tools-entry", Icons.categoryClass(a.category()));
        b.setMaxWidth(Double.MAX_VALUE);
        b.setMinWidth(0);
        b.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        row.prefWidthProperty().bind(b.widthProperty().subtract(16));
        b.setCursor(Cursor.HAND);
        b.disableProperty().bind(a.disabledProperty());
        String tip = a.planned() ? I18n.t("catalog.plannedTip") : a.description();
        if (!tip.isEmpty()) {
            b.setTooltip(new Tooltip(tip));
        }
        b.setOnAction(e -> a.run());
        return b;
    }

    /** A large tile button (icon above label) for the prominent actions of a panel ("Text", "Image"). */
    public static Button bigButton(String icon, String category, String textKey, String tipKey, Runnable r) {
        Button b = new Button(I18n.t(textKey), Icons.tile(icon, category, 30));
        b.setContentDisplay(ContentDisplay.TOP);
        b.getStyleClass().addAll("flat", "tools-big", Icons.categoryClass(category));
        b.setCursor(Cursor.HAND);
        b.setMaxWidth(Double.MAX_VALUE);
        if (tipKey != null && I18n.has(tipKey)) {
            b.setTooltip(new Tooltip(I18n.t(tipKey)));
        }
        b.setOnAction(e -> r.run());
        return b;
    }
}
