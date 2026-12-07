package io.github.pdfx.app.sidebar;

import io.github.pdfx.app.Fx;
import io.github.pdfx.app.I18n;
import io.github.pdfx.app.Icons;
import io.github.pdfx.app.dialogs.Dialogs;
import io.github.pdfx.app.tools.ToolHost;
import io.github.pdfx.app.viewer.DocumentContext;
import io.github.pdfx.app.viewer.PdfViewport;
import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.nav.NavigationService;
import io.github.pdfx.core.nav.OutlineNode;
import java.util.List;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ToolBar;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;

/** Document outline (bookmarks) with navigation and editing. */
public final class BookmarksPanel extends BorderPane {

    private final DocumentContext ctx;
    private final PdfViewport viewport;
    private final ToolHost host;
    private final TreeView<OutlineNode> tree = new TreeView<>();
    private final Label empty = new Label(I18n.t("bookmarks.none"));
    private final javafx.scene.control.TextField filter = new javafx.scene.control.TextField();
    private List<OutlineNode> nodes = List.of();

    public BookmarksPanel(DocumentContext ctx, PdfViewport viewport, ToolHost host) {
        this.ctx = ctx;
        this.viewport = viewport;
        this.host = host;
        getStyleClass().add("sidebar-panel");
        tree.setShowRoot(false);
        tree.setCellFactory(tv -> new javafx.scene.control.TreeCell<>() {
            @Override
            protected void updateItem(OutlineNode n, boolean isEmpty) {
                super.updateItem(n, isEmpty);
                setText(isEmpty || n == null ? null : n.title());
                setTooltip(isEmpty || n == null || n.title().length() < 30 ? null : new Tooltip(n.title()));
            }
        });
        tree.setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.PRIMARY) {
                navigateSelected();
            }
        });
        tree.setOnKeyPressed(e -> {
            if (e.getCode() == javafx.scene.input.KeyCode.ENTER) {
                navigateSelected();
            }
        });
        Button add = new Button(null, Icons.icon(Icons.BOOKMARK_ADD));
        add.setTooltip(new Tooltip(I18n.t("bookmarks.add")));
        add.setOnAction(e -> addBookmark());
        add.getStyleClass().addAll("flat");
        Button del = new Button(null, Icons.icon(Icons.DELETE));
        del.setTooltip(new Tooltip(I18n.t("bookmarks.delete")));
        del.setOnAction(e -> deleteSelected());
        del.getStyleClass().addAll("flat");
        filter.setPromptText(I18n.t("bookmarks.filter"));
        filter.textProperty().addListener((o, a, b) -> showNodes());
        javafx.scene.layout.HBox.setHgrow(filter, javafx.scene.layout.Priority.ALWAYS);
        ToolBar bar = new ToolBar(filter, add, del);
        setTop(bar);
        MenuItem rename = new MenuItem(I18n.t("bookmarks.rename"));
        rename.setOnAction(e -> renameSelected());
        MenuItem delete = new MenuItem(I18n.t("bookmarks.delete"));
        delete.setOnAction(e -> deleteSelected());
        MenuItem addItem = new MenuItem(I18n.t("bookmarks.add"));
        addItem.setOnAction(e -> addBookmark());
        tree.setContextMenu(new ContextMenu(addItem, rename, delete));
        setCenter(tree);
        ctx.addDocumentListener(c -> {
            if (c == PdfSession.Change.OUTLINE || c == PdfSession.Change.PAGES || c == PdfSession.Change.RELOADED) {
                reload();
            }
        });
        reload();
    }

    private boolean canModify() {
        var p = ctx.session().permissions();
        return !p.encrypted() || p.owner() || p.canModify();
    }

    private void navigateSelected() {
        TreeItem<OutlineNode> item = tree.getSelectionModel().getSelectedItem();
        if (item == null || item.getValue() == null) {
            return;
        }
        OutlineNode n = item.getValue();
        if (n.destination() != null) {
            viewport.goTo(n.destination());
        } else if (n.uri() != null) {
            host.openExternal(n.uri());
        }
    }

    private void reload() {
        Fx.then(ctx.session().submit(Priority.UI_QUERY, NavigationService::outline), result -> {
            nodes = result;
            showNodes();
        });
    }

    private void showNodes() {
        String q = filter.getText() == null ? "" : filter.getText().strip().toLowerCase(java.util.Locale.ROOT);
        // keep what the user opened, closed and selected (by position in the outline)
        java.util.Map<List<Integer>, Boolean> expanded = new java.util.HashMap<>();
        if (tree.getRoot() != null) {
            remember(tree.getRoot(), expanded);
        }
        TreeItem<OutlineNode> old = tree.getSelectionModel().getSelectedItem();
        List<Integer> selectedPath = old == null || old.getValue() == null ? null : old.getValue().path();
        TreeItem<OutlineNode> root = new TreeItem<>();
        build(root, nodes, q);
        if (q.isEmpty()) {
            restore(root, expanded);
        }
        tree.setRoot(root);
        if (selectedPath != null) {
            TreeItem<OutlineNode> again = find(root, selectedPath);
            if (again != null) {
                tree.getSelectionModel().select(again);
            }
        }
        setCenter(nodes.isEmpty() ? empty : tree);
    }

    private static void remember(TreeItem<OutlineNode> item, java.util.Map<List<Integer>, Boolean> out) {
        if (item.getValue() != null) {
            out.put(item.getValue().path(), item.isExpanded());
        }
        for (TreeItem<OutlineNode> c : item.getChildren()) {
            remember(c, out);
        }
    }

    private static void restore(TreeItem<OutlineNode> item, java.util.Map<List<Integer>, Boolean> state) {
        if (item.getValue() != null && state.containsKey(item.getValue().path())) {
            item.setExpanded(state.get(item.getValue().path()));
        }
        for (TreeItem<OutlineNode> c : item.getChildren()) {
            restore(c, state);
        }
    }

    private static TreeItem<OutlineNode> find(TreeItem<OutlineNode> item, List<Integer> path) {
        if (item.getValue() != null && item.getValue().path().equals(path)) {
            return item;
        }
        for (TreeItem<OutlineNode> c : item.getChildren()) {
            TreeItem<OutlineNode> f = find(c, path);
            if (f != null) {
                return f;
            }
        }
        return null;
    }

    /** Adds matching nodes; a node is kept if it or any descendant matches. Matches are expanded. */
    private static boolean build(TreeItem<OutlineNode> parent, List<OutlineNode> nodes, String q) {
        boolean any = false;
        for (OutlineNode n : nodes) {
            TreeItem<OutlineNode> item = new TreeItem<>(n);
            boolean childMatch = build(item, n.children(), q);
            boolean self = q.isEmpty() || n.title().toLowerCase(java.util.Locale.ROOT).contains(q);
            if (self || childMatch) {
                item.setExpanded(q.isEmpty() ? n.open() : childMatch);
                parent.getChildren().add(item);
                any = true;
            }
        }
        return any;
    }

    private void addBookmark() {
        if (!canModify()) {
            return;
        }
        int page = viewport.currentPageProperty().get();
        Dialogs.prompt(I18n.t("bookmarks.add"), I18n.t("bookmarks.titlePrompt"), I18n.t("bookmarks.defaultTitle",
                page + 1), false).filter(s -> !s.isBlank()).ifPresent(title ->
                Fx.then(ctx.session().execute(NavigationService.addBookmark(title.strip(), page)), null));
    }

    private void renameSelected() {
        TreeItem<OutlineNode> item = tree.getSelectionModel().getSelectedItem();
        if (item == null || !canModify()) {
            return;
        }
        OutlineNode n = item.getValue();
        Dialogs.prompt(I18n.t("bookmarks.rename"), I18n.t("bookmarks.titlePrompt"), n.title(), false)
                .filter(s -> !s.isBlank())
                .ifPresent(t -> Fx.then(ctx.session().execute(NavigationService.renameBookmark(n.path(), t.strip())),
                        null));
    }

    private void deleteSelected() {
        TreeItem<OutlineNode> item = tree.getSelectionModel().getSelectedItem();
        if (item == null || !canModify()) {
            return;
        }
        OutlineNode n = item.getValue();
        // undoable, so no question first (as in Acrobat)
        Fx.then(ctx.session().execute(NavigationService.deleteBookmark(n.path())), null);
    }
}
