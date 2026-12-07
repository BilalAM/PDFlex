package io.github.pdfx.app.dialogs;

import io.github.pdfx.app.AppPrefs;
import io.github.pdfx.app.Fx;
import io.github.pdfx.app.I18n;
import io.github.pdfx.app.Icons;
import io.github.pdfx.app.tools.SignatureCodec;
import io.github.pdfx.core.sign.SignatureService;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;
import javafx.stage.FileChooser;

/** Fill &amp; Sign drawing pad and digital signature dialogs. */
public final class SignatureDialogs {

    private SignatureDialogs() {
    }

    /** Lets the user draw a signature; returns it normalized. */
    public static Optional<SignatureCodec.Signature> draw() {
        Dialog<SignatureCodec.Signature> d = new Dialog<>();
        d.initOwner(Fx.owner());
        d.setTitle(I18n.t("dialog.sigdraw.title"));
        d.setHeaderText(I18n.t("dialog.sigdraw.header"));
        Canvas canvas = new Canvas(520, 180);
        GraphicsContext g = canvas.getGraphicsContext2D();
        List<double[]> strokes = new ArrayList<>();
        List<Double> current = new ArrayList<>();
        Runnable clear = () -> {
            g.setFill(Color.WHITE);
            g.fillRect(0, 0, canvas.getWidth(), canvas.getHeight());
            g.setStroke(Color.LIGHTGRAY);
            g.setLineWidth(1);
            g.strokeLine(20, canvas.getHeight() - 40, canvas.getWidth() - 20, canvas.getHeight() - 40);
            strokes.clear();
        };
        clear.run();
        canvas.setOnMousePressed(e -> {
            current.clear();
            current.add(e.getX());
            current.add(e.getY());
            g.setStroke(Color.web("#0d1b52"));
            g.setLineWidth(2.4);
            g.setLineCap(StrokeLineCap.ROUND);
            g.setLineJoin(StrokeLineJoin.ROUND);
            g.beginPath();
            g.moveTo(e.getX(), e.getY());
        });
        canvas.setOnMouseDragged(e -> {
            current.add(e.getX());
            current.add(e.getY());
            g.lineTo(e.getX(), e.getY());
            g.stroke();
        });
        canvas.setOnMouseReleased(e -> {
            if (current.size() >= 4) {
                double[] s = new double[current.size()];
                for (int i = 0; i < s.length; i++) {
                    s[i] = current.get(i);
                }
                strokes.add(s);
            }
            current.clear();
        });
        Button clearButton = new Button(I18n.t("button.clear"));
        clearButton.setOnAction(e -> clear.run());
        StackPane frame = new StackPane(canvas);
        frame.getStyleClass().add("signature-pad");
        VBox box = new VBox(8, frame, new HBox(clearButton));
        d.getDialogPane().setContent(box);
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        d.setResultConverter(b -> b == ButtonType.OK && !strokes.isEmpty() ? SignatureCodec.normalize(strokes) : null);
        Optional<SignatureCodec.Signature> r = d.showAndWait();
        r.ifPresent(sig -> AppPrefs.setSignature(SignatureCodec.encode(sig)));
        return r;
    }

    /**
     * @param placement an empty signature field's name, {@link #PLACE_PAGE} (a box at the bottom of the current
     *                  page) or {@link #PLACE_INVISIBLE}
     */
    public record SignRequest(Path keystore, char[] password, String reason, String location, String contact,
                              String placement) {
    }

    public static final String PLACE_PAGE = "\u0000page";
    public static final String PLACE_INVISIBLE = "\u0000none";

    /** Collects what is needed to apply a digital signature. */
    public static Optional<SignRequest> sign() {
        return sign(java.util.List.of());
    }

    /** @param emptyFields signature fields that can be signed (shown first, as in Acrobat) */
    public static Optional<SignRequest> sign(java.util.List<String> emptyFields) {
        Dialog<SignRequest> d = new Dialog<>();
        d.initOwner(Fx.owner());
        d.setTitle(I18n.t("dialog.sign.title"));
        d.setHeaderText(I18n.t("dialog.sign.header"));
        GridPane g = new GridPane();
        g.setHgap(10);
        g.setVgap(8);
        g.setPadding(new Insets(10, 4, 4, 4));
        TextField file = new TextField();
        file.setPrefColumnCount(30);
        Button browse = new Button(I18n.t("button.browse"));
        browse.setOnAction(e -> {
            FileChooser fc = new FileChooser();
            fc.setTitle(I18n.t("dialog.sign.chooseId"));
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("PKCS#12 (*.p12, *.pfx)", "*.p12", "*.pfx"));
            Path dir = idsDirectory();
            if (Files.isDirectory(dir)) {
                fc.setInitialDirectory(dir.toFile());
            }
            File f = fc.showOpenDialog(Fx.owner());
            if (f != null) {
                file.setText(f.getAbsolutePath());
            }
        });
        Button create = new Button(I18n.t("dialog.sign.createId"), Icons.icon(Icons.CERTIFICATE));
        create.setOnAction(e -> createId().ifPresent(p -> file.setText(p.toString())));
        PasswordField pwd = new PasswordField();
        TextField reason = new TextField();
        TextField location = new TextField();
        TextField contact = new TextField();
        Label error = new Label();
        error.getStyleClass().add("danger");
        // where the signature is shown
        javafx.scene.control.ComboBox<String> place = new javafx.scene.control.ComboBox<>();
        for (String f : emptyFields) {
            place.getItems().add(f);
        }
        place.getItems().addAll(PLACE_PAGE, PLACE_INVISIBLE);
        place.setConverter(new javafx.util.StringConverter<>() {
            @Override
            public String toString(String v) {
                return v == null ? "" : v.equals(PLACE_PAGE) ? I18n.t("dialog.sign.placePage")
                        : v.equals(PLACE_INVISIBLE) ? I18n.t("dialog.sign.placeNone")
                        : I18n.t("dialog.sign.placeField", v);
            }

            @Override
            public String fromString(String s) {
                return s;
            }
        });
        place.getSelectionModel().select(0);
        place.setMaxWidth(Double.MAX_VALUE);
        int r = 0;
        g.addRow(r++, new Label(I18n.t("dialog.sign.id")), new HBox(6, file, browse));
        g.add(create, 1, r++);
        g.addRow(r++, new Label(I18n.t("dialog.sign.password")), pwd);
        g.addRow(r++, new Label(I18n.t("dialog.sign.reason")), reason);
        g.addRow(r++, new Label(I18n.t("dialog.sign.location")), location);
        g.addRow(r++, new Label(I18n.t("dialog.sign.contact")), contact);
        g.addRow(r++, new Label(I18n.t("dialog.sign.place")), place);
        g.add(error, 0, r, 2, 1);
        d.getDialogPane().setContent(g);
        ButtonType signButton = new ButtonType(I18n.t("dialog.sign.ok"), javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
        d.getDialogPane().getButtonTypes().addAll(signButton, ButtonType.CANCEL);
        Node ok = d.getDialogPane().lookupButton(signButton);
        ok.addEventFilter(javafx.event.ActionEvent.ACTION, e -> {
            Path p = file.getText().isBlank() ? null : Path.of(file.getText().strip());
            if (p == null || !Files.isRegularFile(p)) {
                error.setText(I18n.t("dialog.sign.noId"));
                e.consume();
                return;
            }
            try {
                SignatureService.loadPkcs12(p, pwd.getText().toCharArray());
            } catch (Exception ex) {
                error.setText(I18n.t("dialog.sign.badId", ex.getMessage()));
                e.consume();
            }
        });
        d.setResultConverter(b -> b != signButton ? null : new SignRequest(Path.of(file.getText().strip()),
                pwd.getText().toCharArray(), reason.getText(), location.getText(), contact.getText(),
                place.getValue()));
        return d.showAndWait();
    }

    public static Path idsDirectory() {
        return Path.of(System.getProperty("user.home"), ".pdfx", "ids");
    }

    /** Creates a self-signed digital ID; returns the .p12 path. */
    public static Optional<Path> createId() {
        Dialog<Path> d = new Dialog<>();
        d.initOwner(Fx.owner());
        d.setTitle(I18n.t("dialog.createId.title"));
        d.setHeaderText(I18n.t("dialog.createId.header"));
        GridPane g = new GridPane();
        g.setHgap(10);
        g.setVgap(8);
        TextField name = new TextField(AppPrefs.author());
        TextField email = new TextField();
        PasswordField p1 = new PasswordField();
        PasswordField p2 = new PasswordField();
        Label error = new Label();
        error.getStyleClass().add("danger");
        g.addRow(0, new Label(I18n.t("dialog.createId.name")), name);
        g.addRow(1, new Label(I18n.t("dialog.createId.email")), email);
        g.addRow(2, new Label(I18n.t("dialog.createId.password")), p1);
        g.addRow(3, new Label(I18n.t("dialog.protect.confirm")), p2);
        g.add(error, 0, 4, 2, 1);
        d.getDialogPane().setContent(g);
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        Node ok = d.getDialogPane().lookupButton(ButtonType.OK);
        ok.addEventFilter(javafx.event.ActionEvent.ACTION, e -> {
            if (name.getText().isBlank()) {
                error.setText(I18n.t("dialog.createId.nameRequired"));
                e.consume();
            } else if (p1.getText().length() < 6 || !p1.getText().equals(p2.getText())) {
                error.setText(I18n.t("dialog.createId.passwordRule"));
                e.consume();
            }
        });
        d.setResultConverter(b -> {
            if (b != ButtonType.OK) {
                return null;
            }
            try {
                Path dir = idsDirectory();
                Files.createDirectories(dir);
                String safe = name.getText().strip().replaceAll("[^A-Za-z0-9._-]+", "_");
                Path target = dir.resolve(safe + ".p12");
                int n = 2;
                while (Files.exists(target)) {
                    target = dir.resolve(safe + "-" + n++ + ".p12");
                }
                SignatureService.createSelfSigned(name.getText().strip(), email.getText().strip(), target,
                        p1.getText().toCharArray());
                return target;
            } catch (Exception ex) {
                Fx.showError(I18n.t("dialog.createId.failed"), ex);
                return null;
            }
        });
        return d.showAndWait();
    }

    public static void showValidation(List<SignatureService.SignatureInfo> infos) {
        if (infos.isEmpty()) {
            Fx.info(I18n.t("dialog.validate.title"), I18n.t("dialog.validate.none"));
            return;
        }
        Dialog<Void> d = new Dialog<>();
        d.initOwner(Fx.owner());
        d.setTitle(I18n.t("dialog.validate.title"));
        d.setHeaderText(I18n.t("dialog.validate.header", infos.size()));
        VBox box = new VBox(12);
        DateFormat df = DateFormat.getDateTimeInstance();
        for (SignatureService.SignatureInfo i : infos) {
            var level = i.level();
            boolean ok = level == SignatureService.SignatureInfo.Level.GOOD;
            Label title = new Label(i.signerName() == null ? "?" : i.signerName(),
                    Icons.icon(ok ? Icons.VALID : Icons.WARNING, 18));
            title.getStyleClass().add(ok ? "success" : level == SignatureService.SignatureInfo.Level.BAD ? "danger" : "warning");
            title.setStyle("-fx-font-weight: bold;");
            Label msg = new Label(i.message());
            msg.setWrapText(true);
            msg.setMaxWidth(520);
            VBox entry = new VBox(4, title, msg);
            if (i.signDate() != null) {
                entry.getChildren().add(new Label(I18n.t("dialog.validate.date", df.format(i.signDate().getTime()))));
            }
            if (i.reason() != null && !i.reason().isBlank()) {
                entry.getChildren().add(new Label(I18n.t("dialog.validate.reason", i.reason())));
            }
            if (i.subject() != null) {
                Label subj = new Label(i.subject());
                subj.getStyleClass().add("text-muted");
                subj.setWrapText(true);
                subj.setMaxWidth(520);
                entry.getChildren().add(subj);
            }
            box.getChildren().add(entry);
        }
        d.getDialogPane().setContent(box);
        d.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        d.showAndWait();
    }
}
