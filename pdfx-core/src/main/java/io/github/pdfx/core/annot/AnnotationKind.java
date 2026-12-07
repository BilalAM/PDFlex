package io.github.pdfx.core.annot;

/** Annotation types the editor can create and edit. */
public enum AnnotationKind {
    HIGHLIGHT("Highlight", "Highlight"),
    UNDERLINE("Underline", "Underline"),
    STRIKEOUT("StrikeOut", "Strikethrough"),
    SQUIGGLY("Squiggly", "Squiggly"),
    NOTE("Text", "Sticky Note"),
    FREE_TEXT("FreeText", "Text Box"),
    INK("Ink", "Drawing"),
    SQUARE("Square", "Rectangle"),
    CIRCLE("Circle", "Ellipse"),
    LINE("Line", "Line"),
    POLYGON("Polygon", "Polygon"),
    POLYLINE("PolyLine", "Polyline"),
    STAMP("Stamp", "Stamp"),
    FILE_ATTACHMENT("FileAttachment", "Attachment"),
    REDACT("Redact", "Redaction mark");

    private final String subtype;
    private final String displayName;

    AnnotationKind(String subtype, String displayName) {
        this.subtype = subtype;
        this.displayName = displayName;
    }

    public String subtype() {
        return subtype;
    }

    public String displayName() {
        return displayName;
    }

    public boolean isTextMarkup() {
        return this == HIGHLIGHT || this == UNDERLINE || this == STRIKEOUT || this == SQUIGGLY;
    }

    /** True if PDFBox can regenerate the appearance stream (e.g. after a color change). */
    public boolean hasAppearanceHandler() {
        return this != STAMP && this != FILE_ATTACHMENT && this != REDACT;
    }

    public static AnnotationKind fromSubtype(String subtype) {
        for (AnnotationKind k : values()) {
            if (k.subtype.equals(subtype)) {
                return k;
            }
        }
        return null;
    }
}
