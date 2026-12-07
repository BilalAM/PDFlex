package io.github.pdfx.core.forms;

public enum FieldKind {
    TEXT, CHECKBOX, RADIO, COMBO, LIST, PUSH_BUTTON, SIGNATURE;

    /** Kinds the UI draws as interactive controls (their widgets are hidden from the page bitmap). */
    public boolean isInteractive() {
        return this == TEXT || this == CHECKBOX || this == RADIO || this == COMBO || this == LIST;
    }
}
