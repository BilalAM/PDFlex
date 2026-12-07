package io.github.pdfx.app.services;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import java.awt.print.PrinterJob;
import java.util.concurrent.CompletableFuture;
import org.apache.pdfbox.printing.Orientation;
import org.apache.pdfbox.printing.PDFPageable;

/**
 * Vector-quality printing through AWT's {@link PrinterJob} and PDFBox's {@link PDFPageable}. The
 * native print dialog and the job run on the document worker: the dialog queries the document, and
 * PDFBox objects must only be touched by that thread. The JavaFX thread stays responsive meanwhile.
 */
public final class PrintService {

    private PrintService() {
    }

    /** Completes with true if printed, false if the user cancelled. */
    public static CompletableFuture<Boolean> print(PdfSession session) {
        PrinterJob job = PrinterJob.getPrinterJob();
        return session.submit(Priority.EDIT, s -> {
            if (!s.permissions().canPrint()) {
                throw new SecurityException(io.github.pdfx.app.I18n.t("error.printNotAllowed"));
            }
            job.setJobName(s.displayName());
            // A fresh PDFPageable uses its own renderer, so form widgets hidden in the viewer are printed.
            job.setPageable(new PDFPageable(s.document(), Orientation.AUTO, false, 0));
            return null;
        }).thenApplyAsync(v -> job.printDialog()) // the dialog must not block the document thread
                .thenCompose(ok -> !ok ? CompletableFuture.completedFuture(false)
                        : session.submit(Priority.EDIT, s -> {
                            job.print();
                            return true;
                        }));
    }
}
