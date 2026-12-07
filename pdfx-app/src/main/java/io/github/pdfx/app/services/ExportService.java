package io.github.pdfx.app.services;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.IntConsumer;
import javax.imageio.ImageIO;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;

/** Export pages as images or the document as plain text. */
public final class ExportService {

    private ExportService() {
    }

    /**
     * Renders each page to PNG/JPEG in {@code dir}; returns written files. Each page is a separate
     * background task, so the viewer keeps rendering (its tasks have higher priority) during a long export;
     * images are encoded off the document thread.
     */
    public static CompletableFuture<List<Path>> exportImages(PdfSession session, Path dir, String baseName,
                                                             String format, float dpi, IntConsumer progress) {
        boolean jpeg = format.equalsIgnoreCase("jpg");
        int n = session.pageCount();
        List<Path> out = new ArrayList<>();
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
        for (int i = 0; i < n; i++) {
            int page = i;
            chain = chain.thenCompose(v -> session.submit(Priority.BACKGROUND,
                    s -> new PDFRenderer(s.document()).renderImageWithDPI(page, dpi, ImageType.RGB)))
                    .thenAcceptAsync(img -> {
                        Path f = dir.resolve(String.format("%s-%0" + String.valueOf(n).length() + "d.%s", baseName,
                                page + 1, jpeg ? "jpg" : "png"));
                        try {
                            if (!ImageIO.write(img, jpeg ? "jpg" : "png", f.toFile())) {
                                throw new IOException("No image writer for " + format);
                            }
                        } catch (IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                        out.add(f);
                        if (progress != null) {
                            progress.accept(page + 1);
                        }
                    });
        }
        return chain.thenApply(v -> out);
    }

    public static CompletableFuture<Void> exportText(PdfSession session, Path target) {
        return session.submit(Priority.BACKGROUND, s -> {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            StringWriter w = new StringWriter();
            stripper.writeText(s.document(), w);
            Files.writeString(target, w.toString(), StandardCharsets.UTF_8);
            return null;
        });
    }
}
