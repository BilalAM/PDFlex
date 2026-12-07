package io.github.pdfx.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.edit.TextEditService;
import io.github.pdfx.core.edit.TextEditService.TextRun;
import io.github.pdfx.core.text.PageText;
import io.github.pdfx.core.text.SearchService;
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
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TextEditTest {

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

    /** Heading in bold, then "Hello " and "World" as two Tj operators in ONE text object (no repositioning). */
    private Path sample() throws Exception {
        Path f = dir.resolve("edit.pdf");
        try (PDDocument d = new PDDocument()) {
            PDPage p = new PDPage(PDRectangle.A4);
            d.addPage(p);
            try (PDPageContentStream cs = new PDPageContentStream(d, p)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD), 20);
                cs.newLineAtOffset(72, 760);
                cs.showText("Original Heading");
                cs.endText();
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                cs.newLineAtOffset(72, 700);
                cs.showText("Hello ");
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.TIMES_ROMAN), 12);
                cs.showText("World");
                cs.endText();
            }
            d.save(f.toFile());
        }
        return f;
    }

    private static double xOf(PageText t, String word) {
        var hits = SearchService.search(t, word, SearchService.Options.DEFAULT);
        assertThat(hits).as("'%s' present", word).isNotEmpty();
        return t.glyphs().get(hits.get(0).firstGlyph()).ox();
    }

    @Test
    void findsRunsWithFontAndColor() throws Exception {
        session = PdfSession.open(sample(), null);
        List<TextRun> runs = on(s -> TextEditService.runs(s, 0));
        assertThat(runs).extracting(TextRun::text).containsExactly("Original Heading", "Hello", "World");
        assertThat(runs.get(0).bold()).isTrue();
        assertThat(runs.get(0).fontSize()).isCloseTo(20, within(0.01));
        assertThat(runs.get(0).baseline()[1]).isCloseTo(760, within(0.01));
        assertThat(runs.get(1).fontName()).contains("Helvetica");
    }

    @Test
    void replacesTextKeepsFollowingTextInPlaceAndUndoes() throws Exception {
        Path file = sample();
        session = PdfSession.open(file, null);
        double worldX = xOf(on(s -> s.pageText(0)), "World");

        // edit the first part of a line; "World" is drawn by the next operator in the same text object
        session.execute(TextEditService.replace(0, 1, "Hello", "Goodbye cruel")).get();
        PageText after = on(s -> s.pageText(0));
        assertThat(after.text()).contains("Goodbye cruel").doesNotContain("Hello");
        assertThat(xOf(after, "World")).isCloseTo(worldX, within(0.01));

        // heading: replace and check it is drawn at the same baseline and size
        session.execute(TextEditService.replace(0, 0, "Original Heading", "Neue Überschrift")).get();
        List<TextRun> runs = on(s -> TextEditService.runs(s, 0));
        TextRun heading = runs.stream().filter(r -> r.text().equals("Neue Überschrift")).findFirst().orElseThrow();
        assertThat(heading.baseline()[1]).isCloseTo(760, within(0.01));
        assertThat(heading.fontSize()).isCloseTo(20, within(0.01));
        assertThat(heading.bold()).isTrue();

        on(s -> {
            s.save(file, false);
            return null;
        });
        try (PDDocument d = Loader.loadPDF(file.toFile())) {
            String text = new PDFTextStripper().getText(d);
            assertThat(text).contains("Neue Überschrift").contains("Goodbye cruel").contains("World")
                    .doesNotContain("Original Heading").doesNotContain("Hello");
        }

        // undo both edits (history survives the save)
        session.undo().get();
        session.undo().get();
        PageText restored = on(s -> s.pageText(0));
        assertThat(restored.text()).contains("Original Heading").contains("Hello").doesNotContain("Goodbye");
        assertThat(xOf(restored, "World")).isCloseTo(worldX, within(0.01));
    }

    @Test
    void deletesText() throws Exception {
        session = PdfSession.open(sample(), null);
        session.execute(TextEditService.replace(0, 0, "Original Heading", "")).get();
        assertThat(on(s -> s.pageText(0)).text()).doesNotContain("Original Heading").contains("World");
    }

    @Test
    void refusesStaleEdits() throws Exception {
        session = PdfSession.open(sample(), null);
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                session.execute(TextEditService.replace(0, 0, "something else", "x")).get())
                .hasRootCauseInstanceOf(IllegalStateException.class);
    }

    /** The user's real-world form (skipped when the file is not present). */
    @Test
    void editsRealGovernmentForm() throws Exception {
        Path original = Path.of(System.getProperty("user.home"), "Downloads", "Antrag_auf_Aufenthaltstitel_Juli_2021.pdf");
        Assumptions.assumeTrue(Files.isRegularFile(original), "sample form not available");
        Path copy = Files.copy(original, dir.resolve("antrag.pdf"));
        session = PdfSession.open(copy, null);
        List<TextRun> runs = on(s -> TextEditService.runs(s, 0));
        TextRun label = runs.stream().filter(r -> r.text().startsWith("Familienname")).findFirst().orElseThrow();
        session.execute(TextEditService.replace(0, label.index(), label.text(), "Nachname/")).get();
        on(s -> {
            s.save(copy, false);
            return null;
        });
        try (PDDocument d = Loader.loadPDF(copy.toFile())) {
            PDFTextStripper st = new PDFTextStripper();
            st.setStartPage(1);
            st.setEndPage(1);
            String text = st.getText(d);
            assertThat(text).contains("Nachname/").doesNotContain("Familienname/").contains("Surname");
            // form fields are untouched
            assertThat(d.getDocumentCatalog().getAcroForm().getFields()).isNotEmpty();
        }
    }
}
