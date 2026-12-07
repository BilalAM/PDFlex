package io.github.pdfx.app.tools;

import java.util.Optional;

/** Services the tool controller needs from its document view. */
public interface ToolHost {

    void status(String message);

    /** Opens an external link after asking the user. */
    void openExternal(String uri);

    /** Multi-line or single-line text prompt. */
    Optional<String> promptText(String title, String header, String initial, boolean multiline);

    /** The saved signature, asking the user to draw one if none exists (or {@code redraw}). */
    Optional<SignatureCodec.Signature> signature(boolean redraw);

    /** Called when text or annotation selection changes (menu enablement). */
    void selectionChanged();

    /** Rotate pages from the page context menu. */
    void rotatePage(int pageIndex, int delta);

    /**
     * Asks once per document before the first change of a signed document's content (the change makes the
     * signatures invalid). True to go ahead.
     */
    default boolean confirmSignedEdit() {
        return true;
    }
}
