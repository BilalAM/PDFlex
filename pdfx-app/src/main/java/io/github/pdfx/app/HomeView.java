package io.github.pdfx.app;

import io.github.pdfx.core.meta.DocumentService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/**
 * Start screen modeled on a document app home: navigation column (Home, Recent, Starred, All tools),
 * a plain header with search and the primary "Open file" action, one row of recommended tools, and the
 * recent files as a sortable table.
 */
public final class HomeView extends BorderPane {

    /** What the home screen needs from the main window. */
    public interface Host {
        void openDialog();

        void open(Path file);

        /** Runs an action, asking for a document first when the action needs one. */
        void runTool(AppAction action);

        void reveal(Path file);
    }

    enum Page { HOME, RECENT, STARRED, TOOLS, SAMPLES }

    /** One row of the recent-files table. */
    public record Row(Path path, long openedAt, long size, boolean exists, boolean starred) {
        String name() {
            return path.getFileName() == null ? path.toString() : path.getFileName().toString();
        }

        String folder() {
            return path.getParent() == null ? "" : path.getParent().toString();
        }
    }

    /** Task-oriented categories shown on the All tools page (basic commands stay in menus and the palette). */
    private static final List<String> TOOL_CATEGORIES = List.of("cat.organize", "cat.combine", "cat.comment",
            "cat.sign", "cat.forms", "cat.protect", "cat.convert", "cat.edit");

    /** Recommended tools on the home page: one roomy row, as in Acrobat. */
    /** What people do most, first (four cards: one row on a laptop screen). */
    private static final List<String> RECOMMENDED = List.of("menu.sign.fill", "tool.editText", "menu.pages.merge",
            "menu.pages.organize", "menu.file.new");

    private final Host host;
    private final List<AppAction> actions;
    private final ObservableList<Row> rows = FXCollections.observableArrayList();
    private final StackPane pages = new StackPane();
    private final ToggleGroup navGroup = new ToggleGroup();
    private final Map<Page, ToggleButton> navButtons = new LinkedHashMap<>();
    private final Map<Page, Node> pageNodes = new LinkedHashMap<>();
    private final List<Runnable> refreshers = new ArrayList<>();

    public HomeView(Host host, List<AppAction> actions) {
        this.host = host;
        this.actions = actions;
        getStyleClass().add("home-view");
        setLeft(buildNav());
        pageNodes.put(Page.HOME, scroll(buildHomePage()));
        pageNodes.put(Page.RECENT, buildFilesPage(Page.RECENT));
        pageNodes.put(Page.STARRED, buildFilesPage(Page.STARRED));
        pageNodes.put(Page.TOOLS, scroll(buildToolsPage()));
        pageNodes.put(Page.SAMPLES, scroll(buildSamplesPage()));
        setCenter(pages);
        setMinSize(0, 0);
        setPrefSize(400, 300);
        show(Page.HOME);
        refresh();
    }

    /** Re-reads recent files and tool states (call when the home screen becomes visible). */
    public void refresh() {
        Set<Path> starred = AppPrefs.starred();
        List<Row> list = new ArrayList<>();
        for (AppPrefs.Recent r : AppPrefs.recentEntries()) {
            Path p = r.path();
            boolean exists = Files.isRegularFile(p);
            long size = -1;
            try {
                size = exists ? Files.size(p) : -1;
            } catch (java.io.IOException ignored) {
                // unreadable: show no size
            }
            list.add(new Row(p, r.openedAt(), size, exists, starred.contains(p)));
        }
        // starred files stay listed even after they dropped out of the recent list
        Set<Path> listed = new java.util.HashSet<>();
        list.forEach(row -> listed.add(row.path()));
        for (Path p : starred) {
            if (listed.add(p)) {
                boolean exists = Files.isRegularFile(p);
                long size = -1;
                try {
                    size = exists ? Files.size(p) : -1;
                } catch (java.io.IOException ignored) {
                    // unreadable: show no size
                }
                list.add(new Row(p, 0, size, exists, true));
            }
        }
        rows.setAll(list);
        refreshers.forEach(Runnable::run);
    }

    /** Shows the "All tools" page of the home screen. */
    public void showAllTools() {
        show(Page.TOOLS);
    }

    void show(Page page) {
        ToggleButton b = navButtons.get(page);
        if (navGroup.getSelectedToggle() != b) {
            navGroup.selectToggle(b);
        }
        pages.getChildren().setAll(pageNodes.get(page));
        if (page == Page.SAMPLES) {
            ensureSamples();
        }
    }

    // ------------------------------------------------------------------ samples

    private final FlowPane sampleCards = new FlowPane(14, 14);
    private final Label sampleStatus = new Label();
    private boolean generating;

    /** Where sample documents are created: Documents/PDFx Samples (or the home folder). */
    public static Path samplesDirectory() {
        Path docs = Path.of(System.getProperty("user.home"), "Documents");
        return (Files.isDirectory(docs) ? docs : Path.of(System.getProperty("user.home"))).resolve("PDFx Samples");
    }

    private Node buildSamplesPage() {
        TextField search = searchField("samples.search");
        search.textProperty().addListener((o, a, b) -> {
            String q = b == null ? "" : b.strip().toLowerCase(Locale.ROOT);
            for (Node card : sampleCards.getChildren()) {
                boolean match = q.isEmpty() || String.valueOf(card.getUserData()).toLowerCase(Locale.ROOT).contains(q);
                card.setVisible(match);
                card.setManaged(match);
            }
        });
        Node header = header(I18n.t("samples.title"), I18n.t("samples.subtitle"), search, false);
        Hyperlink folder = new Hyperlink(I18n.t("samples.showFolder"));
        folder.setOnAction(e -> host.reveal(samplesDirectory().resolve(
                io.github.pdfx.core.samples.SampleFactory.describe(samplesDirectory()).get(0).file().getFileName())));
        Hyperlink recreate = new Hyperlink(I18n.t("samples.recreate"));
        recreate.setOnAction(e -> generateSamples());
        HBox links = new HBox(16, sampleStatus, folder, recreate);
        links.setAlignment(Pos.CENTER_LEFT);
        sampleStatus.getStyleClass().add("text-muted");
        VBox page = new VBox(14, header, links, sampleCards);
        page.setPadding(new Insets(26, 32, 32, 32));
        return page;
    }

    private void ensureSamples() {
        if (io.github.pdfx.core.samples.SampleFactory.present(samplesDirectory())) {
            fillSampleCards();
        } else {
            generateSamples();
        }
    }

    private void generateSamples() {
        if (generating) {
            return;
        }
        generating = true;
        sampleStatus.setText(I18n.t("samples.creating"));
        sampleCards.getChildren().clear();
        Path dir = samplesDirectory();
        Thread t = new Thread(() -> {
            Exception error = null;
            try {
                io.github.pdfx.core.samples.SampleFactory.createAll(dir);
            } catch (Exception e) {
                error = e;
            }
            Exception err = error;
            Platform.runLater(() -> {
                generating = false;
                if (err != null) {
                    sampleStatus.setText(I18n.t("samples.failed", err.getMessage()));
                } else {
                    fillSampleCards();
                }
            });
        }, "pdfx-samples");
        t.setDaemon(true);
        t.start();
    }

    private void fillSampleCards() {
        Path dir = samplesDirectory();
        sampleStatus.setText(I18n.t("samples.location", dir));
        sampleCards.getChildren().clear();
        String[] icons = {Icons.FORM, Icons.FORM, Icons.FORM, Icons.DOCUMENT, Icons.SIGN, Icons.LOCK, Icons.SIGNED};
        String[] cats = {"cat.forms", "cat.forms", "cat.forms", "cat.organize", "cat.sign", "cat.protect", "cat.sign"};
        int i = 0;
        for (var sample : io.github.pdfx.core.samples.SampleFactory.describe(dir)) {
            Label title = new Label(sample.title());
            title.getStyleClass().add("tool-card-name");
            Label desc = new Label(sample.description());
            desc.getStyleClass().add("tool-card-desc");
            desc.setWrapText(true);
            desc.setMaxWidth(250);
            VBox text = new VBox(4, title, desc);
            if (sample.password() != null) {
                Label pw = new Label(I18n.t("samples.password", sample.password()));
                pw.getStyleClass().add("catalog-badge");
                text.getChildren().add(pw);
            }
            Button open = new Button(I18n.t("samples.open"));
            open.getStyleClass().add("accent");
            open.setOnAction(e -> host.open(sample.file()));
            VBox box = new VBox(10, new HBox(12, Icons.tile(icons[i % icons.length], cats[i % cats.length], 40), text),
                    open);
            box.getStyleClass().addAll("tool-card", "sample-card", Icons.categoryClass(cats[i % cats.length]));
            box.setPrefWidth(340);
            box.setMinHeight(150);
            box.setUserData(sample.title() + " " + sample.description());
            box.setOnMouseClicked(e -> {
                if (e.getClickCount() == 2) {
                    host.open(sample.file());
                }
            });
            sampleCards.getChildren().add(box);
            i++;
        }
    }

    // ------------------------------------------------------------------ navigation column

    private Node buildNav() {
        VBox nav = new VBox(2);
        nav.getStyleClass().add("home-nav");
        nav.setPadding(new Insets(16, 10, 16, 10));
        nav.setPrefWidth(210);
        nav.setMinWidth(190);
        addNav(nav, Page.HOME, Icons.HOME, "home.nav.home");
        addNav(nav, Page.RECENT, Icons.RECENT, "home.nav.recent");
        addNav(nav, Page.STARRED, Icons.STAR_OUTLINE, "home.nav.starred");
        addNav(nav, Page.TOOLS, Icons.APPS, "home.nav.tools");
        addNav(nav, Page.SAMPLES, Icons.SAMPLES, "home.nav.samples");
        Label files = new Label(I18n.t("home.nav.files").toUpperCase(Locale.ROOT));
        files.getStyleClass().add("home-nav-section");
        Button computer = navAction(Icons.COMPUTER, "home.nav.computer");
        computer.setOnAction(e -> host.openDialog());
        Region spacer = new Region();
        VBox.setVgrow(spacer, Priority.ALWAYS);
        Label privacy = new Label(I18n.t("home.privacyShort"), Icons.icon(Icons.LOCK_PRIVACY, 14));
        privacy.getStyleClass().add("home-nav-note");
        privacy.setWrapText(true);
        nav.getChildren().addAll(files, computer, spacer, privacy);
        navGroup.selectedToggleProperty().addListener((o, a, b) -> {
            if (b == null) {
                // keep one page selected
                Platform.runLater(() -> {
                    if (navGroup.getSelectedToggle() == null && a != null) {
                        navGroup.selectToggle(a);
                    }
                });
                return;
            }
            pages.getChildren().setAll(pageNodes.get((Page) b.getUserData()));
            if (b.getUserData() == Page.SAMPLES) {
                ensureSamples();
            }
        });
        return nav;
    }

    private void addNav(VBox nav, Page page, String icon, String key) {
        ToggleButton b = new ToggleButton(I18n.t(key), Icons.icon(icon, 18));
        b.getStyleClass().add("home-nav-item");
        b.setToggleGroup(navGroup);
        b.setUserData(page);
        b.setMaxWidth(Double.MAX_VALUE);
        b.setAlignment(Pos.CENTER_LEFT);
        b.setGraphicTextGap(12);
        b.setCursor(Cursor.HAND);
        navButtons.put(page, b);
        nav.getChildren().add(b);
    }

    private Button navAction(String icon, String key) {
        Button b = new Button(I18n.t(key), Icons.icon(icon, 18));
        b.getStyleClass().add("home-nav-item");
        b.setMaxWidth(Double.MAX_VALUE);
        b.setAlignment(Pos.CENTER_LEFT);
        b.setGraphicTextGap(12);
        b.setCursor(Cursor.HAND);
        return b;
    }

    // ------------------------------------------------------------------ pages

    private Node buildHomePage() {
        // greeting and search
        int hour = java.time.LocalTime.now().getHour();
        Label hello = new Label(I18n.t(hour < 12 ? "home.morning" : hour < 18 ? "home.afternoon" : "home.evening"));
        hello.getStyleClass().add("home-greeting");
        Label sub = new Label(I18n.t("home.subtitle2"));
        sub.getStyleClass().add("home-page-subtitle");
        TextField search = searchField("home.searchRecent");
        search.getStyleClass().add("home-search");
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        HBox top = new HBox(16, new VBox(6, hello, sub), gap, search);
        top.setAlignment(Pos.CENTER_LEFT);

        // open a file: a large drop area, and "create" next to it
        Label dropIcon = new Label(null, Icons.tile(Icons.PDF, "cat.protect", 52));
        Label dropTitle = new Label(I18n.t("home.drop.title"));
        dropTitle.getStyleClass().add("home-drop-title");
        Label dropHint = new Label(I18n.t("home.drop.hint"));
        dropHint.getStyleClass().add("home-page-subtitle");
        Button open = new Button(I18n.t("home.openFile"), Icons.icon(Icons.OPEN, 16));
        open.getStyleClass().addAll("accent", "home-open-file");
        open.setCursor(Cursor.HAND);
        open.setOnAction(e -> host.openDialog());
        VBox dropText = new VBox(6, dropTitle, dropHint, open);
        HBox drop = new HBox(22, dropIcon, dropText);
        drop.setAlignment(Pos.CENTER_LEFT);
        drop.getStyleClass().add("home-drop");
        drop.setCursor(Cursor.HAND);
        drop.setOnMouseClicked(e -> host.openDialog());
        HBox.setHgrow(drop, Priority.ALWAYS);
        drop.setMaxWidth(Double.MAX_VALUE);
        AppAction blank = find("menu.file.new");
        HBox hero = new HBox(16, drop);
        if (blank != null) {
            Label ct = new Label(I18n.t("home.create.title"));
            ct.getStyleClass().add("home-drop-title");
            Label cs = new Label(I18n.t("home.create.hint"));
            cs.getStyleClass().add("home-page-subtitle");
            cs.setWrapText(true);
            VBox create = new VBox(8, Icons.tile(Icons.CREATE, "cat.create", 40), ct, cs);
            create.getStyleClass().addAll("home-create", "cat-create");
            create.setPrefWidth(240);
            create.setMinWidth(240);
            create.setCursor(Cursor.HAND);
            create.setOnMouseClicked(e -> host.runTool(blank));
            hero.getChildren().add(create);
        }

        // recommended tools
        Hyperlink allTools = new Hyperlink(I18n.t("home.seeAllTools"));
        allTools.setOnAction(e -> show(Page.TOOLS));
        FlowPane cards = new FlowPane(16, 16);
        for (String key : RECOMMENDED) {
            AppAction a = find(key);
            if (a != null && !key.equals("menu.file.new")) {
                cards.getChildren().add(bigToolCard(a));
            }
        }

        // recent and starred in one card with tabs
        FilteredList<Row> filtered = new FilteredList<>(rows, r -> r.openedAt() > 0);
        boolean[] starredTab = {false};
        Runnable refilter = () -> {
            var m = matcher(search.getText());
            filtered.setPredicate(r -> (starredTab[0] ? r.starred() : r.openedAt() > 0) && m.test(r));
        };
        search.textProperty().addListener((o, a, b) -> refilter.run());
        refreshers.add(refilter);
        javafx.scene.control.ToggleGroup tabs = new javafx.scene.control.ToggleGroup();
        javafx.scene.control.ToggleButton recentTab = new javafx.scene.control.ToggleButton(I18n.t("home.recent"));
        javafx.scene.control.ToggleButton starTab = new javafx.scene.control.ToggleButton(I18n.t("home.nav.starred"));
        for (var tb : List.of(recentTab, starTab)) {
            tb.setToggleGroup(tabs);
            tb.getStyleClass().add("home-tab");
            tb.setCursor(Cursor.HAND);
        }
        recentTab.setSelected(true);
        tabs.selectedToggleProperty().addListener((o, a, b) -> {
            if (b == null) {
                a.setSelected(true);
                return;
            }
            starredTab[0] = b == starTab;
            refilter.run();
        });
        Hyperlink viewAll = new Hyperlink(I18n.t("home.viewAll"));
        viewAll.setOnAction(e -> show(starredTab[0] ? Page.STARRED : Page.RECENT));
        Region tabGap = new Region();
        HBox.setHgrow(tabGap, Priority.ALWAYS);
        HBox tabRow = new HBox(4, recentTab, starTab, tabGap, viewAll);
        tabRow.setAlignment(Pos.CENTER_LEFT);
        TableView<Row> table = recentTable(filtered, I18n.t("home.recentEmpty"), true);
        refreshers.add(() -> sizeTable(table, Math.min(6, Math.max(1, filtered.size()))));
        filtered.addListener((javafx.collections.ListChangeListener<Row>) c ->
                sizeTable(table, Math.min(6, Math.max(1, filtered.size()))));
        VBox recentCard = new VBox(10, tabRow, table);
        recentCard.getStyleClass().add("home-card");

        // reopening yesterday's letter is what most visits are for: recent files come right after "open"
        VBox page = new VBox(18, top, hero, recentCard,
                sectionHeader(I18n.t("home.recommended"), allTools), cards);
        VBox.setMargin(hero, new Insets(8, 0, 6, 0));
        VBox.setMargin(recentCard, new Insets(0, 0, 14, 0));
        page.setPadding(new Insets(40, 48, 48, 48));
        page.setMaxWidth(1200);
        page.getStyleClass().add("home-main");
        return page;
    }

    /** A large tool card (icon on top, name, one-line description) for the recommended row. */
    private Node bigToolCard(AppAction a) {
        Label name = new Label(a.text().replace("…", ""));
        name.getStyleClass().add("big-card-name");
        name.setWrapText(true);
        Label desc = new Label(a.description());
        desc.getStyleClass().add("big-card-desc");
        desc.setWrapText(true);
        desc.setMaxHeight(36);
        VBox box = new VBox(10, Icons.tile(a.icon(), a.category(), 44), name, desc);
        box.setAlignment(Pos.TOP_LEFT);
        Button card = new Button(null, box);
        card.getStyleClass().addAll("big-tool-card", Icons.categoryClass(a.category()));
        card.setPrefSize(196, 156);
        card.setMinSize(196, 156);
        card.setMaxSize(196, 156);
        card.setAlignment(Pos.TOP_LEFT);
        box.setPrefWidth(164);
        Fx.keyboardOnlyFocus(card);
        card.setCursor(Cursor.HAND);
        if (!a.description().isEmpty()) {
            card.setTooltip(new Tooltip(a.description()));
        }
        card.setOnAction(e -> host.runTool(a));
        return card;
    }

    private Node buildFilesPage(Page which) {
        boolean starredOnly = which == Page.STARRED;
        TextField search = searchField("home.searchRecent");
        Node header = header(I18n.t(starredOnly ? "home.nav.starred" : "home.nav.recent"),
                I18n.t(starredOnly ? "home.starredHint" : "home.recentHint"), search, true);
        FilteredList<Row> filtered = new FilteredList<>(rows, r -> !starredOnly || r.starred());
        search.textProperty().addListener((o, a, b) -> {
            var m = matcher(b);
            filtered.setPredicate(r -> (starredOnly ? r.starred() : r.openedAt() > 0) && m.test(r));
        });
        refreshers.add(() -> {
            var m = matcher(search.getText());
            filtered.setPredicate(r -> (starredOnly ? r.starred() : r.openedAt() > 0) && m.test(r));
        });
        TableView<Row> table = recentTable(filtered,
                I18n.t(starredOnly ? "home.starredEmpty" : "home.recentEmpty"), false);
        VBox page = new VBox(16, header, table);
        VBox.setVgrow(table, Priority.ALWAYS);
        page.setPadding(new Insets(26, 32, 32, 32));
        return page;
    }

    private Node buildToolsPage() {
        TextField search = searchField("catalog.search");
        VBox sections = new VBox(8);
        Runnable rebuild = () -> {
            sections.getChildren().clear();
            String q = search.getText() == null ? "" : search.getText().strip().toLowerCase(Locale.ROOT);
            for (String cat : TOOL_CATEGORIES) {
                FlowPane flow = new FlowPane(12, 12);
                for (AppAction a : actions) {
                    if (cat.equals(a.category()) && (q.isEmpty() || ToolCatalogView.matches(a, q))) {
                        flow.getChildren().add(toolCard(a));
                    }
                }
                if (flow.getChildren().isEmpty()) {
                    continue;
                }
                javafx.scene.shape.Circle dot = new javafx.scene.shape.Circle(4);
                dot.getStyleClass().addAll("category-dot", Icons.categoryClass(cat));
                Label title = new Label(I18n.t(cat), dot);
                title.setGraphicTextGap(10);
                title.getStyleClass().add("home-section-title");
                VBox.setMargin(title, new Insets(14, 0, 2, 0));
                sections.getChildren().addAll(title, flow);
            }
            if (sections.getChildren().isEmpty()) {
                Label none = new Label(I18n.t("catalog.none"));
                none.getStyleClass().add("text-muted");
                sections.getChildren().add(none);
            }
        };
        search.textProperty().addListener((o, a, b) -> rebuild.run());
        refreshers.add(rebuild);
        rebuild.run();
        VBox page = new VBox(10, header(I18n.t("catalog.title"), I18n.t("home.toolsHint"), search, false), sections);
        page.setPadding(new Insets(26, 32, 32, 32));
        return page;
    }

    // ------------------------------------------------------------------ building blocks

    private Node header(String title, String subtitle, TextField search, boolean withOpen) {
        Label t = new Label(title);
        t.getStyleClass().add("home-page-title");
        Label sub = new Label(subtitle);
        sub.getStyleClass().add("home-page-subtitle");
        VBox text = new VBox(4, t, sub);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox h = new HBox(12, text, spacer, search);
        h.setAlignment(Pos.CENTER_LEFT);
        if (withOpen) {
            Button open = new Button(I18n.t("home.openFile"), Icons.icon(Icons.OPEN, 16));
            open.getStyleClass().addAll("accent", "home-open-file");
            open.setCursor(Cursor.HAND);
            open.setMinWidth(Region.USE_PREF_SIZE);
            open.setOnAction(e -> host.openDialog());
            h.getChildren().add(open);
        }
        VBox.setMargin(h, new Insets(0, 0, 14, 0));
        return h;
    }

    private static TextField searchField(String promptKey) {
        TextField f = new TextField();
        f.setPromptText(I18n.t(promptKey));
        f.setPrefWidth(260);
        f.getStyleClass().add("home-search");
        return f;
    }

    private static Node sectionHeader(String title, Hyperlink link) {
        Label l = new Label(title);
        l.getStyleClass().add("home-section-title");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox h = new HBox(l, spacer, link);
        h.setAlignment(Pos.CENTER_LEFT);
        return h;
    }

    private static java.util.function.Predicate<Row> matcher(String query) {
        String q = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        return r -> q.isEmpty() || r.path().toString().toLowerCase(Locale.ROOT).contains(q);
    }

    private AppAction find(String key) {
        for (AppAction a : actions) {
            if (a.key().equals(key)) {
                return a;
            }
        }
        return null;
    }

    /** Compact tool card: colored icon tile, name and one-line description. */
    private Node toolCard(AppAction a) {
        Label name = new Label(a.text().replace("…", ""));
        name.getStyleClass().add("tool-card-name");
        Label desc = new Label(a.description());
        desc.getStyleClass().add("tool-card-desc");
        desc.setMaxWidth(178);
        VBox text = new VBox(2, name, desc);
        text.setMinWidth(0);
        HBox box = new HBox(12, Icons.tile(a.icon(), a.category(), 36), text);
        box.setAlignment(Pos.CENTER_LEFT);
        if (a.planned()) {
            Label badge = new Label(I18n.t("catalog.planned"));
            badge.getStyleClass().add("catalog-badge");
            text.getChildren().add(badge);
        }
        Button card = new Button(null, box);
        card.getStyleClass().addAll("tool-card", Icons.categoryClass(a.category()));
        card.setPrefWidth(256);
        card.setMinHeight(64);
        card.setAlignment(Pos.CENTER_LEFT);
        Fx.keyboardOnlyFocus(card);
        if (a.planned()) {
            card.getStyleClass().add("planned");
            card.setTooltip(new Tooltip(I18n.t("catalog.plannedTip")));
        } else {
            card.setCursor(Cursor.HAND);
            if (!a.description().isEmpty()) {
                card.setTooltip(new Tooltip(a.description()));
            }
            card.setOnAction(e -> host.runTool(a));
        }
        return card;
    }

    private static void sizeTable(TableView<?> table, int visibleRows) {
        double h = 44 + visibleRows * table.getFixedCellSize() + 4; // header + rows + borders
        table.setPrefHeight(h);
        table.setMinHeight(h);
        table.setMaxHeight(h);
    }

    private TableView<Row> recentTable(ObservableList<Row> items, String emptyText, boolean compact) {
        TableView<Row> table = new TableView<>(items);
        table.getStyleClass().add("recent-table");
        table.setFixedCellSize(54);
        table.getSelectionModel().setSelectionMode(SelectionMode.SINGLE);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);

        TableColumn<Row, Row> star = new TableColumn<>("");
        star.setCellValueFactory(c -> new javafx.beans.property.SimpleObjectProperty<>(c.getValue()));
        star.setCellFactory(c -> new StarCell());
        star.setSortable(false);
        star.setResizable(false);
        star.setPrefWidth(44);
        star.setMinWidth(44);
        star.setMaxWidth(44);

        TableColumn<Row, Row> name = new TableColumn<>(I18n.t("home.col.name"));
        name.setCellValueFactory(c -> new javafx.beans.property.SimpleObjectProperty<>(c.getValue()));
        name.setCellFactory(c -> new NameCell());
        name.setComparator((a, b) -> a.name().compareToIgnoreCase(b.name()));
        name.setPrefWidth(320);

        TableColumn<Row, String> folder = new TableColumn<>(I18n.t("home.col.location"));
        folder.setCellValueFactory(c -> new javafx.beans.property.SimpleStringProperty(c.getValue().folder()));
        folder.setCellFactory(c -> mutedCell());
        folder.setPrefWidth(300);

        TableColumn<Row, Long> opened = new TableColumn<>(I18n.t("home.col.opened"));
        opened.setCellValueFactory(c -> new javafx.beans.property.SimpleObjectProperty<>(c.getValue().openedAt()));
        opened.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(Long v, boolean empty) {
                super.updateItem(v, empty);
                setText(empty || v == null ? null : formatOpened(v));
                if (!getStyleClass().contains("muted-cell")) {
                    getStyleClass().add("muted-cell");
                }
            }
        });
        opened.setPrefWidth(150);

        TableColumn<Row, Long> size = new TableColumn<>(I18n.t("home.col.size"));
        size.setCellValueFactory(c -> new javafx.beans.property.SimpleObjectProperty<>(c.getValue().size()));
        size.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(Long v, boolean empty) {
                super.updateItem(v, empty);
                setText(empty || v == null || v < 0 ? (empty ? null : "—") : DocumentService.humanSize(v));
                if (!getStyleClass().contains("muted-cell")) {
                    getStyleClass().add("muted-cell");
                }
            }
        });
        size.setPrefWidth(90);

        table.getColumns().add(star);
        table.getColumns().add(name);
        if (!compact) {
            table.getColumns().add(folder); // the home page shows the folder under the name
        }
        table.getColumns().add(opened);
        table.getColumns().add(size);
        if (compact) {
            for (TableColumn<Row, ?> col : table.getColumns()) {
                col.setSortable(false);
            }
        }

        table.setRowFactory(tv -> {
            TableRow<Row> row = new TableRow<>() {
                @Override
                protected void updateItem(Row r, boolean empty) {
                    super.updateItem(r, empty);
                    pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("missing"),
                            !empty && r != null && !r.exists());
                }
            };
            row.setOnMouseClicked(e -> {
                if (e.getClickCount() == 2 && !row.isEmpty() && row.getItem().exists()) {
                    host.open(row.getItem().path());
                }
            });
            row.setContextMenu(rowMenu(row));
            return row;
        });
        table.setOnKeyPressed(e -> {
            Row r = table.getSelectionModel().getSelectedItem();
            if (e.getCode() == KeyCode.ENTER && r != null && r.exists()) {
                host.open(r.path());
            }
        });

        Label emptyLabel = new Label(emptyText);
        emptyLabel.getStyleClass().add("text-muted");
        emptyLabel.setWrapText(true);
        Button open = new Button(I18n.t("home.openFile"), Icons.icon(Icons.OPEN, 16));
        open.setOnAction(e -> host.openDialog());
        VBox empty = new VBox(10, Icons.tile(Icons.PDF, "cat.protect", 48), emptyLabel, open);
        empty.setAlignment(Pos.CENTER);
        empty.setPadding(new Insets(20));
        table.setPlaceholder(empty);
        return table;
    }

    private ContextMenu rowMenu(TableRow<Row> row) {
        MenuItem open = new MenuItem(I18n.t("menu.file.open").replace("…", ""));
        open.setOnAction(e -> host.open(row.getItem().path()));
        MenuItem reveal = new MenuItem(I18n.t("menu.file.reveal"));
        reveal.setOnAction(e -> host.reveal(row.getItem().path()));
        MenuItem star = new MenuItem();
        star.setOnAction(e -> {
            AppPrefs.setStarred(row.getItem().path(), !row.getItem().starred());
            refresh();
        });
        MenuItem remove = new MenuItem(I18n.t("home.removeRecent"));
        remove.setOnAction(e -> {
            AppPrefs.removeRecent(row.getItem().path());
            refresh();
        });
        ContextMenu m = new ContextMenu(open, reveal, star, new SeparatorMenuItem(), remove);
        m.setOnShowing(e -> {
            if (row.getItem() == null) {
                m.hide();
                return;
            }
            boolean exists = row.getItem().exists();
            open.setDisable(!exists);
            reveal.setDisable(!exists);
            star.setText(I18n.t(row.getItem().starred() ? "home.unstar" : "home.star"));
        });
        return m;
    }

    private static TableCell<Row, String> mutedCell() {
        return new TableCell<>() {
            @Override
            protected void updateItem(String v, boolean empty) {
                super.updateItem(v, empty);
                setText(empty ? null : v);
                if (!getStyleClass().contains("muted-cell")) {
                    getStyleClass().add("muted-cell");
                }
                setTooltip(empty || v == null || v.isEmpty() ? null : new Tooltip(v));
            }
        };
    }

    static String formatOpened(long millis) {
        if (millis <= 0) {
            return "—";
        }
        ZonedDateTime t = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault());
        LocalDate today = LocalDate.now();
        String time = t.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT));
        if (t.toLocalDate().equals(today)) {
            return I18n.t("home.today", time);
        }
        if (t.toLocalDate().equals(today.minusDays(1))) {
            return I18n.t("home.yesterday", time);
        }
        return t.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM));
    }

    private final class NameCell extends TableCell<Row, Row> {
        @Override
        protected void updateItem(Row r, boolean empty) {
            super.updateItem(r, empty);
            if (empty || r == null) {
                setGraphic(null);
                setText(null);
                return;
            }
            StackPane tile = Icons.tile(Icons.PDF, "cat.protect", 28);
            tile.getStyleClass().add("pdf-tile");
            Label name = new Label(r.name());
            name.getStyleClass().add("recent-row-name");
            Label where = new Label(r.folder());
            where.getStyleClass().add("recent-row-folder");
            VBox text = new VBox(1, name, where);
            HBox box = new HBox(12, tile, text);
            box.setAlignment(Pos.CENTER_LEFT);
            if (!r.exists()) {
                Label missing = new Label(I18n.t("home.missing"));
                missing.getStyleClass().add("recent-missing");
                box.getChildren().add(missing);
            }
            setGraphic(box);
            setText(null);
        }
    }

    private final class StarCell extends TableCell<Row, Row> {
        @Override
        protected void updateItem(Row r, boolean empty) {
            super.updateItem(r, empty);
            if (empty || r == null) {
                setGraphic(null);
                return;
            }
            Button b = new Button(null, Icons.icon(r.starred() ? Icons.STAR : Icons.STAR_OUTLINE, 16));
            b.getStyleClass().addAll("flat", "star-button");
            if (r.starred()) {
                b.getStyleClass().add("starred");
            }
            Fx.keyboardOnlyFocus(b);
            b.setCursor(Cursor.HAND);
            b.setTooltip(new Tooltip(I18n.t(r.starred() ? "home.unstar" : "home.star")));
            b.setOnAction(e -> {
                AppPrefs.setStarred(r.path(), !r.starred());
                refresh();
            });
            setGraphic(b);
            setAlignment(Pos.CENTER);
        }
    }

    private static ScrollPane scroll(Node content) {
        ScrollPane sp = new ScrollPane(content);
        sp.setFitToWidth(true);
        sp.getStyleClass().add("home-scroll");
        sp.setMinSize(0, 0);
        sp.setPrefSize(400, 300);
        return sp;
    }
}
