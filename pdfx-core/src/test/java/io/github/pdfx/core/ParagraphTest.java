package io.github.pdfx.core;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.pdfx.core.content.BlockService;
import io.github.pdfx.core.content.ParagraphService;
import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.edit.TextEditService;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ParagraphTest {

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

    @Test
    void linesAreGroupedAndAParagraphReflows() throws Exception {
        Path f = dir.resolve("p.pdf");
        try (PDDocument d = new PDDocument()) {
            PDPage p = new PDPage(PDRectangle.A4);
            d.addPage(p);
            try (PDPageContentStream cs = new PDPageContentStream(d, p)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD), 16);
                cs.newLineAtOffset(72, 760);
                cs.showText("A heading");
                cs.endText();
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 11);
                cs.setLeading(14);
                cs.newLineAtOffset(72, 730);
                cs.showText("The first line of the paragraph goes here and is fairly");
                cs.newLine();
                cs.showText("long, the second line follows it with the same spacing,");
                cs.newLine();
                cs.showText("and the third line ends the paragraph.");
                cs.endText();
                cs.beginText();
                cs.newLineAtOffset(72, 660);
                cs.showText("A separate paragraph after a gap.");
                cs.endText();
            }
            d.save(f.toFile());
        }
        session = PdfSession.open(f, null);
        List<TextEditService.TextRun> runs = on(s -> TextEditService.runs(s, 0));
        List<ParagraphService.Group> groups = ParagraphService.group(runs);
        assertThat(groups).extracting(g -> g.runs().size()).containsExactly(1, 3, 1);
        ParagraphService.Group para = groups.get(1);
        assertThat(para.text()).startsWith("The first line").endsWith("the paragraph.");
        assertThat(para.lineSpacing()).isEqualTo(14.0 / 11, org.assertj.core.api.Assertions.within(0.01));

        var block = ParagraphService.toBlock(para, "A completely rewritten paragraph. " + para.text(), 0,
                BlockService.newId());
        session.execute(ParagraphService.replace(0, para, block)).get(30, TimeUnit.SECONDS);
        String text = on(s -> s.pageText(0)).text();
        assertThat(text).contains("A heading").contains("A completely rewritten paragraph")
                .contains("A separate paragraph");
        List<io.github.pdfx.core.content.Block> blocks = on(s -> BlockService.blocks(s, 0));
        assertThat(blocks).hasSize(1);
        session.undo().get(30, TimeUnit.SECONDS);
        assertThat(on(s -> s.pageText(0)).text()).doesNotContain("completely rewritten");
    }
}
