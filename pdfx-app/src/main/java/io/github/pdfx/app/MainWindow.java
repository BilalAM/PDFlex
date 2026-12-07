package io.github.pdfx.app;

import io.github.pdfx.app.dialogs.Dialogs;
import io.github.pdfx.app.dialogs.MergeDialog;
import io.github.pdfx.app.dialogs.SignatureDialogs;
import io.github.pdfx.app.services.ExportService;
import io.github.pdfx.app.services.PrintService;
import io.github.pdfx.app.tools.ToolController;
import io.github.pdfx.app.tools.ToolKind;
import io.github.pdfx.app.tools.ToolSettings;
import io.github.pdfx.app.viewer.FormLayerAccess;
import io.github.pdfx.app.viewer.ImageCache;
import io.github.pdfx.app.viewer.PageLayout;
import io.github.pdfx.app.viewer.PdfViewport;
import io.github.pdfx.core.annot.AnnotationService;
import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.forms.FormService;
import io.github.pdfx.core.geom.PageGeometry;
import io.github.pdfx.core.geom.PageInfo;
import io.github.pdfx.core.meta.DocumentService;
import io.github.pdfx.core.nav.Destination;
import io.github.pdfx.core.nav.NavigationService;
import io.github.pdfx.core.pages.PageService;
import io.github.pdfx.core.security.SecurityService;
import io.github.pdfx.core.sign.SignatureService;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.Separator;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Slider;
import javafx.scene.control.Spinner;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.ToolBar;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Application window: menus, toolbars, document tabs, status bar. */
public final class MainWindow {

    private static final Logger LOG = LoggerFactory.getLogger(MainWindow.class);
    private static final boolean MAC = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");

    private final Stage stage;
    private final BorderPane root = new BorderPane();
    private final TabPane tabs = new TabPane();
    private final StackPane center = new StackPane();
    private final Node home;
    private final Label statusMessage = new Label();
    private final Label statusPage = new Label();
    private final Label statusZoom = new Label();
    private final TextField pageField = new TextField();
    private final Label pageCount = new Label("/ 0");
    private final ComboBox<String> zoomBox = new ComboBox<>();
    private final ToggleGroup toolGroup = new ToggleGroup();
    private final Map<ToolKind, ToggleButton> toolButtons = new EnumMap<>(ToolKind.class);
    private final HBox toolOptions = new HBox(8);
    private final ColorPicker colorPicker = new ColorPicker();
    private final Menu recentMenu = new Menu(I18n.t("menu.file.recent"));
    private final List<AppAction> docActions = new ArrayList<>();
    /** Every action, for the tool catalog and the command palette. */
    private final List<AppAction> allActions = new ArrayList<>();
    private final java.util.Deque<Path> closedTabs = new java.util.ArrayDeque<>();
    private final javafx.scene.control.SplitPane workArea = new javafx.scene.control.SplitPane();
    private ToolsPane toolsPanel;
    private final javafx.scene.layout.HBox toolsHolder = new javafx.scene.layout.HBox();
    private final javafx.beans.property.BooleanProperty homeShown =
            new javafx.beans.property.SimpleBooleanProperty(false);
    private Toast toast;
    private VBox topBars;
    private Node toolsToolbar;
    private Node statusBar;
    private javafx.scene.layout.BorderPane workPane;
    private final Map<String, Button> globalNav = new java.util.LinkedHashMap<>();
    private boolean readMode;
    private Runnable afterOpen;
    private javafx.animation.Timeline autosave;
    private final Map<PageLayout.Mode, RadioMenuItem> layoutItems = new EnumMap<>(PageLayout.Mode.class);
    private final CheckMenuItem nightItem = new CheckMenuItem(I18n.t("menu.view.night"));
    private final CheckMenuItem darkItem = new CheckMenuItem(I18n.t("menu.view.dark"));
    private final CheckMenuItem highlightFieldsItem = new CheckMenuItem(I18n.t("menu.forms.highlight"));
    private final ExecutorService background = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "pdfx-background");
        t.setDaemon(true);
        return t;
    });
    private boolean syncingUi;
    private ObjectProperty<Color> boundColor;
    private Runnable unbindDocument = () -> { };

    // actions
    private AppAction save;
    private AppAction saveAs;
    private AppAction undo;
    private AppAction redo;
    private AppAction copy;
    private AppAction deleteAnnotation;
    private AppAction print;
    private AppAction prevPage;
    private AppAction nextPage;
    private AppAction back;
    private AppAction forward;
    private AppAction removeSecurity;
    private AppAction revert;

    public MainWindow(Stage stage) {
        this.stage = stage;
        Fx.setOwner(stage);
        MenuBar menuBar = buildMenus();
        home = buildHome();
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.ALL_TABS);
        tabs.getStyleClass().add("document-tabs");
        center.getChildren().addAll(home, tabs);
        // Home is shown when no document is open, or when the user picks the Home tab
        home.visibleProperty().bind(homeShown.or(javafx.beans.binding.Bindings.isEmpty(tabs.getTabs())));
        tabs.visibleProperty().bind(home.visibleProperty().not());
        homeShown.addListener((o, a, b) -> {
            if (b && home instanceof HomeView hv) {
                hv.refresh();
            }
            tabChanged();
            updateToolsPanel();
        });
        toast = new Toast(center);
        toastLayer = center;

        if (MAC) {
            menuBar.setUseSystemMenuBar(true);
        }
        toolsToolbar = buildToolsToolbar(); // kept for tool state sync; not shown (quick tools + options bar)
        TabStrip strip = new TabStrip(tabs, homeShown, t -> {
            if (t instanceof DocumentTab dt) {
                closeTab(dt);
            }
        }, this::openDialog);
        topBars = MAC ? new VBox(strip, buildGlobalBar(null)) : new VBox(strip, buildGlobalBar(menuBar));
        topBars.getStyleClass().add("top-bars");
        root.setTop(topBars);
        toolsPanel = new ToolsPane(allActions);
        toolsPanel.setOnGroupChanged(this::updateGlobalNav);
        io.github.pdfx.core.content.FontCatalog.load(); // installed fonts for the Edit panel (background)
        Node[] editPanel = new Node[1];
        toolsPanel.setCustomPanel("cat.edit", g -> {
            if (editPanel[0] == null) {
                editPanel[0] = EditPanel.build(() -> current() == null ? null : current().view().tools(),
                        key -> {
                            AppAction act = action(key);
                            if (act != null && !act.isDisabled()) {
                                act.run();
                            }
                        });
            }
            return editPanel[0];
        });
        Node[] formsPanel = new Node[1];
        toolsPanel.setCustomPanel("cat.forms", g -> {
            if (formsPanel[0] == null) {
                formsPanel[0] = FormsPanel.build(() -> current() == null ? null : current().view().tools(),
                        toolsPanel.groupActions("cat.forms"));
            }
            return formsPanel[0];
        });
        ResizeHandle.setWidth(toolsPanel, AppPrefs.toolsPanelWidth());
        ResizeHandle toolsHandle = new ResizeHandle(toolsPanel, true, 220, 480, AppPrefs::setToolsPanelWidth);
        toolsHolder.getChildren().addAll(toolsPanel, toolsHandle);
        toolsHolder.getStyleClass().add("tools-holder");
        javafx.scene.layout.BorderPane work = new javafx.scene.layout.BorderPane(center);
        work.setLeft(toolsHolder);
        work.setMinSize(0, 0);
        work.setPrefSize(400, 300);
        workPane = work;
        root.setCenter(work);
        statusBar = new Region(); // messages are shown as toasts
        statusBar.setManaged(false);

        tabs.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> tabChanged());
        tabs.getTabs().addListener((ListChangeListener<Tab>) c -> {
            while (c.next()) {
                for (Tab t : c.getRemoved()) {
                    if (t instanceof DocumentTab dt) {
                        saveViewState(dt);
                        if (!isRecovery(dt.session().file())) {
                            closedTabs.push(dt.session().file());
                            deleteRecovery(dt.session().file());
                        }
                        dt.dispose();
                    }
                }
            }
            if (tabs.getTabs().isEmpty() && readMode) {
                setReadMode(false); // the home page needs its toolbars back
            }
            updateActions();
            updateToolsPanel();
        });

        center.setMinSize(0, 0);
        center.setPrefSize(400, 300);
        tabs.setMinSize(0, 0);
        tabs.setPrefSize(400, 300);
        Scene scene = new Scene(root, 1280, 860);
        // more ways to zoom: Cmd/Ctrl with "+" (Shift+=), the numeric keypad, and layouts with a + key
        for (String combo : List.of("Shortcut+Shift+Equals", "Shortcut+Add", "Shortcut+Plus")) {
            scene.getAccelerators().put(javafx.scene.input.KeyCombination.keyCombination(combo), () -> {
                if (current() != null) {
                    current().view().viewport().zoomIn();
                }
            });
        }
        scene.getAccelerators().put(javafx.scene.input.KeyCombination.keyCombination("Shortcut+Subtract"), () -> {
            if (current() != null) {
                current().view().viewport().zoomOut();
            }
        });
        scene.getStylesheets().add(MainWindow.class.getResource("app.css").toExternalForm());
        if (AppPrefs.darkTheme()) {
            root.getStyleClass().add("dark");
        }
        scene.setOnDragOver(e -> {
            if (e.getDragboard().hasFiles() && e.getGestureSource() == null && e.getDragboard().getFiles().stream()
                    .anyMatch(f -> f.getName().toLowerCase(Locale.ROOT).endsWith(".pdf"))) {
                e.acceptTransferModes(TransferMode.COPY); // only PDFs: the cursor shows that others are refused
                e.consume();
            }
        });
        scene.setOnDragDropped(e -> {
            boolean ok = false;
            if (e.getDragboard().hasFiles()) {
                for (File f : e.getDragboard().getFiles()) {
                    if (f.getName().toLowerCase(Locale.ROOT).endsWith(".pdf")) {
                        open(f.toPath());
                        ok = true;
                    }
                }
            }
            e.setDropCompleted(ok);
            e.consume();
        });
        stage.setScene(scene);
        applyTextSize();
        stage.setTitle(PdfxApp.NAME);
        stage.setOnCloseRequest(e -> {
            if (!confirmCloseAll()) {
                e.consume();
            } else {
                background.shutdownNow();
            }
        });
        scene.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> {
            // Ctrl+Y redoes on Windows and Linux (as in Acrobat and Office), besides Ctrl+Shift+Z
            if (!MAC && e.isControlDown() && !e.isShiftDown() && e.getCode() == javafx.scene.input.KeyCode.Y
                    && !(scene.getFocusOwner() instanceof javafx.scene.control.TextInputControl)
                    && redo != null && !redo.disabledProperty().get()) {
                redo.run();
                e.consume();
                return;
            }
            if (readMode && e.getCode() == javafx.scene.input.KeyCode.ESCAPE) {
                setReadMode(false);
                e.consume();
            }
        });
        updateActions();
        updateToolsPanel();
        startAutosave();
    }

    public void show() {
        stage.setMinWidth(640);
        stage.setMinHeight(420);
        // optional start size, e.g. -Dpdfx.window=2800x1600 (used to test large monitors)
        double w = 1280;
        double h = 860;
        String size = System.getProperty("pdfx.window");
        if (size != null && size.matches("\\d+x\\d+")) {
            w = Double.parseDouble(size.substring(0, size.indexOf('x')));
            h = Double.parseDouble(size.substring(size.indexOf('x') + 1));
        }
        // the size and place of last time; on a first start, as large as the screen allows
        javafx.geometry.Rectangle2D screen = javafx.stage.Screen.getPrimary().getVisualBounds();
        double[] saved = size == null ? AppPrefs.windowBounds() : null;
        boolean placed = false;
        if (saved != null) {
            for (javafx.stage.Screen sc : javafx.stage.Screen.getScreensForRectangle(saved[0], saved[1], saved[2],
                    saved[3])) {
                placed = sc != null; // still on a connected screen
            }
        }
        if (placed) {
            stage.setX(saved[0]);
            stage.setY(saved[1]);
            stage.setWidth(saved[2]);
            stage.setHeight(saved[3]);
            stage.setMaximized(AppPrefs.windowMaximized());
        } else {
            stage.setWidth(Math.min(w, screen.getWidth()));
            stage.setHeight(Math.min(h, screen.getHeight()));
            if (size == null && (screen.getWidth() < 1400 || screen.getHeight() < 900)) {
                stage.setMaximized(true); // a laptop screen: use all of it
            }
        }
        stage.setOnHiding(e -> {
            AppPrefs.setWindowMaximized(stage.isMaximized());
            if (!stage.isMaximized() && !stage.isFullScreen()) {
                AppPrefs.setWindowBounds(stage.getX(), stage.getY(), stage.getWidth(), stage.getHeight());
            }
        });
        stage.show();
        cleanUntitled();
        Platform.runLater(() -> {
            offerRecovery();
            // once per start, never while the app is used: is there a newer version?
            io.github.pdfx.app.update.Updater.startupCheck(this::quitRequested, this::status);
        });
    }

    /** For automated UI checks: runs an action by its key (e.g. menu.file.properties). */
    void runAction(String key) {
        action(key).run();
    }

    /** For automated UI checks: shows a home page (HOME, RECENT, STARRED, TOOLS). */
    /** Makes the app's text (menus, panels, buttons, dialogs) normal, large or extra large. */
    private void applyTextSize() {
        double px = switch (AppPrefs.textSize()) {
            case 1 -> 15.5;
            case 2 -> 18;
            default -> 13.5;
        };
        String style = String.format(java.util.Locale.ROOT, "-fx-font-size: %.1fpx;", px);
        stage.getScene().getRoot().setStyle(style);
        Fx.setDialogStyle(style);
    }

    /** Shows the open documents (leaves the Home page). */
    private void showDocuments() {
        homeShown.set(false);
    }

    void showHomePage(String page) {
        if (home instanceof HomeView hv) {
            hv.show(HomeView.Page.valueOf(page));
        }
        homeShown.set(true);
    }

    /** For automated UI checks: opens the tools pane on a tool group ("all" = All tools). */
    void showToolGroupForTest(String group) {
        AppPrefs.setToolsPanelVisible(true);
        toolsPanel.showGroup("all".equals(group) ? null : group);
        updateToolsPanel();
    }

    /** For automated UI checks: switches the theme without persisting it. */
    void previewTheme(boolean dark) {
        PdfxApp.applyTheme(dark);
        root.getStyleClass().remove("dark");
        if (dark) {
            root.getStyleClass().add("dark");
        }
    }

    DocumentTab currentTab() {
        return current();
    }

    /**
     * Menu shortcuts (⌘C, ⌘A, ⌘Z, ⌘B ...) reach the menu before a text control on macOS; while the user types
     * in a text field, a form field or the text editor, they are passed to that control instead.
     *
     * @return true if a text control handled it
     */
    private boolean forwardShortcut(javafx.scene.input.KeyCode code) {
        Node fo = stage.getScene() == null ? null : stage.getScene().getFocusOwner();
        if (fo instanceof javafx.scene.control.TextInputControl t) {
            switch (code) {
                case C -> t.copy();
                case X -> t.cut();
                case V -> t.paste();
                case A -> t.selectAll();
                case Z -> t.undo();
                case Y -> t.redo();
                default -> {
                    // B: nothing to do in a plain text field
                }
            }
            return true;
        }
        if (fo instanceof io.github.pdfx.app.tools.RichTextEditor r) {
            return r.shortcut(code);
        }
        return false;
    }

    /** The document in front, or null when none is open or the Home tab is shown. */
    private DocumentTab current() {
        if (homeShown.get()) {
            return null;
        }
        Tab t = tabs.getSelectionModel().getSelectedItem();
        return t instanceof DocumentTab dt ? dt : null;
    }

    private void withDoc(java.util.function.Consumer<DocumentTab> action) {
        DocumentTab t = current();
        if (t != null) {
            action.accept(t);
        }
    }

    private AppAction doc(String key, String icon, String accel, java.util.function.Consumer<DocumentTab> action) {
        AppAction a = new AppAction(key, icon, accel, () -> withDoc(action));
        docActions.add(a);
        allActions.add(a);
        return a;
    }

    private AppAction act(String key, String icon, String accel, Runnable action) {
        AppAction a = new AppAction(key, icon, accel, action);
        allActions.add(a);
        return a;
    }

    private void status(String message) {
        statusMessage.setText(message == null ? "" : message);
        if (toast != null) {
            // a message right after a change offers to undo it (the document's last step)
            DocumentTab t = current();
            Runnable undoIt = null;
            if (t != null && message != null) {
                var st = t.context().undoStateProperty().get();
                long since = System.currentTimeMillis() - lastChange;
                if (st.canUndo() && since < 1500) {
                    undoIt = () -> Fx.then(t.session().undo(), null);
                }
            }
            toast.show(message, undoIt);
        }
    }

    private StackPane toastLayer;

    /** When a document last changed (for the Undo button of the message that follows). */
    private volatile long lastChange;

    // ------------------------------------------------------------------ menus

    private MenuBar buildMenus() {
        AppAction openA = act("menu.file.open", Icons.OPEN, "Shortcut+O", this::openDialog);
        AppAction newBlank = act("menu.file.new", Icons.CREATE, "Shortcut+N", this::newBlank).category("cat.create");
        AppAction fromImages = act("menu.file.fromImages", Icons.IMAGE, null, this::createFromImages)
                .category("cat.create");
        AppAction fromText = act("menu.file.fromText", Icons.DOCUMENT, null, this::createFromText)
                .category("cat.create");
        AppAction close = doc("menu.file.close", Icons.CLOSE, "Shortcut+W", this::closeTab);
        save = doc("menu.file.save", Icons.SAVE, "Shortcut+S", t -> save(t, false, null));
        saveAs = doc("menu.file.saveAs", Icons.SAVE_AS, "Shortcut+Shift+S", t -> save(t, true, null));
        revert = doc("menu.file.revert", null, null, this::revert);
        AppAction exportImages = doc("menu.file.exportImages", Icons.IMAGE, null, this::exportImages);
        AppAction exportText = doc("menu.file.exportText", Icons.EXPORT, null, this::exportText);
        AppAction exportWord = doc("menu.file.exportWord", Icons.DOCUMENT, null, this::exportWord);
        print = doc("menu.file.print", Icons.PRINT, "Shortcut+P", this::print);
        AppAction properties = doc("menu.file.properties", Icons.PROPERTIES, "Shortcut+D", this::properties);
        AppAction prefs = act("menu.edit.preferences", Icons.SETTINGS, "Shortcut+Comma", this::preferences);
        AppAction exit = act("menu.file.exit", null, MAC ? null : "Shortcut+Q", () -> {
            if (confirmCloseAll()) {
                Platform.exit();
            }
        });
        recentMenu.setOnShowing(e -> rebuildRecent());
        rebuildRecent();
        Menu export = new Menu(I18n.t("menu.file.export"), null, exportWord.menuItem(), exportImages.menuItem(),
                exportText.menuItem());
        Menu create = new Menu(I18n.t("menu.file.create"), null, newBlank.menuItem(), fromImages.menuItem(),
                fromText.menuItem());
        Menu file = new Menu(I18n.t("menu.file"), null, create, openA.menuItem(), recentMenu, close.menuItem(),
                new SeparatorMenuItem(), save.menuItem(), saveAs.menuItem(), revert.menuItem(), new SeparatorMenuItem(),
                export, new SeparatorMenuItem(), print.menuItem(), new SeparatorMenuItem(), properties.menuItem());
        if (!MAC) {
            file.getItems().addAll(new SeparatorMenuItem(), exit.menuItem());
        }

        undo = doc("menu.edit.undo", Icons.UNDO, "Shortcut+Z", t -> {
            if (!forwardShortcut(javafx.scene.input.KeyCode.Z)) {
                Fx.then(t.session().undo(), null);
            }
        });
        redo = doc("menu.edit.redo", Icons.REDO, "Shortcut+Shift+Z", t -> {
            if (!forwardShortcut(javafx.scene.input.KeyCode.Y)) {
                Fx.then(t.session().redo(), null);
            }
        });
        copy = doc("menu.edit.copy", Icons.COPY, "Shortcut+C", t -> {
            if (!forwardShortcut(javafx.scene.input.KeyCode.C)) {
                t.view().tools().copySelection();
            }
        });
        AppAction selectAll = doc("menu.edit.selectAll", Icons.SELECT_ALL, "Shortcut+A", t -> {
            if (!forwardShortcut(javafx.scene.input.KeyCode.A)) {
                t.view().tools().selectAll();
            }
        });
        deleteAnnotation = doc("menu.edit.deleteAnnotation", Icons.DELETE, null,
                t -> t.view().tools().deleteSelectedAnnotation());
        AppAction find = doc("menu.edit.find", Icons.FIND, "Shortcut+F",
                t -> t.view().findBar().show(t.view().tools().selectedText()));
        AppAction findNext = doc("menu.edit.findNext", null, "Shortcut+G", t -> {
            t.view().findBar().show(null);
            t.view().findBar().step(true);
        });
        AppAction findPrev = doc("menu.edit.findPrevious", null, "Shortcut+Shift+G", t -> {
            t.view().findBar().show(null);
            t.view().findBar().step(false);
        });
        AppAction advSearch = doc("menu.edit.advancedSearch", Icons.SEARCH_RESULTS, "Shortcut+Shift+F",
                t -> t.view().showAdvancedSearch());
        Menu edit = new Menu(I18n.t("menu.edit"), null, undo.menuItem(), redo.menuItem(), new SeparatorMenuItem(),
                copy.menuItem(), selectAll.menuItem(), deleteAnnotation.menuItem(), new SeparatorMenuItem(),
                find.menuItem(), findNext.menuItem(), findPrev.menuItem(), advSearch.menuItem(), new SeparatorMenuItem(),
                prefs.menuItem());

        AppAction zoomIn = doc("menu.view.zoomIn", Icons.ZOOM_IN, "Shortcut+Equals", t -> t.view().viewport().zoomIn());
        AppAction zoomOut = doc("menu.view.zoomOut", Icons.ZOOM_OUT, "Shortcut+Minus",
                t -> t.view().viewport().zoomOut());
        AppAction fitPage = doc("menu.view.fitPage", Icons.FIT_PAGE, "Shortcut+0",
                t -> t.view().viewport().zoomModeProperty().set(PdfViewport.ZoomMode.FIT_PAGE));
        AppAction actual = doc("menu.view.actualSize", null, "Shortcut+1", t -> {
            t.view().viewport().setZoom(1.0);
        });
        AppAction fitWidth = doc("menu.view.fitWidth", Icons.FIT_WIDTH, "Shortcut+2",
                t -> t.view().viewport().zoomModeProperty().set(PdfViewport.ZoomMode.FIT_WIDTH));
        AppAction rotCw = doc("menu.view.rotateCw", Icons.ROTATE_CW, "Shortcut+R", t -> t.view().viewport().rotateView(90));
        AppAction rotCcw = doc("menu.view.rotateCcw", Icons.ROTATE_CCW, "Shortcut+Shift+R",
                t -> t.view().viewport().rotateView(-90));
        AppAction sidebar = doc("menu.view.sidebar", Icons.SIDEBAR, "F4", t -> t.view().toggleSidebar());
        AppAction fullScreen = act("menu.view.fullScreen", Icons.FULLSCREEN, "Shortcut+L",
                () -> stage.setFullScreen(!stage.isFullScreen()));
        Menu layoutMenu = new Menu(I18n.t("menu.view.pageDisplay"));
        ToggleGroup layoutGroup = new ToggleGroup();
        for (PageLayout.Mode m : PageLayout.Mode.values()) {
            RadioMenuItem item = new RadioMenuItem(I18n.t("layout." + m.name()));
            item.setToggleGroup(layoutGroup);
            item.setOnAction(e -> withDoc(t -> t.view().viewport().layoutModeProperty().set(m)));
            layoutItems.put(m, item);
            layoutMenu.getItems().add(item);
        }
        nightItem.setOnAction(e -> withDoc(t -> t.view().viewport().nightModeProperty().set(nightItem.isSelected())));
        darkItem.setSelected(AppPrefs.darkTheme());
        darkItem.setOnAction(e -> setDarkTheme(darkItem.isSelected()));
        Menu view = new Menu(I18n.t("menu.view"), null, zoomIn.menuItem(), zoomOut.menuItem(), actual.menuItem(),
                fitPage.menuItem(), fitWidth.menuItem(), new SeparatorMenuItem(), rotCw.menuItem(), rotCcw.menuItem(),
                new SeparatorMenuItem(), layoutMenu, sidebar.menuItem(), new SeparatorMenuItem(), nightItem, darkItem,
                fullScreen.menuItem());

        prevPage = doc("menu.go.previous", Icons.PREV, null, t -> t.view().viewport().previousPage());
        nextPage = doc("menu.go.next", Icons.NEXT, null, t -> t.view().viewport().nextPage());
        AppAction first = doc("menu.go.first", Icons.FIRST, null, t -> t.view().viewport().firstPage());
        AppAction last = doc("menu.go.last", Icons.LAST, null, t -> t.view().viewport().lastPage());
        AppAction goTo = doc("menu.go.page", null, "Shortcut+Shift+N", t -> Dialogs.goToPage(
                t.view().viewport().currentPageProperty().get(), t.context().pages().size())
                .ifPresent(p -> t.view().viewport().goToPage(p)));
        back = doc("menu.go.back", Icons.BACK, "Alt+Left", t -> t.view().viewport().goBack());
        forward = doc("menu.go.forward", Icons.FORWARD, "Alt+Right", t -> t.view().viewport().goForward());
        Menu go = new Menu(I18n.t("menu.go"), null, nextPage.menuItem(), prevPage.menuItem(), first.menuItem(),
                last.menuItem(), goTo.menuItem(), new SeparatorMenuItem(), back.menuItem(), forward.menuItem());

        Menu comment = new Menu(I18n.t("menu.comment"));
        for (ToolKind k : ToolKind.values()) {
            // only comment tools here (page content and form tools are in Edit and Prepare a Form)
            boolean commentTool = k == ToolKind.SELECT || k == ToolKind.HAND || k.creates() != null;
            if (!commentTool || k == ToolKind.SIGNATURE || k == ToolKind.REDACT || k.isEditMode() || k.isFormDesign()) {
                continue;
            }
            MenuItem item = new MenuItem(I18n.t(k.textKey()), Icons.icon(k.icon()));
            item.setOnAction(e -> setTool(k));
            comment.getItems().add(item);
            if (k == ToolKind.HAND || k == ToolKind.SQUIGGLY) {
                comment.getItems().add(new SeparatorMenuItem());
            }
        }
        AppAction commentsList = doc("menu.comment.list", Icons.COMMENTS, null,
                t -> t.view().showPanel(DocumentView.Panel.COMMENTS));
        comment.getItems().addAll(new SeparatorMenuItem(), commentsList.menuItem());
        docMenu(comment);

        highlightFieldsItem.setSelected(AppPrefs.highlightFields());
        highlightFieldsItem.setOnAction(e -> withDoc(t -> t.view().toggleFieldHighlight()));
        AppAction resetForm = doc("menu.forms.reset", null, null,
                t -> Fx.then(t.session().execute(FormService.resetForm()), null));
        AppAction importFdf = doc("menu.forms.import", null, null, this::importFdf);
        AppAction exportFdf = doc("menu.forms.export", null, null, this::exportFdf);
        AppAction flatten = doc("menu.forms.flatten", null, null, this::flattenForm);
        Menu forms = new Menu(I18n.t("menu.forms"), null, highlightFieldsItem, resetForm.menuItem(),
                new SeparatorMenuItem(), importFdf.menuItem(), exportFdf.menuItem(), new SeparatorMenuItem(),
                flatten.menuItem());

        AppAction rotPageCw = doc("menu.pages.rotateCw", Icons.ROTATE_CW, null,
                t -> t.view().rotatePages(List.of(t.view().viewport().currentPageProperty().get()), 90));
        AppAction rotPageCcw = doc("menu.pages.rotateCcw", Icons.ROTATE_CCW, null,
                t -> t.view().rotatePages(List.of(t.view().viewport().currentPageProperty().get()), -90));
        AppAction delPages = doc("menu.pages.delete", Icons.DELETE, null, t -> t.view().deletePagesByRange());
        AppAction insBlank = doc("menu.pages.insertBlank", Icons.PLUS, null,
                t -> t.view().insertBlankPage(t.view().viewport().currentPageProperty().get() + 1));
        AppAction insFile = doc("menu.pages.insertFile", Icons.INSERT, null,
                t -> t.view().insertPagesFromFile(t.view().viewport().currentPageProperty().get() + 1));
        AppAction extract = doc("menu.pages.extract", Icons.EXPORT, null, t -> t.view().extractPagesByRange());
        AppAction merge = act("menu.pages.merge", Icons.MERGE, null, this::merge);
        AppAction split = doc("menu.pages.split", Icons.SPLIT, null, this::split);
        AppAction addBookmark = doc("menu.pages.addBookmark", Icons.BOOKMARK_ADD, "Shortcut+B", t -> {
            if (!forwardShortcut(javafx.scene.input.KeyCode.B)) {
                addBookmark(t);
            }
        });
        // page design (Edit panel)
        AppAction headerFooter = doc("menu.pages.headerFooter", Icons.HEADER_FOOTER, null,
                t -> pageDesign(t, "hf"));
        AppAction pageNumbers = doc("menu.pages.pageNumbers", Icons.NUMBERS, null, t -> pageDesign(t, "numbers"));
        AppAction watermark = doc("menu.pages.watermark", Icons.WATERMARK, null, t -> pageDesign(t, "wm"));
        AppAction background = doc("menu.pages.background", Icons.BACKGROUND, null, t -> pageDesign(t, "bg"));
        AppAction crop = doc("menu.pages.crop", Icons.CROP, null, t -> pageDesign(t, "crop"));
        AppAction removeHf = doc("menu.pages.removeHeaderFooter", Icons.HEADER_FOOTER, null,
                t -> removeDesign(t, io.github.pdfx.core.content.PageDesignService.Kind.HEADER_FOOTER));
        AppAction removeWm = doc("menu.pages.removeWatermark", Icons.WATERMARK, null,
                t -> removeDesign(t, io.github.pdfx.core.content.PageDesignService.Kind.WATERMARK));
        AppAction removeBg = doc("menu.pages.removeBackground", Icons.BACKGROUND, null,
                t -> removeDesign(t, io.github.pdfx.core.content.PageDesignService.Kind.BACKGROUND));
        for (AppAction a : List.of(headerFooter, pageNumbers, watermark, background, crop, removeHf, removeWm,
                removeBg)) {
            a.category("cat.edit");
        }
        Menu design = new Menu(I18n.t("menu.pages.design"), null, headerFooter.menuItem(), pageNumbers.menuItem(),
                watermark.menuItem(), background.menuItem(), crop.menuItem(), new SeparatorMenuItem(),
                removeHf.menuItem(), removeWm.menuItem(), removeBg.menuItem());
        Menu pages = new Menu(I18n.t("menu.pages"), null, rotPageCw.menuItem(), rotPageCcw.menuItem(),
                delPages.menuItem(), insBlank.menuItem(), insFile.menuItem(), extract.menuItem(),
                new SeparatorMenuItem(), merge.menuItem(), split.menuItem(), new SeparatorMenuItem(),
                addBookmark.menuItem(), new SeparatorMenuItem(), design);

        AppAction protect = doc("menu.protect.encrypt", Icons.LOCK, null, this::protect);
        removeSecurity = doc("menu.protect.remove", Icons.UNLOCK, null, this::removeSecurity);
        Menu protectMenu = new Menu(I18n.t("menu.protect"), null, protect.menuItem(), removeSecurity.menuItem());

        AppAction fillSign = doc("menu.sign.fill", Icons.SIGNATURE, null, t -> setTool(ToolKind.SIGNATURE));
        AppAction redraw = act("menu.sign.redraw", null, null, () -> SignatureDialogs.draw()
                .ifPresent(s -> withDoc(t -> setTool(ToolKind.SIGNATURE))));
        AppAction digital = doc("menu.sign.digital", Icons.SIGN, null, this::signDigitally);
        AppAction createId = act("menu.sign.createId", Icons.CERTIFICATE, null,
                () -> SignatureDialogs.createId().ifPresent(p -> Fx.info(I18n.t("dialog.createId.title"),
                        I18n.t("dialog.createId.done", p))));
        AppAction validate = doc("menu.sign.validate", Icons.SIGNED, null, t -> Fx.then(
                t.session().submit(Priority.UI_QUERY, SignatureService::verify), SignatureDialogs::showValidation));
        Menu sign = new Menu(I18n.t("menu.sign"), null, fillSign.menuItem(), redraw.menuItem(), new SeparatorMenuItem(),
                digital.menuItem(), createId.menuItem(), validate.menuItem());

        AppAction samples = act("menu.help.samples", Icons.SAMPLES, null, () -> showHomePage("SAMPLES"));
        AppAction shortcuts = act("menu.help.shortcuts", null, null, this::showShortcuts);
        AppAction about = act("menu.help.about", Icons.INFO, null, this::showAbout);
        AppAction checkUpdates = act("menu.help.checkUpdates", "mdi2r-refresh", null,
                () -> io.github.pdfx.app.update.Updater.checkNow(this::quitRequested));
        Menu help = new Menu(I18n.t("menu.help"), null, samples.menuItem(), shortcuts.menuItem(),
                new SeparatorMenuItem(), checkUpdates.menuItem(), about.menuItem());

        // ---- workspace / new tools
        AppAction palette = act("menu.view.palette", Icons.PALETTE, "Shortcut+K",
                () -> new CommandPalette(stage, allActions).show());
        AppAction toolsToggle = act("menu.view.toolsPanel", Icons.TOOLS, "Shift+F4", this::toggleToolsPanel);
        AppAction read = doc("menu.view.readMode", Icons.READ, "Shortcut+Shift+H", t -> setReadMode(!readMode));
        AppAction resetPanels = act("menu.view.resetPanels", null, null, this::resetPanels);
        AppAction organize = doc("menu.pages.organize", Icons.ORGANIZE, "Shortcut+Shift+O",
                t -> t.view().showOrganize(!t.view().isOrganizing()));
        AppAction reopen = act("menu.file.reopenClosed", null, "Shortcut+Shift+T", this::reopenClosedTab);
        AppAction reveal = doc("menu.file.reveal", Icons.FOLDER, null, t -> reveal(t.session().file()));
        AppAction redactTool = doc("menu.protect.redact", Icons.REDACT, null, t -> setTool(ToolKind.REDACT));
        AppAction applyRedactions = doc("menu.protect.applyRedactions", Icons.REDACT, null, this::applyRedactions);
        AppAction sanitize = doc("menu.protect.sanitize", Icons.SANITIZE, null, this::sanitize);
        AppAction ocr = doc("menu.tools.ocr", Icons.OCR, null, this::recognizeText);
        AppAction compress = doc("menu.tools.compress", Icons.COMPRESS, null, this::compressFile);
        view.getItems().addAll(new SeparatorMenuItem(), palette.menuItem(), toolsToggle.menuItem(), read.menuItem(),
                resetPanels.menuItem());
        file.getItems().add(3, reopen.menuItem());
        file.getItems().add(4, reveal.menuItem());
        int exportAt = file.getItems().indexOf(export);
        file.getItems().addAll(exportAt + 1, List.of(compress.menuItem(), ocr.menuItem()));
        pages.getItems().add(0, organize.menuItem());
        pages.getItems().add(1, new SeparatorMenuItem());
        protectMenu.getItems().addAll(new SeparatorMenuItem(), redactTool.menuItem(), applyRedactions.menuItem(),
                sanitize.menuItem());
        // tools as actions (for the catalog and palette)
        for (ToolKind k : ToolKind.values()) {
            if (k == ToolKind.SELECT || k == ToolKind.HAND || k == ToolKind.SIGNATURE || k == ToolKind.REDACT
                    || k == ToolKind.FORM_SELECT) {
                continue; // Signature and Redact already have menu actions (Fill & Sign, Protect)
            }
            AppAction toolAction = doc(k.textKey(), k.icon(), null, t -> setTool(k)).category(
                    k == ToolKind.SIGNATURE ? "cat.sign" : k == ToolKind.REDACT ? "cat.protect"
                    : k.isEditMode() ? "cat.edit" : k.isFormDesign() ? "cat.forms" : "cat.comment");
            if (k == ToolKind.EDIT_TEXT || k == ToolKind.ADD_IMAGE || k == ToolKind.ADD_TEXT) {
                edit.getItems().add(edit.getItems().size() - 2, toolAction.menuItem());
            }
        }
        assignCategories(ocr, compress);

        // keep references used by the toolbar
        toolbarActions = new AppAction[] {openA, save, print, undo, redo, find, first, prevPage, nextPage, last,
            zoomOut, zoomIn, fitWidth, fitPage, rotCcw, rotCw, sidebar};
        return new MenuBar(file, edit, view, go, comment, forms, pages, protectMenu, sign, help);
    }

    private AppAction[] toolbarActions;

    /** Puts the menu actions into catalog categories by their key prefix. */
    private void assignCategories(AppAction ocr, AppAction compress) {
        Map<String, String> exact = Map.ofEntries(
                Map.entry("menu.pages.merge", "cat.combine"), Map.entry("menu.pages.split", "cat.combine"),
                Map.entry("menu.pages.extract", "cat.combine"), Map.entry("menu.file.exportImages", "cat.convert"),
                Map.entry("menu.file.exportText", "cat.convert"), Map.entry("menu.file.print", "cat.file"),
                Map.entry("menu.file.exportWord", "cat.convert"),
                Map.entry("menu.edit.find", "cat.view"), Map.entry("menu.edit.advancedSearch", "cat.view"),
                Map.entry("menu.comment.list", "cat.comment"), Map.entry("menu.edit.preferences", "cat.file"));
        for (AppAction a : allActions) {
            if (a.category() != null) {
                continue;
            }
            String k = a.key();
            String c = exact.get(k);
            if (c == null) {
                if (k.startsWith("menu.file.")) {
                    c = "cat.file";
                } else if (k.startsWith("menu.view.")) {
                    c = "cat.view";
                } else if (k.startsWith("menu.go.")) {
                    c = "cat.navigate";
                } else if (k.startsWith("menu.edit.")) {
                    c = "cat.edit";
                } else if (k.startsWith("menu.pages.")) {
                    c = "cat.organize";
                } else if (k.startsWith("menu.forms.")) {
                    c = "cat.forms";
                } else if (k.startsWith("menu.protect.")) {
                    c = "cat.protect";
                } else if (k.startsWith("menu.sign.")) {
                    c = "cat.sign";
                }
            }
            if (MAC && k.equals("menu.file.exit")) {
                c = null; // the macOS application menu provides Quit
            }
            a.category(c);
        }
        ocr.category("cat.scan");
        compress.category("cat.scan");
    }

    private AppAction action(String key) {
        for (AppAction a : allActions) {
            if (a.key().equals(key)) {
                return a;
            }
        }
        throw new IllegalArgumentException(key);
    }

    // ------------------------------------------------------------------ workspace

    private void updateToolsPanel() {
        // the tools pane belongs to documents (the Home page has its own tool cards)
        boolean show = current() != null && !home.isVisible() && AppPrefs.toolsPanelVisible() && !readMode;
        toolsHolder.setVisible(show);
        toolsHolder.setManaged(show);
        toolsPanel.refresh();
        updateGlobalNav();
    }

    private void toggleToolsPanel() {
        AppPrefs.setToolsPanelVisible(!AppPrefs.toolsPanelVisible());
        updateToolsPanel();
    }

    /** Opens the tools pane on a tool group (null = All tools); a second click on the same one closes it. */
    private void showToolGroup(String group) {
        if (current() == null) {
            return;
        }
        boolean visible = toolsHolder.isVisible();
        if (visible && java.util.Objects.equals(toolsPanel.group(), group)) {
            AppPrefs.setToolsPanelVisible(false);
        } else {
            AppPrefs.setToolsPanelVisible(true);
            toolsPanel.showGroup(group);
        }
        updateToolsPanel();
    }

    private void resetPanels() {
        AppPrefs.setToolsPanelVisible(true);
        AppPrefs.setToolsPanelWidth(280);
        AppPrefs.setSidePanelWidth(300);
        ResizeHandle.setWidth(toolsPanel, 280);
        toolsPanel.showAllTools();
        updateToolsPanel();
        withDoc(t -> t.view().resetPanels());
    }

    private void setReadMode(boolean on) {
        readMode = on;
        topBars.setVisible(!on);
        topBars.setManaged(!on);
        tabs.getStyleClass().remove("read-mode");
        if (on) {
            tabs.getStyleClass().add("read-mode");
        }
        for (Tab t : tabs.getTabs()) {
            if (t instanceof DocumentTab dt) {
                dt.view().setReadMode(on);
            }
        }
        updateToolsPanel();
        // a button to leave read mode stays in the corner (Esc works too)
        if (readModeExit == null && toastLayer != null) {
            readModeExit = new Button(I18n.t("readMode.exit"), Icons.icon(Icons.CLOSE, 16));
            readModeExit.getStyleClass().add("read-mode-exit");
            readModeExit.setOnAction(e -> setReadMode(false));
            StackPane.setAlignment(readModeExit, Pos.TOP_RIGHT);
            StackPane.setMargin(readModeExit, new Insets(12, 28, 0, 0));
            toastLayer.getChildren().add(readModeExit);
        }
        if (readModeExit != null) {
            readModeExit.setVisible(on);
        }
        if (on) {
            status(I18n.t("status.readMode"));
        }
    }

    private Button readModeExit;

    private void reopenClosedTab() {
        while (!closedTabs.isEmpty()) {
            Path p = closedTabs.pop();
            if (Files.isRegularFile(p)) {
                open(p);
                return;
            }
        }
    }

    /** Shows the file in Finder / Explorer / the Linux file manager. */
    private void reveal(Path file) {
        background.execute(() -> {
            try {
                String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
                if (os.contains("mac")) {
                    new ProcessBuilder("open", "-R", file.toString()).start();
                } else if (os.contains("win")) {
                    new ProcessBuilder("explorer.exe", "/select,", file.toString()).start();
                } else {
                    new ProcessBuilder("xdg-open", file.getParent().toString()).start();
                }
            } catch (IOException e) {
                Platform.runLater(() -> Fx.showError(I18n.t("menu.file.reveal"), e));
            }
        });
    }

    private javafx.scene.control.ContextMenu tabMenu(DocumentTab tab) {
        MenuItem close = new MenuItem(I18n.t("menu.file.close"));
        close.setOnAction(e -> closeTab(tab));
        MenuItem closeOthers = new MenuItem(I18n.t("tab.closeOthers"));
        closeOthers.setOnAction(e -> {
            for (Tab t : new ArrayList<>(tabs.getTabs())) {
                if (t != tab && t instanceof DocumentTab dt) {
                    closeTab(dt);
                }
            }
        });
        MenuItem reopen = new MenuItem(I18n.t("menu.file.reopenClosed"));
        reopen.setOnAction(e -> reopenClosedTab());
        MenuItem reveal = new MenuItem(I18n.t("menu.file.reveal"));
        reveal.setOnAction(e -> reveal(tab.session().file()));
        MenuItem copyPath = new MenuItem(I18n.t("tab.copyPath"));
        copyPath.setOnAction(e -> {
            javafx.scene.input.ClipboardContent cc = new javafx.scene.input.ClipboardContent();
            cc.putString(tab.session().file().toString());
            javafx.scene.input.Clipboard.getSystemClipboard().setContent(cc);
        });
        javafx.scene.control.ContextMenu m = new javafx.scene.control.ContextMenu(close, closeOthers, reopen,
                new SeparatorMenuItem(), reveal, copyPath);
        m.setOnShowing(e -> reopen.setDisable(closedTabs.isEmpty()));
        return m;
    }

    // ------------------------------------------------------------------ autosave & recovery

    private static Path recoveryDir() {
        return Path.of(System.getProperty("user.home"), ".pdfx", "recovery");
    }

    private static Path recoveryFile(Path original) {
        String name = original.getFileName().toString().replaceFirst("(?i)\\.pdf$", "");
        String id = Integer.toHexString(original.toAbsolutePath().toString().hashCode());
        return recoveryDir().resolve(name + "-" + id + ".pdf");
    }

    /** The change count of each document's last autosaved copy. */
    private final java.util.Map<io.github.pdfx.core.document.PdfSession, Long> autosaved =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private final java.util.Set<io.github.pdfx.core.document.PdfSession> autosaveWarned =
            java.util.Collections.newSetFromMap(java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>()));

    private void startAutosave() {
        autosave = new javafx.animation.Timeline(new javafx.animation.KeyFrame(javafx.util.Duration.seconds(60),
                e -> autosaveAll()));
        autosave.setCycleCount(javafx.animation.Animation.INDEFINITE);
        autosave.play();
    }

    private void autosaveAll() {
        if (!AppPrefs.autosave()) {
            return;
        }
        for (Tab tab : tabs.getTabs()) {
            if (tab instanceof DocumentTab t && t.isDirty()) {
                Path original = t.session().file();
                boolean recovered = isRecovery(original);
                Path target = recovered ? original : recoveryFile(original);
                t.session().submit(Priority.BACKGROUND, s -> {
                    long changes = s.undoManager().changeCount();
                    // nothing new since the last copy, or saved meanwhile: no copy (big files take long)
                    if (!s.undoManager().isDirty() || Long.valueOf(changes).equals(autosaved.get(s))) {
                        return null;
                    }
                    Files.createDirectories(recoveryDir());
                    if (s.saveCopy(target)) {
                        autosaved.put(s, changes);
                        if (!recovered) {
                            Files.writeString(target.resolveSibling(target.getFileName() + ".source"),
                                    original.toString());
                        }
                    } else {
                        autosaved.put(s, changes);
                        if (autosaveWarned.add(s)) {
                            Platform.runLater(() -> status(I18n.t("autosave.unavailable")));
                        }
                    }
                    return null;
                });
            }
        }
    }

    private static boolean isRecovery(Path file) {
        return file != null && file.toAbsolutePath().startsWith(recoveryDir());
    }

    /** Folder of documents created with File > Create (not saved by the user yet). */
    private static Path newDocsDir() {
        return Path.of(System.getProperty("user.home"), ".pdfx", "new");
    }

    private static boolean isUntitled(Path file) {
        return file != null && file.toAbsolutePath().startsWith(newDocsDir());
    }

    /** A new document the user chose not to save is removed (once its tab has let go of it). */
    private void discardUntitled(DocumentTab t) {
        Path f = t.session().file();
        if (!isUntitled(f)) {
            return;
        }
        t.session().closeAsync().whenComplete((v, e) -> {
            try {
                Files.deleteIfExists(f);
            } catch (IOException ignored) {
                // best effort
            }
        });
    }

    /** New documents left behind by a crash long ago are removed at start-up. */
    private static void cleanUntitled() {
        try (var files = Files.list(newDocsDir())) {
            long limit = System.currentTimeMillis() - 30L * 24 * 3600 * 1000;
            files.filter(p -> {
                try {
                    return Files.getLastModifiedTime(p).toMillis() < limit;
                } catch (IOException e) {
                    return false;
                }
            }).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best effort
                }
            });
        } catch (IOException | RuntimeException ignored) {
            // no folder yet
        }
    }

    private Path untitledFile() throws IOException {
        Files.createDirectories(newDocsDir());
        int n = 1;
        Path p;
        do {
            p = newDocsDir().resolve(I18n.t("create.untitled") + (n == 1 ? "" : " " + n) + ".pdf");
            n++;
        } while (Files.exists(p) || isOpen(p));
        return p;
    }

    /** "letter" -> "letter.pdf" (save dialogs do not always add it). */
    static File withPdfExtension(File f) {
        return f.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".pdf") ? f
                : new File(f.getParentFile(), f.getName() + ".pdf");
    }

    /** True if two paths name the same file (also through links, or with different letter case on macOS). */
    static boolean sameFile(Path a, Path b) {
        try {
            if (Files.exists(a) && Files.exists(b)) {
                return Files.isSameFile(a, b);
            }
        } catch (IOException ignored) {
            // compare the names
        }
        return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
    }

    private boolean isOpen(Path p) {
        for (Tab t : tabs.getTabs()) {
            if (t instanceof DocumentTab dt && sameFile(dt.session().file(), p)) {
                return true;
            }
        }
        return false;
    }

    private void newBlank() {
        io.github.pdfx.app.dialogs.Dialogs.newDocument().ifPresent(r -> createAndOpen(f ->
                io.github.pdfx.core.content.CreateService.blank(f, r.pages(), r.size(), r.landscape())));
    }

    private void createFromImages() {
        FileChooser fc = new FileChooser();
        fc.setTitle(I18n.t("menu.file.fromImages"));
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("filter.images"), "*.png", "*.jpg",
                "*.jpeg", "*.gif", "*.bmp", "*.tif", "*.tiff"));
        fc.setInitialDirectory(AppPrefs.lastDirectory().toFile());
        List<File> files = fc.showOpenMultipleDialog(stage);
        if (files == null || files.isEmpty()) {
            return;
        }
        AppPrefs.setLastDirectory(files.get(0).toPath().getParent());
        List<Path> paths = files.stream().map(File::toPath).toList();
        createAndOpen(f -> io.github.pdfx.core.content.CreateService.fromImages(f, paths,
                io.github.pdfx.core.content.CreateService.defaultSize(), true));
    }

    private void createFromText() {
        FileChooser fc = new FileChooser();
        fc.setTitle(I18n.t("menu.file.fromText"));
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("filter.text"), "*.txt", "*.md",
                "*.markdown", "*.text"));
        fc.setInitialDirectory(AppPrefs.lastDirectory().toFile());
        File f = fc.showOpenDialog(stage);
        if (f == null) {
            return;
        }
        AppPrefs.setLastDirectory(f.toPath().getParent());
        createAndOpen(t -> io.github.pdfx.core.content.CreateService.fromText(t,
                io.github.pdfx.core.content.CreateService.readText(f.toPath()),
                io.github.pdfx.core.content.CreateService.defaultSize(), "Arial"));
    }

    @FunctionalInterface
    private interface Creator {
        void create(Path target) throws IOException;
    }

    /** Writes a new document (in the background) and opens it, ready to edit. */
    private void createAndOpen(Creator c) {
        Path target;
        try {
            target = untitledFile();
        } catch (IOException e) {
            Fx.showError(I18n.t("menu.file.create"), e);
            return;
        }
        Fx.then(CompletableFuture.runAsync(() -> {
            try {
                c.create(target);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }, background), v -> {
            afterOpen = () -> withDoc(t -> {
                showToolGroup("cat.edit");
                setTool(ToolKind.ADD_TEXT); // ready to type, as in Acrobat's "Create blank PDF"
            });
            open(target);
        }, I18n.t("menu.file.create"));
    }

    /** Removes the autosaved copy that belongs to {@code file} (or {@code file} itself if it is one). */
    private static void deleteRecovery(Path file) {
        if (file == null) {
            return;
        }
        try {
            Path r = isRecovery(file) ? file : recoveryFile(file);
            Files.deleteIfExists(r);
            Files.deleteIfExists(r.resolveSibling(r.getFileName() + ".source"));
        } catch (IOException ignored) {
            // best effort
        }
    }

    /** After a crash, offers to open autosaved copies of documents that had unsaved changes. */
    private void offerRecovery() {
        Path dir = recoveryDir();
        if (!Files.isDirectory(dir)) {
            return;
        }
        List<Path> found = new ArrayList<>();
        try (var files = Files.list(dir)) {
            files.filter(p -> p.toString().endsWith(".pdf")).forEach(found::add);
        } catch (IOException e) {
            return;
        }
        if (found.isEmpty()) {
            return;
        }
        // one line per document: its real name, folder and when the copy was made; ticked = open it
        javafx.scene.layout.VBox list = new javafx.scene.layout.VBox(8);
        List<javafx.scene.control.CheckBox> boxes = new ArrayList<>();
        java.text.DateFormat when = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM,
                java.text.DateFormat.SHORT);
        for (Path p : found) {
            String name = p.getFileName().toString();
            String folder = "";
            try {
                Path src = p.resolveSibling(p.getFileName() + ".source");
                if (Files.isRegularFile(src)) {
                    Path orig = Path.of(Files.readString(src).strip());
                    name = orig.getFileName().toString();
                    folder = orig.getParent() == null ? "" : orig.getParent().toString();
                }
                folder = (folder.isEmpty() ? "" : folder + "  ·  ")
                        + when.format(new java.util.Date(Files.getLastModifiedTime(p).toMillis()));
            } catch (IOException | RuntimeException ignored) {
                // show what is known
            }
            javafx.scene.control.CheckBox cb = new javafx.scene.control.CheckBox(name);
            cb.setSelected(true);
            cb.setStyle("-fx-font-weight: bold;");
            javafx.scene.control.Label sub = new javafx.scene.control.Label(folder);
            sub.getStyleClass().add("text-muted");
            sub.setPadding(new javafx.geometry.Insets(0, 0, 0, 26));
            list.getChildren().add(new javafx.scene.layout.VBox(2, cb, sub));
            boxes.add(cb);
        }
        javafx.scene.control.Label intro = new javafx.scene.control.Label(I18n.t("recovery.intro"));
        intro.setWrapText(true);
        javafx.scene.layout.VBox body = new javafx.scene.layout.VBox(14, intro, list);
        body.setPadding(new javafx.geometry.Insets(4, 0, 0, 0));
        body.setPrefWidth(480);
        ButtonType open = new ButtonType(I18n.t("recovery.open"), javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
        ButtonType later = new ButtonType(I18n.t("recovery.later"), javafx.scene.control.ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert a = new Alert(Alert.AlertType.INFORMATION, "", open, later);
        a.getDialogPane().setContent(body);
        a.initOwner(stage);
        a.setTitle(I18n.t("recovery.title"));
        a.setHeaderText(I18n.t("recovery.header"));
        boolean recover = a.showAndWait().filter(b -> b == open).isPresent();
        if (!recover) {
            return; // asked again next time
        }
        for (int i = 0; i < found.size(); i++) {
            Path p = found.get(i);
            if (boxes.get(i).isSelected()) {
                open(p);
            } else {
                // not wanted: to the Trash / Recycle Bin (recoverable), not deleted outright
                boolean trashed = false;
                try {
                    trashed = java.awt.Desktop.isDesktopSupported()
                            && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.MOVE_TO_TRASH)
                            && java.awt.Desktop.getDesktop().moveToTrash(p.toFile());
                } catch (RuntimeException ignored) {
                    // fall through
                }
                try {
                    if (!trashed) {
                        Files.deleteIfExists(p);
                    }
                    Files.deleteIfExists(p.resolveSibling(p.getFileName() + ".source"));
                } catch (IOException ignored) {
                    // best effort
                }
            }
        }
        if (recover) {
            status(I18n.t("recovery.opened"));
        }
    }

    // ------------------------------------------------------------------ redaction & sanitize

    private void applyRedactions(DocumentTab t) {
        // the marks are /Redact annotations in the document: count them on all pages
        Map<Integer, List<io.github.pdfx.core.geom.Box>> marks;
        try {
            marks = t.session().submit(Priority.EDIT, io.github.pdfx.core.clean.RedactionService::marks)
                    .get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            Fx.showError(I18n.t("menu.protect.applyRedactions"), e);
            return;
        }
        int n = marks.values().stream().mapToInt(List::size).sum();
        if (n == 0) {
            Fx.info(I18n.t("menu.protect.applyRedactions"), I18n.t("redact.none"));
            setTool(ToolKind.REDACT);
            return;
        }
        String text = I18n.t("redact.confirm", n) + (t.session().signedHint() ? "\n\n" + I18n.t("confirm.signedEdit.text")
                : "");
        if (!Fx.confirmAction(I18n.t("menu.protect.applyRedactions"), text, I18n.t("redact.apply"), true)) {
            return;
        }
        status(I18n.t("redact.applying"));
        Fx.then(t.session().submit(Priority.EDIT, s ->
                io.github.pdfx.core.clean.RedactionService.applyMarks(s, 200)), pages -> {
                    status(I18n.t("redact.done", pages));
                    setTool(ToolKind.SELECT);
                }, I18n.t("menu.protect.applyRedactions"));
    }

    private void sanitize(DocumentTab t) {
        Dialogs.sanitize().ifPresent(o -> Fx.then(t.session().submit(Priority.EDIT, s ->
                io.github.pdfx.core.clean.SanitizeService.sanitize(s, o)), r -> Fx.info(
                        I18n.t("menu.protect.sanitize"), I18n.t("sanitize.done", r.scripts(), r.attachments(),
                                r.comments())), I18n.t("menu.protect.sanitize")));
    }

    private void docMenu(Menu m) {
        m.setOnShowing(e -> m.getItems().forEach(i -> {
            if (!(i instanceof SeparatorMenuItem) && i.disableProperty().isBound() == false) {
                i.setDisable(current() == null);
            }
        }));
    }

    private void rebuildRecent() {
        recentMenu.getItems().clear();
        for (Path p : AppPrefs.recentFiles()) {
            MenuItem item = new MenuItem(p.getFileName() + "  —  " + p.getParent());
            item.setOnAction(e -> open(p));
            recentMenu.getItems().add(item);
        }
        if (recentMenu.getItems().isEmpty()) {
            MenuItem none = new MenuItem(I18n.t("menu.file.recent.none"));
            none.setDisable(true);
            recentMenu.getItems().add(none);
        } else {
            MenuItem clear = new MenuItem(I18n.t("menu.file.recent.clear"));
            clear.setOnAction(e -> {
                AppPrefs.clearRecent();
                if (home instanceof HomeView hv) {
                    hv.refresh();
                }
            });
            recentMenu.getItems().addAll(new SeparatorMenuItem(), clear);
        }
    }

    // ------------------------------------------------------------------ toolbars

    /**
     * The global bar under the tabs, as in Acrobat: (Menu,) All tools, Edit, Convert, E-Sign on the left;
     * "Find text or tools" and Save, Print, Share on the right.
     */
    private Node buildGlobalBar(MenuBar menuBar) {
        javafx.scene.layout.HBox left = new javafx.scene.layout.HBox(2);
        left.setAlignment(Pos.CENTER_LEFT);
        if (menuBar != null) {
            // Windows/Linux: the menus live behind a "Menu" button (macOS uses the system menu bar)
            javafx.scene.control.MenuButton menu = new javafx.scene.control.MenuButton(I18n.t("global.menu"),
                    Icons.icon(Icons.MENU, 18));
            menu.getItems().addAll(menuBar.getMenus());
            menu.getStyleClass().addAll("flat", "global-menu");
            Fx.keyboardOnlyFocus(menu);
            left.getChildren().addAll(menu, new Separator(javafx.geometry.Orientation.VERTICAL));
        }
        Label brand = new Label(null, AppLogo.mark(22));
        brand.getStyleClass().add("brand");
        left.getChildren().add(0, brand);
        String[][] nav = {{null, "global.allTools", Icons.APPS}, {"cat.edit", "global.edit", Icons.EDIT_TEXT},
            {"cat.convert", "global.convert", Icons.CONVERT}, {"cat.sign", "global.esign", Icons.SIGNATURE}};
        for (String[] n : nav) {
            Button b = new Button(I18n.t(n[1]), Icons.icon(n[2], 18));
            b.getStyleClass().addAll("flat", "global-nav");
            Fx.keyboardOnlyFocus(b);
            b.setCursor(javafx.scene.Cursor.HAND);
            String group = n[0];
            b.setOnAction(e -> {
                if (current() == null) {
                    if (group == null) {
                        if (home instanceof HomeView hv) {
                            hv.showAllTools(); // without a document the Home page lists the tools
                        }
                        homeShown.set(true);
                    } else {
                        // Edit, Export or Fill & Sign need a document: choose one, then the tools open
                        pendingGroup = group;
                        openDialog();
                    }
                    return;
                }
                showToolGroup(group);
                if ("cat.edit".equals(group) && toolsHolder.isVisible()) {
                    setTool(ToolKind.EDIT_TEXT); // Edit opens straight into editing, as in Acrobat
                }
            });
            globalNav.put(group == null ? "" : group, b);
            left.getChildren().add(b);
        }
        TextField find = new TextField();
        find.setPromptText(I18n.t("global.find"));
        find.getStyleClass().add("global-find");
        find.setPrefColumnCount(18);
        javafx.scene.control.ContextMenu suggestions = new javafx.scene.control.ContextMenu();
        suggestions.getStyleClass().add("find-suggestions");
        find.textProperty().addListener((o, a, b) -> {
            String q = b == null ? "" : b.strip().toLowerCase(Locale.ROOT);
            suggestions.getItems().clear();
            if (q.length() < 2) {
                suggestions.hide();
                return;
            }
            if (current() != null) {
                MenuItem inDoc = new MenuItem(I18n.t("global.findInDocument", b.strip()), Icons.icon(Icons.FIND, 16));
                inDoc.setOnAction(e -> findInDocument(b.strip()));
                suggestions.getItems().add(inDoc);
            }
            int n = 0;
            for (AppAction act : allActions) {
                if (n < 7 && act.category() != null && !act.isDisabled() && ToolCatalogView.matches(act, q)) {
                    MenuItem item = new MenuItem(act.text().replace("…", ""), Icons.icon(act.icon(), 16));
                    item.setOnAction(e -> {
                        find.clear();
                        act.run();
                    });
                    suggestions.getItems().add(item);
                    n++;
                }
            }
            if (!suggestions.getItems().isEmpty() && find.isFocused()) {
                suggestions.show(find, javafx.geometry.Side.BOTTOM, 0, 2);
            } else {
                suggestions.hide();
            }
        });
        find.setOnAction(e -> {
            suggestions.hide();
            String q = find.getText().strip();
            if (q.isEmpty()) {
                return;
            }
            if (current() != null) {
                findInDocument(q);
            } else {
                new CommandPalette(stage, allActions).show(q);
            }
        });
        javafx.scene.layout.StackPane findBox = new javafx.scene.layout.StackPane(find);
        org.kordamp.ikonli.javafx.FontIcon mag = Icons.icon(Icons.FIND, 16);
        mag.setMouseTransparent(true);
        javafx.scene.layout.StackPane.setAlignment(mag, Pos.CENTER_LEFT);
        javafx.scene.layout.StackPane.setMargin(mag, new Insets(0, 0, 0, 9));
        findBox.getChildren().add(mag);

        AppAction[] a = toolbarActions; // open, save, print, undo, redo, ...
        javafx.scene.control.MenuButton share = new javafx.scene.control.MenuButton(null, Icons.icon(Icons.SHARE, 18));
        share.getStyleClass().addAll("flat", "global-icon");
        share.setTooltip(new Tooltip(I18n.t("global.share")));
        Fx.keyboardOnlyFocus(share);
        MenuItem reveal = new MenuItem(I18n.t("menu.file.reveal"), Icons.icon(Icons.FOLDER, 16));
        reveal.setOnAction(e -> withDoc(t -> reveal(t.session().file())));
        MenuItem copyPath = new MenuItem(I18n.t("global.copyPath"), Icons.icon(Icons.COPY, 16));
        copyPath.setOnAction(e -> withDoc(t -> {
            javafx.scene.input.ClipboardContent cc = new javafx.scene.input.ClipboardContent();
            cc.putString(t.session().file().toString());
            cc.putFiles(List.of(t.session().file().toFile()));
            javafx.scene.input.Clipboard.getSystemClipboard().setContent(cc);
            status(I18n.t("status.pathCopied"));
        }));
        share.getItems().addAll(reveal, copyPath);
        share.disableProperty().bind(save.disabledProperty());
        Node[] icons = {a[3].button(), a[4].button(), new Separator(javafx.geometry.Orientation.VERTICAL),
            a[1].button(), a[2].button(), share};
        javafx.scene.layout.HBox right = new javafx.scene.layout.HBox(4, findBox);
        right.getChildren().addAll(icons);
        right.setAlignment(Pos.CENTER_RIGHT);
        Region spacer = new Region();
        javafx.scene.layout.HBox.setHgrow(spacer, javafx.scene.layout.Priority.ALWAYS);
        javafx.scene.layout.HBox bar = new javafx.scene.layout.HBox(6, left, spacer, right);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(5, 10, 5, 10));
        bar.getStyleClass().add("global-bar");
        return bar;
    }

    /** Highlights the global-bar button of the tool group shown in the tools pane. */
    private void updateGlobalNav() {
        String g = toolsHolder.isVisible() ? toolsPanel.group() : "-";
        for (Map.Entry<String, Button> e : globalNav.entrySet()) {
            boolean active = toolsHolder.isVisible() && (e.getKey().isEmpty() ? g == null : e.getKey().equals(g));
            e.getValue().pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("selected"), active);
        }
    }

    private void findInDocument(String q) {
        withDoc(t -> {
            t.view().findBar().show(q);
        });
    }

    private Node buildMainToolbar() {
        AppAction[] a = toolbarActions;
        pageField.setPrefColumnCount(4);
        pageField.setAlignment(Pos.CENTER_RIGHT);
        pageField.setTooltip(new Tooltip(I18n.t("toolbar.page")));
        pageField.setOnAction(e -> withDoc(t -> {
            String s = pageField.getText().strip();
            List<PageInfo> pages = t.context().pages();
            for (PageInfo p : pages) {
                if (p.label().equals(s)) {
                    t.view().viewport().goToPage(p.index());
                    return;
                }
            }
            try {
                int n = Integer.parseInt(s);
                t.view().viewport().goToPage(Math.max(1, Math.min(n, pages.size())) - 1);
            } catch (NumberFormatException ex) {
                updateActions();
            }
            t.view().viewport().scrollPane().requestFocus();
        }));
        zoomBox.setEditable(true);
        zoomBox.setPrefWidth(120);
        zoomBox.setTooltip(new Tooltip(I18n.t("toolbar.zoom")));
        List<String> zoomItems = new ArrayList<>(List.of(I18n.t("zoom.FIT_WIDTH"), I18n.t("zoom.FIT_PAGE"),
                I18n.t("zoom.ACTUAL_SIZE")));
        for (double z : PdfViewport.ZOOM_LEVELS) {
            zoomItems.add(Math.round(z * 100) + "%");
        }
        zoomBox.setItems(FXCollections.observableArrayList(zoomItems));
        zoomBox.setOnAction(e -> {
            if (syncingUi) {
                return;
            }
            String v = zoomBox.getEditor().getText() == null ? zoomBox.getValue() : zoomBox.getEditor().getText();
            if (zoomBox.getValue() != null && !zoomBox.getValue().equals(v) && zoomItems.contains(zoomBox.getValue())) {
                v = zoomBox.getValue();
            }
            applyZoomText(v);
        });
        Button night = new Button(null, Icons.icon(Icons.NIGHT, 18));
        night.setTooltip(new Tooltip(I18n.t("menu.view.night")));
        night.getStyleClass().addAll("flat", "toolbar-button");
        Fx.keyboardOnlyFocus(night);
        night.setOnAction(e -> withDoc(t -> {
            boolean on = !t.view().viewport().nightModeProperty().get();
            t.view().viewport().nightModeProperty().set(on);
            nightItem.setSelected(on);
        }));
        Label brand = new Label(PdfxApp.NAME, AppLogo.mark(24));
        brand.getStyleClass().add("brand");
        brand.setGraphicTextGap(8);
        Region left = new Region();
        HBox.setHgrow(left, javafx.scene.layout.Priority.ALWAYS);
        Region right = new Region();
        HBox.setHgrow(right, javafx.scene.layout.Priority.ALWAYS);
        // order of toolbarActions: open, save, print, undo, redo, find, first, prev, next, last,
        //                          zoomOut, zoomIn, fitWidth, fitPage, rotCcw, rotCw, sidebar
        HBox nav = new HBox(4, a[7].button(), pageField, pageCount, a[8].button());
        nav.setAlignment(Pos.CENTER);
        nav.getStyleClass().add("toolbar-group");
        HBox zoom = new HBox(4, a[10].button(), zoomBox, a[11].button(), a[12].button(), a[13].button());
        zoom.setAlignment(Pos.CENTER);
        zoom.getStyleClass().add("toolbar-group");
        HBox bar = new HBox(6, brand, new Separator(javafx.geometry.Orientation.VERTICAL),
                a[0].labeledButton("toolbar.open"), a[1].labeledButton("toolbar.save"),
                a[2].labeledButton("toolbar.print"), new Separator(javafx.geometry.Orientation.VERTICAL),
                a[3].button(), a[4].button(), left, nav, zoom, right, a[5].labeledButton("toolbar.search"),
                a[16].button(), night);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(5, 10, 5, 10));
        bar.getStyleClass().add("main-toolbar");
        return bar;
    }

    private void applyZoomText(String v) {
        withDoc(t -> {
            PdfViewport vp = t.view().viewport();
            if (v == null) {
                return;
            }
            if (v.equals(I18n.t("zoom.FIT_WIDTH"))) {
                vp.zoomModeProperty().set(PdfViewport.ZoomMode.FIT_WIDTH);
            } else if (v.equals(I18n.t("zoom.FIT_PAGE"))) {
                vp.zoomModeProperty().set(PdfViewport.ZoomMode.FIT_PAGE);
            } else if (v.equals(I18n.t("zoom.ACTUAL_SIZE"))) {
                vp.setZoom(1.0);
            } else {
                try {
                    double z = Double.parseDouble(v.replace("%", "").replace(',', '.').strip()) / 100.0;
                    vp.setZoom(z);
                } catch (NumberFormatException ex) {
                    // restore the displayed value
                }
            }
            vp.scrollPane().requestFocus();
        });
        Platform.runLater(this::updateActions);
    }

    private Node buildToolsToolbar() {
        ToolBar bar = new ToolBar();
        bar.getStyleClass().add("tools-toolbar");
        for (ToolKind k : ToolKind.values()) {
            ToggleButton b = new ToggleButton(null, Icons.icon(k.icon(), 18));
            b.setTooltip(new Tooltip(I18n.t(k.textKey())));
            b.setToggleGroup(toolGroup);
            b.setUserData(k);
            b.getStyleClass().addAll("tool-button", toolGroupClass(k));
            Fx.keyboardOnlyFocus(b);
            b.setCursor(javafx.scene.Cursor.HAND);
            toolButtons.put(k, b);
            bar.getItems().add(b);
            if (k == ToolKind.HAND || k == ToolKind.SQUIGGLY || k == ToolKind.STAMP || k == ToolKind.REDACT) {
                bar.getItems().add(new Separator());
            }
        }
        toolGroup.selectedToggleProperty().addListener((o, a, b) -> {
            if (syncingUi) {
                return;
            }
            if (b == null) {
                // keep one tool selected
                Platform.runLater(() -> toolButtons.get(ToolKind.SELECT).setSelected(true));
                return;
            }
            setTool((ToolKind) b.getUserData());
        });

        // per-tool options
        colorPicker.getStyleClass().add("button");
        colorPicker.setTooltip(new Tooltip(I18n.t("toolbar.color")));
        Spinner<Double> width = new Spinner<>(0.5, 12, ToolSettings.get().lineWidthProperty().get(), 0.5);
        width.setPrefWidth(80);
        width.setEditable(true);
        width.setTooltip(new Tooltip(I18n.t("toolbar.lineWidth")));
        width.valueProperty().addListener((o, a, b) -> ToolSettings.get().lineWidthProperty().set(b));
        Slider opacity = new Slider(0.1, 1, ToolSettings.get().opacityProperty().get());
        opacity.setPrefWidth(90);
        opacity.setTooltip(new Tooltip(I18n.t("toolbar.opacity")));
        opacity.valueProperty().addListener((o, a, b) -> ToolSettings.get().opacityProperty().set(b.doubleValue()));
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
        Spinner<Double> fontSize = new Spinner<>(6, 72, ToolSettings.get().fontSizeProperty().get(), 1);
        fontSize.setPrefWidth(80);
        fontSize.setEditable(true);
        fontSize.setTooltip(new Tooltip(I18n.t("toolbar.fontSize")));
        fontSize.valueProperty().addListener((o, a, b) -> ToolSettings.get().fontSizeProperty().set(b));
        Label widthLabel = new Label(I18n.t("toolbar.lineWidth"));
        Label opacityLabel = new Label(I18n.t("toolbar.opacity"));
        Label fontLabel = new Label(I18n.t("toolbar.fontSize"));
        toolOptions.setAlignment(Pos.CENTER_LEFT);
        toolOptions.getProperties().put("nodes", new Node[] {colorPicker, widthLabel, width, opacityLabel, opacity,
            stamp, fontLabel, fontSize});
        Region spacer = new Region();
        HBox.setHgrow(spacer, javafx.scene.layout.Priority.ALWAYS);
        bar.getItems().addAll(spacer, toolOptions);
        toolButtons.get(ToolKind.SELECT).setSelected(true);
        updateToolOptions(ToolKind.SELECT);
        return bar;
    }

    /** Color family of a tool button (icon color in the tools toolbar). */
    private static String toolGroupClass(ToolKind k) {
        return switch (k) {
            case SELECT, HAND -> "tool-neutral";
            case HIGHLIGHT, UNDERLINE, STRIKEOUT, SQUIGGLY -> "tool-markup";
            case NOTE, FREE_TEXT -> "tool-text";
            case INK, RECTANGLE, ELLIPSE, LINE, ARROW -> "tool-draw";
            case STAMP -> "tool-stamp";
            case SIGNATURE -> "tool-sign";
            case REDACT -> "tool-redact";
            case EDIT_TEXT, ADD_IMAGE, ADD_TEXT, ADD_LINK, DRAW_LINE, DRAW_ARROW, DRAW_RECT, DRAW_ELLIPSE -> "tool-edit";
            case FORM_SELECT, FORM_TEXT, FORM_CHECKBOX, FORM_RADIO, FORM_DROPDOWN, FORM_LIST, FORM_BUTTON,
                 FORM_SIGNATURE, FORM_DATE -> "tool-forms";
        };
    }

    private void updateToolOptions(ToolKind k) {
        Node[] n = (Node[]) toolOptions.getProperties().get("nodes");
        toolOptions.getChildren().clear();
        if (boundColor != null) {
            colorPicker.valueProperty().unbindBidirectional(boundColor);
            boundColor = null;
        }
        if (k.hasColor()) {
            boundColor = ToolSettings.get().colorProperty(k);
            colorPicker.setValue(boundColor.get());
            colorPicker.valueProperty().bindBidirectional(boundColor);
            toolOptions.getChildren().add(n[0]);
        }
        if (k.hasLineWidth()) {
            toolOptions.getChildren().addAll(n[1], n[2]);
        }
        if (k.creates() != null && k != ToolKind.STAMP && k != ToolKind.SIGNATURE) {
            toolOptions.getChildren().addAll(n[3], n[4]);
        }
        if (k == ToolKind.STAMP) {
            toolOptions.getChildren().add(n[5]);
        }
        if (k == ToolKind.FREE_TEXT) {
            toolOptions.getChildren().addAll(n[6], n[7]);
        }
    }

    private void setTool(ToolKind k) {
        withDoc(t -> t.view().tools().toolProperty().set(k));
        syncingUi = true;
        toolButtons.get(k).setSelected(true);
        syncingUi = false;
        updateToolOptions(k);
        if (k == ToolKind.SIGNATURE) {
            status(I18n.t("status.signatureHint"));
        }
    }

    private Node buildStatusBar() {
        Region spacer = new Region();
        HBox.setHgrow(spacer, javafx.scene.layout.Priority.ALWAYS);
        HBox bar = new HBox(16, statusMessage, spacer, statusPage, statusZoom);
        bar.getStyleClass().add("status-bar");
        bar.setPadding(new Insets(3, 10, 3, 10));
        bar.setAlignment(Pos.CENTER_LEFT);
        return bar;
    }

    private Node buildHome() {
        HomeView view = new HomeView(new HomeView.Host() {
            @Override
            public void openDialog() {
                MainWindow.this.openDialog();
            }

            @Override
            public void open(Path file) {
                MainWindow.this.open(file);
            }

            @Override
            public void runTool(AppAction action) {
                runOrOpenFirst(action);
            }

            @Override
            public void reveal(Path file) {
                MainWindow.this.reveal(file);
            }
        }, allActions);
        view.visibleProperty().addListener((o, a, b) -> {
            if (b) {
                view.refresh();
            }
        });
        return view;
    }

    private void runOrOpenFirst(AppAction a) {
        if (docActions.contains(a) && current() == null) {
            afterOpen = a::run;
            openDialog();
        } else {
            a.run();
        }
    }



    // ------------------------------------------------------------------ state sync

    private void tabChanged() {
        unbindDocument.run();
        unbindDocument = () -> { };
        DocumentTab t = current();
        if (t != null) {
            ToolController tc = t.view().tools();
            setTool(tc.toolProperty().get());
            nightItem.setSelected(t.view().viewport().nightModeProperty().get());
            stage.setTitle(t.session().displayName() + " — " + PdfxApp.NAME);
        } else {
            stage.setTitle(PdfxApp.NAME);
        }
        updateActions();
        updateToolsPanel();
    }

    /** Enables/disables actions and refreshes toolbar fields for the current document. */
    void updateActions() {
        DocumentTab t = current();
        boolean has = t != null;
        for (AppAction a : docActions) {
            a.setDisabled(!has);
        }
        // menu items that are not actions: they only apply to an open document
        nightItem.setDisable(!has);
        highlightFieldsItem.setDisable(!has);
        layoutItems.values().forEach(i -> i.setDisable(!has));
        if (!has) {
            pageField.setText("");
            pageCount.setText("/ 0");
            statusPage.setText("");
            statusZoom.setText("");
            pageField.setDisable(true);
            zoomBox.setDisable(true);
            return;
        }
        pageField.setDisable(false);
        zoomBox.setDisable(false);
        var state = t.context().undoStateProperty().get();
        var perms = t.session().permissions();
        PdfViewport vp = t.view().viewport();
        undo.setDisabled(!state.canUndo());
        redo.setDisabled(!state.canRedo());
        undo.disabledProperty();
        copy.setDisabled(!t.view().tools().hasTextSelectionProperty().get() || !perms.canCopy());
        deleteAnnotation.setDisabled(t.view().tools().selectedAnnotationProperty().get() == null);
        print.setDisabled(!perms.canPrint());
        back.setDisabled(!vp.canGoBack());
        forward.setDisabled(!vp.canGoForward());
        removeSecurity.setDisabled(!perms.encrypted() || !perms.owner());
        revert.setDisabled(!state.dirty());
        int page = vp.currentPageProperty().get();
        int count = t.context().pages().size();
        prevPage.setDisabled(page <= 0);
        nextPage.setDisabled(page >= count - 1);
        if (!pageField.isFocused()) {
            pageField.setText(count == 0 ? "" : t.context().pages().get(Math.min(page, count - 1)).label());
        }
        pageCount.setText("/ " + count);
        if (!zoomBox.getEditor().isFocused()) {
            syncingUi = true;
            zoomBox.getEditor().setText(Math.round(vp.zoomProperty().get() * 100) + "%");
            syncingUi = false;
        }
        statusZoom.setText(Math.round(vp.zoomProperty().get() * 100) + "%");
        if (count > 0 && page < count) {
            PageInfo info = t.context().pages().get(page);
            double w = PageGeometry.displayWidth(info, 0);
            double h = PageGeometry.displayHeight(info, 0);
            statusPage.setText(String.format(Locale.ROOT, "%.0f × %.0f mm", w * 25.4 / 72, h * 25.4 / 72));
        }
        RadioMenuItem li = layoutItems.get(vp.layoutModeProperty().get());
        if (li != null) {
            li.setSelected(true);
        }
        highlightFieldsItem.setSelected(FormLayerAccess.isHighlight());
        t.updateTitle();
    }

    // ------------------------------------------------------------------ open / close

    private void openDialog() {
        FileChooser fc = DocumentView.pdfChooser(I18n.t("menu.file.open"));
        List<File> files = fc.showOpenMultipleDialog(stage);
        if (files != null) {
            for (File f : files) {
                AppPrefs.setLastDirectory(f.toPath().getParent());
                open(f.toPath());
            }
        } else {
            pendingGroup = null; // nothing opened: no tools to show later
        }
    }

    public void open(Path file) {
        Path abs = file.toAbsolutePath().normalize();
        for (Tab t : tabs.getTabs()) {
            // the same file through another path (a link, /tmp vs /private/tmp, other letter case) too
            if (t instanceof DocumentTab dt && sameFile(dt.session().file(), abs)) {
                showDocuments();
                tabs.getSelectionModel().select(t);
                return;
            }
        }
        if (!Files.isRegularFile(abs)) {
            Fx.showError(I18n.t("error.open"), I18n.t("error.notFound", abs));
            return;
        }
        openWithPassword(abs, null, false);
    }

    /** A plain-language reason why a file could not be opened. */
    private static String openProblem(Path file, Throwable cause) {
        try {
            if (Files.size(file) == 0) {
                return I18n.t("error.open.empty");
            }
            byte[] head = new byte[1024];
            int n;
            try (var in = Files.newInputStream(file)) {
                n = in.read(head);
            }
            String start = new String(head, 0, Math.max(0, n), java.nio.charset.StandardCharsets.ISO_8859_1);
            if (!start.contains("%PDF")) {
                return I18n.t("error.open.notPdf");
            }
        } catch (IOException e) {
            return I18n.t("error.open.unreadable");
        }
        if (cause instanceof java.nio.file.AccessDeniedException) {
            return I18n.t("error.open.unreadable");
        }
        return I18n.t("error.open.damaged");
    }

    private void openWithPassword(Path file, String password, boolean retry) {
        status(I18n.t("status.opening", file.getFileName()));
        stage.getScene().setCursor(javafx.scene.Cursor.WAIT);
        CompletableFuture.supplyAsync(() -> {
            try {
                return PdfSession.open(file, password);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }, background).whenComplete((session, err) -> Platform.runLater(() -> {
            stage.getScene().setCursor(javafx.scene.Cursor.DEFAULT);
            status(null);
            if (err != null) {
                Throwable cause = Fx.unwrap(err);
                if (cause instanceof UncheckedIOException u) {
                    cause = u.getCause();
                }
                if (cause instanceof InvalidPasswordException) {
                    Dialogs.password(file.getFileName().toString(), retry)
                            .ifPresent(p -> openWithPassword(file, p, true));
                } else {
                    Fx.showError(I18n.t("error.open"), I18n.t("error.openFriendly", file.getFileName(),
                            openProblem(file, cause)), cause);
                }
                return;
            }
            addTab(session);
        }));
    }

    /** A tool group to show once the document being opened is there (chosen before opening). */
    private String pendingGroup;

    private void addTab(PdfSession session) {
        DocumentTab tab = new DocumentTab(session, this::status, this::updateActions);
        if (pendingGroup != null) {
            String g = pendingGroup;
            pendingGroup = null;
            Platform.runLater(() -> {
                showToolGroup(g);
                if ("cat.edit".equals(g) && toolsHolder.isVisible()) {
                    setTool(ToolKind.EDIT_TEXT);
                }
            });
        }
        tab.context().undoStateProperty().addListener((o, a, b) -> {
            if (b != null && (a == null || b.canUndo() && !java.util.Objects.equals(a.undoName(), b.undoName())
                    || b.dirty() != a.dirty())) {
                lastChange = System.currentTimeMillis();
            }
        });
        tab.setOnCloseRequest(e -> {
            e.consume();
            closeTab(tab);
        });
        PdfViewport vp = tab.view().viewport();
        String state = AppPrefs.restoreViewState() ? AppPrefs.viewState(session.file()) : null;
        if (state != null) {
            vp.restoreState(state);
        } else {
            vp.layoutModeProperty().set(Dialogs.parse(PageLayout.Mode.class, AppPrefs.defaultLayout(),
                    PageLayout.Mode.CONTINUOUS));
            PdfViewport.ZoomMode zm = Dialogs.parse(PdfViewport.ZoomMode.class, AppPrefs.defaultZoom(),
                    PdfViewport.ZoomMode.FIT_WIDTH);
            if (zm == PdfViewport.ZoomMode.ACTUAL_SIZE) {
                vp.zoomModeProperty().set(PdfViewport.ZoomMode.CUSTOM);
                vp.zoomProperty().set(1.0);
            } else {
                vp.zoomModeProperty().set(zm);
            }
            session.submit(Priority.UI_QUERY, NavigationService::openAction).thenAccept(d -> {
                if (d != null && d.pageIndex() > 0) {
                    Platform.runLater(() -> vp.goTo(d, false));
                }
            });
        }
        vp.currentPageProperty().addListener((o, a, b) -> updateActions());
        tab.view().tools().hasTextSelectionProperty().addListener((o, a, b) -> updateActions());
        tab.view().tools().selectedAnnotationProperty().addListener((o, a, b) -> updateActions());
        tab.view().tools().toolProperty().addListener((o, a, b) -> {
            if (tab == current()) {
                syncingUi = true;
                toolButtons.get(b).setSelected(true);
                syncingUi = false;
                updateToolOptions(b);
            }
        });
        tab.setContextMenu(tabMenu(tab));
        tab.view().setMoreToolsAction(() -> {
            if (!AppPrefs.toolsPanelVisible()) {
                toggleToolsPanel();
            }
            toolsPanel.focusSearch();
        });
        tabs.getTabs().add(tab);
        tabs.getSelectionModel().select(tab);
        if (readMode) {
            tab.view().setReadMode(true);
        }
        if (isRecovery(session.file())) {
            tab.setText(I18n.t("recovery.tabTitle", session.displayName()));
        } else if (!isUntitled(session.file())) {
            AppPrefs.addRecent(session.file());
        }
        if (afterOpen != null) {
            Runnable r = afterOpen;
            afterOpen = null;
            Platform.runLater(r);
        }
        Platform.runLater(() -> vp.scrollPane().requestFocus());
    }

    private void saveViewState(DocumentTab t) {
        try {
            AppPrefs.setViewState(t.session().file(), t.view().viewport().saveState());
        } catch (RuntimeException e) {
            LOG.debug("cannot save view state", e);
        }
    }

    /**
     * Commits a form field that is still being typed in and returns whether the document has unsaved
     * changes, as seen by the worker after all queued edits (the UI-side flag can lag behind).
     * A recovered (autosaved) document always counts as unsaved.
     */
    private boolean needsSave(DocumentTab t) {
        flushPendingEdits(t);
        if (isRecovery(t.session().file()) || isUntitled(t.session().file())) {
            return true; // a recovered or newly created document has not been saved by the user yet
        }
        try {
            return t.session().submit(Priority.EDIT, s -> s.undoManager().isDirty()).get(3, TimeUnit.SECONDS);
        } catch (Exception e) {
            return t.isDirty();
        }
    }

    /** Moves focus off a form field or text box so its value is committed before saving or closing. */
    private void flushPendingEdits(DocumentTab t) {
        // text being typed in a block or line editor becomes part of the document first
        t.view().tools().commitPendingEdits();
        javafx.scene.Node fo = stage.getScene() == null ? null : stage.getScene().getFocusOwner();
        for (javafx.scene.Node n = fo; n != null; n = n.getParent()) {
            if (n == t.view()) {
                t.view().viewport().scrollPane().requestFocus();
                return;
            }
        }
    }

    private void closeTab(DocumentTab t) {
        if (needsSave(t)) {
            switch (Fx.askSave(t.session().displayName())) {
                case SAVE -> save(t, false, () -> {
                    if (t.isDirty()) {
                        closeTab(t); // changed again while saving
                    } else {
                        tabs.getTabs().remove(t);
                    }
                });
                case DISCARD -> {
                    deleteRecovery(t.session().file());
                    tabs.getTabs().remove(t);
                    discardUntitled(t);
                }
                default -> {
                    // cancelled
                }
            }
        } else {
            tabs.getTabs().remove(t);
        }
    }

    /** Brings the window to the front (a file was opened from outside). */
    void toFront() {
        if (stage.isIconified()) {
            stage.setIconified(false);
        }
        stage.toFront();
        stage.requestFocus();
    }

    /** Quitting the app (system request): true if every document was saved or its changes discarded. */
    boolean quitRequested() {
        if (!confirmCloseAll()) {
            return false;
        }
        background.shutdownNow();
        return true;
    }

    private boolean confirmCloseAll() {
        for (Tab tab : new ArrayList<>(tabs.getTabs())) {
            if (!(tab instanceof DocumentTab t)) {
                continue;
            }
            if (needsSave(t)) {
                tabs.getSelectionModel().select(t);
                Fx.SaveChoice c = Fx.askSave(t.session().displayName());
                if (c == Fx.SaveChoice.CANCEL) {
                    return false;
                }
                if (c == Fx.SaveChoice.SAVE && !saveBlocking(t)) {
                    return false;
                }
                if (c == Fx.SaveChoice.DISCARD) {
                    deleteRecovery(t.session().file());
                    discardUntitled(t);
                }
            }
        }
        for (Tab tab : new ArrayList<>(tabs.getTabs())) {
            if (tab instanceof DocumentTab t) {
                saveViewState(t);
            }
        }
        tabs.getTabs().clear();
        AppPrefs.flush();
        return true;
    }

    private boolean saveBlocking(DocumentTab t) {
        Path before = t.session().file();
        Path target = saveTarget(t, false);
        if (target == null) {
            return false;
        }
        try {
            t.session().submit(Priority.EDIT, s -> {
                s.save(target, false);
                return null;
            }).get(5, TimeUnit.MINUTES);
            afterSave(before, target);
            return true;
        } catch (Exception e) {
            Fx.showError(I18n.t("error.save"), Fx.unwrap(e));
            return false;
        }
    }

    // ------------------------------------------------------------------ save

    private Path chooseSaveTarget(DocumentTab t) {
        FileChooser fc = DocumentView.pdfChooser(I18n.t("menu.file.saveAs"));
        Path suggestion = t.session().file();
        if (isRecovery(suggestion)) {
            try {
                Path src = suggestion.resolveSibling(suggestion.getFileName() + ".source");
                if (Files.exists(src)) {
                    suggestion = Path.of(Files.readString(src).strip());
                }
            } catch (IOException | RuntimeException ignored) {
                // fall back to the recovery name
            }
        }
        if (isUntitled(suggestion)) {
            fc.setInitialDirectory(AppPrefs.lastDirectory().toFile()); // not the hidden new-documents folder
        } else if (suggestion.getParent() != null && Files.isDirectory(suggestion.getParent())) {
            fc.setInitialDirectory(suggestion.getParent().toFile());
        }
        fc.setInitialFileName(suggestion.getFileName().toString());
        File f = fc.showSaveDialog(stage);
        if (f == null) {
            return null;
        }
        Path p = f.toPath();
        if (!p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            p = p.resolveSibling(p.getFileName() + ".pdf");
        }
        AppPrefs.setLastDirectory(p.getParent());
        return p;
    }

    /** Where to save: the current file, or a chosen one for Save As, read-only and recovered files. */
    private Path saveTarget(DocumentTab t, boolean as) {
        flushPendingEdits(t);
        Path target = t.session().file();
        if (isRecovery(target) || isUntitled(target)) {
            as = true; // never save into the recovery or new-documents folder
        }
        // the file itself and its folder must be writable (the new file is written next to it first)
        boolean writable = Files.isWritable(target) && target.getParent() != null
                && Files.isWritable(target.getParent());
        if (!as && !writable) {
            Fx.info(I18n.t("save.readOnly.title"), I18n.t("save.readOnly.text", target.getFileName()));
        }
        if (as || !writable) {
            target = chooseSaveTarget(t);
        }
        return target;
    }

    /** Autosaved copies of the old and the new location are obsolete once the document is saved. */
    private static void afterSave(Path before, Path target) {
        deleteRecovery(before);
        deleteRecovery(target);
        if (isUntitled(before) && !before.equals(target)) {
            try {
                Files.deleteIfExists(before); // the new document now lives where the user saved it
            } catch (IOException ignored) {
                // best effort
            }
        }
    }

    private void save(DocumentTab t, boolean as, Runnable after) {
        Path before = t.session().file();
        Path finalTarget = saveTarget(t, as);
        if (finalTarget == null) {
            return;
        }
        status(I18n.t("status.saving", finalTarget.getFileName()));
        Fx.then(t.session().submit(Priority.EDIT, s -> {
            s.save(finalTarget, false);
            return null;
        }), v -> {
            status(I18n.t("status.saved", finalTarget.getFileName()));
            afterSave(before, finalTarget);
            AppPrefs.addRecent(finalTarget);
            t.updateTitle();
            stage.setTitle(t.session().displayName() + " — " + PdfxApp.NAME);
            updateActions();
            if (after != null) {
                after.run();
            }
        }, I18n.t("error.save"));
    }

    private void revert(DocumentTab t) {
        if (Fx.confirmAction(I18n.t("menu.file.revert"), I18n.t("confirm.revert"), I18n.t("verb.revert"), true)) {
            Fx.then(t.session().revert(), null);
        }
    }

    // ------------------------------------------------------------------ commands

    private void print(DocumentTab t) {
        status(I18n.t("status.printing"));
        Fx.then(PrintService.print(t.session()), printed -> status(printed ? I18n.t("status.printed") : null),
                I18n.t("error.print"));
    }

    private void properties(DocumentTab t) {
        record Both(DocumentService.Properties props, io.github.pdfx.core.meta.MetadataService.Report report) {
        }
        Fx.then(t.session().submit(Priority.UI_QUERY, s -> new Both(DocumentService.properties(s),
                io.github.pdfx.core.meta.MetadataService.inspect(s))), both -> {
                    var p = t.session().permissions();
                    boolean editable = !p.encrypted() || p.owner() || p.canModify();
                    Dialogs.properties(both.props(), both.report(), editable).ifPresent(m ->
                            Fx.then(t.session().execute(DocumentService.setMetadata(m)), null));
                }, I18n.t("dialog.properties.title"));
    }

    private void preferences() {
        Dialogs.preferences().ifPresent(r -> {
            AppPrefs.setAuthor(r.author());
            AppPrefs.setDefaultZoom(r.zoom().name());
            AppPrefs.setDefaultLayout(r.layout().name());
            AppPrefs.setRestoreViewState(r.restoreView());
            AppPrefs.setCacheMegabytes(r.cacheMb());
            ImageCache.setBudgetMegabytes(r.cacheMb());
            if (r.highlightFields() != FormLayerAccess.isHighlight()) {
                FormLayerAccess.setHighlight(r.highlightFields());
                AppPrefs.setHighlightFields(r.highlightFields());
                for (Tab tab : tabs.getTabs()) {
                    if (tab instanceof DocumentTab dt) {
                        dt.view().viewport().rebuildForms();
                    }
                }
            }
            if (r.dark() != AppPrefs.darkTheme()) {
                setDarkTheme(r.dark());
            }
            AppPrefs.setAutosave(r.autosave());
            if (r.textSize() != AppPrefs.textSize()) {
                AppPrefs.setTextSize(r.textSize());
                applyTextSize();
            }
            if (r.panelsLeft() != AppPrefs.panelsOnLeft()) {
                AppPrefs.setPanelsOnLeft(r.panelsLeft());
                Fx.info(I18n.t("dialog.prefs.title"), I18n.t("dialog.prefs.panelsLater"));
            }
            AppPrefs.flush();
        });
    }

    private void setDarkTheme(boolean dark) {
        AppPrefs.setDarkTheme(dark);
        PdfxApp.applyTheme(dark);
        root.getStyleClass().remove("dark");
        if (dark) {
            root.getStyleClass().add("dark");
        }
        darkItem.setSelected(dark);
    }

    private void exportImages(DocumentTab t) {
        DirectoryChooser dc = new DirectoryChooser();
        dc.setTitle(I18n.t("menu.file.exportImages"));
        dc.setInitialDirectory(t.session().file().getParent().toFile());
        File dir = dc.showDialog(stage);
        if (dir == null) {
            return;
        }
        String base = t.session().displayName().replaceFirst("(?i)\\.pdf$", "");
        int total = t.context().pages().size();
        Fx.then(ExportService.exportImages(t.session(), dir.toPath(), base, "png", 150,
                        n -> Platform.runLater(() -> status(I18n.t("status.exporting", n, total)))),
                files -> status(I18n.t("status.exported", files.size(), dir.getName())), I18n.t("error.export"));
    }

    private void exportText(DocumentTab t) {
        if (!t.session().permissions().canCopy()) {
            Fx.showError(I18n.t("error.export"), I18n.t("status.copyNotAllowed"));
            return;
        }
        FileChooser fc = new FileChooser();
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("filter.text"), "*.txt"));
        fc.setInitialDirectory(t.session().file().getParent().toFile());
        fc.setInitialFileName(t.session().displayName().replaceFirst("(?i)\\.pdf$", "") + ".txt");
        File f = fc.showSaveDialog(stage);
        if (f != null) {
            Fx.then(ExportService.exportText(t.session(), f.toPath()),
                    v -> status(I18n.t("status.exportedText", f.getName())), I18n.t("error.export"));
        }
    }

    private void importFdf(DocumentTab t) {
        FileChooser fc = new FileChooser();
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("FDF", "*.fdf"));
        File f = fc.showOpenDialog(stage);
        if (f != null) {
            Fx.then(t.session().submit(Priority.EDIT, s -> {
                FormService.importFdf(s, f);
                return null;
            }), null, I18n.t("menu.forms.import"));
        }
    }

    private void exportFdf(DocumentTab t) {
        FileChooser fc = new FileChooser();
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("FDF", "*.fdf"));
        fc.setInitialFileName(t.session().displayName().replaceFirst("(?i)\\.pdf$", "") + ".fdf");
        File f = fc.showSaveDialog(stage);
        if (f != null) {
            Fx.then(t.session().submit(Priority.EDIT, s -> {
                FormService.exportFdf(s, f);
                return null;
            }), v -> status(I18n.t("status.saved", f.getName())), I18n.t("menu.forms.export"));
        }
    }

    private void flattenForm(DocumentTab t) {
        if (Fx.confirmAction(I18n.t("menu.forms.flatten"), I18n.t("confirm.flatten"), I18n.t("verb.flatten"), true)) {
            Fx.then(t.session().submit(Priority.EDIT, s -> {
                FormService.flatten(s);
                return null;
            }), null, I18n.t("menu.forms.flatten"));
        }
    }

    private void merge() {
        List<Path> initial = new ArrayList<>();
        DocumentTab t = current();
        if (t != null && !t.isDirty()) {
            initial.add(t.session().file());
        }
        MergeDialog.show(initial).ifPresent(result -> {
            List<Path> files = result.files();
            FileChooser fc = DocumentView.pdfChooser(I18n.t("menu.pages.merge"));
            fc.setInitialFileName("merged.pdf");
            Path dir = files.isEmpty() ? null : files.get(0).toAbsolutePath().getParent();
            if (dir != null && Files.isDirectory(dir)) {
                fc.setInitialDirectory(dir.toFile());
            }
            File chosen = fc.showSaveDialog(stage);
            if (chosen == null) {
                return;
            }
            File out = withPdfExtension(chosen);
            // the combined file must not replace one of the files it is made of, or a document open here
            for (Path f : files) {
                if (sameFile(f, out.toPath())) {
                    Fx.showError(I18n.t("menu.pages.merge"), I18n.t("merge.targetIsSource", out.getName()));
                    return;
                }
            }
            if (isOpen(out.toPath())) {
                Fx.showError(I18n.t("menu.pages.merge"), I18n.t("merge.targetOpen", out.getName()));
                return;
            }
            status(I18n.t("status.merging", files.size()));
            Fx.then(CompletableFuture.runAsync(() -> {
                try {
                    PageService.merge(files, out.toPath(), result.bookmarkPerFile());
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }, background), v -> {
                status(null);
                open(out.toPath());
            }, I18n.t("menu.pages.merge"));
        });
    }

    private void split(DocumentTab t) {
        int count = t.context().pages().size();
        Dialogs.split(count).ifPresent(req -> {
            List<Integer> starts;
            if (req.mode() == Dialogs.SplitMode.AT_PAGES) {
                try {
                    starts = new ArrayList<>();
                    for (int p : PageService.parseRanges(req.pages(), count)) {
                        starts.add(p);
                    }
                } catch (IllegalArgumentException e) {
                    Fx.showError(I18n.t("menu.pages.split"), e.getMessage());
                    return;
                }
            } else {
                starts = null;
            }
            DirectoryChooser dc = new DirectoryChooser();
            dc.setInitialDirectory(t.session().file().getParent().toFile());
            File dir = dc.showDialog(stage);
            if (dir == null) {
                return;
            }
            String base = t.session().displayName().replaceFirst("(?i)\\.pdf$", "");
            List<Integer> at = starts;
            Fx.then(t.session().submit(Priority.EDIT, s -> switch (req.mode()) {
                case EVERY -> PageService.split(s, req.every(), dir.toPath(), base);
                case AT_PAGES -> PageService.splitAt(s, at, dir.toPath(), base);
                case BOOKMARKS -> PageService.splitAt(s, PageService.topLevelBookmarkPages(s), dir.toPath(), base);
            }), files -> Fx.info(I18n.t("menu.pages.split"), I18n.t("status.split", files.size(), dir)),
                    I18n.t("menu.pages.split"));
        });
    }

    /** Header & footer, page numbers, watermark, background or crop for the current document. */
    private void pageDesign(DocumentTab t, String what) {
        int count = t.context().pages().size();
        int cur = t.view().viewport().currentPageProperty().get();
        if (!t.session().permissions().canModify() && t.session().permissions().encrypted()
                && !t.session().permissions().owner()) {
            status(I18n.t("status.editNotAllowed"));
            return;
        }
        java.util.Optional<io.github.pdfx.core.undo.Command> cmd = switch (what) {
            // page numbers are added to a header & footer the pages already have (not replacing it)
            case "hf", "numbers" -> io.github.pdfx.app.dialogs.PageDesignDialogs.headerFooter(count, cur,
                    what.equals("numbers"), currentHeaderFooter(t, cur)).map(r -> io.github.pdfx.core.content.PageDesignService.headerFooter(
                    r.pages(), r.settings(), what.equals("numbers")));
            case "wm" -> io.github.pdfx.app.dialogs.PageDesignDialogs.watermark(count, cur).map(r ->
                    io.github.pdfx.core.content.PageDesignService.watermark(r.pages(), r.settings()));
            case "bg" -> io.github.pdfx.app.dialogs.PageDesignDialogs.background(count, cur).map(r ->
                    io.github.pdfx.core.content.PageDesignService.background(r.pages(),
                            new float[] {r.settings()[0], r.settings()[1], r.settings()[2]}, r.settings()[3]));
            case "crop" -> io.github.pdfx.app.dialogs.PageDesignDialogs.crop(count, cur).map(r ->
                    io.github.pdfx.core.content.PageDesignService.crop(r.pages(), r.settings()[0], r.settings()[1],
                            r.settings()[2], r.settings()[3]));
            default -> java.util.Optional.empty();
        };
        cmd.ifPresent(c -> Fx.then(t.session().execute(c), v -> status(I18n.t("status.designApplied")),
                I18n.t("error.edit")));
    }

    /** The header & footer the current page already has (to show it for changing), or null. */
    private static io.github.pdfx.core.content.PageDesignService.HeaderFooter currentHeaderFooter(DocumentTab t,
                                                                                                int page) {
        try {
            return t.session().submit(Priority.EDIT, s ->
                    io.github.pdfx.core.content.PageDesignService.currentHeaderFooter(s, page)).get(3, TimeUnit.SECONDS);
        } catch (Exception e) {
            return null;
        }
    }

    private void removeDesign(DocumentTab t, io.github.pdfx.core.content.PageDesignService.Kind kind) {
        List<Integer> all = new ArrayList<>();
        for (int i = 0; i < t.context().pages().size(); i++) {
            all.add(i);
        }
        Fx.then(t.session().execute(io.github.pdfx.core.content.PageDesignService.remove(all, kind)),
                v -> status(I18n.t("status.designRemoved")), I18n.t("error.edit"));
    }

    // ------------------------------------------------------------------ convert, compress, recognize text

    private void exportWord(DocumentTab t) {
        FileChooser fc = new FileChooser();
        fc.setTitle(I18n.t("menu.file.exportWord"));
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("filter.word"), "*.docx"));
        fc.setInitialDirectory(AppPrefs.lastDirectory().toFile());
        fc.setInitialFileName(t.session().displayName().replaceFirst("(?i)\\.pdf$", "") + ".docx");
        File f = fc.showSaveDialog(stage);
        if (f == null) {
            return;
        }
        Path target = f.toPath().getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".docx") ? f.toPath()
                : f.toPath().resolveSibling(f.getName() + ".docx");
        status(I18n.t("status.exporting"));
        Fx.then(t.session().submit(Priority.BACKGROUND, s -> {
            io.github.pdfx.core.clean.WordExport.export(s, target);
            return null;
        }), v -> {
            status(I18n.t("status.exportedWord", target.getFileName()));
            reveal(target);
        }, I18n.t("menu.file.exportWord"));
    }

    private void compressFile(DocumentTab t) {
        if (!Fx.confirmAction(I18n.t("menu.tools.compress"), I18n.t("confirm.compress"), I18n.t("verb.compress"), false)) {
            return;
        }
        var cmd = io.github.pdfx.core.clean.CompressService.compress(
                io.github.pdfx.core.clean.CompressService.Options.MEDIUM);
        status(I18n.t("status.compressing"));
        Fx.then(t.session().execute(cmd), v -> {
            var r = cmd.lastResult();
            status(r.images() == 0 ? I18n.t("status.compressNothing")
                    : I18n.t("status.compressed", r.images(),
                    io.github.pdfx.core.meta.DocumentService.humanSize(r.before() - r.after())));
        }, I18n.t("menu.tools.compress"));
    }

    /** Scan &amp; OCR: makes scanned pages searchable with Tesseract (when installed). */
    private void recognizeText(DocumentTab t) {
        Path tess = io.github.pdfx.core.clean.OcrService.tesseract();
        if (tess == null) {
            Fx.info(I18n.t("menu.tools.ocr"), I18n.t("ocr.install"));
            return;
        }
        List<String> langs = io.github.pdfx.core.clean.OcrService.languages(tess);
        String preferred = Locale.getDefault().getISO3Language();
        String def = langs.contains(preferred) && langs.contains("eng") && !preferred.equals("eng")
                ? preferred + "+eng" : langs.contains("eng") ? "eng" : langs.get(0);
        List<String> choices = new ArrayList<>(langs);
        if (!choices.contains(def)) {
            choices.add(0, def);
        }
        javafx.scene.control.ChoiceDialog<String> d = new javafx.scene.control.ChoiceDialog<>(def, choices);
        d.initOwner(stage);
        d.setTitle(I18n.t("menu.tools.ocr"));
        d.setHeaderText(I18n.t("ocr.header"));
        d.setContentText(I18n.t("ocr.language"));
        d.showAndWait().ifPresent(lang -> ocrPage(t, tess, lang, 0, new int[] {0}));
    }

    /** Recognizes one page after the other (rendering on the document thread, Tesseract in the background). */
    private void ocrPage(DocumentTab t, Path tess, String lang, int page, int[] done) {
        int count = t.context().pages().size();
        if (page >= count) {
            status(done[0] == 0 ? I18n.t("ocr.nothing") : I18n.t("ocr.done", done[0]));
            return;
        }
        status(I18n.t("ocr.progress", page + 1, count));
        Fx.then(t.session().submit(Priority.BACKGROUND, s -> io.github.pdfx.core.clean.OcrService.hasText(s, page)
                ? null : io.github.pdfx.core.clean.OcrService.render(s, page)), img -> {
                    if (img == null) {
                        ocrPage(t, tess, lang, page + 1, done); // already has text
                        return;
                    }
                    Fx.then(CompletableFuture.supplyAsync(() -> {
                        try {
                            return io.github.pdfx.core.clean.OcrService.recognize(tess, img, lang);
                        } catch (IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                    }, background), words -> {
                        if (words.isEmpty()) {
                            ocrPage(t, tess, lang, page + 1, done);
                            return;
                        }
                        Fx.then(t.session().execute(io.github.pdfx.core.clean.OcrService.addTextLayer(page, words,
                                img.getWidth(), img.getHeight())), v -> {
                                    done[0]++;
                                    ocrPage(t, tess, lang, page + 1, done);
                                }, I18n.t("menu.tools.ocr"));
                    }, I18n.t("menu.tools.ocr"));
                }, I18n.t("menu.tools.ocr"));
    }

    private void addBookmark(DocumentTab t) {
        if (!t.session().permissions().canModify() && t.session().permissions().encrypted()
                && !t.session().permissions().owner()) {
            status(I18n.t("status.editNotAllowed"));
            return;
        }
        int page = t.view().viewport().currentPageProperty().get();
        Dialogs.prompt(I18n.t("bookmarks.add"), I18n.t("bookmarks.titlePrompt"),
                I18n.t("bookmarks.defaultTitle", t.context().pageName(page)), false).filter(s -> !s.isBlank()).ifPresent(title ->
                Fx.then(t.session().execute(NavigationService.addBookmark(title.strip(), page)), null));
    }

    private void protect(DocumentTab t) {
        var p = t.session().permissions();
        if (p.encrypted() && !p.owner()) {
            Fx.showError(I18n.t("menu.protect.encrypt"), I18n.t("protect.needOwner"));
            return;
        }
        Dialogs.protect().ifPresent(prot -> Fx.then(t.session().submit(Priority.EDIT, s -> {
            SecurityService.protect(s, prot);
            return null;
        }), v -> {
            if (Fx.confirmAction(I18n.t("menu.protect.encrypt"), I18n.t("protect.saveNow"), I18n.t("button.save"), false)) {
                save(t, false, null);
            }
        }, I18n.t("menu.protect.encrypt")));
    }

    private void removeSecurity(DocumentTab t) {
        Fx.then(t.session().submit(Priority.EDIT, s -> {
            SecurityService.removeSecurity(s);
            return null;
        }), v -> {
            if (Fx.confirmAction(I18n.t("menu.protect.remove"), I18n.t("protect.saveNow"), I18n.t("button.save"), false)) {
                save(t, false, null);
            }
        }, I18n.t("menu.protect.remove"));
    }

    private void signDigitally(DocumentTab t) {
        if (t.isDirty()) {
            if (!Fx.confirmAction(I18n.t("menu.sign.digital"), I18n.t("sign.saveFirst"), I18n.t("button.save"), false)) {
                return;
            }
            save(t, false, () -> signDigitally(t));
            return;
        }
        List<String> empty;
        try {
            empty = t.session().submit(Priority.EDIT, SignatureService::emptySignatureFields).get(3, TimeUnit.SECONDS);
        } catch (Exception e) {
            empty = List.of();
        }
        int page = t.view().viewport().currentPageProperty().get();
        io.github.pdfx.core.geom.PageInfo info = t.context().pages().get(page);
        SignatureDialogs.sign(empty).ifPresent(req -> {
            FileChooser fc = DocumentView.pdfChooser(I18n.t("menu.sign.digital"));
            fc.setInitialDirectory(t.session().file().getParent().toFile());
            fc.setInitialFileName(t.session().displayName().replaceFirst("(?i)\\.pdf$", "") + "-signed.pdf");
            File out = fc.showSaveDialog(stage);
            if (out == null) {
                return;
            }
            status(I18n.t("status.signing"));
            Fx.then(t.session().submit(Priority.EDIT, s -> {
                SignatureService.SigningIdentity id = SignatureService.loadPkcs12(req.keystore(), req.password());
                String place = req.placement();
                String field = place != null && !place.startsWith("\u0000") ? place : null;
                io.github.pdfx.core.geom.Box box = null;
                if (SignatureDialogs.PLACE_PAGE.equals(place)) {
                    // a box above the bottom margin, on the right (as displayed for unrotated pages)
                    double x2 = info.cropX() + info.cropWidth() - 48;
                    double y1 = info.cropY() + 48;
                    box = new io.github.pdfx.core.geom.Box(x2 - 220, y1, x2, y1 + 54);
                }
                SignatureService.sign(s, id, new SignatureService.SignatureRequest(null, req.reason(), req.location(),
                        req.contact(), field, page, box, null), out.toPath());
                return null;
            }), v -> {
                status(I18n.t("status.signed", out.getName()));
                AppPrefs.addRecent(out.toPath());
                t.updateTitle();
                t.view().validateSignatures();
                updateActions();
            }, I18n.t("menu.sign.digital"));
        });
    }

    private void showShortcuts() {
        // every menu command with a shortcut (so the list is always complete), then the keys of the page
        List<String[]> rows = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (AppAction act : allActions) {
            String keys = act.acceleratorText();
            if (!keys.isEmpty() && seen.add(keys)) {
                rows.add(new String[] {keys, I18n.t(act.key()).replace("…", "")});
            }
        }
        String alt = MAC ? "⌥" : "Alt+";
        String mod = MAC ? "⌘" : "Ctrl+";
        rows.add(new String[] {"Page Up / Page Down / Space", I18n.t("shortcuts.scroll")});
        rows.add(new String[] {"Home / End", I18n.t("shortcuts.firstLast")});
        rows.add(new String[] {alt + "← / " + alt + "→", I18n.t("menu.go.back") + " / " + I18n.t("menu.go.forward")});
        rows.add(new String[] {"Esc", I18n.t("shortcuts.escape")});
        rows.add(new String[] {"Delete", I18n.t("menu.edit.deleteAnnotation")});
        rows.add(new String[] {mod + I18n.t("shortcuts.wheel"), I18n.t("shortcuts.zoomWheel")});
        rows.add(new String[] {"Tab / Shift+Tab", I18n.t("shortcuts.fields")});
        javafx.scene.layout.GridPane grid = new javafx.scene.layout.GridPane();
        grid.setHgap(24);
        grid.setVgap(6);
        for (int i = 0; i < rows.size(); i++) {
            Label k = new Label(rows.get(i)[0]);
            k.getStyleClass().add("shortcut-keys");
            Label d = new Label(rows.get(i)[1]);
            grid.addRow(i, k, d);
        }
        ScrollPane sp = new ScrollPane(grid);
        sp.setFitToWidth(true);
        sp.setPrefViewportHeight(Math.min(520, rows.size() * 26));
        sp.setPrefViewportWidth(520);
        Alert a = new Alert(Alert.AlertType.INFORMATION, "", ButtonType.OK);
        a.getDialogPane().setContent(sp);
        a.initOwner(stage);
        a.setTitle(I18n.t("menu.help.shortcuts"));
        a.setHeaderText(I18n.t("menu.help.shortcuts"));
        a.setGraphic(null);
        a.showAndWait();
    }

    /** About this application: logo, name, version (bold), when it was published, and Check for Updates. */
    private void showAbout() {
        javafx.stage.Stage w = new javafx.stage.Stage();
        w.initOwner(stage);
        w.initModality(javafx.stage.Modality.WINDOW_MODAL);
        w.setTitle(I18n.t("menu.help.about"));
        w.setResizable(false);
        Label name = new Label(PdfxApp.NAME);
        name.getStyleClass().add("about-name");
        Label version = new Label(I18n.t("about.version", PdfxApp.VERSION));
        version.getStyleClass().add("about-version");
        String when = I18n.t("about.devBuild");
        if (!PdfxApp.BUILT.isEmpty()) {
            try {
                var t = java.time.Instant.parse(PdfxApp.BUILT).atZone(java.time.ZoneId.systemDefault());
                when = I18n.t("about.published", java.time.format.DateTimeFormatter.ofLocalizedDateTime(
                        java.time.format.FormatStyle.LONG, java.time.format.FormatStyle.SHORT)
                        .withLocale(Locale.getDefault()).format(t));
            } catch (RuntimeException e) {
                when = I18n.t("about.published", PdfxApp.BUILT);
            }
        }
        Label published = new Label(when);
        published.getStyleClass().add("about-muted");
        Label what = new Label(I18n.t("about.what"));
        what.setWrapText(true);
        what.setMaxWidth(340);
        what.setAlignment(Pos.CENTER);
        what.setTextAlignment(javafx.scene.text.TextAlignment.CENTER);
        Label tech = new Label(I18n.t("about.tech", System.getProperty("java.version"),
                System.getProperty("javafx.runtime.version", "?")));
        tech.getStyleClass().add("about-muted");
        Button check = new Button(I18n.t("menu.help.checkUpdates").replace("…", ""));
        check.getStyleClass().add("accent");
        check.setOnAction(e -> {
            w.close();
            io.github.pdfx.app.update.Updater.checkNow(this::quitRequested);
        });
        Button close = new Button(I18n.t("button.close"));
        close.setCancelButton(true);
        close.setOnAction(e -> w.close());
        HBox buttons = new HBox(10, check, close);
        buttons.setAlignment(Pos.CENTER);
        VBox box = new VBox(10, AppLogo.mark(72), name, version, published, what, tech, buttons);
        box.setAlignment(Pos.CENTER);
        box.setPadding(new Insets(28, 36, 24, 36));
        VBox.setMargin(buttons, new Insets(10, 0, 0, 0));
        box.getStyleClass().add("about-window");
        javafx.scene.Scene sc = new javafx.scene.Scene(box);
        sc.getStylesheets().addAll(stage.getScene().getStylesheets());
        sc.getRoot().setStyle(stage.getScene().getRoot().getStyle());
        w.setScene(sc);
        w.showAndWait();
    }

    /** Used by tests and future integrations. */
    Destination currentDestination() {
        DocumentTab t = current();
        return t == null ? null : Destination.page(t.view().viewport().currentPageProperty().get());
    }
}
