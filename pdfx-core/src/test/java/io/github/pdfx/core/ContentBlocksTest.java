package io.github.pdfx.core;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.pdfx.core.content.Block;
import io.github.pdfx.core.content.BlockService;
import io.github.pdfx.core.content.Paragraph;
import io.github.pdfx.core.content.TextStyle;
import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.edit.TextEditService;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ContentBlocksTest {

    @TempDir
    Path dir;

    private PdfSession session;

    @AfterEach
    void close() {
        if (session != null) {
            session.close();
        }
    }

    private <T> T on(PdfSession.DocTask<T> task) throws Exception {
        return session.submit(Priority.EDIT, task).get(60, TimeUnit.SECONDS);
    }

    private List<Block> blocksNow() throws Exception {
        return on(s -> BlockService.blocks(s, 0));
    }

    static List<Paragraph> sample() {
        TextStyle body = TextStyle.BODY;
        return List.of(Paragraph.Preset.HEADING_1.apply(Paragraph.of("Quarterly Update", body)),
                Paragraph.of("Revenue grew in every region, and the new products were well received by customers "
                        + "in Europe and Asia. Grüße aus München — € 4,500.", body).withAlign(Paragraph.Align.JUSTIFY),
                Paragraph.of("First point", body).withList(Paragraph.ListType.BULLET),
                Paragraph.of("Second point", body.withColor(new float[] {0.8f, 0.1f, 0.1f}).withUnderline(true))
                        .withList(Paragraph.ListType.BULLET));
    }

    @Test
    void textBlockIsRealTextAndCanBeEditedAgain() throws Exception {
        session = PdfSession.open(TestPdfs.textDocument(dir, "a.pdf", 1), null);
        Block b = Block.text("b1", 72, 600, 300, 0, sample());
        session.execute(BlockService.add(0, b)).get(30, TimeUnit.SECONDS);
        List<Block> blocks = on(s -> BlockService.blocks(s, 0));
        assertThat(blocks).hasSize(1);
        assertThat(blocks.get(0).height()).isGreaterThan(40);
        assertThat(blocks.get(0).paragraphs()).hasSize(4);
        // the block's text is ordinary page text (searchable, selectable) ...
        assertThat(on(s -> s.pageText(0)).text()).contains("Quarterly Update").contains("München");
        // ... but not offered as loose runs: it is edited as a block
        List<TextEditService.TextRun> runs = on(s -> TextEditService.runs(s, 0));
        assertThat(runs).noneMatch(r -> r.text().contains("Quarterly"));

        Block changed = blocks.get(0).withParagraphs(List.of(Paragraph.of("Replaced text", TextStyle.BODY)));
        session.execute(BlockService.update(0, "b1", changed)).get(30, TimeUnit.SECONDS);
        assertThat(on(s -> s.pageText(0)).text()).contains("Replaced text").doesNotContain("Quarterly");
        session.undo().get(30, TimeUnit.SECONDS);
        assertThat(on(s -> s.pageText(0)).text()).contains("Quarterly");

        Path out = dir.resolve("out.pdf");
        on(s -> {
            s.save(out, false);
            return null;
        });
        try (PDDocument d = Loader.loadPDF(out.toFile())) {
            String text = new PDFTextStripper().getText(d);
            assertThat(text).contains("Quarterly Update").contains("First point").contains("€ 4,500");
            BufferedImage img = new org.apache.pdfbox.rendering.PDFRenderer(d).renderImageWithDPI(0, 60);
            ImageIO.write(img, "png", dir.resolve("blocks.png").toFile());
        }
        session.close();
        session = PdfSession.open(out, null);
        assertThat(blocksNow()).extracting(Block::id).containsExactly("b1");
    }

    @Test
    void shapesImagesDeleteAndArrange() throws Exception {
        session = PdfSession.open(TestPdfs.textDocument(dir, "a.pdf", 1), null);
        Block line = Block.shape("s1", new Block.Shape(Block.Shape.Type.ARROW, 72, 400, 300, 450,
                new float[] {0, 0, 1}, null, 2, false, 1));
        Block rect = Block.shape("s2", new Block.Shape(Block.Shape.Type.RECTANGLE, 100, 300, 250, 380,
                new float[] {1, 0, 0}, new float[] {1, 1, 0}, 1.5, true, 0.6));
        session.execute(BlockService.add(0, line)).get(30, TimeUnit.SECONDS);
        session.execute(BlockService.add(0, rect)).get(30, TimeUnit.SECONDS);
        BufferedImage img = new BufferedImage(40, 20, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(img, "png", png);
        session.execute(BlockService.addImage(0, Block.image("i1", 300, 300, 80, 40, 0, null), png.toByteArray()))
                .get(30, TimeUnit.SECONDS);
        assertThat(blocksNow()).extracting(Block::id).containsExactly("s1", "s2", "i1");
        session.execute(BlockService.arrange(0, "s1", true)).get(30, TimeUnit.SECONDS);
        assertThat(blocksNow()).extracting(Block::id).containsExactly("s2", "i1", "s1");
        session.execute(BlockService.arrange(0, "i1", false)).get(30, TimeUnit.SECONDS);
        assertThat(blocksNow()).extracting(Block::id).containsExactly("i1", "s2", "s1");
        session.execute(BlockService.delete(0, "s2")).get(30, TimeUnit.SECONDS);
        assertThat(blocksNow()).extracting(Block::id).containsExactly("i1", "s1");
        // the page's own text is untouched by all of this
        assertThat(on(s -> s.pageText(0)).text()).contains("Page 1");
    }

    @Test
    void textOnARotatedPageIsUpright() throws Exception {
        Path file = TestPdfs.textDocument(dir, "a.pdf", 1);
        try (PDDocument d = Loader.loadPDF(file.toFile())) {
            d.getPage(0).setRotation(90);
            d.save(file.toFile());
        }
        session = PdfSession.open(file, null);
        // displayed top-left of a /Rotate 90 page is the PDF origin corner
        Block b = Block.text("r1", 60, 60, 250, 90, List.of(Paragraph.of("Upright words", TextStyle.BODY)));
        session.execute(BlockService.add(0, b)).get(30, TimeUnit.SECONDS);
        var text = on(s -> s.pageText(0));
        int at = text.text().indexOf("Upright");
        assertThat(at).isGreaterThanOrEqualTo(0);
        var g = text.glyphs().get(text.glyphOfChar(at));
        // the baseline runs along +y in PDF space, which is left-to-right on screen for a 90 degree page
        assertThat(g.dirY()).isGreaterThan(0.99);
    }

    @Test
    void turnedBlocksAreDrawnAndKeepTheirAngle() throws Exception {
        session = PdfSession.open(TestPdfs.textDocument(dir, "a.pdf", 1), null);
        Block b = Block.text("t", 100, 500, 200, 0, List.of(Paragraph.of("Turned text", TextStyle.BODY))).withAngle(30);
        session.execute(BlockService.add(0, b)).get(30, TimeUnit.SECONDS);
        Block back = blocksNow().get(0);
        assertThat(back.angle()).isEqualTo(30, org.assertj.core.api.Assertions.within(1e-6));
        assertThat(back.bounds().height()).isGreaterThan(back.baseBounds().height()); // the turned box is taller
        var text = on(s -> s.pageText(0));
        var g = text.glyphs().get(text.glyphOfChar(text.text().indexOf("Turned")));
        assertThat(Math.toDegrees(Math.atan2(g.dirY(), g.dirX()))).isEqualTo(30, org.assertj.core.api.Assertions.within(0.5));
    }
}
