package io.github.pdfx.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PdfxCliTest {

    @TempDir
    Path dir;

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int run(String... args) {
        return new PdfxCli(new PrintStream(out, true), new PrintStream(err, true)).run(args);
    }

    private Path pdf(String name, int pages) throws Exception {
        Path f = dir.resolve(name);
        try (PDDocument d = new PDDocument()) {
            for (int i = 0; i < pages; i++) {
                PDPage p = new PDPage(PDRectangle.A4);
                d.addPage(p);
                try (PDPageContentStream cs = new PDPageContentStream(d, p)) {
                    cs.beginText();
                    cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    cs.newLineAtOffset(50, 700);
                    cs.showText("Page " + (i + 1) + " of " + name);
                    cs.endText();
                }
            }
            d.save(f.toFile());
        }
        return f;
    }

    private int pages(Path f, String password) throws Exception {
        try (PDDocument d = Loader.loadPDF(f.toFile(), password)) {
            return d.getNumberOfPages();
        }
    }

    @Test
    void usageAndErrors() {
        assertThat(run()).isEqualTo(2);
        assertThat(run("help")).isZero();
        assertThat(out.toString()).contains("combine");
        assertThat(run("bogus", "x.pdf")).isEqualTo(2);
        assertThat(run("info", dir.resolve("missing.pdf").toString())).isEqualTo(2);
        assertThat(err.toString()).contains("File not found");
    }

    @Test
    void unknownOptionsAndBadNumbersAreUsageErrors() throws Exception {
        Path a = pdf("a.pdf", 3);
        assertThat(run("rotate", a.toString(), "--page", "2")).isEqualTo(2);
        assertThat(err.toString()).contains("Unknown option --page");
        assertThat(run("split", a.toString(), "--every", "abc")).isEqualTo(2);
        assertThat(run("split", a.toString(), "--every", "1", "--at", "2")).isEqualTo(2);
        assertThat(run("delete", a.toString(), "--pages", "0")).isEqualTo(2);
    }

    @Test
    void textOfAPageListPrintsOnlyThosePages() throws Exception {
        Path a = pdf("a.pdf", 5);
        assertThat(run("text", a.toString(), "--pages", "1,5")).isZero();
        assertThat(out.toString()).contains("Page 1 of").contains("Page 5 of").doesNotContain("Page 3 of");
    }

    @Test
    void modifyingAnEncryptedFileWorks() throws Exception {
        Path a = pdf("a.pdf", 3);
        Path enc = dir.resolve("enc.pdf");
        assertThat(run("protect", a.toString(), "--owner", "o", "--user", "u", "--out", enc.toString())).isZero();
        Path out2 = dir.resolve("enc-del.pdf");
        assertThat(run("delete", enc.toString(), "--password", "o", "--pages", "1", "--out", out2.toString()))
                .isZero();
        assertThat(pages(out2, "u")).isEqualTo(2);
    }

    @Test
    void infoAndText() throws Exception {
        Path a = pdf("a.pdf", 3);
        assertThat(run("info", a.toString())).isZero();
        assertThat(out.toString()).contains("Pages:").contains("3");
        out.reset();
        assertThat(run("text", a.toString(), "--pages", "2")).isZero();
        assertThat(out.toString()).contains("Page 2 of a.pdf").doesNotContain("Page 1 of");
    }

    @Test
    void combineExtractSplitRotateDelete() throws Exception {
        Path a = pdf("a.pdf", 2);
        Path b = pdf("b.pdf", 3);
        Path merged = dir.resolve("m.pdf");
        assertThat(run("combine", merged.toString(), a.toString(), b.toString())).isZero();
        assertThat(pages(merged, "")).isEqualTo(5);
        Path ex = dir.resolve("ex.pdf");
        assertThat(run("extract", merged.toString(), "--pages", "2-3", "--out", ex.toString())).isZero();
        assertThat(pages(ex, "")).isEqualTo(2);
        Path parts = dir.resolve("parts");
        assertThat(run("split", merged.toString(), "--at", "3", "--dir", parts.toString())).isZero();
        try (var files = Files.list(parts)) {
            assertThat(files.count()).isEqualTo(2);
        }
        assertThat(run("rotate", merged.toString(), "--pages", "1", "--degrees", "90")).isZero();
        try (PDDocument d = Loader.loadPDF(dir.resolve("m-rotated.pdf").toFile())) {
            assertThat(d.getPage(0).getRotation()).isEqualTo(90);
        }
        assertThat(run("delete", merged.toString(), "--pages", "1-2", "--out", dir.resolve("d.pdf").toString())).isZero();
        assertThat(pages(dir.resolve("d.pdf"), "")).isEqualTo(3);
    }

    @Test
    void protectDecryptSanitize() throws Exception {
        Path a = pdf("a.pdf", 1);
        Path p = dir.resolve("p.pdf");
        assertThat(run("protect", a.toString(), "--owner", "own", "--user", "usr", "--out", p.toString())).isZero();
        assertThat(pages(p, "usr")).isEqualTo(1);
        Path dec = dir.resolve("dec.pdf");
        assertThat(run("decrypt", p.toString(), "--password", "own", "--out", dec.toString())).isZero();
        try (PDDocument d = Loader.loadPDF(dec.toFile())) {
            assertThat(d.isEncrypted()).isFalse();
        }
        assertThat(run("sanitize", a.toString())).isZero();
        assertThat(Files.exists(dir.resolve("a-sanitized.pdf"))).isTrue();
    }
}
