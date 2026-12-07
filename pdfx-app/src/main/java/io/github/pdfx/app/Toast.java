package io.github.pdfx.app;

import javafx.animation.FadeTransition;
import javafx.animation.PauseTransition;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.AccessibleRole;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.util.Duration;

/**
 * Short status messages ("Saved", "3 matches") shown at the bottom centre of the window, instead of a
 * permanent status bar. A message stays long enough to be read (longer messages longer), stays while the
 * mouse is over it, can be closed, and after a change offers to undo it right there.
 */
public final class Toast {

    private final HBox box = new HBox(10);
    private final Label label = new Label();
    private final Button undo = new Button(I18n.t("toast.undo"));
    private final Button close = new Button("✕");
    private final FadeTransition in;
    private final PauseTransition hold = new PauseTransition();
    private final FadeTransition out;
    private Runnable undoAction;

    /** Adds the toast layer to {@code overlay} (a StackPane on top of the window content). */
    public Toast(StackPane overlay) {
        box.getStyleClass().add("toast");
        box.setAlignment(Pos.CENTER_LEFT);
        box.setOpacity(0);
        box.setVisible(false);
        box.setMaxWidth(620);
        box.setMaxHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        label.getStyleClass().add("toast-text");
        label.setWrapText(true);
        HBox.setHgrow(label, Priority.ALWAYS);
        label.setAccessibleRole(AccessibleRole.TEXT);
        undo.getStyleClass().add("toast-undo");
        undo.setOnAction(e -> {
            Runnable r = undoAction;
            hide();
            if (r != null) {
                r.run();
            }
        });
        close.getStyleClass().add("toast-close");
        close.setAccessibleText(I18n.t("toast.close"));
        close.setOnAction(e -> hide());
        box.getChildren().addAll(label, undo, close);
        StackPane.setAlignment(box, Pos.BOTTOM_CENTER);
        StackPane.setMargin(box, new Insets(0, 0, 76, 0));
        box.setPickOnBounds(true);
        overlay.getChildren().add(box);
        in = new FadeTransition(Duration.millis(140), box);
        in.setToValue(1);
        out = new FadeTransition(Duration.millis(400), box);
        out.setToValue(0);
        out.setOnFinished(e -> box.setVisible(false));
        hold.setOnFinished(e -> {
            if (!box.isHover()) {
                out.playFromStart();
            }
        });
        // while the mouse is over it, it stays; when the mouse leaves, it fades after a moment
        box.hoverProperty().addListener((o, a, b) -> {
            if (b) {
                hold.stop();
                out.stop();
                box.setOpacity(1);
            } else if (box.isVisible()) {
                hold.setDuration(Duration.seconds(2));
                hold.playFromStart();
            }
        });
    }

    public void show(String message) {
        show(message, null);
    }

    /** Shows a message; with {@code undoAction}, an Undo button that runs it. */
    public void show(String message, Runnable undoAction) {
        if (message == null || message.isBlank()) {
            return;
        }
        this.undoAction = undoAction;
        label.setText(message);
        undo.setVisible(undoAction != null);
        undo.setManaged(undoAction != null);
        // reading time: about 4 seconds plus a second for every 12 words, at most 12 seconds
        int words = message.split("\\s+").length;
        double seconds = Math.min(12, 4 + words / 12.0) + (undoAction != null ? 2 : 0);
        out.stop();
        hold.stop();
        box.setVisible(true);
        box.setOpacity(Math.max(box.getOpacity(), 0.01));
        in.playFromStart();
        hold.setDuration(Duration.seconds(seconds));
        hold.playFromStart();
        // screen readers announce it
        label.notifyAccessibleAttributeChanged(javafx.scene.AccessibleAttribute.TEXT);
    }

    public void hide() {
        hold.stop();
        out.playFromStart();
    }

    /** The text currently (or last) shown, for tests. */
    public String text() {
        return label.getText();
    }
}
