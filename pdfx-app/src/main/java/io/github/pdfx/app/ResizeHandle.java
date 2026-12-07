package io.github.pdfx.app;

import java.util.function.DoubleConsumer;
import javafx.scene.Cursor;
import javafx.scene.layout.Region;

/**
 * A thin vertical grip between a side panel and the document. Dragging it changes the panel's width
 * directly; the width is reported once, when the drag ends (so a saved width never drifts).
 */
public final class ResizeHandle extends Region {

    private double startX;
    private double startWidth;

    /**
     * @param panel       the panel being resized
     * @param panelOnLeft true if the panel is left of the handle (dragging right makes it wider)
     * @param onResized   called with the final width after a drag
     */
    public ResizeHandle(Region panel, boolean panelOnLeft, double min, double max, DoubleConsumer onResized) {
        getStyleClass().add("resize-handle");
        setCursor(Cursor.H_RESIZE);
        setMinWidth(5);
        setPrefWidth(5);
        setMaxWidth(5);
        setOnMousePressed(e -> {
            startX = e.getScreenX();
            startWidth = panel.getWidth();
            e.consume();
        });
        setOnMouseDragged(e -> {
            double dx = e.getScreenX() - startX;
            double w = Math.max(min, Math.min(max, startWidth + (panelOnLeft ? dx : -dx)));
            panel.setPrefWidth(w);
            panel.setMinWidth(w);
            panel.setMaxWidth(w);
            e.consume();
        });
        setOnMouseReleased(e -> {
            if (onResized != null) {
                onResized.accept(panel.getPrefWidth());
            }
            e.consume();
        });
    }

    /** Fixes the width of {@code panel} (used when showing it). */
    public static void setWidth(Region panel, double w) {
        panel.setPrefWidth(w);
        panel.setMinWidth(w);
        panel.setMaxWidth(w);
    }
}
