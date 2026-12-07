package io.github.pdfx.core.annot;

import io.github.pdfx.core.geom.Box;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;

/**
 * Read-only view of an annotation for the UI.
 *
 * @param annotation the underlying PDFBox object; only pass it back to services (worker thread), never
 *                   read it from the UI thread
 * @param rect       /Rect in PDF user space
 * @param color      RGB components 0..1, or null
 * @param kind       one of {@link AnnotationKind}, or null for unsupported types
 * @param replyTo    COS dictionary of the annotation this one replies to (/IRT), or null
 */
public record AnnotationInfo(int pageIndex, String subtype, AnnotationKind kind, String author, String contents,
                             String modified, Box rect, float[] color, boolean locked, PDAnnotation annotation,
                             Object replyTo) {

    public boolean isReply() {
        return replyTo != null;
    }

    public String displayType() {
        return kind != null ? kind.displayName() : subtype;
    }
}
