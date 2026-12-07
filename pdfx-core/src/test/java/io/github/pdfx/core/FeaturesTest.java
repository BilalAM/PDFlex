package io.github.pdfx.core;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.pdfx.core.annot.AnnotationInfo;
import io.github.pdfx.core.annot.AnnotationService;
import io.github.pdfx.core.annot.Style;
import io.github.pdfx.core.clean.RedactionService;
import io.github.pdfx.core.clean.SanitizeService;
import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.geom.Box;
import io.github.pdfx.core.nav.NavigationService;
import io.github.pdfx.core.nav.OutlineNode;
import io.github.pdfx.core.pages.PageService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FeaturesTest {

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
        return session.submit(Priority.EDIT, task).get(30, TimeUnit.SECONDS);
    }

    private int annotationCount() throws Exception {
        List<AnnotationInfo> l = on(s -> AnnotationService.list(s, 0));
        return l.size();
    }

    @Test
    void undoSurvivesRepeatedSaves() throws Exception {
        Path file = TestPdfs.textDocument(dir, "a.pdf", 2);
        session = PdfSession.open(file, null);
        session.execute(AnnotationService.createNote(0, 100, 500, "one", Style.DEFAULT, "me")).get();
        on(s -> {
            s.save(file, false);
            return null;
        });
        assertThat(session.undoManager().isDirty()).isFalse();
        assertThat(session.undoManager().state().canUndo()).isTrue();
        session.execute(AnnotationService.createNote(0, 200, 500, "two", Style.DEFAULT, "me")).get();
        on(s -> {
            s.save(file, false);
            return null;
        });
        try (PDDocument d = Loader.loadPDF(file.toFile())) {
            assertThat(d.getPage(0).getAnnotations()).hasSize(3); // 2 notes + link
        }
        session.undo().get();
        assertThat(session.undoManager().isDirty()).isTrue();
        session.undo().get();
        assertThat(annotationCount()).isZero();
        on(s -> {
            s.save(file, false);
            return null;
        });
        try (PDDocument d = Loader.loadPDF(file.toFile())) {
            assertThat(d.getPage(0).getAnnotations()).hasSize(1);
        }
        // autosave copy does not change the session
        session.execute(AnnotationService.createNote(0, 100, 500, "three", Style.DEFAULT, "me")).get();
        Path copy = dir.resolve("recovery.pdf");
        boolean ok = on(s -> s.saveCopy(copy));
        assertThat(ok).isTrue();
        assertThat(session.undoManager().isDirty()).isTrue();
        try (PDDocument d = Loader.loadPDF(copy.toFile())) {
            assertThat(d.getPage(0).getAnnotations()).hasSize(2);
        }
    }

    @Test
    void splitAtPagesAndByBookmarks() throws Exception {
        session = PdfSession.open(TestPdfs.textDocument(dir, "a.pdf", 6), null);
        Path out = Files.createDirectory(dir.resolve("out"));
        List<Path> parts = on(s -> PageService.splitAt(s, List.of(2, 5), out, "p"));
        assertThat(parts).hasSize(3);
        try (PDDocument d = Loader.loadPDF(parts.get(1).toFile())) {
            assertThat(d.getNumberOfPages()).isEqualTo(3);
        }
        List<Integer> starts = on(PageService::topLevelBookmarkPages);
        assertThat(starts).containsExactly(0, 1, 2, 3, 4, 5);
    }

    @Test
    void combineAddsBookmarkPerFile() throws Exception {
        Path a = TestPdfs.textDocument(dir, "alpha.pdf", 2);
        Path b = TestPdfs.textDocument(dir, "beta.pdf", 3);
        Path merged = dir.resolve("merged.pdf");
        PageService.merge(List.of(a, b), merged, true);
        session = PdfSession.open(merged, null);
        List<OutlineNode> outline = on(NavigationService::outline);
        assertThat(outline).extracting(OutlineNode::title).containsExactly("alpha", "beta");
        assertThat(outline.get(1).destination().pageIndex()).isEqualTo(2);
        assertThat(outline.get(1).children()).extracting(OutlineNode::title)
                .containsExactly("Chapter 1", "Chapter 2", "Chapter 3");
        assertThat(outline.get(1).children().get(0).destination().pageIndex()).isEqualTo(2);
    }

    @Test
    void sanitizeRemovesMetadataAndComments() throws Exception {
        session = PdfSession.open(TestPdfs.textDocument(dir, "a.pdf", 1), null);
        session.execute(io.github.pdfx.core.meta.DocumentService.setMetadata(
                new io.github.pdfx.core.meta.DocumentService.Metadata("Secret title", "Bob", "", ""))).get();
        session.execute(AnnotationService.createNote(0, 100, 500, "internal", Style.DEFAULT, "me")).get();
        SanitizeService.Report r = on(s -> SanitizeService.sanitize(s,
                new SanitizeService.Options(true, true, true, true, true)));
        assertThat(r.comments()).isEqualTo(1);
        assertThat(on(io.github.pdfx.core.meta.DocumentService::properties).metadata().title()).isEmpty();
        assertThat(on(NavigationService::outline)).isEmpty();
        assertThat(session.undoManager().isDirty()).isTrue();
    }

    @Test
    void redactionRemovesTextUnderneath() throws Exception {
        Path file = TestPdfs.textDocument(dir, "a.pdf", 1);
        session = PdfSession.open(file, null);
        assertThat(on(s -> s.pageText(0)).text()).contains("Hello World");
        int pages = on(s -> RedactionService.apply(s, Map.of(0, List.of(new Box(60, 640, 300, 665))), 100));
        assertThat(pages).isEqualTo(1);
        on(s -> {
            s.save(file, false);
            return null;
        });
        try (PDDocument d = Loader.loadPDF(file.toFile())) {
            String text = new org.apache.pdfbox.text.PDFTextStripper().getText(d);
            // only what was under the mark is gone; the rest of the page is still text
            assertThat(text).doesNotContain("Hello").doesNotContain("World").contains("Page 1");
            // the link overlapped the redacted area and must be gone
            assertThat(d.getPage(0).getAnnotations()).isEmpty();
        }
    }

    @Test
    void repliesFormThreadsAndAreDeletedWithParent() throws Exception {
        session = PdfSession.open(TestPdfs.textDocument(dir, "a.pdf", 1), null);
        session.execute(AnnotationService.createNote(0, 100, 500, "question", Style.DEFAULT, "me")).get();
        AnnotationInfo note = on(s -> AnnotationService.list(s, 0)).get(0);
        session.execute(AnnotationService.reply(note, "answer", "you")).get();
        List<AnnotationInfo> all = on(s -> AnnotationService.list(s, 0));
        assertThat(all).hasSize(2);
        AnnotationInfo reply = all.get(1);
        assertThat(reply.isReply()).isTrue();
        assertThat(reply.replyTo()).isSameAs(note.annotation().getCOSObject());
        session.execute(AnnotationService.delete(note)).get();
        assertThat(annotationCount()).isZero();
        session.undo().get();
        assertThat(annotationCount()).isEqualTo(2);
    }
}
