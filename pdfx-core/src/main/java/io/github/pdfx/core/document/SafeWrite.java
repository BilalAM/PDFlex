package io.github.pdfx.core.document;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import org.apache.pdfbox.pdmodel.PDDocument;

/**
 * Writes a new PDF file safely: first to a temporary file next to the target, then moved into place, so a
 * failure (disk full, a crash) never leaves a half-written file where a good one was.
 */
public final class SafeWrite {

    private SafeWrite() {
    }

    public static void save(PDDocument doc, Path target) throws IOException {
        Path abs = target.toAbsolutePath();
        Path dir = abs.getParent();
        Path tmp = dir.resolve(".pdfx-" + UUID.randomUUID().toString().substring(0, 8) + ".tmp");
        try {
            doc.save(tmp.toFile());
            try {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** {@code file} if it does not exist yet, else "name (2).pdf", "name (3).pdf" ... */
    public static Path unique(Path file) {
        if (!Files.exists(file)) {
            return file;
        }
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 2; i < 10000; i++) {
            Path p = file.resolveSibling(base + " (" + i + ")" + ext);
            if (!Files.exists(p)) {
                return p;
            }
        }
        return file;
    }
}
