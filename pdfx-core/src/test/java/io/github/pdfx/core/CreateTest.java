package io.github.pdfx.core;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.pdfx.core.content.CreateService;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CreateTest {

    @TempDir
    Path dir;

    @Test
    void blankImagesAndText() throws Exception {
        Path blank = dir.resolve("blank.pdf");
        CreateService.blank(blank, 3, CreateService.Size.LETTER, true);
        try (PDDocument d = Loader.loadPDF(blank.toFile())) {
            assertThat(d.getNumberOfPages()).isEqualTo(3);
            assertThat(d.getPage(0).getMediaBox().getWidth()).isGreaterThan(d.getPage(0).getMediaBox().getHeight());
        }
        Path img = dir.resolve("a.png");
        ImageIO.write(new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB), "png", img.toFile());
        Path pics = dir.resolve("pics.pdf");
        CreateService.fromImages(pics, List.of(img, img), CreateService.Size.A4, true);
        try (PDDocument d = Loader.loadPDF(pics.toFile())) {
            assertThat(d.getNumberOfPages()).isEqualTo(2);
        }
        StringBuilder md = new StringBuilder("# Report\n\nIntro paragraph that is long enough to wrap.\n- one\n- two\n");
        for (int i = 0; i < 120; i++) {
            md.append("Line ").append(i).append(" of a long text file.\n\n");
        }
        Path text = dir.resolve("text.pdf");
        CreateService.fromText(text, md.toString(), CreateService.Size.A4, "Arial");
        try (PDDocument d = Loader.loadPDF(text.toFile())) {
            assertThat(d.getNumberOfPages()).isGreaterThan(1);
            String all = new PDFTextStripper().getText(d);
            assertThat(all).contains("Report").contains("one").contains("Line 119");
        }
    }
}
