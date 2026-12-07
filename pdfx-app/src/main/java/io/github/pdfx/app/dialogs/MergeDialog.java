package io.github.pdfx.app.dialogs;

import io.github.pdfx.app.AppPrefs;
import io.github.pdfx.app.Fx;
import io.github.pdfx.app.I18n;
import io.github.pdfx.app.Icons;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.ListView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

/** Choose and order files to combine into one PDF. */
public final class MergeDialog {

    private MergeDialog() {
    }

    public record Result(List<Path> files, boolean bookmarkPerFile) {
    }

    public static Optional<Result> show(List<Path> initial) {
        Dialog<Result> d = new Dialog<>();
        d.initOwner(Fx.owner());
        d.setTitle(I18n.t("dialog.merge.title"));
        d.setHeaderText(I18n.t("dialog.merge.header"));
        ObservableList<Path> files = FXCollections.observableArrayList(initial);
        ListView<Path> list = new ListView<>(files);
        list.setPrefSize(520, 300);
        list.setCellFactory(lv -> new javafx.scene.control.ListCell<>() {
            @Override
            protected void updateItem(Path p, boolean empty) {
                super.updateItem(p, empty);
                setText(empty || p == null ? null : p.getFileName() + "   —   " + p.getParent());
            }
        });
        Button add = new Button(I18n.t("dialog.merge.add"), Icons.icon(Icons.PLUS));
        add.setOnAction(e -> {
            FileChooser fc = new FileChooser();
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("PDF", "*.pdf", "*.PDF"));
            fc.setInitialDirectory(AppPrefs.lastDirectory().toFile());
            List<File> chosen = fc.showOpenMultipleDialog(Fx.owner());
            if (chosen != null) {
                chosen.forEach(f -> files.add(f.toPath()));
            }
        });
        Button remove = new Button(I18n.t("dialog.merge.remove"), Icons.icon(Icons.DELETE));
        remove.setOnAction(e -> {
            int i = list.getSelectionModel().getSelectedIndex();
            if (i >= 0) {
                files.remove(i);
            }
        });
        Button up = new Button(I18n.t("dialog.merge.up"), Icons.icon("mdi2a-arrow-up", 16));
        up.setOnAction(e -> move(list, files, -1));
        Button down = new Button(I18n.t("dialog.merge.down"), Icons.icon("mdi2a-arrow-down", 16));
        down.setOnAction(e -> move(list, files, 1));
        VBox buttons = new VBox(6, add, remove, up, down);
        // the buttons keep their full labels ("Move Up", not "Move …")
        buttons.getChildren().forEach(n -> {
            Button b = (Button) n;
            b.setMaxWidth(Double.MAX_VALUE);
            b.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
            b.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        });
        buttons.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        list.setPrefWidth(460);
        list.setPlaceholder(new javafx.scene.control.Label(I18n.t("dialog.merge.empty")));
        // files can also be dragged in from Finder / Explorer
        list.setOnDragOver(e -> {
            if (e.getDragboard().hasFiles()) {
                e.acceptTransferModes(javafx.scene.input.TransferMode.COPY);
            }
            e.consume();
        });
        list.setOnDragDropped(e -> {
            boolean ok = false;
            if (e.getDragboard().hasFiles()) {
                for (File f : e.getDragboard().getFiles()) {
                    if (f.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")) {
                        files.add(f.toPath());
                        ok = true;
                    }
                }
            }
            e.setDropCompleted(ok);
            e.consume();
        });
        HBox content = new HBox(10, list, buttons);
        HBox.setHgrow(list, Priority.ALWAYS);
        javafx.scene.control.CheckBox perFile = new javafx.scene.control.CheckBox(I18n.t("dialog.merge.bookmarks"));
        perFile.setSelected(true);
        d.getDialogPane().setContent(new VBox(10, content, perFile));
        ButtonType combine = new ButtonType(I18n.t("dialog.merge.ok"), javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
        d.getDialogPane().getButtonTypes().addAll(combine, ButtonType.CANCEL);
        Node ok = d.getDialogPane().lookupButton(combine);
        ok.disableProperty().bind(javafx.beans.binding.Bindings.size(files).lessThan(2));
        d.setResultConverter(b -> b == combine ? new Result(List.copyOf(files), perFile.isSelected()) : null);
        return d.showAndWait();
    }

    private static void move(ListView<Path> list, ObservableList<Path> files, int dir) {
        int i = list.getSelectionModel().getSelectedIndex();
        int j = i + dir;
        if (i < 0 || j < 0 || j >= files.size()) {
            return;
        }
        Path p = files.remove(i);
        files.add(j, p);
        list.getSelectionModel().select(j);
    }
}
