package io.github.pdfx.app.sidebar;

import io.github.pdfx.app.I18n;
import io.github.pdfx.app.viewer.DocumentContext;
import io.github.pdfx.app.viewer.ImageCache;
import io.github.pdfx.app.viewer.PdfViewport;
import io.github.pdfx.core.geom.PageGeometry;
import io.github.pdfx.core.geom.PageInfo;
import io.github.pdfx.render.PageRenderer;
import io.github.pdfx.render.TileKey;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Pos;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.DataFormat;
import javafx.scene.input.Dragboard;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/** Page thumbnails: navigation, multi-selection, page operations and drag-to-reorder. */
public final class ThumbnailsPanel extends BorderPane {

    private static final double BASE_WIDTH = 120;
    private static final DataFormat PAGES = new DataFormat("application/x-pdfx-pages");

    private final DocumentContext ctx;
    private final PdfViewport viewport;
    private final PageActions actions;
    private final ListView<Integer> list = new ListView<>();
    private final ObservableList<Integer> items = FXCollections.observableArrayList();
    private boolean syncing;
    private double thumbWidth = BASE_WIDTH;

    public ThumbnailsPanel(DocumentContext ctx, PdfViewport viewport, PageActions actions) {
        this.ctx = ctx;
        this.viewport = viewport;
        this.actions = actions;
        getStyleClass().add("sidebar-panel");
        list.setItems(items);
        list.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        list.setCellFactory(lv -> new ThumbCell());
        list.getStyleClass().add("thumbnail-list");
        setCenter(list);
        javafx.scene.control.Slider size = new javafx.scene.control.Slider(50, 150, 100);
        size.setTooltip(new javafx.scene.control.Tooltip(I18n.t("thumbnails.size")));
        javafx.scene.control.Label pct = new javafx.scene.control.Label("100%");
        size.valueProperty().addListener((o, a, b) -> {
            thumbWidth = BASE_WIDTH * b.doubleValue() / 100.0;
            pct.setText(Math.round(b.doubleValue()) + "%");
            list.refresh();
        });
        javafx.scene.layout.HBox top = new javafx.scene.layout.HBox(6, new javafx.scene.control.Label(
                I18n.t("thumbnails.size")), size, pct);
        top.setAlignment(Pos.CENTER_LEFT);
        top.setPadding(new javafx.geometry.Insets(0, 0, 6, 0));
        javafx.scene.layout.HBox.setHgrow(size, javafx.scene.layout.Priority.ALWAYS);
        setTop(top);
        reload();
        ctx.pagesProperty().addListener((o, a, b) -> reload());
        ctx.addPageListener((page, what) -> {
            if (what == DocumentContext.What.RENDER || what == DocumentContext.What.STRUCTURE) {
                if (what == DocumentContext.What.STRUCTURE) {
                    reload();
                } else {
                    list.refresh();
                }
            }
        });
        list.getSelectionModel().selectedIndexProperty().addListener((o, a, b) -> {
            if (!syncing && b.intValue() >= 0 && list.getSelectionModel().getSelectedIndices().size() == 1) {
                viewport.goToPage(b.intValue());
            }
        });
        viewport.currentPageProperty().addListener((o, a, b) -> syncSelection(b.intValue()));
        list.setContextMenu(buildMenu());
        list.setOnKeyPressed(e -> {
            if ((e.getCode() == javafx.scene.input.KeyCode.DELETE || e.getCode() == javafx.scene.input.KeyCode.BACK_SPACE)
                    && actions.canAssemble()) {
                actions.deletePages(selected());
                e.consume();
            }
        });
    }

    private void reload() {
        int n = ctx.pages().size();
        syncing = true;
        items.setAll(IntStream.range(0, n).boxed().toList());
        syncing = false;
        syncSelection(viewport.currentPageProperty().get());
    }

    private void syncSelection(int page) {
        if (page < 0 || page >= items.size()) {
            return;
        }
        if (list.getSelectionModel().getSelectedIndices().contains(page)
                && list.getSelectionModel().getSelectedIndices().size() > 1) {
            return; // keep multi-selection while scrolling
        }
        syncing = true;
        list.getSelectionModel().clearAndSelect(page);
        syncing = false;
        // only scroll when the current page's thumbnail is out of sight (not while the user scrolls the list)
        if (!visible(page)) {
            list.scrollTo(Math.max(0, page - 1));
        }
    }

    private boolean visible(int index) {
        var flow = (javafx.scene.control.skin.VirtualFlow<?>) list.lookup(".virtual-flow");
        if (flow == null || flow.getFirstVisibleCell() == null || flow.getLastVisibleCell() == null) {
            return false;
        }
        return index > flow.getFirstVisibleCell().getIndex() && index < flow.getLastVisibleCell().getIndex();
    }

    private List<Integer> selected() {
        List<Integer> out = new ArrayList<>(list.getSelectionModel().getSelectedIndices());
        out.removeIf(i -> i < 0);
        if (out.isEmpty()) {
            out.add(viewport.currentPageProperty().get());
        }
        out.sort(Integer::compare);
        return out;
    }

    private ContextMenu buildMenu() {
        MenuItem rotCw = new MenuItem(I18n.t("pages.rotateCw"));
        rotCw.setOnAction(e -> actions.rotatePages(selected(), 90));
        MenuItem rotCcw = new MenuItem(I18n.t("pages.rotateCcw"));
        rotCcw.setOnAction(e -> actions.rotatePages(selected(), -90));
        MenuItem del = new MenuItem(I18n.t("pages.delete"));
        del.setOnAction(e -> actions.deletePages(selected()));
        MenuItem blankBefore = new MenuItem(I18n.t("pages.insertBlankBefore"));
        blankBefore.setOnAction(e -> actions.insertBlankPage(selected().get(0)));
        MenuItem blankAfter = new MenuItem(I18n.t("pages.insertBlankAfter"));
        blankAfter.setOnAction(e -> actions.insertBlankPage(selected().get(selected().size() - 1) + 1));
        MenuItem fromFile = new MenuItem(I18n.t("pages.insertFromFile"));
        fromFile.setOnAction(e -> actions.insertPagesFromFile(selected().get(selected().size() - 1) + 1));
        MenuItem extract = new MenuItem(I18n.t("pages.extract"));
        extract.setOnAction(e -> actions.extractPages(selected()));
        ContextMenu menu = new ContextMenu(rotCw, rotCcw, new SeparatorMenuItem(), blankBefore, blankAfter, fromFile,
                new SeparatorMenuItem(), extract, new SeparatorMenuItem(), del);
        menu.setOnShowing(e -> {
            boolean can = actions.canAssemble();
            for (MenuItem m : menu.getItems()) {
                m.setDisable(!can && m != extract);
            }
            del.setDisable(!can || selected().size() >= ctx.pages().size());
        });
        return menu;
    }

    private final class ThumbCell extends ListCell<Integer> {
        private final ImageView image = new ImageView();
        private final Label label = new Label();
        private final StackPane frame = new StackPane(image);
        private final VBox box = new VBox(4, frame, label);
        private volatile int showing = -1;

        ThumbCell() {
            box.setAlignment(Pos.CENTER);
            frame.getStyleClass().add("thumbnail-frame");
            label.getStyleClass().add("thumbnail-label");
            image.setPreserveRatio(true);
            setOnDragDetected(e -> {
                if (getItem() == null || !actions.canAssemble()) {
                    return;
                }
                if (!list.getSelectionModel().getSelectedIndices().contains(getIndex())) {
                    list.getSelectionModel().clearAndSelect(getIndex());
                }
                Dragboard db = startDragAndDrop(TransferMode.MOVE);
                ClipboardContent cc = new ClipboardContent();
                cc.put(PAGES, new ArrayList<>(selected()));
                db.setContent(cc);
                db.setDragView(image.snapshot(null, null));
                e.consume();
            });
            setOnDragOver(e -> {
                if (e.getDragboard().hasContent(PAGES) && e.getGestureSource() instanceof ThumbCell) {
                    e.acceptTransferModes(TransferMode.MOVE);
                    boolean after = e.getY() > getHeight() / 2;
                    getStyleClass().removeAll("drop-before", "drop-after");
                    getStyleClass().add(after ? "drop-after" : "drop-before");
                }
                e.consume();
            });
            setOnDragExited(e -> getStyleClass().removeAll("drop-before", "drop-after"));
            setOnDragDropped(e -> {
                getStyleClass().removeAll("drop-before", "drop-after");
                Object content = e.getDragboard().getContent(PAGES);
                if (content instanceof List<?> l && getItem() != null) {
                    List<Integer> pages = new ArrayList<>();
                    for (Object o : l) {
                        pages.add((Integer) o);
                    }
                    int target = getIndex() + (e.getY() > getHeight() / 2 ? 1 : 0);
                    actions.movePages(pages, target);
                    e.setDropCompleted(true);
                } else {
                    e.setDropCompleted(false);
                }
                e.consume();
            });
        }

        @Override
        protected void updateItem(Integer page, boolean empty) {
            super.updateItem(page, empty);
            if (empty || page == null || page >= ctx.pages().size()) {
                showing = -1;
                setGraphic(null);
                setText(null);
                return;
            }
            showing = page;
            PageInfo info = ctx.pages().get(page);
            double w = PageGeometry.displayWidth(info, 0);
            double h = PageGeometry.displayHeight(info, 0);
            double scale = thumbWidth / Math.max(w, h * 0.77);
            image.setFitWidth(w * scale);
            image.setFitHeight(h * scale);
            frame.setPrefSize(w * scale, h * scale);
            frame.setMaxSize(w * scale, h * scale);
            label.setText(info.label());
            setGraphic(box);
            double outputScale = getScene() != null && getScene().getWindow() != null
                    ? getScene().getWindow().getOutputScaleX() : 1;
            double deviceScale = scale * outputScale;
            int milli = (int) Math.round(deviceScale * 1000);
            int[] size = PageRenderer.pageSizePx(info, milli / 1000.0, 0);
            TileKey key = new TileKey(ctx.session().generation(), page, ctx.session().pageVersion(page), milli, 0, 0, 0,
                    size[0], size[1]);
            Image cached = ImageCache.get(ctx.id(), key);
            if (cached != null) {
                image.setImage(cached);
                return;
            }
            image.setImage(null);
            int requested = page;
            PageRenderer.renderThumbnail(ctx.session(), page, milli / 1000.0, () -> showing == requested)
                    .whenComplete((img, err) -> Platform.runLater(() -> {
                        if (err != null) {
                            return;
                        }
                        Image fx = ImageCache.toFx(img);
                        ImageCache.put(ctx.id(), key, fx);
                        if (showing == requested) {
                            image.setImage(fx);
                        }
                    }));
        }
    }
}
