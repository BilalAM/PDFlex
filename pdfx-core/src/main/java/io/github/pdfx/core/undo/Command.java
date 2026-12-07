package io.github.pdfx.core.undo;

import io.github.pdfx.core.document.PdfSession;

/**
 * A reversible modification of a document. Both methods run on the document worker thread.
 */
public interface Command {

    /** Human readable name shown in the Edit menu ("Undo Add Highlight"). */
    String name();

    void execute(PdfSession session) throws Exception;

    void undo(PdfSession session) throws Exception;

    /** Commands of the same kind on the same object may merge (e.g. successive moves). */
    default boolean mergeWith(Command next) {
        return false;
    }
}
