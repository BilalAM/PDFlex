package io.github.pdfx.app.sidebar;

import io.github.pdfx.app.Fx;
import io.github.pdfx.app.I18n;
import io.github.pdfx.app.viewer.DocumentContext;
import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.meta.DocumentService;
import javafx.geometry.Insets;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.VBox;

/** Optional content groups (layers) visibility. */
public final class LayersPanel extends BorderPane {

    private final DocumentContext ctx;
    private final VBox box = new VBox(8);

    public LayersPanel(DocumentContext ctx) {
        this.ctx = ctx;
        getStyleClass().add("sidebar-panel");
        box.setPadding(new Insets(8));
        ScrollPane sp = new ScrollPane(box);
        sp.setFitToWidth(true);
        setCenter(sp);
        ctx.addDocumentListener(c -> {
            if (c == PdfSession.Change.RELOADED) {
                reload();
            }
        });
        reload();
    }

    private void reload() {
        Fx.then(ctx.session().submit(Priority.BACKGROUND, DocumentService::layers), layers -> {
            box.getChildren().clear();
            if (layers.isEmpty()) {
                box.getChildren().add(new Label(I18n.t("layers.none")));
                return;
            }
            for (DocumentService.Layer l : layers) {
                CheckBox cb = new CheckBox(l.name());
                cb.setSelected(l.visible());
                cb.selectedProperty().addListener((o, a, b) -> Fx.then(ctx.session().submit(Priority.EDIT, s -> {
                    DocumentService.setLayerVisible(s, l, b);
                    return null;
                }), null));
                box.getChildren().add(cb);
            }
            Label note = new Label(I18n.t("layers.note"));
            note.setWrapText(true);
            note.getStyleClass().add("text-muted");
            box.getChildren().add(note);
        });
    }
}
