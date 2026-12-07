package io.github.pdfx.app.tools;

import io.github.pdfx.core.content.Paragraph;
import io.github.pdfx.core.content.TextStyle;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.scene.paint.Color;

/**
 * The formatting shown in the Edit panel: used for new text and shapes, and applied to the selected
 * block when the user changes it (FX thread only). The block tool that owns the selection registers as
 * {@link #target} and is told about each change.
 */
public final class EditStyle {

    /** What a format control changed. */
    public enum Change { FONT, SIZE, COLOR, BOLD, ITALIC, UNDERLINE, STRIKE, ALIGN, LIST, LINE_SPACING, PRESET,
        STROKE, FILL, LINE_WIDTH, DASH }

    public interface Target {
        void formatChanged(Change change);
    }

    private static final EditStyle INSTANCE = new EditStyle();

    public final ObjectProperty<String> family = new SimpleObjectProperty<>("Arial");
    public final DoubleProperty size = new SimpleDoubleProperty(12);
    public final ObjectProperty<Color> color = new SimpleObjectProperty<>(Color.web("#222222"));
    public final BooleanProperty bold = new SimpleBooleanProperty();
    public final BooleanProperty italic = new SimpleBooleanProperty();
    public final BooleanProperty underline = new SimpleBooleanProperty();
    public final BooleanProperty strike = new SimpleBooleanProperty();
    public final ObjectProperty<Paragraph.Align> align = new SimpleObjectProperty<>(Paragraph.Align.LEFT);
    public final ObjectProperty<Paragraph.ListType> list = new SimpleObjectProperty<>(Paragraph.ListType.NONE);
    public final DoubleProperty lineSpacing = new SimpleDoubleProperty(1.25);
    public final ObjectProperty<Paragraph.Preset> preset = new SimpleObjectProperty<>(Paragraph.Preset.BODY);

    public final ObjectProperty<Color> stroke = new SimpleObjectProperty<>(Color.web("#1473e6"));
    /** Fill colour of shapes; null = no fill. */
    public final ObjectProperty<Color> fill = new SimpleObjectProperty<>(null);
    public final DoubleProperty lineWidth = new SimpleDoubleProperty(2);
    public final BooleanProperty dashed = new SimpleBooleanProperty();

    /** True while a block's formatting is being loaded into the controls (no change is applied then). */
    private boolean loading;
    private Target target;

    private EditStyle() {
        watch(family, Change.FONT);
        watch(size, Change.SIZE);
        watch(color, Change.COLOR);
        watch(bold, Change.BOLD);
        watch(italic, Change.ITALIC);
        watch(underline, Change.UNDERLINE);
        watch(strike, Change.STRIKE);
        watch(align, Change.ALIGN);
        watch(list, Change.LIST);
        watch(lineSpacing, Change.LINE_SPACING);
        watch(stroke, Change.STROKE);
        watch(fill, Change.FILL);
        watch(lineWidth, Change.LINE_WIDTH);
        watch(dashed, Change.DASH);
    }

    public static EditStyle get() {
        return INSTANCE;
    }

    private void watch(javafx.beans.value.ObservableValue<?> p, Change c) {
        p.addListener((o, a, b) -> {
            if (!loading && target != null) {
                target.formatChanged(c);
            }
        });
    }

    public void setTarget(Target t) {
        this.target = t;
    }

    public Target target() {
        return target;
    }

    /** Applies a preset (Heading 1, Body, ...) to the controls and the selection. */
    public void applyPreset(Paragraph.Preset p) {
        loading = true;
        try {
            preset.set(p);
            size.set(p.size);
            bold.set(p.bold);
            italic.set(p == Paragraph.Preset.QUOTE);
        } finally {
            loading = false;
        }
        if (target != null) {
            target.formatChanged(Change.PRESET);
        }
    }

    /** The text style the controls describe. */
    public TextStyle textStyle() {
        Color c = color.get() == null ? Color.BLACK : color.get();
        return new TextStyle(family.get(), size.get(), rgb(c), bold.get(), italic.get(), underline.get(), strike.get());
    }

    /** Shows a paragraph's formatting in the controls without applying anything. */
    public void load(Paragraph p) {
        loading = true;
        try {
            TextStyle s = p.style();
            family.set(s.family());
            size.set(s.size());
            color.set(Color.color(clamp(s.rgb()[0]), clamp(s.rgb()[1]), clamp(s.rgb()[2])));
            bold.set(s.bold());
            italic.set(s.italic());
            underline.set(s.underline());
            strike.set(s.strike());
            align.set(p.align());
            list.set(p.list());
            lineSpacing.set(p.lineSpacing());
        } finally {
            loading = false;
        }
    }

    /** Shows a shape's formatting in the controls without applying anything. */
    public void load(io.github.pdfx.core.content.Block.Shape s) {
        loading = true;
        try {
            if (s.stroke() != null) {
                stroke.set(Color.color(clamp(s.stroke()[0]), clamp(s.stroke()[1]), clamp(s.stroke()[2])));
            }
            fill.set(s.fill() == null ? null : Color.color(clamp(s.fill()[0]), clamp(s.fill()[1]), clamp(s.fill()[2])));
            lineWidth.set(s.lineWidth());
            dashed.set(s.dashed());
        } finally {
            loading = false;
        }
    }

    private static double clamp(float v) {
        return Math.max(0, Math.min(1, v));
    }

    public static float[] rgb(Color c) {
        return c == null ? null : new float[] {(float) c.getRed(), (float) c.getGreen(), (float) c.getBlue()};
    }
}
