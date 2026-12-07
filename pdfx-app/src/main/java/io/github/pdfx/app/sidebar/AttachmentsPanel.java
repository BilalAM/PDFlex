package io.github.pdfx.app.sidebar;

import io.github.pdfx.app.AppPrefs;
import io.github.pdfx.app.Fx;
import io.github.pdfx.app.I18n;
import io.github.pdfx.app.viewer.DocumentContext;
import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.meta.DocumentService;
import java.io.File;
import javafx.collections.FXCollections;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ToolBar;
import javafx.scene.layout.BorderPane;
import javafx.stage.FileChooser;

/** Embedded files. Attachments are never opened or executed, only saved to disk on request. */
public final class AttachmentsPanel extends BorderPane {

    private final DocumentContext ctx;
    private final ListView<DocumentService.Attachment> list = new ListView<>();

    public AttachmentsPanel(DocumentContext ctx) {
        this.ctx = ctx;
        getStyleClass().add("sidebar-panel");
        list.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(DocumentService.Attachment a, boolean empty) {
                super.updateItem(a, empty);
                if (empty || a == null) {
                    setText(null);
                } else {
                    String size = a.size() >= 0 ? DocumentService.humanSize(a.size()) : "";
                    String where = a.pageIndex() >= 0 ? I18n.t("attachments.onPage", ctx.pageName(a.pageIndex())) : "";
                    setText(a.name() + "\n" + size + " " + where);
                }
            }
        });
        list.setPlaceholder(new Label(I18n.t("attachments.none")));
        Button save = new Button(I18n.t("attachments.save"));
        save.disableProperty().bind(list.getSelectionModel().selectedItemProperty().isNull());
        save.setOnAction(e -> saveSelected());
        list.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                saveSelected();
            }
        });
        setTop(new ToolBar(save));
        setCenter(list);
        ctx.addDocumentListener(c -> {
            if (c == PdfSession.Change.RELOADED || c == PdfSession.Change.PAGES) {
                reload();
            }
        });
        reload();
    }

    private void reload() {
        Fx.then(ctx.session().submit(Priority.BACKGROUND, DocumentService::attachments),
                items -> list.setItems(FXCollections.observableArrayList(items)));
    }

    private void saveSelected() {
        DocumentService.Attachment a = list.getSelectionModel().getSelectedItem();
        if (a == null) {
            return;
        }
        FileChooser fc = new FileChooser();
        fc.setInitialDirectory(AppPrefs.lastDirectory().toFile());
        fc.setInitialFileName(new File(a.name()).getName());
        File f = fc.showSaveDialog(Fx.owner());
        if (f != null) {
            Fx.then(ctx.session().submit(Priority.EDIT, s -> {
                DocumentService.saveAttachment(a, f.toPath());
                return null;
            }), v -> Fx.info(I18n.t("attachments.saved"), f.getAbsolutePath()));
        }
    }
}
