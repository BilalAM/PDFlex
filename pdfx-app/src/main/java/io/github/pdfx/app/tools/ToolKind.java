package io.github.pdfx.app.tools;

import io.github.pdfx.app.Icons;
import io.github.pdfx.core.annot.AnnotationKind;
import javafx.scene.paint.Color;

/** Interactive tools of the viewer. */
public enum ToolKind {
    SELECT(Icons.SELECT, "tool.select", null, null),
    HAND(Icons.HAND, "tool.hand", null, null),
    HIGHLIGHT(Icons.HIGHLIGHT, "tool.highlight", AnnotationKind.HIGHLIGHT, Color.web("#ffeb3b")),
    UNDERLINE(Icons.UNDERLINE, "tool.underline", AnnotationKind.UNDERLINE, Color.web("#00a651")),
    STRIKEOUT(Icons.STRIKEOUT, "tool.strikeout", AnnotationKind.STRIKEOUT, Color.web("#e53935")),
    SQUIGGLY(Icons.SQUIGGLY, "tool.squiggly", AnnotationKind.SQUIGGLY, Color.web("#8e24aa")),
    NOTE(Icons.NOTE, "tool.note", AnnotationKind.NOTE, Color.web("#ffd54f")),
    FREE_TEXT(Icons.FREE_TEXT, "tool.freetext", AnnotationKind.FREE_TEXT, Color.web("#000000")),
    INK(Icons.INK, "tool.ink", AnnotationKind.INK, Color.web("#1e40af")),
    RECTANGLE(Icons.RECTANGLE, "tool.rectangle", AnnotationKind.SQUARE, Color.web("#e53935")),
    ELLIPSE(Icons.ELLIPSE, "tool.ellipse", AnnotationKind.CIRCLE, Color.web("#e53935")),
    LINE(Icons.LINE, "tool.line", AnnotationKind.LINE, Color.web("#e53935")),
    ARROW(Icons.ARROW, "tool.arrow", AnnotationKind.LINE, Color.web("#e53935")),
    STAMP(Icons.STAMP, "tool.stamp", AnnotationKind.STAMP, null),
    SIGNATURE(Icons.SIGNATURE, "tool.signature", AnnotationKind.INK, Color.web("#0d1b52")),
    REDACT(Icons.REDACT, "tool.redact", null, null),
    EDIT_TEXT(Icons.EDIT_TEXT, "tool.editText", null, null),
    ADD_IMAGE(Icons.IMAGE, "tool.addImage", null, null),
    // Edit mode: new page content
    ADD_TEXT(Icons.TEXT_ADD, "tool.addText", null, null),
    ADD_LINK(Icons.LINK, "tool.addLink", null, null),
    DRAW_LINE(Icons.LINE, "tool.drawLine", null, null),
    DRAW_ARROW(Icons.ARROW, "tool.drawArrow", null, null),
    DRAW_RECT(Icons.RECTANGLE, "tool.drawRect", null, null),
    DRAW_ELLIPSE(Icons.ELLIPSE, "tool.drawEllipse", null, null),
    // Prepare a form
    FORM_SELECT(Icons.SELECT_ALL, "tool.formSelect", null, null),
    FORM_TEXT(Icons.TEXT_FIELD, "tool.formText", null, null),
    FORM_CHECKBOX(Icons.CHECKBOX, "tool.formCheckbox", null, null),
    FORM_RADIO(Icons.RADIO, "tool.formRadio", null, null),
    FORM_DROPDOWN(Icons.DROPDOWN, "tool.formDropdown", null, null),
    FORM_LIST(Icons.LISTBOX, "tool.formList", null, null),
    FORM_BUTTON(Icons.BUTTON, "tool.formButton", null, null),
    FORM_SIGNATURE(Icons.SIGNATURE, "tool.formSignature", null, null),
    FORM_DATE(Icons.DATE, "tool.formDate", null, null);

    private final String icon;
    private final String textKey;
    private final AnnotationKind creates;
    private final Color defaultColor;

    ToolKind(String icon, String textKey, AnnotationKind creates, Color defaultColor) {
        this.icon = icon;
        this.textKey = textKey;
        this.creates = creates;
        this.defaultColor = defaultColor;
    }

    public String icon() {
        return icon;
    }

    public String textKey() {
        return textKey;
    }

    public AnnotationKind creates() {
        return creates;
    }

    public Color defaultColor() {
        return defaultColor;
    }

    public boolean isTextMarkup() {
        return creates != null && creates.isTextMarkup();
    }

    public boolean hasColor() {
        return defaultColor != null;
    }

    /** Tools of "Prepare a form" (fields are shown as design boxes). */
    public boolean isFormDesign() {
        return name().startsWith("FORM_");
    }

    /** Tools of Edit mode (they work with page content and show content outlines). */
    public boolean isEditMode() {
        return this == EDIT_TEXT || this == ADD_TEXT || this == ADD_IMAGE || this == ADD_LINK || this == DRAW_LINE
                || this == DRAW_ARROW
                || this == DRAW_RECT || this == DRAW_ELLIPSE;
    }

    public boolean hasLineWidth() {
        return this == INK || this == RECTANGLE || this == ELLIPSE || this == LINE || this == ARROW;
    }
}
