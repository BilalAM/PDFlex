package io.github.pdfx.app;

import java.util.function.Consumer;
import javafx.beans.property.BooleanProperty;
import javafx.collections.ListChangeListener;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;

/**
 * The row of tabs at the top of the window, as in Acrobat: a Home tab, one tab per open document (with
 * its unsaved-changes dot and a close button) and "+" to open a file. It drives the TabPane underneath,
 * whose own header is hidden.
 */
public final class TabStrip extends HBox {

    private final TabPane tabs;
    private final BooleanProperty homeShown;
    private final Consumer<Tab> closer;
    private final HBox docTabs = new HBox(2);
    private final Button home;

    /**
     * @param homeShown true while the Home page is shown in front of the documents
     * @param closer    closes a tab (asking to save first)
     */
    public TabStrip(TabPane tabs, BooleanProperty homeShown, Consumer<Tab> closer, Runnable openFile) {
        super(2);
        this.tabs = tabs;
        this.homeShown = homeShown;
        this.closer = closer;
        getStyleClass().add("tab-strip");
        setAlignment(Pos.BOTTOM_LEFT);
        home = new Button(I18n.t("tabs.home"), Icons.icon(Icons.HOME, 16));
        home.getStyleClass().addAll("strip-tab", "home-tab");
        home.setCursor(Cursor.HAND);
        Fx.keyboardOnlyFocus(home);
        home.setOnAction(e -> homeShown.set(true));
        docTabs.setAlignment(Pos.BOTTOM_LEFT);
        docTabs.setMinWidth(0);
        HBox.setHgrow(docTabs, Priority.SOMETIMES);
        Button add = new Button(null, Icons.icon(Icons.PLUS, 16));
        add.getStyleClass().addAll("flat", "strip-add");
        add.setTooltip(new Tooltip(I18n.t("menu.file.open")));
        Fx.keyboardOnlyFocus(add);
        add.setCursor(Cursor.HAND);
        add.setOnAction(e -> openFile.run());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        getChildren().addAll(home, docTabs, add, spacer);

        tabs.getTabs().addListener((ListChangeListener<Tab>) c -> rebuild());
        tabs.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> {
            if (b != null) {
                homeShown.set(false);
            }
            updateSelection();
        });
        homeShown.addListener((o, a, b) -> updateSelection());
        rebuild();
    }

    private void rebuild() {
        docTabs.getChildren().clear();
        for (Tab t : tabs.getTabs()) {
            docTabs.getChildren().add(chip(t));
        }
        updateSelection();
    }

    private HBox chip(Tab t) {
        Label name = new Label();
        name.textProperty().bind(t.textProperty());
        name.setGraphic(Icons.pdf(15)); // own icon: the tab's graphic node already sits in the hidden header
        name.setGraphicTextGap(6);
        name.getStyleClass().add("strip-tab-name");
        name.setMinWidth(0);
        Button close = new Button(null, Icons.icon(Icons.CLOSE, 14));
        close.getStyleClass().addAll("flat", "strip-tab-close");
        close.setTooltip(new Tooltip(I18n.t("menu.file.close")));
        Fx.keyboardOnlyFocus(close);
        close.setOnAction(e -> closer.accept(t));
        HBox chip = new HBox(6, name, close);
        chip.setAlignment(Pos.CENTER_LEFT);
        chip.getStyleClass().add("strip-tab");
        chip.setUserData(t);
        chip.setCursor(Cursor.HAND);
        chip.setMaxWidth(240);
        chip.setMinWidth(90);
        HBox.setHgrow(chip, Priority.SOMETIMES);
        chip.setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.MIDDLE) {
                closer.accept(t);
            } else if (e.getButton() == MouseButton.PRIMARY) {
                tabs.getSelectionModel().select(t);
                homeShown.set(false);
            }
        });
        chip.setOnContextMenuRequested(e -> {
            if (t.getContextMenu() != null) {
                t.getContextMenu().show(chip, e.getScreenX(), e.getScreenY());
            }
        });
        if (t.getTooltip() != null) {
            Tooltip.install(chip, t.getTooltip());
        }
        t.tooltipProperty().addListener((o, a, b) -> {
            if (a != null) {
                Tooltip.uninstall(chip, a);
            }
            if (b != null) {
                Tooltip.install(chip, b);
            }
        });
        return chip;
    }

    private void updateSelection() {
        boolean onHome = homeShown.get() || tabs.getTabs().isEmpty();
        home.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("selected"), onHome);
        Tab sel = tabs.getSelectionModel().getSelectedItem();
        for (var n : docTabs.getChildren()) {
            n.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("selected"),
                    !onHome && n.getUserData() == sel);
        }
    }
}
