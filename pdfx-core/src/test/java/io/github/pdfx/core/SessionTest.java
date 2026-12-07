package io.github.pdfx.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.pdfx.core.annot.AnnotationInfo;
import io.github.pdfx.core.annot.AnnotationKind;
import io.github.pdfx.core.annot.AnnotationService;
import io.github.pdfx.core.annot.Style;
import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.forms.FieldInfo;
import io.github.pdfx.core.forms.FieldKind;
import io.github.pdfx.core.forms.FormService;
import io.github.pdfx.core.geom.Box;
import io.github.pdfx.core.meta.DocumentService;
import io.github.pdfx.core.nav.LinkInfo;
import io.github.pdfx.core.nav.NavigationService;
import io.github.pdfx.core.nav.OutlineNode;
import io.github.pdfx.core.pages.PageService;
import io.github.pdfx.core.security.SecurityService;
import io.github.pdfx.core.sign.SignatureService;
import io.github.pdfx.core.text.PageText;
import io.github.pdfx.core.text.SearchService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SessionTest {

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

    private List<AnnotationInfo> annots() throws Exception {
        return on(s -> AnnotationService.list(s, 0));
    }

    @Test
    void opensAndReadsPagesOutlineLinks() throws Exception {
        session = PdfSession.open(TestPdfs.textDocument(dir, "a.pdf", 3), null);
        assertThat(session.pageCount()).isEqualTo(3);
        assertThat(session.pages().get(0).cropWidth()).isEqualTo(612);
        List<OutlineNode> outline = on(NavigationService::outline);
        assertThat(outline).extracting(OutlineNode::title).containsExactly("Chapter 1", "Chapter 2", "Chapter 3");
        assertThat(outline.get(2).destination().pageIndex()).isEqualTo(2);
        List<LinkInfo> links = on(s -> NavigationService.links(s, 0));
        assertThat(links).singleElement().extracting(LinkInfo::uri).isEqualTo("https://example.org");
    }

    @Test
    void extractsTextWithGeometryAndSearches() throws Exception {
        session = PdfSession.open(TestPdfs.textDocument(dir, "a.pdf", 2), null);
        PageText text = on(s -> s.pageText(1));
        assertThat(text.text()).contains("Page 2").contains("Hello World café");
        List<SearchService.Hit> hits = SearchService.search(text, "world", SearchService.Options.DEFAULT);
        assertThat(hits).hasSize(1);
        Box b = text.glyphs().get(hits.get(0).firstGlyph()).bounds();
        // "World" starts right of x=72 on the baseline y=650 (12pt text)
        assertThat(b.x1()).isBetween(100.0, 140.0);
        assertThat(b.y1()).isBetween(645.0, 650.0);
        assertThat(b.y2()).isBetween(658.0, 663.0);
        assertThat(SearchService.search(text, "cafe", SearchService.Options.DEFAULT)).hasSize(1);
        assertThat(SearchService.search(text, "cafe", new SearchService.Options(false, false, false))).isEmpty();
        assertThat(SearchService.search(text, "Worl", new SearchService.Options(false, true, true))).isEmpty();
        assertThat(SearchService.search(text, "hello   world", SearchService.Options.DEFAULT)).hasSize(1);
        assertThat(SearchService.search(text, "WORLD", new SearchService.Options(true, false, true))).isEmpty();
        List<double[]> quads = text.lineQuads(hits.get(0).firstGlyph(), hits.get(0).lastGlyph());
        assertThat(quads).hasSize(1);
        assertThat(text.textBetween(hits.get(0).firstGlyph(), hits.get(0).lastGlyph())).isEqualTo("World");
    }

    @Test
    void annotationsUndoRedoSaveReload() throws Exception {
        Path file = TestPdfs.textDocument(dir, "a.pdf", 1);
        session = PdfSession.open(file, null);
        PageText text = on(s -> s.pageText(0));
        var hit = SearchService.search(text, "Hello", SearchService.Options.DEFAULT).get(0);
        List<double[]> quads = text.lineQuads(hit.firstGlyph(), hit.lastGlyph());
        session.execute(AnnotationService.createTextMarkup(0, AnnotationKind.HIGHLIGHT, quads, Style.DEFAULT, "me",
                "Hello")).get();
        session.execute(AnnotationService.createNote(0, 300, 500, "A note", Style.DEFAULT, "me")).get();
        session.execute(AnnotationService.createInk(0, List.of(new double[] {100, 100, 120, 130, 150, 120}),
                Style.DEFAULT, "me")).get();
        session.execute(AnnotationService.createShape(0, AnnotationKind.SQUARE, new Box(200, 200, 300, 260),
                Style.DEFAULT, "me")).get();
        session.execute(AnnotationService.createLine(0, 50, 50, 200, 80, true, Style.DEFAULT, "me")).get();
        session.execute(AnnotationService.createFreeText(0, 300, 400, "Typed\ntext", Style.DEFAULT, "me")).get();
        session.execute(AnnotationService.createStamp(0, 300, 300, AnnotationService.StampType.APPROVED, "me")).get();
        List<AnnotationInfo> list = on(s -> AnnotationService.list(s, 0));
        assertThat(list).extracting(AnnotationInfo::kind).containsExactly(AnnotationKind.HIGHLIGHT,
                AnnotationKind.NOTE, AnnotationKind.INK, AnnotationKind.SQUARE, AnnotationKind.LINE,
                AnnotationKind.FREE_TEXT, AnnotationKind.STAMP);
        assertThat(session.undoManager().isDirty()).isTrue();

        // move twice: merged into one undo step
        AnnotationInfo note = list.get(1);
        session.execute(AnnotationService.move(note, 10, 0)).get();
        session.execute(AnnotationService.move(note, 5, 5)).get();
        AnnotationInfo moved = on(s -> AnnotationService.list(s, 0)).get(1);
        assertThat(moved.rect().x1()).isEqualTo(note.rect().x1() + 15);
        session.undo().get();
        assertThat(on(s -> AnnotationService.list(s, 0)).get(1).rect().x1()).isEqualTo(note.rect().x1());

        session.undo().get(); // removes the stamp
        assertThat(annots()).hasSize(6);
        session.redo().get();
        assertThat(annots()).hasSize(7);

        session.execute(AnnotationService.delete(on(s -> AnnotationService.list(s, 0)).get(0))).get();
        assertThat(annots()).hasSize(6);

        on(s -> {
            s.save(file, false);
            return null;
        });
        assertThat(session.undoManager().isDirty()).isFalse();
        try (PDDocument reloaded = Loader.loadPDF(file.toFile())) {
            List<PDAnnotation> annots = reloaded.getPage(0).getAnnotations();
            // 6 markups + the original link
            assertThat(annots).hasSize(7);
            for (PDAnnotation a : annots) {
                if (!"Link".equals(a.getSubtype())) {
                    assertThat(a.getAppearance()).as(a.getSubtype() + " has appearance").isNotNull();
                    assertThat(a.getAppearance().getNormalAppearance()).isNotNull();
                }
            }
        }
        assertThat(Files.list(dir).filter(p -> p.getFileName().toString().endsWith(".tmp"))).isEmpty();
    }

    @Test
    void pageOperationsAreUndoable() throws Exception {
        session = PdfSession.open(TestPdfs.textDocument(dir, "a.pdf", 4), null);
        session.execute(PageService.rotate(List.of(0, 2), 90)).get();
        assertThat(session.pages().get(0).rotation()).isEqualTo(90);
        assertThat(session.pages().get(2).rotation()).isEqualTo(90);
        session.execute(PageService.delete(List.of(1, 3))).get();
        assertThat(session.pageCount()).isEqualTo(2);
        assertThat(on(s -> s.pageText(1)).text()).contains("Page 3");
        session.undo().get();
        assertThat(session.pageCount()).isEqualTo(4);
        assertThat(on(s -> s.pageText(3)).text()).contains("Page 4");
        session.execute(PageService.move(List.of(3), 0)).get();
        assertThat(on(s -> s.pageText(0)).text()).contains("Page 4");
        assertThat(on(s -> s.pageText(1)).text()).contains("Page 1");
        session.undo().get();
        assertThat(on(s -> s.pageText(0)).text()).contains("Page 1");
        session.execute(PageService.insertBlank(1, null)).get();
        assertThat(session.pageCount()).isEqualTo(5);
        assertThat(on(s -> s.pageText(1)).isEmpty()).isTrue();
        Path other = TestPdfs.textDocument(dir, "b.pdf", 2);
        session.execute(PageService.insertFromFile(other, null, 0)).get();
        assertThat(session.pageCount()).isEqualTo(7);
        assertThatThrownBy(() -> session.execute(PageService.delete(List.of(0, 1, 2, 3, 4, 5, 6))).get())
                .hasRootCauseInstanceOf(IllegalArgumentException.class);
        Path extracted = dir.resolve("extract.pdf");
        on(s -> {
            PageService.extract(s, List.of(2, 3), extracted.toFile());
            return null;
        });
        try (PDDocument d = Loader.loadPDF(extracted.toFile())) {
            assertThat(d.getNumberOfPages()).isEqualTo(2);
        }
        // source document must be unaffected by the extraction
        assertThat(session.pageCount()).isEqualTo(7);
        on(s -> {
            s.save(s.file(), false);
            return null;
        });
        assertThat(session.pageCount()).isEqualTo(7);
    }

    @Test
    void parsesRanges() {
        assertThat(PageService.parseRanges("1-3, 5, 7-", 8)).containsExactly(0, 1, 2, 4, 6, 7);
        assertThatThrownBy(() -> PageService.parseRanges("0", 3)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PageService.parseRanges("2-9", 3)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PageService.parseRanges("x", 3)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fillsFormsAndPersists() throws Exception {
        Path file = TestPdfs.formDocument(dir);
        session = PdfSession.open(file, null);
        List<FieldInfo> fields = on(s -> FormService.fieldsForPage(s, 0));
        assertThat(fields).extracting(FieldInfo::kind).containsExactly(FieldKind.TEXT, FieldKind.CHECKBOX);
        assertThat(fields.get(0).value()).isEqualTo("initial");
        assertThat(fields.get(1).onValue()).isEqualTo("Yes");
        assertThat(fields.get(1).isChecked()).isFalse();
        // interactive widgets are hidden from the page bitmap
        int hidden = on(s -> s.hiddenAnnotations().size());
        assertThat(hidden).isEqualTo(2);

        session.execute(FormService.setValue(fields.get(0).id(), "Jane Doe")).get();
        session.execute(FormService.setValue(fields.get(1).id(), "Yes")).get();
        assertThat(on(s -> FormService.fieldsForPage(s, 0)).get(1).isChecked()).isTrue();
        session.undo().get();
        assertThat(on(s -> FormService.fieldsForPage(s, 0)).get(1).isChecked()).isFalse();
        session.redo().get();
        on(s -> {
            s.save(file, false);
            return null;
        });
        List<FieldInfo> after = on(s -> FormService.fieldsForPage(s, 0));
        assertThat(after.get(0).value()).isEqualTo("Jane Doe");
        assertThat(after.get(1).isChecked()).isTrue();

        session.execute(FormService.resetForm()).get();
        assertThat(on(s -> FormService.fieldsForPage(s, 0)).get(1).isChecked()).isFalse();
    }

    @Test
    void passwordProtectionRoundTrip() throws Exception {
        Path file = TestPdfs.textDocument(dir, "a.pdf", 1);
        session = PdfSession.open(file, null);
        on(s -> {
            SecurityService.protect(s, new SecurityService.Protection("user", "owner", true, false, true, true, true,
                    true));
            s.save(file, false);
            return null;
        });
        assertThat(session.permissions().encrypted()).isTrue();
        assertThat(session.permissions().owner()).isTrue();
        session.closeAsync().get();
        session = null;
        assertThatThrownBy(() -> PdfSession.open(file, null)).isInstanceOf(InvalidPasswordException.class);
        session = PdfSession.open(file, "user");
        assertThat(session.permissions().canCopy()).isFalse();
        assertThat(session.permissions().owner()).isFalse();
        session.closeAsync().get();
        session = PdfSession.open(file, "owner");
        on(s -> {
            SecurityService.removeSecurity(s);
            s.save(file, false);
            return null;
        });
        session.closeAsync().get();
        session = PdfSession.open(file, null);
        assertThat(session.permissions().encrypted()).isFalse();
    }

    @Test
    void signsAndVerifies() throws Exception {
        Path file = TestPdfs.textDocument(dir, "a.pdf", 1);
        Path p12 = dir.resolve("id.p12");
        char[] pwd = "secret".toCharArray();
        SignatureService.createSelfSigned("Test Signer", "test@example.org", p12, pwd);
        SignatureService.SigningIdentity id = SignatureService.loadPkcs12(p12, pwd);
        session = PdfSession.open(file, null);
        Path signed = dir.resolve("signed.pdf");
        on(s -> {
            SignatureService.sign(s, id, new SignatureService.SignatureRequest(null, "Approval", "Berlin", null), signed);
            return null;
        });
        assertThat(session.file()).isEqualTo(signed);
        List<SignatureService.SignatureInfo> infos = on(SignatureService::verify);
        assertThat(infos).hasSize(1);
        SignatureService.SignatureInfo info = infos.get(0);
        assertThat(info.message()).isNotNull();
        assertThat(info.status()).isEqualTo(SignatureService.Status.VALID);
        assertThat(info.signerName()).isEqualTo("Test Signer");
        assertThat(info.trusted()).isFalse();

        // tamper with a byte inside the signed range -> invalid
        byte[] bytes = Files.readAllBytes(signed);
        int idx = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1).indexOf("/Producer");
        int target = idx > 0 ? idx : 20;
        bytes[target + 2] = (byte) (bytes[target + 2] ^ 0x01);
        Path tampered = dir.resolve("tampered.pdf");
        Files.write(tampered, bytes);
        session.closeAsync().get();
        session = PdfSession.open(tampered, null);
        SignatureService.Status st = on(SignatureService::verify).get(0).status();
        assertThat(st).isIn(SignatureService.Status.INVALID, SignatureService.Status.ERROR);
    }

    @Test
    void propertiesAndBookmarks() throws Exception {
        session = PdfSession.open(TestPdfs.textDocument(dir, "a.pdf", 2), null);
        DocumentService.Properties props = on(DocumentService::properties);
        assertThat(props.description()).containsEntry("Pages", "2");
        assertThat(props.fonts()).anyMatch(f -> f.startsWith("Helvetica"));
        session.execute(DocumentService.setMetadata(new DocumentService.Metadata("T", "A", "S", "K"))).get();
        assertThat(on(DocumentService::properties).metadata().title()).isEqualTo("T");
        session.undo().get();
        assertThat(on(DocumentService::properties).metadata().title()).isEmpty();

        session.execute(NavigationService.addBookmark("New", 1)).get();
        assertThat(on(NavigationService::outline)).hasSize(3);
        session.execute(NavigationService.renameBookmark(List.of(2), "Renamed")).get();
        assertThat(on(NavigationService::outline).get(2).title()).isEqualTo("Renamed");
        session.undo().get();
        session.undo().get();
        assertThat(on(NavigationService::outline)).hasSize(2);
        on(s -> {
            NavigationService.deleteBookmark(s, List.of(0));
            return null;
        });
        assertThat(on(NavigationService::outline)).extracting(OutlineNode::title).containsExactly("Chapter 2");
    }

    @Test
    void mergeAndSplit() throws Exception {
        Path a = TestPdfs.textDocument(dir, "a.pdf", 2);
        Path b = TestPdfs.textDocument(dir, "b.pdf", 3);
        Path merged = dir.resolve("merged.pdf");
        PageService.merge(List.of(a, b), merged);
        session = PdfSession.open(merged, null);
        assertThat(session.pageCount()).isEqualTo(5);
        Path out = Files.createDirectory(dir.resolve("split"));
        List<Path> parts = on(s -> PageService.split(s, 2, out, "part"));
        assertThat(parts).hasSize(3);
    }
}
