package io.github.pdfx.app.sidebar;

import io.github.pdfx.app.Fx;
import io.github.pdfx.app.I18n;
import io.github.pdfx.app.tools.ToolController;
import io.github.pdfx.app.tools.ToolSettings;
import io.github.pdfx.app.viewer.DocumentContext;
import io.github.pdfx.app.viewer.PdfViewport;
import io.github.pdfx.core.annot.AnnotationInfo;
import io.github.pdfx.core.annot.AnnotationService;
import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import java.util.ArrayList;
import java.util.List;
import javafx.animation.PauseTransition;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;
import javafx.util.Duration;

/** List of all comments/annotations in the document. */
public final class CommentsPanel extends BorderPane {

    private final DocumentContext ctx;
    private final PdfViewport viewport;
    private final ToolController tools;
    private final ObservableList<AnnotationInfo> all = FXCollections.observableArrayList();
    private final FilteredList<AnnotationInfo> filtered = new FilteredList<>(all, a -> true);
    private final ListView<AnnotationInfo> list = new ListView<>(filtered);
    private final Label summary = new Label();
    private final TextField filter = new TextField();
    private final javafx.scene.control.ComboBox<String> type = new javafx.scene.control.ComboBox<>();
    private final javafx.scene.control.ComboBox<String> author = new javafx.scene.control.ComboBox<>();
    private final javafx.scene.control.ComboBox<String> sort = new javafx.scene.control.ComboBox<>();
    private final PauseTransition debounce = new PauseTransition(Duration.millis(400));
    private boolean active;
    private boolean stale = true;
    private boolean syncing;

    public CommentsPanel(DocumentContext ctx, PdfViewport viewport, ToolController tools) {
        this.ctx = ctx;
        this.viewport = viewport;
        this.tools = tools;
        getStyleClass().add("sidebar-panel");
        filter.setPromptText(I18n.t("comments.filter"));
        filter.textProperty().addListener((o, a, b) -> applyFilter());
        type.setPromptText(I18n.t("comments.allTypes"));
        author.setPromptText(I18n.t("comments.allAuthors"));
        sort.getItems().addAll(I18n.t("comments.sort.page"), I18n.t("comments.sort.author"),
                I18n.t("comments.sort.type"), I18n.t("comments.sort.date"));
        sort.getSelectionModel().select(0);
        for (javafx.scene.control.ComboBox<String> c : List.of(type, author, sort)) {
            c.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(c, javafx.scene.layout.Priority.ALWAYS);
            c.setOnAction(e -> applyFilter());
        }
        javafx.scene.control.Button export = new javafx.scene.control.Button(null,
                io.github.pdfx.app.Icons.icon(io.github.pdfx.app.Icons.EXPORT, 16));
        export.getStyleClass().add("flat");
        export.setTooltip(new javafx.scene.control.Tooltip(I18n.t("comments.export")));
        export.setOnAction(e -> exportSummary());
        summary.getStyleClass().add("text-muted");
        HBox filters = new HBox(4, type, author);
        HBox sortRow = new HBox(4, sort, export);
        VBox top = new VBox(6, filter, filters, sortRow, summary);
        top.setPadding(new javafx.geometry.Insets(6));
        setTop(top);
        list.setCellFactory(lv -> new CommentCell());
        list.setOnMouseClicked(e -> {
            AnnotationInfo a = list.getSelectionModel().getSelectedItem();
            if (a != null && e.getClickCount() == 2) {
                tools.editComment(a);
            }
        });
        // choosing a comment in the list (mouse or arrow keys) shows it selected on its page
        list.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> {
            if (b != null && !syncing) {
                viewport.reveal(b.pageIndex(), b.rect());
                syncing = true;
                try {
                    tools.showSelectedAnnotation(b);
                } finally {
                    syncing = false;
                }
            }
        });
        // and a comment selected on the page is selected in the list
        tools.selectedAnnotationProperty().addListener((o, a, b) -> {
            if (syncing || b == null) {
                return;
            }
            for (AnnotationInfo x : list.getItems()) {
                if (x.annotation().getCOSObject() == b.annotation().getCOSObject()) {
                    syncing = true;
                    try {
                        list.getSelectionModel().select(x);
                        list.scrollTo(x);
                    } finally {
                        syncing = false;
                    }
                    break;
                }
            }
        });
        list.setOnKeyPressed(e -> {
            AnnotationInfo a = list.getSelectionModel().getSelectedItem();
            if (a == null) {
                return;
            }
            if ((e.getCode() == javafx.scene.input.KeyCode.DELETE || e.getCode() == javafx.scene.input.KeyCode.BACK_SPACE)
                    && !a.locked() && ctx.session().permissions().canAnnotate()) {
                Fx.then(ctx.session().execute(AnnotationService.delete(a)), null);
                e.consume();
            } else if (e.getCode() == javafx.scene.input.KeyCode.ENTER) {
                tools.editComment(a);
                e.consume();
            }
        });
        MenuItem edit = new MenuItem(I18n.t("ctx.editComment"));
        edit.setOnAction(e -> {
            AnnotationInfo a = list.getSelectionModel().getSelectedItem();
            if (a != null) {
                tools.editComment(a);
            }
        });
        MenuItem reply = new MenuItem(I18n.t("ctx.reply"));
        reply.setOnAction(e -> {
            AnnotationInfo a = list.getSelectionModel().getSelectedItem();
            if (a != null) {
                tools.replyTo(a);
            }
        });
        MenuItem del = new MenuItem(I18n.t("ctx.delete"));
        del.setOnAction(e -> {
            AnnotationInfo a = list.getSelectionModel().getSelectedItem();
            if (a != null && !a.locked() && ctx.session().permissions().canAnnotate()) {
                Fx.then(ctx.session().execute(AnnotationService.delete(a)), null);
            }
        });
        list.setContextMenu(new ContextMenu(reply, edit, del));
        setCenter(list);
        debounce.setOnFinished(e -> reload());
        ctx.addPageListener((p, what) -> {
            if (what == DocumentContext.What.RENDER || what == DocumentContext.What.STRUCTURE) {
                stale = true;
                if (active) {
                    debounce.playFromStart();
                }
            }
        });
        ctx.addDocumentListener(c -> {
            if (c == PdfSession.Change.RELOADED) {
                stale = true;
                if (active) {
                    debounce.playFromStart();
                }
            }
        });
    }

    /** Loads lazily: only while the panel is visible. */
    public void setActive(boolean active) {
        this.active = active;
        if (active && stale) {
            reload();
        }
    }

    private static boolean contains(String s, String q) {
        return s != null && s.toLowerCase(java.util.Locale.ROOT).contains(q);
    }

    private void reload() {
        stale = false;
        int count = ctx.pages().size();
        summary.setText(I18n.t("comments.loading"));
        Fx.then(ctx.session().submit(Priority.BACKGROUND, s -> {
            List<AnnotationInfo> out = new ArrayList<>();
            for (int i = 0; i < count && i < s.pageCount(); i++) {
                out.addAll(AnnotationService.list(s, i));
            }
            return out;
        }), items -> {
            loaded = items;
            // filter choices from what the document contains
            java.util.TreeSet<String> types = new java.util.TreeSet<>();
            java.util.TreeSet<String> authors = new java.util.TreeSet<>();
            for (AnnotationInfo a : items) {
                types.add(a.displayType());
                if (a.author() != null && !a.author().isBlank()) {
                    authors.add(a.author());
                }
            }
            String t = type.getValue();
            String au = author.getValue();
            type.getItems().setAll(I18n.t("comments.allTypes"));
            type.getItems().addAll(types);
            author.getItems().setAll(I18n.t("comments.allAuthors"));
            author.getItems().addAll(authors);
            type.setValue(t != null && type.getItems().contains(t) ? t : type.getItems().get(0));
            author.setValue(au != null && author.getItems().contains(au) ? au : author.getItems().get(0));
            applyFilter();
        });
    }

    private List<AnnotationInfo> loaded = List.of();

    /** Text, type and author filters plus the sort order (replies stay with their comment). */
    private void applyFilter() {
        String q = filter.getText() == null ? "" : filter.getText().strip().toLowerCase(java.util.Locale.ROOT);
        String t = type.getSelectionModel().getSelectedIndex() <= 0 ? null : type.getValue();
        String au = author.getSelectionModel().getSelectedIndex() <= 0 ? null : author.getValue();
        List<AnnotationInfo> items = new ArrayList<>(loaded);
        java.util.Comparator<AnnotationInfo> order = switch (sort.getSelectionModel().getSelectedIndex()) {
            case 1 -> java.util.Comparator.comparing(a -> a.author() == null ? "" : a.author());
            case 2 -> java.util.Comparator.comparing(AnnotationInfo::displayType);
            case 3 -> java.util.Comparator.comparingLong((AnnotationInfo a) -> time(a.modified())).reversed();
            default -> java.util.Comparator.comparingInt(AnnotationInfo::pageIndex);
        };
        items.sort(order.thenComparingInt(AnnotationInfo::pageIndex));
        // keep the place in the list: the selected comment stays selected after the list is refreshed
        AnnotationInfo before = list.getSelectionModel().getSelectedItem();
        all.setAll(threaded(items));
        // a thread is shown when its comment or one of its replies matches; replies never stand alone
        java.util.Map<Object, AnnotationInfo> byObject = new java.util.IdentityHashMap<>();
        for (AnnotationInfo x : loaded) {
            byObject.put(x.annotation().getCOSObject(), x);
        }
        java.util.Set<Object> shownRoots = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (AnnotationInfo x : loaded) {
            boolean match = (q.isEmpty() || contains(x.contents(), q) || contains(x.author(), q)
                    || contains(x.displayType(), q)) && (au == null || au.equals(x.author()));
            AnnotationInfo root = rootOf(x, byObject);
            boolean typeOk = t == null || t.equals(root.displayType());
            if (match && typeOk) {
                shownRoots.add(root.annotation().getCOSObject());
            }
        }
        filtered.setPredicate(x -> shownRoots.contains(rootOf(x, byObject).annotation().getCOSObject()));
        if (before != null) {
            for (AnnotationInfo x : filtered) {
                if (x.annotation().getCOSObject() == before.annotation().getCOSObject()) {
                    syncing = true;
                    try {
                        list.getSelectionModel().select(x);
                    } finally {
                        syncing = false;
                    }
                    break;
                }
            }
        }
        summary.setText(I18n.t("comments.shown", filtered.size(), loaded.size()));
    }

    /** Writes the shown comments as a readable text file (Acrobat: Summarize Comments). */
    private void exportSummary() {
        javafx.stage.FileChooser fc = new javafx.stage.FileChooser();
        fc.setTitle(I18n.t("comments.export"));
        fc.setInitialFileName(ctx.session().displayName().replaceFirst("(?i)\\.pdf$", "") + "-comments.txt");
        java.io.File f = fc.showSaveDialog(getScene().getWindow());
        if (f == null) {
            return;
        }
        StringBuilder sb = new StringBuilder(I18n.t("comments.exportTitle", ctx.session().displayName()))
                .append("\n\n");
        for (AnnotationInfo a : filtered) {
            sb.append(a.isReply() ? "    ↳ " : "").append(I18n.t("comments.exportLine", pageLabel(a.pageIndex()),
                    a.isReply() ? I18n.t("comments.reply") : a.displayType(), a.author() == null ? "" : a.author(),
                    date(a.modified()))).append('\n');
            if (a.contents() != null && !a.contents().isBlank()) {
                for (String line : a.contents().strip().split("\\R")) {
                    sb.append(a.isReply() ? "      " : "  ").append(line).append('\n');
                }
            }
            sb.append('\n');
        }
        try {
            java.nio.file.Files.writeString(f.toPath(), sb.toString());
        } catch (java.io.IOException ex) {
            Fx.showError(I18n.t("comments.export"), ex);
        }
    }

    private static AnnotationInfo rootOf(AnnotationInfo a, java.util.Map<Object, AnnotationInfo> byObject) {
        AnnotationInfo cur = a;
        for (int i = 0; i < 20 && cur.isReply() && byObject.get(cur.replyTo()) != null; i++) {
            cur = byObject.get(cur.replyTo());
        }
        return cur;
    }

    /** A PDF date ("D:20261203104008+01'00'") as milliseconds, 0 if none. */
    static long time(String pdfDate) {
        java.util.Calendar c = pdfDate == null ? null : org.apache.pdfbox.util.DateConverter.toCalendar(pdfDate);
        return c == null ? 0 : c.getTimeInMillis();
    }

    /** A PDF date for people ("3 Dec 2026, 10:40"), empty if none. */
    static String date(String pdfDate) {
        long t = time(pdfDate);
        return t == 0 ? "" : java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM,
                java.text.DateFormat.SHORT).format(new java.util.Date(t));
    }

    private String pageLabel(int index) {
        var pages = ctx.pages();
        if (index >= 0 && index < pages.size() && pages.get(index).label() != null
                && !pages.get(index).label().equals(String.valueOf(index + 1))) {
            return pages.get(index).label() + " (" + (index + 1) + ")";
        }
        return String.valueOf(index + 1);
    }

    /** Orders comments so that each reply follows its parent (depth-first). */
    static List<AnnotationInfo> threaded(List<AnnotationInfo> items) {
        List<AnnotationInfo> out = new ArrayList<>();
        java.util.Map<Object, List<AnnotationInfo>> children = new java.util.IdentityHashMap<>();
        java.util.Set<Object> present = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (AnnotationInfo a : items) {
            present.add(a.annotation().getCOSObject());
        }
        for (AnnotationInfo a : items) {
            if (a.isReply() && present.contains(a.replyTo())) {
                children.computeIfAbsent(a.replyTo(), k -> new ArrayList<>()).add(a);
            }
        }
        for (AnnotationInfo a : items) {
            if (!a.isReply() || !present.contains(a.replyTo())) {
                addWithReplies(a, children, out, 0);
            }
        }
        return out;
    }

    private static void addWithReplies(AnnotationInfo a, java.util.Map<Object, List<AnnotationInfo>> children,
                                       List<AnnotationInfo> out, int depth) {
        if (depth > 20) {
            return;
        }
        out.add(a);
        for (AnnotationInfo r : children.getOrDefault(a.annotation().getCOSObject(), List.of())) {
            addWithReplies(r, children, out, depth + 1);
        }
    }

    private final class CommentCell extends ListCell<AnnotationInfo> {
        @Override
        protected void updateItem(AnnotationInfo a, boolean empty) {
            super.updateItem(a, empty);
            if (empty || a == null) {
                setGraphic(null);
                setText(null);
                return;
            }
            Rectangle swatch = new Rectangle(10, 10, ToolSettings.color(a.color()));
            Label type = new Label(a.isReply() ? I18n.t("comments.reply") : a.displayType());
            type.setStyle("-fx-font-weight: bold;");
            String when = date(a.modified());
            Label meta = new Label(I18n.t("comments.meta", pageLabel(a.pageIndex()), a.author() == null ? "" : a.author())
                    + (when.isEmpty() ? "" : " · " + when));
            meta.getStyleClass().add("text-muted");
            VBox box = new VBox(2, new HBox(6, swatch, type), meta);
            if (a.contents() != null && !a.contents().isBlank()) {
                Label text = new Label(a.contents().strip());
                text.setWrapText(true);
                text.setMaxWidth(220);
                text.setMaxHeight(a == list.getSelectionModel().getSelectedItem() ? Double.MAX_VALUE : 60);
                box.getChildren().add(text);
            }
            if (a.isReply()) {
                box.setPadding(new javafx.geometry.Insets(0, 0, 0, 18));
                box.getStyleClass().add("comment-reply");
            }
            setGraphic(box);
            setText(null);
        }
    }
}
