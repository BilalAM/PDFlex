package io.github.pdfx.core;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.meta.MetadataService;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MetadataTest {

    @TempDir
    Path dir;

    @Test
    void inspectsGeneratedDocument() throws Exception {
        try (PdfSession s = PdfSession.open(TestPdfs.textDocument(dir, "a.pdf", 3), null)) {
            MetadataService.Report r = s.submit(Priority.EDIT, MetadataService::inspect).get();
            assertThat(r.sections()).containsKeys("Document information", "File & format", "Pages", "Viewing",
                    "Structure", "Content", "Security");
            assertThat(r.sections().get("Pages").get("Pages")).isEqualTo("3");
            assertThat(r.sections().get("Pages").get("Page sizes")).contains("Letter").contains("×3");
            assertThat(r.sections().get("Structure").get("Bookmarks")).isEqualTo("3");
            assertThat(r.sections().get("Content").get("   Link")).isEqualTo("1");
            assertThat(r.fonts()).anyMatch(f -> f.name().equals("Helvetica") && f.pages().equals("1–3"));
            assertThat(r.sections().get("Security").get("Encryption")).isEqualTo("None");
        }
    }

    @Test
    void inspectsRealForm() throws Exception {
        Path original = Path.of(System.getProperty("user.home"), "Downloads", "Antrag_auf_Aufenthaltstitel_Juli_2021.pdf");
        Assumptions.assumeTrue(Files.isRegularFile(original), "sample form not available");
        Path copy = Files.copy(original, dir.resolve("antrag.pdf"));
        try (PdfSession s = PdfSession.open(copy, null)) {
            MetadataService.Report r = s.submit(Priority.EDIT, MetadataService::inspect).get();
            r.sections().forEach((k, v) -> System.out.println("[" + k + "] " + v));
            System.out.println("fonts=" + r.fonts().size() + " images=" + r.images().size() + " xmp=" + r.xmp());
            assertThat(r.sections().get("Content").get("Form fields")).isEqualTo("190");
            assertThat(r.images()).isNotEmpty();
        }
    }
}
