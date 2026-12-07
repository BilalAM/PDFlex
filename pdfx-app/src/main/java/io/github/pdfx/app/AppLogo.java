package io.github.pdfx.app;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import javafx.scene.Node;
import javafx.scene.SnapshotParameters;
import javafx.scene.image.Image;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.SVGPath;
import javafx.scene.transform.Scale;

/** The PDFx app mark: a red rounded tile with a white page (folded corner) and text lines. Original artwork. */
public final class AppLogo {

    private AppLogo() {
    }

    /** Vector logo node of {@code size} x {@code size} logical pixels. */
    public static Node mark(double size) {
        double s = size / 64.0; // artwork is designed on a 64 x 64 grid
        Rectangle tile = new Rectangle(64, 64);
        tile.setArcWidth(18);
        tile.setArcHeight(18);
        tile.setFill(new LinearGradient(0, 0, 0, 1, true, CycleMethod.NO_CYCLE,
                new Stop(0, Color.web("#f04438")), new Stop(1, Color.web("#c8102e"))));
        SVGPath page = new SVGPath();
        page.setContent("M20 12 H38 L46 20 V52 H20 Z");
        page.setFill(Color.WHITE);
        SVGPath fold = new SVGPath();
        fold.setContent("M38 12 V20 H46 Z");
        fold.setFill(Color.web("#fbd0cc"));
        SVGPath lines = new SVGPath();
        lines.setContent("M25 28 H41 V31 H25 Z M25 35 H41 V38 H25 Z M25 42 H35 V45 H25 Z");
        lines.setFill(Color.web("#e5252a"));
        javafx.scene.Group art = new javafx.scene.Group(tile, page, fold, lines);
        art.getTransforms().add(new Scale(s, s, 0, 0));
        StackPane box = new StackPane(new javafx.scene.Group(art));
        box.setMinSize(size, size);
        box.setPrefSize(size, size);
        box.setMaxSize(size, size);
        box.getStyleClass().add("app-logo");
        return box;
    }

    /** Raster versions for window icons (call on the FX thread). */
    public static List<Image> icons() {
        List<Image> out = new ArrayList<>();
        for (int size : new int[] {16, 32, 48, 64, 128, 256, 512}) {
            out.add(snapshot(size));
        }
        return out;
    }

    static WritableImage snapshot(int size) {
        Node n = mark(size);
        new javafx.scene.Scene(new javafx.scene.Group(n), Color.TRANSPARENT);
        SnapshotParameters p = new SnapshotParameters();
        p.setFill(Color.TRANSPARENT);
        return n.snapshot(p, null);
    }

    /** Sets the macOS Dock / Windows taskbar icon when the platform supports it. */
    public static void installTaskbarIcon() {
        try {
            if (!java.awt.Taskbar.isTaskbarSupported()) {
                return;
            }
            java.awt.Taskbar tb = java.awt.Taskbar.getTaskbar();
            if (!tb.isSupported(java.awt.Taskbar.Feature.ICON_IMAGE)) {
                return;
            }
            WritableImage img = snapshot(512);
            int w = (int) img.getWidth();
            int h = (int) img.getHeight();
            BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            PixelReader r = img.getPixelReader();
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    out.setRGB(x, y, r.getArgb(x, y));
                }
            }
            tb.setIconImage(out);
        } catch (UnsupportedOperationException | SecurityException e) {
            // not available on this platform
        }
    }
}
