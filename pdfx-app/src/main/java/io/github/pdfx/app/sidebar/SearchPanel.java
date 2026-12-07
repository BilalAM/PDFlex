package io.github.pdfx.app.sidebar;

import io.github.pdfx.app.I18n;
import io.github.pdfx.app.viewer.DocumentContext;
import io.github.pdfx.app.viewer.PdfViewport;
import io.github.pdfx.core.text.SearchService;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/** Advanced search: full result list with context. Shares the model with the find bar. */
public final class SearchPanel extends BorderPane {

    private final DocumentContext ctx;
    private final PdfViewport viewport;
    private final TextField query = new TextField();
    private final CheckBox matchCase = new CheckBox(I18n.t("search.matchCase"));
    private final CheckBox wholeWords = new CheckBox(I18n.t("search.wholeWords"));
    private final CheckBox diacritics = new CheckBox(I18n.t("search.diacritics"));

    public SearchPanel(DocumentContext ctx, PdfViewport viewport) {
        this.ctx = ctx;
        this.viewport = viewport;
        getStyleClass().add("sidebar-panel");
        query.setPromptText(I18n.t("search.prompt"));
        query.setOnAction(e -> run());
        diacritics.setSelected(true);
        Button go = new Button(I18n.t("search.go"));
        go.setOnAction(e -> run());
        HBox row = new HBox(6, query, go);
        HBox.setHgrow(query, Priority.ALWAYS);
        Label status = new Label();
        status.textProperty().bind(ctx.search().statusProperty());
        status.getStyleClass().add("text-muted");
        setTop(new VBox(6, row, new VBox(4, matchCase, wholeWords, diacritics), status));
        ListView<SearchService.Hit> list = new ListView<>(ctx.search().hits());
        list.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(SearchService.Hit h, boolean empty) {
                super.updateItem(h, empty);
                setText(empty || h == null ? null : I18n.t("search.resultPage", ctx.pageName(h.pageIndex())) + "  " + h.context());
                setWrapText(true);
                setPrefWidth(0);
            }
        });
        list.setOnMouseClicked(e -> {
            SearchService.Hit h = list.getSelectionModel().getSelectedItem();
            if (h != null) {
                ctx.search().select(h);
                reveal(h);
            }
        });
        setCenter(list);
    }

    public void focusQuery(String initial) {
        if (initial != null && !initial.isBlank()) {
            query.setText(initial);
        }
        Platform.runLater(query::requestFocus);
    }

    private void run() {
        SearchService.Options o = new SearchService.Options(matchCase.isSelected(), wholeWords.isSelected(),
                diacritics.isSelected());
        ctx.search().search(query.getText(), o, viewport.currentPageProperty().get(), this::reveal);
    }

    private void reveal(SearchService.Hit h) {
        var text = ctx.text(h.pageIndex());
        if (text != null) {
            viewport.reveal(h.pageIndex(), text.glyphs().get(h.firstGlyph()).bounds());
        } else {
            ctx.withText(h.pageIndex(), t -> viewport.reveal(h.pageIndex(), t.glyphs().get(h.firstGlyph()).bounds()));
        }
    }
}
