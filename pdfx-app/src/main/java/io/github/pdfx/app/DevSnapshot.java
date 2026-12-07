package io.github.pdfx.app;

import java.awt.image.BufferedImage;
import java.util.List;
import java.io.File;
import java.io.IOException;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.stage.Stage;
import javafx.util.Duration;
import javax.imageio.ImageIO;

/**
 * Developer aid for automated UI checks: with {@code -Dpdfx.snapshot=/path/shot.png} the window is
 * rendered to a PNG after {@code pdfx.snapshot.delay} ms (default 6000); {@code -Dpdfx.snapshot.exit=true}
 * quits afterwards. {@code -Dpdfx.snapshot.actions=...} runs a comma separated list of test actions first.
 */
final class DevSnapshot {

    private DevSnapshot() {
    }

    static void scheduleIfRequested(Stage stage, MainWindow window) {
        String target = System.getProperty("pdfx.snapshot");
        if (target == null || target.isBlank()) {
            return;
        }
        long delay = Long.getLong("pdfx.snapshot.delay", 6000);
        String actions = System.getProperty("pdfx.snapshot.actions", "");
        if (!actions.isBlank()) {
            // phases separated by ';' run 700 ms apart (e.g. click, then type into the editor it opened)
            String[] phases = actions.split(";");
            for (int k = 0; k < phases.length; k++) {
                String phase = phases[k];
                PauseTransition a = new PauseTransition(Duration.millis(delay / 2.0 + k * 700));
                a.setOnFinished(e -> runActions(window, phase));
                a.play();
            }
        }
        PauseTransition p = new PauseTransition(Duration.millis(delay));
        p.setOnFinished(e -> {
            try {
                write(stage, new File(target));
                int n = 1;
                for (javafx.stage.Window w : List.copyOf(javafx.stage.Window.getWindows())) {
                    if (w != stage && w.isShowing() && w.getScene() != null) {
                        writeScene(w.getScene(), new File(target.replace(".png", "-window" + n++ + ".png")));
                    }
                }
                if (Boolean.getBoolean("pdfx.snapshot.dumpWide")) {
                    dumpWide(stage.getScene().getRoot(), 0);
                }
            } catch (IOException ex) {
                ex.printStackTrace();
            }
            if (Boolean.getBoolean("pdfx.snapshot.exit")) {
                Platform.exit();
            }
        });
        p.play();
    }

    /** Actions: page:N, zoom:Z, find:TEXT, rotate, layout:MODE, night, panel:NAME, tool:KIND, selectAll. */
    private static void runActions(MainWindow window, String actions) {
        if (actions.contains("theme:dark")) {
            window.previewTheme(true);
        }
        for (String a : actions.split(",")) {
            if (a.startsWith("home:")) {
                window.showHomePage(a.substring(5));
            }
            if (a.equals("dialogOk")) {
                // presses the default button of an open dialog (to test dialogs end to end)
                for (javafx.stage.Window w : List.copyOf(javafx.stage.Window.getWindows())) {
                    if (w.getScene() != null && w.getScene().getRoot() instanceof javafx.scene.control.DialogPane dp) {
                        var ok = dp.lookupButton(javafx.scene.control.ButtonType.OK);
                        if (ok instanceof javafx.scene.control.Button b) {
                            b.fire();
                        }
                    }
                }
            }
            if (a.startsWith("group:")) {
                window.showToolGroupForTest(a.substring(6));
            }
            if (a.startsWith("action:")) {
                // run later so that a modal dialog does not block the remaining actions
                String key = a.substring(7);
                Platform.runLater(() -> window.runAction(key));
            }
        }
        DocumentTab t = window.currentTab();
        if (t == null) {
            return;
        }
        var vp = t.view().viewport();
        for (String a : actions.split(",")) {
            String[] kv = a.split(":", 2);
            String v = kv.length > 1 ? kv[1] : "";
            switch (kv[0]) {
                case "page" -> vp.goToPage(Integer.parseInt(v) - 1);
                case "zoom" -> vp.setZoom(Double.parseDouble(v));
                case "find" -> {
                    t.view().findBar().show(v);
                    t.view().findBar().step(true);
                }
                case "rotate" -> vp.rotateView(90);
                case "layout" -> vp.layoutModeProperty().set(io.github.pdfx.app.viewer.PageLayout.Mode.valueOf(v));
                case "night" -> vp.nightModeProperty().set(true);
                case "panel" -> t.view().showPanel(DocumentView.Panel.valueOf(v));
                case "tool" -> t.view().tools().toolProperty().set(io.github.pdfx.app.tools.ToolKind.valueOf(v));
                case "selectAll" -> t.view().tools().selectAll();
                case "selectAllEditor" -> {
                    var focus = window.currentTab().getTabPane().getScene().getFocusOwner();
                    if (focus instanceof io.github.pdfx.app.tools.RichTextEditor r) {
                        r.shortcut(javafx.scene.input.KeyCode.A);
                    }
                }
                case "pickFont" -> {
                    // picks a font in the Edit panel's font box, as a mouse click in its list does
                    var scene = window.currentTab().getTabPane().getScene();
                    for (javafx.scene.Node n : scene.getRoot().lookupAll(".combo-box-base")) {
                        if (n instanceof javafx.scene.control.ComboBox<?> cb && cb.getTooltip() != null
                                && cb.getTooltip().getText().equals(io.github.pdfx.app.I18n.t("edit.font"))) {
                            cb.requestFocus();
                            @SuppressWarnings("unchecked")
                            var c = (javafx.scene.control.ComboBox<String>) cb;
                            c.setValue(v);
                        }
                    }
                }
                case "boldSelection" -> {
                    // selects the last N typed characters in the rich editor and makes them bold + red
                    var focus = window.currentTab().getTabPane().getScene().getFocusOwner();
                    if (focus instanceof io.github.pdfx.app.tools.RichTextEditor r) {
                        int n = Integer.parseInt(v);
                        for (int i = 0; i < n; i++) {
                            r.fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED, "", "",
                                    javafx.scene.input.KeyCode.LEFT, true, false, false, false));
                        }
                        io.github.pdfx.app.tools.EditStyle.get().bold.set(true);
                        io.github.pdfx.app.tools.EditStyle.get().color.set(javafx.scene.paint.Color.web("#d32f2f"));
                    }
                }
                case "clickPage" -> {
                    // clickPage:FX:FY[:CLICKS] clicks at a fraction of the current page (PRESSED + RELEASED)
                    String[] p = v.split(":");
                    var pv = vp.pageView(vp.currentPageProperty().get());
                    double x = pv.getWidth() * Double.parseDouble(p[0]);
                    double y = pv.getHeight() * Double.parseDouble(p[1]);
                    int clicks = p.length > 2 ? Integer.parseInt(p[2]) : 1;
                    var sp = pv.localToScene(x, y);
                    for (var type : List.of(javafx.scene.input.MouseEvent.MOUSE_PRESSED,
                            javafx.scene.input.MouseEvent.MOUSE_RELEASED)) {
                        javafx.event.Event.fireEvent(pv, new javafx.scene.input.MouseEvent(type, sp.getX(), sp.getY(),
                                sp.getX(), sp.getY(), javafx.scene.input.MouseButton.PRIMARY, clicks, false, false,
                                false, false, true, false, false, true, false, true, null));
                    }
                }
                case "type" -> {
                    // type:TEXT types into the focused text control (e.g. the block editor)
                    var focus = window.currentTab().getTabPane().getScene().getFocusOwner();
                    if (focus instanceof javafx.scene.control.TextInputControl tic) {
                        tic.insertText(tic.getCaretPosition(), v.replace("\\n", "\n"));
                    } else if (focus instanceof io.github.pdfx.app.tools.RichTextEditor r) {
                        r.type(v.replace("\\n", "\n"));
                    }
                }
                case "organize" -> t.view().showOrganize(true);
                case "editTextDemo" -> {
                    // Edit Text tool: click the run starting with v.split("=")[0], type v.split("=")[1], Enter
                    String[] parts = v.split("=", 2);
                    t.view().tools().toolProperty().set(io.github.pdfx.app.tools.ToolKind.EDIT_TEXT);
                    javafx.animation.PauseTransition wait = new javafx.animation.PauseTransition(javafx.util.Duration.millis(800));
                    wait.setOnFinished(ev -> {
                        var pv = vp.pageView(vp.currentPageProperty().get());
                        var run = t.context().textRuns(pv.pageIndex()).stream()
                                .filter(r -> r.text().startsWith(parts[0])).findFirst().orElse(null);
                        if (run == null) {
                            System.out.println("EDITDEMO run not found");
                            return;
                        }
                        var b = pv.toLocal(run.bounds());
                        double x = b.x1() + 3;
                        double y = (b.y1() + b.y2()) / 2;
                        var sp = pv.localToScene(x, y);
                        for (var type : List.of(javafx.scene.input.MouseEvent.MOUSE_MOVED, javafx.scene.input.MouseEvent.MOUSE_PRESSED,
                                javafx.scene.input.MouseEvent.MOUSE_RELEASED)) {
                            // this constructor takes scene coordinates
                            javafx.event.Event.fireEvent(pv, new javafx.scene.input.MouseEvent(type, sp.getX(), sp.getY(),
                                    sp.getX(), sp.getY(),
                                    javafx.scene.input.MouseButton.PRIMARY, 1, false, false, false, false,
                                    type != javafx.scene.input.MouseEvent.MOUSE_MOVED, false, false, true, false, true, null));
                        }
                        javafx.animation.PauseTransition typeIt = new javafx.animation.PauseTransition(javafx.util.Duration.millis(400));
                        typeIt.setOnFinished(ev2 -> {
                            var editor = (javafx.scene.control.TextField) pv.lookup(".inline-text-editor");
                            System.out.println("EDITDEMO editor=" + (editor != null) + " text='" + (editor == null ? "" : editor.getText()) + "'");
                            if (editor != null) {
                                editor.setText(parts[1]);
                                editor.fireEvent(new javafx.event.ActionEvent());
                            }
                        });
                        typeIt.play();
                    });
                    wait.play();
                }
                case "dragDemo" -> {
                    // dragDemo:<text prefix or IMAGE>:<dx>:<dy>   (pixels, Edit tool)
                    String[] parts = v.split(":");
                    t.view().tools().toolProperty().set(io.github.pdfx.app.tools.ToolKind.EDIT_TEXT);
                    javafx.animation.PauseTransition wait = new javafx.animation.PauseTransition(
                            javafx.util.Duration.millis(900));
                    wait.setOnFinished(ev -> {
                        var pv = vp.pageView(vp.currentPageProperty().get());
                        io.github.pdfx.core.geom.Box src = null;
                        if ("IMAGE".equals(parts[0])) {
                            var objs = t.context().pageObjects(pv.pageIndex());
                            src = objs.isEmpty() ? null : objs.get(0).bounds();
                        } else {
                            src = t.context().textRuns(pv.pageIndex()).stream()
                                    .filter(r -> r.text().startsWith(parts[0])).map(r -> r.bounds()).findFirst().orElse(null);
                        }
                        if (src == null) {
                            System.out.println("DRAGDEMO target not found: " + parts[0]);
                            return;
                        }
                        var b = pv.toLocal(src);
                        double x0 = (b.x1() + b.x2()) / 2;
                        double y0 = (b.y1() + b.y2()) / 2;
                        double dx = Double.parseDouble(parts[1]);
                        double dy = Double.parseDouble(parts[2]);
                        fire(pv, javafx.scene.input.MouseEvent.MOUSE_PRESSED, x0, y0, true);
                        for (int k = 1; k <= 5; k++) {
                            fire(pv, javafx.scene.input.MouseEvent.MOUSE_DRAGGED, x0 + dx * k / 5, y0 + dy * k / 5, true);
                        }
                        fire(pv, javafx.scene.input.MouseEvent.MOUSE_RELEASED, x0 + dx, y0 + dy, false);
                        System.out.println("DRAGDEMO dragged " + parts[0] + " by " + dx + "," + dy);
                    });
                    wait.play();
                }
                case "fillDemo" -> {
                    var fields = t.view().lookupAll(".pdf-field");
                    for (var n : fields) {
                        if (n instanceof javafx.scene.control.TextField tf) {
                            tf.requestFocus();
                            tf.setText(v);
                            t.view().viewport().scrollPane().requestFocus(); // leaving the field commits
                            System.out.println("FILLDEMO filled '" + v + "'");
                            break;
                        }
                    }
                }
                case "clickField" -> {
                    // synthetic click on the first text field, then report whether it kept the focus
                    var fields = t.view().lookupAll(".pdf-field");
                    for (var n : fields) {
                        if (n instanceof javafx.scene.control.TextField tf) {
                            var b = tf.localToScene(tf.getBoundsInLocal());
                            double x = b.getMinX() + 10;
                            double y = b.getMinY() + b.getHeight() / 2;
                            for (var type : new javafx.event.EventType[] {javafx.scene.input.MouseEvent.MOUSE_PRESSED,
                                javafx.scene.input.MouseEvent.MOUSE_RELEASED, javafx.scene.input.MouseEvent.MOUSE_CLICKED}) {
                                @SuppressWarnings("unchecked")
                                var et = (javafx.event.EventType<javafx.scene.input.MouseEvent>) type;
                                javafx.event.Event.fireEvent(tf, new javafx.scene.input.MouseEvent(et, 10,
                                        b.getHeight() / 2, x, y, javafx.scene.input.MouseButton.PRIMARY, 1, false, false,
                                        false, false, true, false, false, true, false, true, null));
                            }
                            javafx.application.Platform.runLater(() -> javafx.application.Platform.runLater(() ->
                                    System.out.println("CLICKFIELD focused=" + tf.isFocused() + " owner="
                                            + tf.getScene().getFocusOwner().getClass().getSimpleName() + " prompt=" + (tf.getScene().getFocusOwner() instanceof javafx.scene.control.TextField o ? o.getPromptText() + " cls=" + o.getStyleClass() : "-"))));
                            break;
                        }
                    }
                }
                case "theme", "action", "home" -> {
                    // handled above
                }
                case "redactMark" -> t.context().addRedaction(vp.currentPageProperty().get(),
                        new io.github.pdfx.core.geom.Box(60, 600, 400, 680));
                case "annotate" -> {
                    int page = vp.currentPageProperty().get();
                    var info = t.context().pages().get(page);
                    t.session().execute(io.github.pdfx.core.annot.AnnotationService.createStamp(page,
                            info.cropX() + info.cropWidth() * 0.7, info.cropY() + info.cropHeight() * 0.85,
                            io.github.pdfx.core.annot.AnnotationService.StampType.APPROVED, "dev"));
                    t.context().withText(page, text -> {
                        var hits = io.github.pdfx.core.text.SearchService.search(text, "lazy dog",
                                io.github.pdfx.core.text.SearchService.Options.DEFAULT);
                        if (!hits.isEmpty()) {
                            t.session().execute(io.github.pdfx.core.annot.AnnotationService.createTextMarkup(page,
                                    io.github.pdfx.core.annot.AnnotationKind.HIGHLIGHT,
                                    text.lineQuads(hits.get(0).firstGlyph(), hits.get(0).lastGlyph()),
                                    io.github.pdfx.app.tools.ToolSettings.get().styleFor(
                                            io.github.pdfx.app.tools.ToolKind.HIGHLIGHT), "dev", null));
                        }
                    });
                }
                default -> System.err.println("unknown action " + a);
            }
        }
    }

    private static void fire(javafx.scene.Node target, javafx.event.EventType<javafx.scene.input.MouseEvent> type,
                             double localX, double localY, boolean down) {
        var sp = target.localToScene(localX, localY);
        javafx.event.Event.fireEvent(target, new javafx.scene.input.MouseEvent(type, sp.getX(), sp.getY(), sp.getX(),
                sp.getY(), javafx.scene.input.MouseButton.PRIMARY, 1, false, false, false, false, down, false, false,
                true, false, true, null));
    }

    static void write(Stage stage, File file) throws IOException {
        writeScene(stage.getScene(), file);
    }

    static void writeScene(javafx.scene.Scene scene, File file) throws IOException {
        WritableImage img = scene.snapshot(null);
        int w = (int) img.getWidth();
        int h = (int) img.getHeight();
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        PixelReader r = img.getPixelReader();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                out.setRGB(x, y, r.getArgb(x, y));
            }
        }
        ImageIO.write(out, "png", file);
        System.out.println("snapshot written: " + file + " (" + w + "x" + h + ")");
    }

    /** Prints nodes wider than the window that have opacity effects (diagnostics). */
    private static void dumpWide(Node n, int depth) {
        double w = n.getBoundsInParent().getWidth();
        if (w > 1500 || n.getOpacity() < 1 && w > 600) {
            System.out.println("  ".repeat(depth) + n.getClass().getSimpleName() + " " + n.getStyleClass() + " w="
                    + Math.round(w) + " h=" + Math.round(n.getBoundsInParent().getHeight()) + " opacity="
                    + n.getOpacity() + " visible=" + n.isVisible());
        }
        if (n instanceof Parent p) {
            for (Node c : p.getChildrenUnmodifiable()) {
                dumpWide(c, depth + 1);
            }
        }
    }
}
