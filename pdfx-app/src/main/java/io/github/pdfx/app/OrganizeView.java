package io.github.pdfx.app;

import io.github.pdfx.app.sidebar.PageActions;
import io.github.pdfx.app.viewer.DocumentContext;
import io.github.pdfx.app.viewer.Thumbnails;
import io.github.pdfx.core.geom.PageInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import javafx.animation.PauseTransition;
import javafx.geometry.Bounds;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.control.Tooltip;
import javafx.scene.image.ImageView;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.DataFormat;
import javafx.scene.input.Dragboard;
import javafx.scene.input.KeyCode;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

/**
 * "Organize pages" grid: all pages as cards with multi-selection, drag-to-reorder and page operations.
 * Thumbnails are rendered lazily for the cards that are visible.
 */
public final class OrganizeView extends BorderPane {

    private static final DataFormat PAGES = new DataFormat("application/x-pdfx-organize-pages");

    private final DocumentContext ctx;
    private final PageActions actions;
    private final Runnable onDone;
    private final java.util.function.IntConsumer onOpenPage;
    private final FlowPane grid = new FlowPane(18, 18);
    private final ScrollPane scroll = new ScrollPane(grid);
    private final TreeSet<Integer> selected = new TreeSet<>();
    private final List<Card> cards = new ArrayList<>();
    private final Label info = new Label();
    private final PauseTransition lazy = new PauseTransition(Duration.millis(60));
    private double box = 160;
    private int anchor = -1;
    private volatile boolean active;

    public OrganizeView(DocumentContext ctx, PageActions actions, Runnable onDone,
                        java.util.function.IntConsumer onOpenPage) {
        this.ctx = ctx;
        this.actions = actions;
        this.onDone = onDone;
        this.onOpenPage = onOpenPage;
        getStyleClass().add("organize-view");
        grid.setPadding(new Insets(20));
        grid.getStyleClass().add("organize-grid");
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("organize-scroll");
        setCenter(scroll);
        setTop(toolbar());
        lazy.setOnFinished(e -> loadVisible());
        scroll.vvalueProperty().addListener((o, a, b) -> lazy.playFromStart());
        scroll.viewportBoundsProperty().addListener((o, a, b) -> lazy.playFromStart());
        ctx.addPageListener((page, what) -> {
            if (what == DocumentContext.What.STRUCTURE) {
                rebuild();
            } else if (what == DocumentContext.What.RENDER && active && page >= 0 && page < cards.size()) {
                cards.get(page).loaded = false;
                lazy.playFromStart();
            }
        });
        setOnKeyPressed(e -> {
            if ((e.getCode() == KeyCode.DELETE || e.getCode() == KeyCode.BACK_SPACE) && !selected.isEmpty()) {
                actions.deletePages(new ArrayList<>(selected));
                selected.clear(); // the indices now belong to other pages
                updateSelection();
            } else if (e.getCode() == KeyCode.A && e.isShortcutDown()) {
                selected.clear();
                for (int i = 0; i < cards.size(); i++) {
                    selected.add(i);
                }
                updateSelection();
            } else if (e.getCode() == KeyCode.ESCAPE) {
                onDone.run();
            }
        });
        setFocusTraversable(true);
        rebuild();
    }

    public void setActive(boolean active) {
        this.active = active;
        if (active) {
            rebuild();
            requestFocus();
        }
    }

    private javafx.scene.layout.HBox toolbar() {
        Button rotL = button(Icons.ROTATE_CCW, "pages.rotateCcw", () -> actions.rotatePages(sel(), -90));
        Button rotR = button(Icons.ROTATE_CW, "pages.rotateCw", () -> actions.rotatePages(sel(), 90));
        Button del = button(Icons.DELETE, "pages.delete", () -> {
            actions.deletePages(sel());
            selected.clear();
            updateSelection();
        });
        Button blank = button(Icons.PLUS, "pages.insertBlankAfter",
                () -> actions.insertBlankPage(sel().get(sel().size() - 1) + 1));
        Button fromFile = button(Icons.INSERT, "pages.insertFromFile",
                () -> actions.insertPagesFromFile(sel().get(sel().size() - 1) + 1));
        Button extract = button(Icons.EXPORT, "pages.extract", () -> actions.extractPages(sel()));
        Button left = button(Icons.PREV, "organize.moveLeft", () -> {
            List<Integer> s = sel();
            if (s.get(0) > 0) {
                moveSelection(s, s.get(0) - 1);
            }
        });
        Button right = button(Icons.NEXT, "organize.moveRight", () -> {
            List<Integer> s = sel();
            int last = s.get(s.size() - 1);
            if (last < cards.size() - 1) {
                moveSelection(s, last + 2);
            }
        });
        Slider size = new Slider(90, 280, box);
        size.setPrefWidth(120);
        size.setTooltip(new Tooltip(I18n.t("thumbnails.size")));
        size.valueProperty().addListener((o, a, b) -> {
            box = b.doubleValue();
            rebuild();
        });
        Region spacer = new Region();
        javafx.scene.layout.HBox.setHgrow(spacer, javafx.scene.layout.Priority.ALWAYS);
        Button done = new Button(I18n.t("organize.done"));
        done.getStyleClass().add("accent");
        done.setOnAction(e -> onDone.run());
        Label title = new Label(I18n.t("organize.title"), Icons.icon(Icons.ORGANIZE, 18));
        title.getStyleClass().add("organize-title");
        javafx.scene.layout.HBox bar = new javafx.scene.layout.HBox(6, title, new javafx.scene.control.Separator(
                javafx.geometry.Orientation.VERTICAL), rotL, rotR, left, right, blank, fromFile, extract, del,
                new javafx.scene.control.Separator(javafx.geometry.Orientation.VERTICAL), info, spacer, size, done);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("organize-bar");
        bar.setPadding(new Insets(5, 10, 5, 10));
        assembleButtons = List.of(rotL, rotR, del, blank, fromFile, left, right, extract);
        updateEnabled();
        return bar;
    }

    private Button button(String icon, String key, Runnable r) {
        Button b = new Button(null, Icons.icon(icon, 18));
        b.setTooltip(new Tooltip(I18n.t(key)));
        b.getStyleClass().add("flat");
        b.setOnAction(e -> r.run());
        return b;
    }

    private List<javafx.scene.control.Button> assembleButtons = List.of();

    /** Permissions change when the document is re-opened (e.g. with the owner password). */
    private void updateEnabled() {
        boolean can = actions.canAssemble();
        for (Button b : assembleButtons) {
            b.setDisable(!can);
        }
    }

    /** Moves pages and keeps them selected at their new positions, so repeated moves keep moving them. */
    private void moveSelection(List<Integer> pages, int target) {
        List<Integer> sorted = new ArrayList<>(new java.util.TreeSet<>(pages));
        int start = target;
        for (int i : sorted) {
            if (i < target) {
                start--;
            }
        }
        start = Math.max(0, Math.min(start, cards.size() - sorted.size()));
        actions.movePages(sorted, target);
        selected.clear();
        for (int k = 0; k < sorted.size(); k++) {
            selected.add(start + k);
        }
        updateSelection();
    }

    private List<Integer> sel() {
        if (selected.isEmpty() && !cards.isEmpty()) {
            selected.add(0);
            updateSelection();
        }
        return new ArrayList<>(selected);
    }

    private void rebuild() {
        updateEnabled();
        int n = ctx.pages().size();
        selected.removeIf(i -> i >= n);
        for (Card c : cards) {
            c.alive = false;
        }
        cards.clear();
        grid.getChildren().clear();
        for (int i = 0; i < n; i++) {
            Card c = new Card(i);
            cards.add(c);
            grid.getChildren().add(c);
        }
        updateSelection();
        lazy.playFromStart();
    }

    private void updateSelection() {
        for (Card c : cards) {
            c.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("selected"), selected.contains(c.page));
        }
        info.setText(selected.isEmpty() ? I18n.t("organize.count", cards.size())
                : I18n.t("organize.selected", selected.size(), cards.size()));
    }

    private void loadVisible() {
        if (!active || getScene() == null) {
            return;
        }
        Bounds view = scroll.localToScene(scroll.getLayoutBounds());
        double outputScale = getScene().getWindow() != null ? getScene().getWindow().getOutputScaleX() : 1;
        for (Card c : cards) {
            if (c.loaded) {
                continue;
            }
            Bounds b = c.localToScene(c.getLayoutBounds());
            if (b.intersects(view.getMinX(), view.getMinY() - 300, view.getWidth(), view.getHeight() + 600)) {
                c.loaded = true;
                c.load(outputScale);
            }
        }
    }

    private final class Card extends VBox {
        final int page;
        final ImageView image = new ImageView();
        boolean loaded;
        volatile boolean alive = true;

        Card(int page) {
            this.page = page;
            getStyleClass().add("organize-card");
            setAlignment(Pos.CENTER);
            setSpacing(6);
            PageInfo info = ctx.pages().get(page);
            double[] sz = Thumbnails.size(info, box);
            image.setFitWidth(sz[0]);
            image.setFitHeight(sz[1]);
            StackPane frame = new StackPane(image);
            frame.getStyleClass().add("thumbnail-frame");
            frame.setPrefSize(sz[0], sz[1]);
            frame.setMaxSize(sz[0], sz[1]);
            StackPane holder = new StackPane(frame);
            holder.setPrefSize(box, box);
            holder.setMinSize(box, box);
            Label label = new Label(info.label());
            getChildren().addAll(holder, label);
            setOnMouseClicked(e -> {
                requestFocus();
                OrganizeView.this.requestFocus();
                if (e.getClickCount() == 2) {
                    onOpenPage.accept(page);
                    return;
                }
                if (e.isShiftDown() && anchor >= 0) {
                    selected.clear();
                    for (int i = Math.min(anchor, page); i <= Math.max(anchor, page); i++) {
                        selected.add(i);
                    }
                } else if (e.isShortcutDown()) {
                    if (!selected.remove(page)) {
                        selected.add(page);
                    }
                    anchor = page;
                } else {
                    selected.clear();
                    selected.add(page);
                    anchor = page;
                }
                updateSelection();
            });
            setOnDragDetected(e -> {
                if (!actions.canAssemble()) {
                    return;
                }
                if (!selected.contains(page)) {
                    selected.clear();
                    selected.add(page);
                    updateSelection();
                }
                Dragboard db = startDragAndDrop(TransferMode.MOVE);
                ClipboardContent cc = new ClipboardContent();
                cc.put(PAGES, new ArrayList<>(selected));
                db.setContent(cc);
                db.setDragView(snapshot(null, null));
                e.consume();
            });
            setOnDragOver(e -> {
                if (e.getDragboard().hasContent(PAGES)) {
                    e.acceptTransferModes(TransferMode.MOVE);
                    boolean after = e.getX() > getWidth() / 2;
                    getStyleClass().removeAll("drop-before", "drop-after");
                    getStyleClass().add(after ? "drop-after" : "drop-before");
                }
                e.consume();
            });
            setOnDragExited(e -> getStyleClass().removeAll("drop-before", "drop-after"));
            setOnDragDropped(e -> {
                getStyleClass().removeAll("drop-before", "drop-after");
                if (e.getDragboard().getContent(PAGES) instanceof List<?> l) {
                    List<Integer> pages = new ArrayList<>();
                    for (Object o : l) {
                        pages.add((Integer) o);
                    }
                    int target = page + (e.getX() > getWidth() / 2 ? 1 : 0);
                    moveSelection(pages, target);
                    e.setDropCompleted(true);
                } else {
                    e.setDropCompleted(false);
                }
                e.consume();
            });
        }

        void load(double outputScale) {
            PageInfo info = ctx.pages().get(page);
            double[] sz = Thumbnails.size(info, box);
            Thumbnails.load(ctx, page, sz[2], outputScale, image::setImage, () -> active && alive);
        }
    }
}
