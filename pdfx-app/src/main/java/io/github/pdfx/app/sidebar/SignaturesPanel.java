package io.github.pdfx.app.sidebar;

import io.github.pdfx.app.Fx;
import io.github.pdfx.app.I18n;
import io.github.pdfx.app.Icons;
import io.github.pdfx.app.viewer.DocumentContext;
import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.sign.SignatureService;
import java.text.DateFormat;
import java.util.List;
import java.util.function.Consumer;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToolBar;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.VBox;

/** Lists digital signatures and their validation status. */
public final class SignaturesPanel extends BorderPane {

    private final DocumentContext ctx;
    private final VBox box = new VBox(10);
    private final Consumer<List<SignatureService.SignatureInfo>> onResult;

    public SignaturesPanel(DocumentContext ctx, Consumer<List<SignatureService.SignatureInfo>> onResult) {
        this.ctx = ctx;
        this.onResult = onResult;
        getStyleClass().add("sidebar-panel");
        box.setPadding(new Insets(8));
        Button validate = new Button(I18n.t("signatures.validate"), Icons.icon(Icons.SIGNED));
        validate.setOnAction(e -> validate());
        setTop(new ToolBar(validate));
        ScrollPane sp = new ScrollPane(box);
        sp.setFitToWidth(true);
        setCenter(sp);
        ctx.addDocumentListener(c -> {
            if (c == PdfSession.Change.RELOADED || c == PdfSession.Change.SAVED) {
                validate();
            }
        });
        validate();
    }

    public void validate() {
        Fx.then(ctx.session().submit(Priority.BACKGROUND, SignatureService::verify), infos -> {
            box.getChildren().clear();
            if (infos.isEmpty()) {
                box.getChildren().add(new Label(I18n.t("signatures.none")));
            }
            DateFormat df = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT);
            for (SignatureService.SignatureInfo i : infos) {
                var level = i.level();
            boolean ok = level == SignatureService.SignatureInfo.Level.GOOD;
                Label name = new Label(i.signerName() == null ? "?" : i.signerName(),
                        Icons.icon(ok ? Icons.VALID : Icons.WARNING, 16));
                name.getStyleClass().add(ok ? "success" : level == SignatureService.SignatureInfo.Level.BAD ? "danger" : "warning");
                name.setStyle("-fx-font-weight: bold;");
                Label msg = new Label(i.message());
                msg.setWrapText(true);
                VBox entry = new VBox(3, name, msg);
                if (i.signDate() != null) {
                    entry.getChildren().add(new Label(df.format(i.signDate().getTime())));
                }
                box.getChildren().add(entry);
            }
            onResult.accept(infos);
        });
    }
}
