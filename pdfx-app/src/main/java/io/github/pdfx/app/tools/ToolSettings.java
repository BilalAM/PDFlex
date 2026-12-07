package io.github.pdfx.app.tools;

import io.github.pdfx.core.annot.AnnotationService;
import io.github.pdfx.core.annot.Style;
import java.util.EnumMap;
import java.util.Map;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.scene.paint.Color;

/**
 * Appearance settings for new annotations, shared by all documents. Like Acrobat, every tool keeps its own
 * colour, line width, opacity and fill (a faint highlight does not make the next text box faint), and the
 * settings are remembered between sessions.
 */
public final class ToolSettings {

    private static final java.util.prefs.Preferences PREFS =
            java.util.prefs.Preferences.userRoot().node("io/github/pdfx/tools");
    private static final ToolSettings INSTANCE = new ToolSettings();

    private final Map<ToolKind, ObjectProperty<Color>> colors = new EnumMap<>(ToolKind.class);
    private final Map<ToolKind, DoubleProperty> lineWidths = new EnumMap<>(ToolKind.class);
    private final Map<ToolKind, DoubleProperty> opacities = new EnumMap<>(ToolKind.class);
    private final Map<ToolKind, ObjectProperty<Color>> fills = new EnumMap<>(ToolKind.class);
    private final DoubleProperty fontSize = new SimpleDoubleProperty(PREFS.getDouble("fontSize", 12));
    private ToolKind current = ToolKind.HIGHLIGHT;
    private final ObjectProperty<AnnotationService.StampType> stamp =
            new SimpleObjectProperty<>(AnnotationService.StampType.APPROVED);
    private ToolSettings() {
        for (ToolKind k : ToolKind.values()) {
            String key = k.name();
            Color def = k.defaultColor();
            Color saved = parse(PREFS.get(key + ".color", null));
            ObjectProperty<Color> c = new SimpleObjectProperty<>(saved != null ? saved : def);
            c.addListener((o, a, b) -> PREFS.put(key + ".color", b == null ? "" : b.toString()));
            colors.put(k, c);
            DoubleProperty w = new SimpleDoubleProperty(PREFS.getDouble(key + ".width", 2.0));
            w.addListener((o, a, b) -> PREFS.putDouble(key + ".width", b.doubleValue()));
            lineWidths.put(k, w);
            DoubleProperty op = new SimpleDoubleProperty(PREFS.getDouble(key + ".opacity", 1.0));
            op.addListener((o, a, b) -> PREFS.putDouble(key + ".opacity", b.doubleValue()));
            opacities.put(k, op);
            ObjectProperty<Color> f = new SimpleObjectProperty<>(parse(PREFS.get(key + ".fill", null)));
            f.addListener((o, a, b) -> PREFS.put(key + ".fill", b == null ? "" : b.toString()));
            fills.put(k, f);
        }
        fontSize.addListener((o, a, b) -> PREFS.putDouble("fontSize", b.doubleValue()));
    }

    private static Color parse(String s) {
        try {
            return s == null || s.isBlank() ? null : Color.web(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The tool whose settings the no-argument property methods mean. */
    public void setCurrent(ToolKind k) {
        if (k != null) {
            current = k;
        }
    }

    public DoubleProperty lineWidthProperty(ToolKind k) {
        return lineWidths.get(k);
    }

    public DoubleProperty opacityProperty(ToolKind k) {
        return opacities.get(k);
    }

    public ObjectProperty<Color> fillProperty(ToolKind k) {
        return fills.get(k);
    }

    public static ToolSettings get() {
        return INSTANCE;
    }

    public ObjectProperty<Color> colorProperty(ToolKind kind) {
        return colors.get(kind);
    }

    public DoubleProperty lineWidthProperty() {
        return lineWidths.get(current);
    }

    public DoubleProperty opacityProperty() {
        return opacities.get(current);
    }

    public DoubleProperty fontSizeProperty() {
        return fontSize;
    }

    public ObjectProperty<AnnotationService.StampType> stampProperty() {
        return stamp;
    }

    public ObjectProperty<Color> fillProperty() {
        return fills.get(current);
    }

    public Style styleFor(ToolKind kind) {
        Color c = colors.get(kind).get();
        if (c == null) {
            c = Color.BLACK;
        }
        Color f = kind == ToolKind.RECTANGLE || kind == ToolKind.ELLIPSE ? fills.get(kind).get() : null;
        float op = (float) opacities.get(kind).get();
        if (kind == ToolKind.HIGHLIGHT && op > 0.99f) {
            op = 1f; // highlight uses Multiply blend in its appearance, so full opacity keeps text readable
        }
        return new Style(rgb(c), f == null ? null : rgb(f), op, (float) lineWidths.get(kind).get(),
                (float) fontSize.get());
    }

    public static float[] rgb(Color c) {
        return new float[] {(float) c.getRed(), (float) c.getGreen(), (float) c.getBlue()};
    }

    public static Color color(float[] rgb) {
        if (rgb == null || rgb.length < 3) {
            return Color.GRAY;
        }
        return Color.color(clamp(rgb[0]), clamp(rgb[1]), clamp(rgb[2]));
    }

    private static double clamp(float v) {
        return Math.max(0, Math.min(1, v));
    }
}
