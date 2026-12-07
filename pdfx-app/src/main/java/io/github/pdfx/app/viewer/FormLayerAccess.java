package io.github.pdfx.app.viewer;

/** Public switches for the (package-private) form overlay. */
public final class FormLayerAccess {

    private FormLayerAccess() {
    }

    public static boolean isHighlight() {
        return FormLayer.isHighlight();
    }

    public static void setHighlight(boolean on) {
        FormLayer.setHighlight(on);
    }
}
