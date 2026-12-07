package io.github.pdfx.app;

import io.github.pdfx.app.viewer.DocumentContext;
import io.github.pdfx.app.viewer.PdfViewport;
import io.github.pdfx.core.text.SearchService;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;

/** Incremental find bar (Ctrl/Cmd+F). */
public final class FindBar extends HBox {

    private final DocumentContext ctx;
    private final PdfViewport viewport;
    private final TextField field = new TextField();
    private final ToggleButton matchCase = new ToggleButton("Aa");
    private final ToggleButton wholeWords = new ToggleButton("“ab”");

    public FindBar(DocumentContext ctx, PdfViewport viewport) {
        this.ctx = ctx;
        this.viewport = viewport;
        getStyleClass().add("find-bar");
        setAlignment(Pos.CENTER_LEFT);
        setSpacing(6);
        field.setPromptText(I18n.t("search.prompt"));
        field.setPrefColumnCount(24);
        matchCase.setTooltip(new Tooltip(I18n.t("search.matchCase")));
        wholeWords.setTooltip(new Tooltip(I18n.t("search.wholeWords")));
        Button prev = new Button(null, Icons.icon(Icons.PREV));
        prev.setTooltip(new Tooltip(I18n.t("search.previous")));
        prev.setOnAction(e -> step(false));
        Button next = new Button(null, Icons.icon(Icons.NEXT));
        next.setTooltip(new Tooltip(I18n.t("search.next")));
        next.setOnAction(e -> step(true));
        Label status = new Label();
        status.textProperty().bind(ctx.search().statusProperty());
        status.getStyleClass().add("text-muted");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Button close = new Button(null, Icons.icon(Icons.CLOSE));
        close.setTooltip(new Tooltip(I18n.t("button.close")));
        close.setOnAction(e -> hide());
        for (Button b : new Button[] {prev, next, close}) {
            b.getStyleClass().add("flat");
        }
        getChildren().addAll(Icons.icon(Icons.FIND), field, prev, next, matchCase, wholeWords, status, spacer, close);
        field.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) {
                step(!e.isShiftDown());
                e.consume();
            } else if (e.getCode() == KeyCode.ESCAPE) {
                hide();
                e.consume();
            }
        });
        // search as you type (debounced so that each keystroke does not restart a document-wide search)
        javafx.animation.PauseTransition typing = new javafx.animation.PauseTransition(javafx.util.Duration.millis(280));
        typing.setOnFinished(e -> {
            if (field.getText().strip().length() >= 2) {
                restart();
            } else if (field.getText().isBlank()) {
                ctx.search().clear();
            }
        });
        field.textProperty().addListener((o, a, b) -> {
            if (isVisible()) {
                typing.playFromStart();
            }
        });
        matchCase.selectedProperty().addListener((o, a, b) -> restart());
        wholeWords.selectedProperty().addListener((o, a, b) -> restart());
        setVisible(false);
        setManaged(false);
    }

    public void show(String initial) {
        setVisible(true);
        setManaged(true);
        if (initial != null && !initial.isBlank() && !initial.contains("\n")) {
            field.setText(initial.strip());
        }
        Platform.runLater(() -> {
            field.requestFocus();
            field.selectAll();
        });
    }

    public void hide() {
        setVisible(false);
        setManaged(false);
        ctx.search().clear();
        viewport.scrollPane().requestFocus();
    }

    private SearchService.Options options() {
        return new SearchService.Options(matchCase.isSelected(), wholeWords.isSelected(), true);
    }

    private void restart() {
        if (!field.getText().isBlank()) {
            ctx.search().search(field.getText(), options(), viewport.currentPageProperty().get(), this::reveal);
        }
    }

    /** Starts a search for a new query, or moves to the next/previous hit of the current one. */
    public void step(boolean forward) {
        String q = field.getText();
        if (q.isBlank()) {
            return;
        }
        if (!ctx.search().isSame(q.strip(), options())) {
            ctx.search().search(q, options(), viewport.currentPageProperty().get(), this::reveal);
            return;
        }
        SearchService.Hit h = ctx.search().step(forward);
        if (h != null) {
            reveal(h);
        }
    }

    private void reveal(SearchService.Hit h) {
        ctx.withText(h.pageIndex(), t -> viewport.reveal(h.pageIndex(), t.glyphs().get(h.firstGlyph()).bounds()));
    }
}
