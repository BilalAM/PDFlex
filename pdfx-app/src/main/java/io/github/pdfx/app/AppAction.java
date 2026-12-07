package io.github.pdfx.app;

import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.control.Button;
import javafx.scene.control.MenuItem;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCombination;

/**
 * One user command shared by menu items, toolbar buttons and keyboard shortcuts, so they are always
 * enabled/disabled together.
 */
public final class AppAction {

    private final String key;
    private final String text;
    private final String icon;
    private String category;
    private boolean planned;
    private final KeyCombination accelerator;
    private final Runnable handler;
    private final BooleanProperty disabled = new SimpleBooleanProperty(false);

    public AppAction(String textKey, String icon, String accelerator, Runnable handler) {
        this.key = textKey;
        this.text = I18n.t(textKey);
        this.icon = icon;
        this.accelerator = accelerator == null ? null : KeyCombination.keyCombination(accelerator);
        this.handler = handler;
    }

    public void run() {
        if (!disabled.get()) {
            handler.run();
        }
    }

    public BooleanProperty disabledProperty() {
        return disabled;
    }

    public void setDisabled(boolean d) {
        disabled.set(d || planned);
    }

    public String text() {
        return text;
    }

    public String key() {
        return key;
    }

    public String icon() {
        return icon;
    }

    /** Catalog category key (e.g. "cat.organize"), or null if the action is not listed in the tool catalog. */
    public String category() {
        return category;
    }

    public AppAction category(String categoryKey) {
        this.category = categoryKey;
        return this;
    }

    /** Planned tools are listed in the catalog but cannot run yet. */
    public boolean planned() {
        return planned;
    }

    public AppAction planned(boolean p) {
        this.planned = p;
        if (p) {
            disabled.set(true);
        }
        return this;
    }

    /** One-line description from {@code desc.<key>}, or empty. */
    public String description() {
        String k = "desc." + key;
        return I18n.has(k) ? I18n.t(k) : "";
    }

    public String acceleratorText() {
        return accelerator == null ? "" : accelerator.getDisplayText();
    }

    public KeyCombination accelerator() {
        return accelerator;
    }

    public boolean isDisabled() {
        return disabled.get();
    }

    public MenuItem menuItem() {
        MenuItem m = new MenuItem(text);
        if (icon != null) {
            m.setGraphic(Icons.icon(icon));
        }
        if (accelerator != null) {
            m.setAccelerator(accelerator);
        }
        m.disableProperty().bind(disabled);
        m.setOnAction(e -> run());
        return m;
    }

    /** Toolbar button with icon and text label (primary actions). */
    public Button labeledButton(String labelKey) {
        Button b = button();
        b.setText(I18n.t(labelKey));
        b.getStyleClass().add("labeled-toolbar-button");
        b.setGraphicTextGap(6);
        return b;
    }

    public Button button() {
        Button b = new Button(null, Icons.icon(icon == null ? Icons.DOCUMENT : icon, 18));
        String tip = accelerator == null ? text : text + "  (" + accelerator.getDisplayText() + ")";
        b.setTooltip(new Tooltip(tip));
        b.getStyleClass().addAll("flat", "toolbar-button");
        Fx.keyboardOnlyFocus(b);
        b.setCursor(javafx.scene.Cursor.HAND);
        b.disableProperty().bind(disabled);
        b.setOnAction(e -> run());
        return b;
    }
}
