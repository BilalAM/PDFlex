package io.github.pdfx.app;

import io.github.pdfx.app.tools.ToolKind;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import javafx.beans.property.ObjectProperty;
import javafx.geometry.Pos;
import javafx.geometry.Side;
import javafx.scene.Cursor;
import javafx.scene.control.Button;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.Separator;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/**
 * The quick-action toolbar floating over the left edge of the document (as in Acrobat): the everyday tools
 * as icons, the active one highlighted, and "⋯" to choose which tools it shows (remembered). It can be
 * dragged up and down by its grip.
 */
public final class QuickToolsBar extends VBox {

    /** Tools that can be placed on the bar, in display order. */
    public static final List<ToolKind> AVAILABLE = List.of(ToolKind.SELECT, ToolKind.HAND, ToolKind.NOTE,
            ToolKind.HIGHLIGHT, ToolKind.UNDERLINE, ToolKind.STRIKEOUT, ToolKind.INK, ToolKind.FREE_TEXT,
            ToolKind.RECTANGLE, ToolKind.ELLIPSE, ToolKind.LINE, ToolKind.ARROW, ToolKind.STAMP,
            ToolKind.EDIT_TEXT, ToolKind.ADD_IMAGE, ToolKind.SIGNATURE, ToolKind.REDACT);

    /** Acrobat's default set: select, comment, highlight, draw, text, sign. */
    public static final List<ToolKind> DEFAULT = List.of(ToolKind.SELECT, ToolKind.NOTE, ToolKind.HIGHLIGHT,
            ToolKind.INK, ToolKind.FREE_TEXT, ToolKind.EDIT_TEXT, ToolKind.SIGNATURE);

    private final ObjectProperty<ToolKind> tool;
    private final Runnable more;
    private final Map<ToolKind, ToggleButton> buttons = new EnumMap<>(ToolKind.class);
    private final ToggleGroup group = new ToggleGroup();
    private boolean syncing;
    private double dragStartY;
    private double dragStartTranslate;

    public QuickToolsBar(ObjectProperty<ToolKind> tool, Runnable more) {
        super(2);
        this.tool = tool;
        this.more = more;
        getStyleClass().add("quick-tools");
        setAlignment(Pos.TOP_CENTER);
        setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        group.selectedToggleProperty().addListener((o, a, b) -> {
            if (syncing) {
                return;
            }
            // clicking the active tool again returns to Select
            tool.set(b == null ? ToolKind.SELECT : (ToolKind) b.getUserData());
        });
        tool.addListener((o, a, b) -> sync(b));
        rebuild();
    }

    private void rebuild() {
        getChildren().clear();
        buttons.clear();
        group.getToggles().clear();
        Region grip = new Region();
        grip.getStyleClass().add("quick-grip");
        grip.setCursor(Cursor.V_RESIZE);
        grip.setPrefSize(28, 8);
        grip.setOnMousePressed(e -> {
            dragStartY = e.getScreenY();
            dragStartTranslate = getTranslateY();
            e.consume();
        });
        grip.setOnMouseDragged(e -> {
            double max = getParent() == null ? 0 : Math.max(0, getParent().getLayoutBounds().getHeight() - getHeight() - 24);
            setTranslateY(Math.max(0, Math.min(max, dragStartTranslate + e.getScreenY() - dragStartY)));
            e.consume();
        });
        getChildren().add(grip);
        for (ToolKind k : AppPrefs.quickTools(DEFAULT)) {
            // a short name under each icon: easier to recognise than the icon alone
            String shortName = I18n.has("quick." + k.name()) ? I18n.t("quick." + k.name()) : null;
            ToggleButton b = new ToggleButton(shortName, Icons.icon(k.icon(), 20));
            b.setContentDisplay(javafx.scene.control.ContentDisplay.TOP);
            b.setGraphicTextGap(2);
            b.setToggleGroup(group);
            b.setUserData(k);
            b.getStyleClass().add("quick-tool");
            b.setTooltip(new Tooltip(I18n.t(k.textKey())));
            Fx.keyboardOnlyFocus(b);
            b.setCursor(Cursor.HAND);
            buttons.put(k, b);
            getChildren().add(b);
            if (k == ToolKind.SELECT || k == ToolKind.HAND) {
                getChildren().add(new Separator());
            }
        }
        getChildren().add(new Separator());
        Button moreButton = new Button(I18n.t("quick.moreShort"), Icons.icon(Icons.MORE, 20));
        moreButton.setContentDisplay(javafx.scene.control.ContentDisplay.TOP);
        moreButton.setGraphicTextGap(2);
        moreButton.getStyleClass().add("quick-tool");
        moreButton.setTooltip(new Tooltip(I18n.t("quick.customize")));
        Fx.keyboardOnlyFocus(moreButton);
        moreButton.setCursor(Cursor.HAND);
        moreButton.setOnAction(e -> customizeMenu().show(moreButton, Side.RIGHT, 4, 0));
        getChildren().add(moreButton);
        sync(tool.get());
    }

    /** "⋯": all tools (opens the Tools pane) plus a check list of the tools shown on this bar. */
    private ContextMenu customizeMenu() {
        ContextMenu m = new ContextMenu();
        MenuItem all = new MenuItem(I18n.t("quick.more"), Icons.icon(Icons.APPS, 16));
        all.setOnAction(e -> more.run());
        m.getItems().addAll(all, new SeparatorMenuItem());
        List<ToolKind> shown = AppPrefs.quickTools(DEFAULT);
        for (ToolKind k : AVAILABLE) {
            CheckMenuItem item = new CheckMenuItem(I18n.t(k.textKey()), Icons.icon(k.icon(), 16));
            item.setSelected(shown.contains(k));
            item.setDisable(k == ToolKind.SELECT); // Select is always there
            item.setOnAction(e -> {
                List<ToolKind> now = new ArrayList<>();
                for (ToolKind t : AVAILABLE) {
                    if (t == k ? item.isSelected() : AppPrefs.quickTools(DEFAULT).contains(t)) {
                        now.add(t);
                    }
                }
                AppPrefs.setQuickTools(now);
                rebuild();
            });
            m.getItems().add(item);
        }
        MenuItem reset = new MenuItem(I18n.t("quick.reset"));
        reset.setOnAction(e -> {
            AppPrefs.setQuickTools(DEFAULT);
            rebuild();
        });
        m.getItems().addAll(new SeparatorMenuItem(), reset);
        return m;
    }

    private void sync(ToolKind k) {
        syncing = true;
        ToggleButton b = buttons.get(k);
        group.selectToggle(b); // null for a tool that is not on the bar (chosen from the Tools pane)
        syncing = false;
    }
}
