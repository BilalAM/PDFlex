package io.github.pdfx.core;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.pdfx.core.clean.CompressService;
import io.github.pdfx.core.clean.OcrService;
import io.github.pdfx.core.clean.WordExport;
import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConvertTest {

    @TempDir
    Path dir;

    private Path photoPdf() throws Exception {
        Path f = dir.resolve("photo.pdf");
        BufferedImage img = new BufferedImage(2400, 1800, BufferedImage.TYPE_INT_RGB);
        Random r = new Random(1);
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                img.setRGB(x, y, new Color((x / 9 + r.nextInt(30)) % 256, (y / 7) % 256, (x + y) % 256).getRGB());
            }
        }
        try (PDDocument d = new PDDocument()) {
            PDPage p = new PDPage(PDRectangle.A4);
            d.addPage(p);
            try (PDPageContentStream cs = new PDPageContentStream(d, p)) {
                cs.drawImage(LosslessFactory.createFromImage(d, img), 50, 400, 495, 371);
            }
            d.save(f.toFile());
        }
        return f;
    }

    @Test
    void compressMakesBigImagesSmaller() throws Exception {
        Path f = photoPdf();
        long before = Files.size(f);
        try (PdfSession s = PdfSession.open(f, null)) {
            var cmd = CompressService.compress(CompressService.Options.MEDIUM);
            s.execute(cmd).get(120, TimeUnit.SECONDS);
            assertThat(cmd.lastResult().images()).isEqualTo(1);
            Path out = dir.resolve("small.pdf");
            s.submit(Priority.EDIT, x -> {
                x.save(out, false);
                return null;
            }).get();
            assertThat(Files.size(out)).isLessThan(before / 3);
        }
    }

    @Test
    void wordExportContainsTextAndPictures() throws Exception {
        Path f = TestPdfs.textDocument(dir, "a.pdf", 2);
        Path docx = dir.resolve("a.docx");
        try (PdfSession s = PdfSession.open(f, null)) {
            s.submit(Priority.EDIT, x -> {
                WordExport.export(x, docx);
                return null;
            }).get();
        }
        try (ZipFile z = new ZipFile(docx.toFile())) {
            String xml = new String(z.getInputStream(z.getEntry("word/document.xml")).readAllBytes());
            assertThat(xml).contains("Page 1").contains("Page 2").contains("Hello World café").contains("w:br w:type=\"page\"");
        }
        Path pics = dir.resolve("pics.docx");
        try (PdfSession s = PdfSession.open(photoPdf(), null)) {
            s.submit(Priority.EDIT, x -> {
                WordExport.export(x, pics);
                return null;
            }).get();
        }
        try (ZipFile z = new ZipFile(pics.toFile())) {
            assertThat(z.getEntry("word/media/image1.png")).isNotNull();
        }
    }

    @Test
    void ocrTextLayerIsInvisibleButSearchable() throws Exception {
        Path f = photoPdf();
        try (PdfSession s = PdfSession.open(f, null)) {
            // words as Tesseract reports them for a 2480 x 3508 px rendering (A4 at 300 dpi)
            List<OcrService.Word> words = List.of(new OcrService.Word("Invoice", 200, 300, 400, 80),
                    new OcrService.Word("2026", 650, 300, 220, 80));
            s.execute(OcrService.addTextLayer(0, words, 2480, 3508)).get(30, TimeUnit.SECONDS);
            String text = s.submit(Priority.EDIT, x -> x.pageText(0)).get().text();
            assertThat(text).contains("Invoice").contains("2026");
        }
    }
}
