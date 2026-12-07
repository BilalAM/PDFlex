package io.github.pdfx.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.edit.PageObjectService;
import io.github.pdfx.core.edit.PageObjectService.PageObject;
import io.github.pdfx.core.edit.TextEditService;
import io.github.pdfx.core.edit.TextEditService.TextRun;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MoveContentTest {

    @TempDir
    Path dir;

    private PdfSession session;

    @AfterEach
    void close() throws Exception {
        if (session != null) {
            session.closeAsync().get(10, TimeUnit.SECONDS);
        }
    }

    private <T> T on(PdfSession.DocTask<T> task) throws Exception {
        return session.submit(Priority.EDIT, task).get(60, TimeUnit.SECONDS);
    }

    private Path sample() throws Exception {
        Path f = dir.resolve("move.pdf");
        try (PDDocument d = new PDDocument()) {
            PDPage p = new PDPage(PDRectangle.A4);
            d.addPage(p);
            BufferedImage img = new BufferedImage(40, 20, BufferedImage.TYPE_INT_RGB);
            var xobj = LosslessFactory.createFromImage(d, img);
            try (PDPageContentStream cs = new PDPageContentStream(d, p)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.TIMES_BOLD), 18);
                cs.newLineAtOffset(72, 760);
                cs.showText("Move me");
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                cs.showText(" and not me");
                cs.endText();
                cs.drawImage(xobj, 300, 500, 80, 40);
            }
            d.save(f.toFile());
        }
        return f;
    }

    @Test
    void movesTextExactlyAndKeepsFollowingText() throws Exception {
        Path file = sample();
        session = PdfSession.open(file, null);
        List<TextRun> before = on(s -> TextEditService.runs(s, 0));
        TextRun moveMe = before.stream().filter(r -> r.text().equals("Move me")).findFirst().orElseThrow();
        TextRun other = before.stream().filter(r -> r.text().equals("and not me")).findFirst().orElseThrow();

        session.execute(TextEditService.move(0, moveMe.index(), moveMe.text(), 50, -100)).get();
        List<TextRun> after = on(s -> TextEditService.runs(s, 0));
        TextRun moved = after.stream().filter(r -> r.text().equals("Move me")).findFirst().orElseThrow();
        TextRun stayed = after.stream().filter(r -> r.text().equals("and not me")).findFirst().orElseThrow();
        assertThat(moved.baseline()[0]).isCloseTo(moveMe.baseline()[0] + 50, within(0.01));
        assertThat(moved.baseline()[1]).isCloseTo(moveMe.baseline()[1] - 100, within(0.01));
        assertThat(moved.fontName()).isEqualTo(moveMe.fontName()); // the original font, not a substitute
        assertThat(moved.fontSize()).isCloseTo(18, within(0.01));
        assertThat(stayed.baseline()[0]).isCloseTo(other.baseline()[0], within(0.01));
        assertThat(stayed.baseline()[1]).isCloseTo(other.baseline()[1], within(0.01));

        on(s -> {
            s.save(file, false);
            return null;
        });
        try (PDDocument d = Loader.loadPDF(file.toFile())) {
            String text = new org.apache.pdfbox.text.PDFTextStripper().getText(d);
            assertThat(text.split("Move me", -1)).hasSize(2); // exactly once
        }
        session.undo().get();
        TextRun back = on(s -> TextEditService.runs(s, 0)).stream().filter(r -> r.text().equals("Move me"))
                .findFirst().orElseThrow();
        assertThat(back.baseline()[1]).isCloseTo(760, within(0.01));
    }

    @Test
    void movesAndDeletesImages() throws Exception {
        session = PdfSession.open(sample(), null);
        List<PageObject> objs = on(s -> PageObjectService.objects(s, 0));
        assertThat(objs).singleElement().satisfies(o -> {
            assertThat(o.kind()).isEqualTo(PageObjectService.Kind.IMAGE);
            assertThat(o.bounds().x1()).isCloseTo(300, within(0.01));
            assertThat(o.bounds().width()).isCloseTo(80, within(0.01));
        });
        PageObject img = objs.get(0);
        session.execute(PageObjectService.move(0, 0, img.bounds(), -100, 50)).get();
        PageObject moved = on(s -> PageObjectService.objects(s, 0)).get(0);
        assertThat(moved.bounds().x1()).isCloseTo(200, within(0.01));
        assertThat(moved.bounds().y1()).isCloseTo(550, within(0.01));
        assertThat(moved.bounds().y1()).isCloseTo(550, within(0.01));
        assertThat(moved.bounds().height()).isCloseTo(40, within(0.01));
        // repeated moves fold into one wrapper (no growing q/Q nesting)
        for (int k = 0; k < 5; k++) {
            PageObject cur = on(s -> PageObjectService.objects(s, 0)).get(0);
            session.execute(PageObjectService.move(0, 0, cur.bounds(), 1, 0)).get();
        }
        assertThat(on(s -> PageObjectService.objects(s, 0)).get(0).bounds().x1()).isCloseTo(205, within(0.01));
        int depth = on(s -> {
            int d = 0;
            int max = 0;
            for (Object t : new org.apache.pdfbox.pdfparser.PDFStreamParser(s.page(0)).parse()) {
                if (t instanceof org.apache.pdfbox.contentstream.operator.Operator op) {
                    if ("q".equals(op.getName())) {
                        max = Math.max(max, ++d);
                    } else if ("Q".equals(op.getName())) {
                        d--;
                    }
                }
            }
            return max;
        });
        assertThat(depth).isLessThanOrEqualTo(3);
        for (int k = 0; k < 5; k++) {
            PageObject cur = on(s -> PageObjectService.objects(s, 0)).get(0);
            session.execute(PageObjectService.move(0, 0, cur.bounds(), -1, 0)).get();
        }
        moved = on(s -> PageObjectService.objects(s, 0)).get(0);
        // move again and delete
        session.execute(PageObjectService.move(0, 0, moved.bounds(), 10, 10)).get();
        assertThat(on(s -> PageObjectService.objects(s, 0)).get(0).bounds().x1()).isCloseTo(210, within(0.01));
        PageObject latest = on(s -> PageObjectService.objects(s, 0)).get(0);
        session.execute(PageObjectService.delete(0, 0, latest.bounds())).get();
        List<PageObject> none = on(s -> PageObjectService.objects(s, 0));
        assertThat(none).isEmpty();
        while (session.undoManager().state().canUndo()) {
            session.undo().get();
        }
        assertThat(on(s -> PageObjectService.objects(s, 0)).get(0).bounds().x1()).isCloseTo(300, within(0.01));
        // text is untouched by image edits
        assertThat(on(s -> s.pageText(0)).text()).contains("Move me");
    }

    @Test
    void movesLogoOnRealForm() throws Exception {
        Path original = Path.of(System.getProperty("user.home"), "Downloads", "Antrag_auf_Aufenthaltstitel_Juli_2021.pdf");
        Assumptions.assumeTrue(Files.isRegularFile(original), "sample form not available");
        Path copy = Files.copy(original, dir.resolve("antrag.pdf"));
        session = PdfSession.open(copy, null);
        List<PageObject> objs = on(s -> PageObjectService.objects(s, 0));
        System.out.println("objects on page 1: " + objs);
        assertThat(objs).isNotEmpty();
        PageObject logo = objs.get(0);
        session.execute(PageObjectService.move(0, logo.index(), logo.bounds(), -20, -15)).get();
        PageObject moved = on(s -> PageObjectService.objects(s, 0)).get(logo.index());
        assertThat(moved.bounds().x1()).isCloseTo(logo.bounds().x1() - 20, within(0.05));
        // the logo must actually be painted at its new place (its clip rectangle moved with it)
        java.awt.image.BufferedImage img = on(s -> new org.apache.pdfbox.rendering.PDFRenderer(s.document())
                .renderImage(0, 2f));
        org.apache.pdfbox.pdmodel.common.PDRectangle crop = on(s -> s.page(0).getCropBox());
        int dark = 0;
        for (double x = moved.bounds().x1(); x < moved.bounds().x2(); x += 0.5) {
            for (double y = moved.bounds().y1(); y < moved.bounds().y2(); y += 0.5) {
                int px = (int) ((x - crop.getLowerLeftX()) * 2);
                int py = (int) ((crop.getUpperRightY() - y) * 2);
                if (px >= 0 && py >= 0 && px < img.getWidth() && py < img.getHeight()) {
                    int rgb = img.getRGB(px, py);
                    if (((rgb >> 16) & 0xFF) + ((rgb >> 8) & 0xFF) + (rgb & 0xFF) < 300) {
                        dark++;
                    }
                }
            }
        }
        assertThat(dark).as("logo pixels at the new position").isGreaterThan(20);
        on(s -> {
            s.save(copy, false);
            return null;
        });
        try (PDDocument d = Loader.loadPDF(copy.toFile())) {
            assertThat(d.getDocumentCatalog().getAcroForm().getFields()).isNotEmpty();
        }
    }
}
