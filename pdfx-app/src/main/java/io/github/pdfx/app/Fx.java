package io.github.pdfx.app;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.stage.Window;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Small JavaFX helpers: thread hops, error dialogs, confirmations. */
public final class Fx {

    private static final Logger LOG = LoggerFactory.getLogger(Fx.class);
    private static Window owner;

    private Fx() {
    }

    public static void setOwner(Window w) {
        owner = w;
    }

    public static Window owner() {
        return owner;
    }

    public static void run(Runnable r) {
        if (Platform.isFxApplicationThread()) {
            r.run();
        } else {
            Platform.runLater(r);
        }
    }

    /** Delivers the result on the FX thread; errors (except cancellation) are shown in a dialog. */
    public static <T> void then(CompletableFuture<T> future, Consumer<T> onSuccess) {
        then(future, onSuccess, null);
    }

    public static <T> void then(CompletableFuture<T> future, Consumer<T> onSuccess, String errorTitle) {
        future.whenComplete((value, error) -> Platform.runLater(() -> {
            if (error == null) {
                if (onSuccess != null) {
                    onSuccess.accept(value);
                }
                return;
            }
            Throwable cause = unwrap(error);
            if (cause instanceof CancellationException) {
                return;
            }
            showError(errorTitle != null ? errorTitle : I18n.t("error.title"), cause);
        }));
    }

    /** As {@link #then(CompletableFuture, Consumer, String)}; {@code onFailure} runs after the error is shown. */
    public static <T> void then(CompletableFuture<T> future, Consumer<T> onSuccess, String errorTitle,
                                Runnable onFailure) {
        future.whenComplete((value, error) -> Platform.runLater(() -> {
            if (error == null) {
                if (onSuccess != null) {
                    onSuccess.accept(value);
                }
                return;
            }
            Throwable cause = unwrap(error);
            if (!(cause instanceof CancellationException)) {
                showError(errorTitle != null ? errorTitle : I18n.t("error.title"), cause);
            }
            if (onFailure != null) {
                onFailure.run();
            }
        }));
    }

    /**
     * The control can be reached with Tab (for keyboard and screen-reader users), but clicking it with the
     * mouse does not take the keyboard away from the document (arrow keys keep scrolling the page).
     */
    public static void keyboardOnlyFocus(javafx.scene.Node n) {
        n.setFocusTraversable(true);
        n.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, e -> n.setFocusTraversable(false));
        n.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_RELEASED, e ->
                Platform.runLater(() -> n.setFocusTraversable(true)));
        // icon-only buttons: screen readers read the tooltip as the button's name
        if (n instanceof javafx.scene.control.Control c) {
            java.util.function.Consumer<javafx.scene.control.Tooltip> name = t -> {
                if (t != null && (c.getAccessibleText() == null || c.getAccessibleText().isBlank())) {
                    c.setAccessibleText(t.getText());
                }
            };
            name.accept(c.getTooltip());
            c.tooltipProperty().addListener((o, a, b) -> name.accept(b));
        }
    }

    private static String dialogStyle = "";
    private static boolean windowHook;

    /** The text size of every dialog and popup window (the main window's root has it too). */
    public static void setDialogStyle(String style) {
        dialogStyle = style == null ? "" : style;
        if (!windowHook) {
            windowHook = true;
            javafx.stage.Window.getWindows().addListener((javafx.collections.ListChangeListener<javafx.stage.Window>) c -> {
                while (c.next()) {
                    for (javafx.stage.Window w : c.getAddedSubList()) {
                        if (w instanceof javafx.stage.Stage && w.getScene() != null
                                && w.getScene().getRoot() != null && w != owner) {
                            String own = w.getScene().getRoot().getStyle();
                            if (own == null || own.isBlank() || own.contains("-fx-font-size")) {
                                w.getScene().getRoot().setStyle(dialogStyle);
                            }
                        }
                    }
                }
            });
        }
    }

    public static Throwable unwrap(Throwable t) {
        while ((t instanceof CompletionException || t instanceof ExecutionException) && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }

    public static void showError(String title, Throwable error) {
        showError(title, friendly(error), error);
    }

    /** A message a person can act on, for common technical errors. */
    static String friendly(Throwable error) {
        Throwable e = unwrap(error);
        while (e instanceof java.io.UncheckedIOException && e.getCause() != null) {
            e = e.getCause();
        }
        String m = e.getMessage() == null ? "" : e.getMessage();
        String lower = m.toLowerCase(java.util.Locale.ROOT);
        if (e instanceof java.nio.file.AccessDeniedException || lower.contains("permission denied")
                || lower.contains("access is denied")) {
            return I18n.t("error.friendly.access");
        }
        if (lower.contains("no space left") || lower.contains("not enough space") || lower.contains("disk full")) {
            return I18n.t("error.friendly.diskFull");
        }
        if (lower.contains("being used by another process") || lower.contains("locked")) {
            return I18n.t("error.friendly.inUse");
        }
        if (e instanceof java.nio.file.NoSuchFileException || e instanceof java.io.FileNotFoundException) {
            return I18n.t("error.friendly.missing");
        }
        if (e instanceof OutOfMemoryError) {
            return I18n.t("error.friendly.memory");
        }
        if (e instanceof IllegalStateException || e instanceof IllegalArgumentException) {
            return m.isEmpty() ? I18n.t("error.unexpected") : m; // our own messages are written for people
        }
        return I18n.t("error.friendly.generic", m.isEmpty() ? e.getClass().getSimpleName() : m);
    }

    /** An error with a plain message; the technical details can be expanded. */
    public static void showError(String title, String message, Throwable error) {
        LOG.warn(title, error);
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.initOwner(owner);
        String t = title == null ? "" : title.replace("…", "").strip();
        alert.setTitle(t);
        alert.setHeaderText(t);
        alert.setContentText(message);
        StringWriter sw = new StringWriter();
        error.printStackTrace(new PrintWriter(sw));
        TextArea details = new TextArea(sw.toString());
        details.setEditable(false);
        details.setWrapText(false);
        details.setPrefRowCount(12);
        GridPane.setVgrow(details, Priority.ALWAYS);
        GridPane.setHgrow(details, Priority.ALWAYS);
        GridPane pane = new GridPane();
        pane.add(new Label(I18n.t("error.details")), 0, 0);
        pane.add(details, 0, 1);
        alert.getDialogPane().setExpandableContent(pane);
        alert.showAndWait();
    }

    public static void showError(String title, String message) {
        Alert alert = new Alert(Alert.AlertType.ERROR, message, ButtonType.OK);
        alert.initOwner(owner);
        alert.setTitle(title);
        alert.setHeaderText(title);
        alert.showAndWait();
    }

    public static void info(String title, String message) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION, message, ButtonType.OK);
        alert.initOwner(owner);
        alert.setTitle(title);
        alert.setHeaderText(title);
        alert.showAndWait();
    }

    public static boolean confirm(String title, String message) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, message, ButtonType.OK, ButtonType.CANCEL);
        alert.initOwner(owner);
        alert.setTitle(title);
        alert.setHeaderText(title);
        return alert.showAndWait().filter(b -> b == ButtonType.OK).isPresent();
    }

    /**
     * A question with a clear verb on its button ("Delete", "Flatten") instead of OK. Destructive actions get
     * a warning icon, and Cancel is the default so that Enter does not destroy anything by accident.
     */
    public static boolean confirmAction(String title, String message, String actionLabel, boolean destructive) {
        ButtonType action = new ButtonType(actionLabel, ButtonBar.ButtonData.OK_DONE);
        ButtonType cancel = new ButtonType(I18n.t("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert alert = new Alert(destructive ? Alert.AlertType.WARNING : Alert.AlertType.CONFIRMATION, message, action,
                cancel);
        alert.initOwner(owner);
        String t = title == null ? "" : title.replace("…", "").replace("...", "").strip();
        alert.setTitle(t);
        alert.setHeaderText(t);
        if (destructive) {
            ((javafx.scene.control.Button) alert.getDialogPane().lookupButton(action)).setDefaultButton(false);
            ((javafx.scene.control.Button) alert.getDialogPane().lookupButton(cancel)).setDefaultButton(true);
        }
        alert.getDialogPane().setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        return alert.showAndWait().filter(b -> b == action).isPresent();
    }

    /** Save / Don't save / Cancel. Returns SAVE, DISCARD or CANCEL. */
    public enum SaveChoice { SAVE, DISCARD, CANCEL }

    public static SaveChoice askSave(String documentName) {
        ButtonType save = new ButtonType(I18n.t("button.save"), ButtonBar.ButtonData.YES);
        ButtonType discard = new ButtonType(I18n.t("button.dontSave"), ButtonBar.ButtonData.NO);
        ButtonType cancel = new ButtonType(I18n.t("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert alert = new Alert(Alert.AlertType.WARNING, I18n.t("confirm.unsaved.text", documentName), save, discard,
                cancel);
        alert.initOwner(owner);
        alert.setTitle(I18n.t("confirm.unsaved.title"));
        alert.setHeaderText(I18n.t("confirm.unsaved.header", documentName));
        Optional<ButtonType> r = alert.showAndWait();
        if (r.isEmpty() || r.get() == cancel) {
            return SaveChoice.CANCEL;
        }
        return r.get() == save ? SaveChoice.SAVE : SaveChoice.DISCARD;
    }

    public static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }
}
