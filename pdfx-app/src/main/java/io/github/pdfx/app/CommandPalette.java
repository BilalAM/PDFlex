package io.github.pdfx.app;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;

/** Keyboard-driven command palette (Ctrl/Cmd+K): type to filter every command, Enter to run. */
public final class CommandPalette {

    private final List<AppAction> actions;
    private final Window owner;

    public CommandPalette(Window owner, List<AppAction> actions) {
        this.owner = owner;
        this.actions = actions;
    }

    public void show() {
        show("");
    }

    /** Opens with {@code query} already typed. */
    public void show(String query) {
        Stage stage = new Stage(StageStyle.TRANSPARENT);
        stage.initOwner(owner);
        stage.initModality(Modality.WINDOW_MODAL);
        TextField field = new TextField();
        field.setPromptText(I18n.t("palette.prompt"));
        field.getStyleClass().add("palette-field");
        ObservableList<AppAction> items = FXCollections.observableArrayList();
        ListView<AppAction> list = new ListView<>(items);
        list.setPrefHeight(360);
        list.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(AppAction a, boolean empty) {
                super.updateItem(a, empty);
                if (empty || a == null) {
                    setGraphic(null);
                    setText(null);
                    return;
                }
                Label name = new Label(a.text().replace("…", ""));
                Label cat = new Label(a.category() == null ? "" : I18n.t(a.category()));
                cat.getStyleClass().add("text-muted");
                Region spacer = new Region();
                HBox.setHgrow(spacer, javafx.scene.layout.Priority.ALWAYS);
                Label acc = new Label(a.planned() ? I18n.t("catalog.planned") : a.acceleratorText());
                acc.getStyleClass().add("catalog-accel");
                HBox row = new HBox(10, Icons.tile(a.icon(), a.category(), 26), name, cat, spacer, acc);
                row.setAlignment(Pos.CENTER_LEFT);
                row.setOpacity(a.isDisabled() ? 0.45 : 1);
                setGraphic(row);
                setText(null);
            }
        });
        Runnable filter = () -> {
            String q = field.getText() == null ? "" : field.getText().strip().toLowerCase(Locale.ROOT);
            List<AppAction> matched = new ArrayList<>();
            for (AppAction a : actions) {
                if (q.isEmpty() || score(a, q) > 0) {
                    matched.add(a);
                }
            }
            if (!q.isEmpty()) {
                matched.sort(Comparator.comparingInt((AppAction a) -> -score(a, q))
                        .thenComparing(AppAction::isDisabled));
            }
            items.setAll(matched);
            list.getSelectionModel().selectFirst();
        };
        field.textProperty().addListener((o, a, b) -> filter.run());
        if (query != null && !query.isBlank()) {
            field.setText(query);
            field.positionCaret(query.length());
        }
        filter.run();
        Runnable runSelected = () -> {
            AppAction a = list.getSelectionModel().getSelectedItem();
            if (a != null && !a.isDisabled()) {
                stage.close();
                a.run();
            }
        };
        field.setOnKeyPressed(e -> {
            switch (e.getCode()) {
                case DOWN -> {
                    list.getSelectionModel().selectNext();
                    list.scrollTo(list.getSelectionModel().getSelectedIndex());
                    e.consume();
                }
                case UP -> {
                    list.getSelectionModel().selectPrevious();
                    list.scrollTo(list.getSelectionModel().getSelectedIndex());
                    e.consume();
                }
                case ENTER -> {
                    runSelected.run();
                    e.consume();
                }
                case ESCAPE -> stage.close();
                default -> {
                    // typing
                }
            }
        });
        list.setOnMouseClicked(e -> {
            // only a click on an item runs it (not on the scroll bar or the empty area below the items)
            for (javafx.scene.Node n = e.getPickResult().getIntersectedNode(); n != null && n != list; n = n.getParent()) {
                if (n instanceof javafx.scene.control.ListCell<?> cell) {
                    if (!cell.isEmpty()) {
                        runSelected.run();
                    }
                    return;
                }
            }
        });
        list.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) {
                runSelected.run();
            } else if (e.getCode() == KeyCode.ESCAPE) {
                stage.close();
            }
        });
        VBox box = new VBox(6, field, list);
        box.setPadding(new Insets(10));
        box.getStyleClass().add("command-palette");
        box.setPrefWidth(600);
        Scene scene = new Scene(box);
        scene.setFill(null);
        if (owner.getScene() != null) {
            scene.getStylesheets().addAll(owner.getScene().getStylesheets());
            if (owner.getScene().getRoot().getStyleClass().contains("dark")) {
                box.getStyleClass().add("dark");
            }
        }
        stage.setScene(scene);
        stage.focusedProperty().addListener((o, a, b) -> {
            if (!b) {
                stage.close();
            }
        });
        stage.setOnShown(e -> {
            stage.setX(owner.getX() + (owner.getWidth() - stage.getWidth()) / 2);
            stage.setY(owner.getY() + 90);
        });
        stage.show();
        field.requestFocus();
    }

    /** Simple ranking: prefix of name > word prefix > substring > fuzzy subsequence. */
    static int score(AppAction a, String q) {
        String name = a.text().toLowerCase(Locale.ROOT);
        String desc = (a.description() + " " + (a.category() == null ? "" : I18n.t(a.category())))
                .toLowerCase(Locale.ROOT);
        if (name.startsWith(q)) {
            return 100;
        }
        if (name.contains(" " + q)) {
            return 80;
        }
        if (name.contains(q)) {
            return 60;
        }
        if (ToolCatalogView.matches(a, q)) {
            return 40;
        }
        if (desc.contains(q)) {
            return 30;
        }
        int i = 0;
        for (char c : name.toCharArray()) {
            if (i < q.length() && c == q.charAt(i)) {
                i++;
            }
        }
        return i == q.length() ? 10 : 0;
    }
}
