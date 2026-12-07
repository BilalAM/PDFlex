package io.github.pdfx.app;

import io.github.pdfx.app.dialogs.Dialogs;
import io.github.pdfx.app.dialogs.SignatureDialogs;
import io.github.pdfx.app.sidebar.AttachmentsPanel;
import io.github.pdfx.app.sidebar.BookmarksPanel;
import io.github.pdfx.app.sidebar.CommentsPanel;
import io.github.pdfx.app.sidebar.LayersPanel;
import io.github.pdfx.app.sidebar.PageActions;
import io.github.pdfx.app.sidebar.SearchPanel;
import io.github.pdfx.app.sidebar.SignaturesPanel;
import io.github.pdfx.app.sidebar.ThumbnailsPanel;
import io.github.pdfx.app.tools.SignatureCodec;
import io.github.pdfx.app.tools.ToolController;
import io.github.pdfx.app.tools.ToolHost;
import io.github.pdfx.app.viewer.DocumentContext;
import io.github.pdfx.app.viewer.PdfViewport;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.forms.FormService;
import io.github.pdfx.core.pages.PageService;
import io.github.pdfx.core.sign.SignatureService;
import io.github.pdfx.core.undo.Command;
import java.io.File;
import java.net.URI;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;

/** Everything shown for one open document: sidebar, viewer, find bar and banners. */
public final class DocumentView extends BorderPane implements ToolHost, PageActions {

    public enum Panel { THUMBNAILS, BOOKMARKS, COMMENTS, SEARCH, ATTACHMENTS, LAYERS, SIGNATURES }

    private final DocumentContext ctx;
    private final PdfViewport viewport;
    private final ToolController tools;
    private final FindBar findBar;
    private final VBox banners = new VBox();
    /** The document (or the Organize grid) in the centre and the open navigation panel on the side. */
    private final BorderPane body = new BorderPane();
    private final StackPane panelHolder = new StackPane();
    private final BorderPane panelBox = new BorderPane();
    private final Label panelTitle = new Label();
    private final HBox sideArea = new HBox();
    private QuickToolsBar quickBar;
    private final Map<Panel, Node> panels = new LinkedHashMap<>();
    private final Map<Panel, ToggleButton> panelButtons = new LinkedHashMap<>();
    private final ToggleGroup panelGroup = new ToggleGroup();
    private final Consumer<String> statusSink;
    private final Runnable stateChanged;
    private final CommentsPanel commentsPanel;
    private final SearchPanel searchPanel;
    private final SignaturesPanel signaturesPanel;
    private Node signatureBanner;
    private int signatureCount;
    private final VBox iconBar = new VBox(2);
    private final BorderPane viewerPane;
    private final boolean panelsLeft = AppPrefs.panelsOnLeft();
    private OrganizeView organizeView;
    private boolean readMode;
    private Runnable moreTools;

    public DocumentView(DocumentContext ctx, Consumer<String> statusSink, Runnable stateChanged) {
        this.ctx = ctx;
        this.statusSink = statusSink;
        this.stateChanged = stateChanged;
        getStyleClass().add("document-view");
        viewport = new PdfViewport(ctx);
        tools = new ToolController(viewport, ctx, this);
        viewport.setTools(tools);
        findBar = new FindBar(ctx, viewport);

        commentsPanel = new CommentsPanel(ctx, viewport, tools);
        searchPanel = new SearchPanel(ctx, viewport);
        signaturesPanel = new SignaturesPanel(ctx, this::signaturesValidated);
        panels.put(Panel.THUMBNAILS, new ThumbnailsPanel(ctx, viewport, this));
        panels.put(Panel.BOOKMARKS, new BookmarksPanel(ctx, viewport, this));
        panels.put(Panel.COMMENTS, commentsPanel);
        panels.put(Panel.SEARCH, searchPanel);
        panels.put(Panel.ATTACHMENTS, new AttachmentsPanel(ctx));
        panels.put(Panel.LAYERS, new LayersPanel(ctx));
        panels.put(Panel.SIGNATURES, signaturesPanel);

        iconBar.getStyleClass().addAll("sidebar-icons", panelsLeft ? "rail-left" : "rail-right");
        String[][] defs = {{Icons.THUMBNAILS, "panel.thumbnails", "cat.organize"},
            {Icons.BOOKMARKS, "panel.bookmarks", "cat.file"}, {Icons.COMMENTS, "panel.comments", "cat.comment"},
            {Icons.SEARCH_RESULTS, "panel.search", "cat.view"}, {Icons.ATTACHMENTS, "panel.attachments", "cat.convert"},
            {Icons.LAYERS, "panel.layers", "cat.combine"}, {Icons.SIGNED, "panel.signatures", "cat.sign"}};
        int i = 0;
        for (Panel p : Panel.values()) {
            ToggleButton b = new ToggleButton(null, Icons.icon(defs[i][0], 18));
            b.setTooltip(new Tooltip(I18n.t(defs[i][1])));
            b.setToggleGroup(panelGroup);
            b.getStyleClass().addAll("sidebar-toggle", Icons.categoryClass(defs[i][2]));
            b.setCursor(javafx.scene.Cursor.HAND);
            Fx.keyboardOnlyFocus(b);
            panelButtons.put(p, b);
            iconBar.getChildren().add(b);
            i++;
        }
        // as in Acrobat, only the panels that have something to show: no Layers button for a letter
        updateRail();
        ctx.addDocumentListener(c -> {
            if (c == io.github.pdfx.core.document.PdfSession.Change.RELOADED
                    || c == io.github.pdfx.core.document.PdfSession.Change.SAVED) {
                updateRail();
            }
        });
        panelGroup.selectedToggleProperty().addListener((o, a, b) -> {
            Panel shown = null;
            for (Map.Entry<Panel, ToggleButton> e : panelButtons.entrySet()) {
                if (e.getValue() == b) {
                    shown = e.getKey();
                }
            }
            showPanel(shown);
        });

        // the page, with the floating quick-action bar (left) and page/zoom controls (bottom right) over it
        quickBar = new QuickToolsBar(tools.toolProperty(), () -> {
            if (moreTools != null) {
                moreTools.run();
            }
        });
        PageControls pageControls = new PageControls(ctx, viewport);
        StackPane viewerStack = new StackPane(viewport, pageControls);
        StackPane.setAlignment(pageControls, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(pageControls, new Insets(0, 22, 18, 0));
        viewerStack.setMinSize(0, 0);
        // the quick tools stand in their own column next to the page, so they never cover its content
        VBox quickColumn = new VBox(quickBar);
        quickColumn.getStyleClass().add("quick-tools-column");
        quickColumn.setPadding(new Insets(12, 6, 12, 10));
        quickColumn.setMinWidth(Region.USE_PREF_SIZE);
        quickColumn.visibleProperty().bind(quickBar.visibleProperty());
        quickColumn.managedProperty().bind(quickBar.visibleProperty());
        BorderPane center = new BorderPane(viewerStack);
        center.setLeft(quickColumn);
        viewerPane = center;
        center.setTop(new VBox(banners, new ToolOptionsBar(tools.toolProperty()), findBar));
        // never let document content dictate the window size
        center.setMinSize(0, 0);
        center.setPrefSize(400, 300);
        body.setCenter(center);
        body.setMinSize(0, 0);
        body.setPrefSize(400, 300);

        // navigation panel: header (title, close) above the panel; resized with a drag handle
        panelTitle.getStyleClass().add("side-panel-title");
        Button closePanel = new Button(null, Icons.icon(Icons.CLOSE, 16));
        closePanel.getStyleClass().addAll("flat", "side-panel-close");
        closePanel.setTooltip(new Tooltip(I18n.t("panel.close")));
        Fx.keyboardOnlyFocus(closePanel);
        closePanel.setOnAction(e -> showPanel(null));
        Region gap = new Region();
        HBox.setHgrow(gap, javafx.scene.layout.Priority.ALWAYS);
        HBox header = new HBox(6, panelTitle, gap, closePanel);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("side-panel-header");
        panelBox.setTop(header);
        panelBox.setCenter(panelHolder);
        panelBox.getStyleClass().add("sidebar");
        ResizeHandle.setWidth(panelBox, AppPrefs.sidePanelWidth());
        ResizeHandle handle = new ResizeHandle(panelBox, panelsLeft, 200, 640, AppPrefs::setSidePanelWidth);
        if (panelsLeft) {
            sideArea.getChildren().addAll(panelBox, handle);
            setLeft(iconBar);
        } else {
            sideArea.getChildren().addAll(handle, panelBox);
            setRight(iconBar);
        }
        setCenter(body);

        tools.toolProperty().addListener((o, a, b) -> stateChanged.run());
        viewport.currentPageProperty().addListener((o, a, b) -> stateChanged.run());
        viewport.zoomProperty().addListener((o, a, b) -> stateChanged.run());
        ctx.undoStateProperty().addListener((o, a, b) -> stateChanged.run());
        ctx.addDocumentListener(c -> stateChanged.run());
        initBanners();
    }

    public DocumentContext context() {
        return ctx;
    }

    public PdfViewport viewport() {
        return viewport;
    }

    public ToolController tools() {
        return tools;
    }

    public FindBar findBar() {
        return findBar;
    }

    public int signatureCount() {
        return signatureCount;
    }

    // ------------------------------------------------------------------ sidebar

    public void showPanel(Panel p) {
        if (p == null) {
            body.setLeft(null);
            body.setRight(null);
            commentsPanel.setActive(false);
            if (panelGroup.getSelectedToggle() != null) {
                panelGroup.selectToggle(null);
            }
            return;
        }
        ToggleButton b = panelButtons.get(p);
        if (panelGroup.getSelectedToggle() != b) {
            panelGroup.selectToggle(b);
            return; // listener calls back
        }
        panelHolder.getChildren().setAll(panels.get(p));
        panelTitle.setText(I18n.t("panel." + p.name().toLowerCase(java.util.Locale.ROOT)));
        if (panelsLeft) {
            body.setLeft(sideArea);
        } else {
            body.setRight(sideArea);
        }
        commentsPanel.setActive(p == Panel.COMMENTS);
    }

    /** Puts the navigation panel back to its default width and closes it. */
    public void resetPanels() {
        ResizeHandle.setWidth(panelBox, AppPrefs.sidePanelWidth());
        showPanel(null);
    }

    public boolean isPanelShown() {
        return body.getLeft() == sideArea || body.getRight() == sideArea;
    }

    public void toggleSidebar() {
        if (isPanelShown()) {
            showPanel(null);
        } else {
            showPanel(Panel.THUMBNAILS);
        }
    }

    // ------------------------------------------------------------------ modes

    public boolean isOrganizing() {
        return organizeView != null && body.getCenter() == organizeView;
    }

    /** Switches between the page viewer and the "Organize pages" grid. */
    public void showOrganize(boolean on) {
        if (organizeView == null) {
            organizeView = new OrganizeView(ctx, this, () -> showOrganize(false), page -> {
                showOrganize(false);
                viewport.goToPage(page);
            });
        }
        body.setCenter(on ? organizeView : viewerPane);
        organizeView.setActive(on);
        if (!on) {
            viewport.scrollPane().requestFocus();
        }
        stateChanged.run();
    }

    /** Distraction-free reading: hides the rail, side panels and banners. */
    /** What the quick-tools "More" button does (shows the Tools panel). */
    public void setMoreToolsAction(Runnable r) {
        this.moreTools = r;
    }

    public void setReadMode(boolean on) {
        readMode = on;
        quickBar.setVisible(!on);
        iconBar.setVisible(!on);
        iconBar.setManaged(!on);
        banners.setVisible(!on);
        banners.setManaged(!on);
        if (on) {
            showPanel(null);
            if (isOrganizing()) {
                showOrganize(false);
            }
        }
    }

    public boolean isReadMode() {
        return readMode;
    }

    public void showAdvancedSearch() {
        showPanel(Panel.SEARCH);
        searchPanel.focusQuery(tools.selectedText());
    }

    // ------------------------------------------------------------------ banners

    private void initBanners() {
        var p = ctx.session().permissions();
        if (p.encrypted() && !p.owner()) {
            banners.getChildren().add(banner("banner-info", Icons.LOCK, I18n.t("banner.restricted"), null, null));
        }
        ctx.session().submit(Priority.UI_QUERY, s -> new boolean[] {FormService.hasForm(s), FormService.hasXfa(s)})
                .thenAccept(r -> javafx.application.Platform.runLater(() -> {
                    if (r[1]) {
                        banners.getChildren().add(banner("banner-warning", Icons.WARNING, I18n.t("banner.xfa"), null,
                                null));
                    } else if (r[0]) {
                        Node fb = banner("banner-info", Icons.FORM, I18n.t("banner.form"),
                                fieldHighlightText(), null);
                        // the button says what it will do: show or hide the field highlights
                        for (Node n : ((HBox) fb).getChildren()) {
                            if (n instanceof Button b && b.getText() != null) {
                                b.setOnAction(e -> {
                                    toggleFieldHighlight();
                                    b.setText(fieldHighlightText());
                                });
                            }
                        }
                        banners.getChildren().add(fb);
                    }
                }));
    }

    private Node banner(String style, String icon, String text, String actionText, Runnable action) {
        Label l = new Label(text, Icons.icon(icon, 16));
        l.setWrapText(true);
        HBox box = new HBox(10, l);
        box.setAlignment(Pos.CENTER_LEFT);
        box.getStyleClass().addAll("banner", style);
        Region spacer = new Region();
        HBox.setHgrow(spacer, javafx.scene.layout.Priority.ALWAYS);
        box.getChildren().add(spacer);
        if (actionText != null) {
            Button b = new Button(actionText);
            if (action != null) {
                b.setOnAction(e -> action.run());
            }
            box.getChildren().add(b);
        }
        Button close = new Button(null, Icons.icon(Icons.CLOSE));
        close.getStyleClass().add("flat");
        close.setOnAction(e -> banners.getChildren().remove(box));
        box.getChildren().add(close);
        return box;
    }

    private static String fieldHighlightText() {
        return I18n.t(io.github.pdfx.app.viewer.FormLayerAccess.isHighlight() ? "banner.form.hideHighlight"
                : "banner.form.highlight");
    }

    /** Shows the Attachments, Layers and Signatures buttons only when the document has such things. */
    private void updateRail() {
        Fx.then(ctx.session().submit(Priority.UI_QUERY, s -> {
            var doc = s.document();
            var cat = doc.getDocumentCatalog();
            boolean layers = cat.getOCProperties() != null && cat.getOCProperties().getGroupNames().length > 0;
            boolean files = cat.getNames() != null && cat.getNames().getEmbeddedFiles() != null;
            if (!files) {
                for (int i = 0; i < Math.min(s.pageCount(), 200) && !files; i++) {
                    for (var a : s.page(i).getAnnotations()) {
                        if ("FileAttachment".equals(a.getSubtype())) {
                            files = true;
                            break;
                        }
                    }
                }
            }
            boolean sigs = !doc.getSignatureDictionaries().isEmpty();
            return new boolean[] {files, layers, sigs};
        }), has -> {
            Panel[] p = {Panel.ATTACHMENTS, Panel.LAYERS, Panel.SIGNATURES};
            for (int i = 0; i < 3; i++) {
                ToggleButton b = panelButtons.get(p[i]);
                if (b != null) {
                    b.setVisible(has[i]);
                    b.setManaged(has[i]);
                }
            }
        });
    }

    private void signaturesValidated(List<SignatureService.SignatureInfo> infos) {
        signatureCount = infos.size();
        if (signatureBanner != null) {
            banners.getChildren().remove(signatureBanner);
            signatureBanner = null;
        }
        if (infos.isEmpty()) {
            return;
        }
        // as Acrobat: green only when every signature is intact and its signer's identity is verified
        boolean bad = infos.stream().anyMatch(i -> i.level() == SignatureService.SignatureInfo.Level.BAD);
        boolean good = infos.stream().allMatch(i -> i.level() == SignatureService.SignatureInfo.Level.GOOD);
        String text = bad ? I18n.t("banner.signedProblem") : good ? I18n.t("banner.signedValid")
                : I18n.t("banner.signedUnknown");
        signatureBanner = banner(bad ? "banner-danger" : good ? "banner-success" : "banner-warning",
                good ? Icons.VALID : Icons.WARNING, text, I18n.t("banner.signaturePanel"),
                () -> showPanel(Panel.SIGNATURES));
        banners.getChildren().add(0, signatureBanner);
    }

    public void validateSignatures() {
        signaturesPanel.validate();
    }

    public void toggleFieldHighlight() {
        boolean on = !io.github.pdfx.app.viewer.FormLayerAccess.isHighlight();
        io.github.pdfx.app.viewer.FormLayerAccess.setHighlight(on);
        AppPrefs.setHighlightFields(on);
        viewport.rebuildForms();
    }

    // ------------------------------------------------------------------ ToolHost

    @Override
    public void status(String message) {
        statusSink.accept(message);
    }

    @Override
    public void openExternal(String uri) {
        String lower = uri.toLowerCase(java.util.Locale.ROOT).strip();
        if (!(lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("mailto:"))) {
            Fx.showError(I18n.t("link.blocked.title"), I18n.t("link.blocked.text", uri));
            return;
        }
        try {
            URI.create(uri.strip());
        } catch (IllegalArgumentException e) {
            Fx.showError(I18n.t("link.blocked.title"), I18n.t("link.invalid", uri));
            return;
        }
        if (Fx.confirmAction(I18n.t("link.open.title"), I18n.t("link.open.text", uri), I18n.t("verb.openLink"), false)) {
            PdfxApp.hostServices().showDocument(uri.strip());
        }
    }

    public boolean confirmSignedEdit() {
        if (signedEditConfirmed) {
            return true;
        }
        signedEditConfirmed = Fx.confirmAction(I18n.t("confirm.signedEdit.title"), I18n.t("confirm.signedEdit.text"),
                I18n.t("confirm.signedEdit.ok"), true);
        return signedEditConfirmed;
    }

    private boolean signedEditConfirmed;

    @Override
    public Optional<String> promptText(String title, String header, String initial, boolean multiline) {
        return Dialogs.prompt(title, header, initial, multiline);
    }

    @Override
    public Optional<SignatureCodec.Signature> signature(boolean redraw) {
        if (!redraw) {
            SignatureCodec.Signature saved = SignatureCodec.decode(AppPrefs.signature());
            if (!saved.isEmpty()) {
                return Optional.of(saved);
            }
        }
        return SignatureDialogs.draw();
    }

    @Override
    public void selectionChanged() {
        stateChanged.run();
    }

    @Override
    public void rotatePage(int pageIndex, int delta) {
        rotatePages(List.of(pageIndex), delta);
    }

    // ------------------------------------------------------------------ PageActions

    private void run(Command c) {
        Fx.then(ctx.session().execute(c), null, I18n.t("error.edit"));
    }

    @Override
    public boolean canAssemble() {
        var p = ctx.session().permissions();
        return !p.encrypted() || p.owner() || p.canAssemble();
    }

    /** True if pages may be changed; otherwise tells the user why nothing happens. */
    private boolean requireAssemble() {
        if (canAssemble()) {
            return true;
        }
        Fx.showError(I18n.t("pages.restrictedTitle"), I18n.t("pages.restricted"));
        return false;
    }

    @Override
    public void rotatePages(List<Integer> pages, int delta) {
        if (requireAssemble()) {
            run(PageService.rotate(pages, delta));
        }
    }

    @Override
    public void deletePages(List<Integer> pages) {
        if (!requireAssemble()) {
            return;
        }
        if (pages.size() >= ctx.pages().size()) {
            Fx.showError(I18n.t("pages.delete"), I18n.t("pages.deleteAll"));
            return;
        }
        if (Fx.confirmAction(I18n.t("pages.delete"), I18n.t("pages.deleteConfirm", pages.size()), I18n.t("verb.delete"), true)) {
            run(PageService.delete(pages));
        }
    }

    public void deletePagesByRange() {
        int cur = viewport.currentPageProperty().get() + 1;
        Dialogs.pageRange(I18n.t("pages.delete"), I18n.t("pages.rangePrompt", ctx.pages().size()),
                String.valueOf(cur)).ifPresent(spec -> {
                    try {
                        deletePages(PageService.parseRanges(spec, ctx.pages().size()));
                    } catch (IllegalArgumentException e) {
                        Fx.showError(I18n.t("pages.delete"), e.getMessage());
                    }
                });
    }

    @Override
    public void insertBlankPage(int index) {
        if (requireAssemble()) {
            run(PageService.insertBlank(index, null));
        }
    }

    @Override
    public void insertPagesFromFile(int index) {
        if (!requireAssemble()) {
            return;
        }
        FileChooser fc = pdfChooser(I18n.t("pages.insertFromFile"));
        File f = fc.showOpenDialog(Fx.owner());
        if (f != null) {
            AppPrefs.setLastDirectory(f.toPath().getParent());
            insertFrom(f.toPath(), null, index, false);
        }
    }

    private void insertFrom(Path file, String password, int index, boolean retry) {
        ctx.session().execute(PageService.insertFromFile(file, password, index)).whenComplete((v, err) ->
                javafx.application.Platform.runLater(() -> {
                    if (err == null) {
                        return;
                    }
                    Throwable cause = Fx.unwrap(err);
                    if (cause instanceof InvalidPasswordException) {
                        Dialogs.password(file.getFileName().toString(), retry)
                                .ifPresent(pwd -> insertFrom(file, pwd, index, true));
                    } else {
                        Fx.showError(I18n.t("pages.insertFromFile"), cause);
                    }
                }));
    }

    @Override
    public void extractPages(List<Integer> pages) {
        if (!requireAssemble()) {
            return;
        }
        FileChooser fc = pdfChooser(I18n.t("pages.extract"));
        String base = ctx.session().displayName().replaceFirst("(?i)\\.pdf$", "");
        fc.setInitialFileName(base + "-pages.pdf");
        File f = fc.showSaveDialog(Fx.owner());
        if (f == null) {
            return;
        }
        Fx.then(ctx.session().submit(Priority.EDIT, s -> {
            PageService.extract(s, pages, f);
            return null;
        }), v -> statusSink.accept(I18n.t("status.extracted", pages.size(), f.getName())), I18n.t("pages.extract"));
    }

    public void extractPagesByRange() {
        int cur = viewport.currentPageProperty().get() + 1;
        Dialogs.pageRange(I18n.t("pages.extract"), I18n.t("pages.rangePrompt", ctx.pages().size()),
                String.valueOf(cur)).ifPresent(spec -> {
                    try {
                        extractPages(PageService.parseRanges(spec, ctx.pages().size()));
                    } catch (IllegalArgumentException e) {
                        Fx.showError(I18n.t("pages.extract"), e.getMessage());
                    }
                });
    }

    @Override
    public void movePages(List<Integer> pages, int targetIndex) {
        if (!requireAssemble() || pages.isEmpty()) {
            return;
        }
        int first = new java.util.TreeSet<>(pages).first();
        int newIndex = targetIndex;
        for (int i : pages) {
            if (i < targetIndex) {
                newIndex--;
            }
        }
        int dest = Math.max(0, newIndex);
        boolean follow = viewport.currentPageProperty().get() == first;
        Fx.then(ctx.session().execute(PageService.move(pages, targetIndex)), v -> {
            if (follow) {
                viewport.goToPage(dest); // stay on the page that was moved
            }
        }, I18n.t("error.edit"));
    }

    static FileChooser pdfChooser(String title) {
        FileChooser fc = new FileChooser();
        fc.setTitle(title);
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("filter.pdf"), "*.pdf", "*.PDF"));
        fc.setInitialDirectory(AppPrefs.lastDirectory().toFile());
        return fc;
    }

    public void dispose() {
        viewport.dispose();
        ctx.dispose();
    }
}
