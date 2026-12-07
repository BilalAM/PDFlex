package io.github.pdfx.core;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.pdfx.core.annot.AnnotationInfo;
import io.github.pdfx.core.annot.AnnotationService;
import io.github.pdfx.core.annot.Style;
import io.github.pdfx.core.clean.RedactionService;
import io.github.pdfx.core.clean.SanitizeService;
import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.edit.TextEditService;
import io.github.pdfx.core.forms.FieldInfo;
import io.github.pdfx.core.forms.FormService;
import io.github.pdfx.core.geom.Box;
import io.github.pdfx.core.nav.NavigationService;
import io.github.pdfx.core.nav.OutlineNode;
import io.github.pdfx.core.pages.PageService;
import io.github.pdfx.core.security.SecurityService;
import io.github.pdfx.core.sign.SignatureService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSInteger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionJavaScript;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for the bugs found by the feature audit (one test per confirmed bug). */
class AuditRegressionTest {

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

    private static Style red() {
        return new Style(new float[] {1, 0, 0}, null, 1f, 1f, 12f);
    }

    // ------------------------------------------------------------------ saving

    @Test
    void editedEncryptedDocumentCanBeSavedAndStaysEncrypted() throws Exception {
        Path plain = TestPdfs.textDocument(dir, "plain.pdf", 2);
        session = PdfSession.open(plain, null);
        Path enc = dir.resolve("enc.pdf");
        on(s -> {
            SecurityService.protect(s, new SecurityService.Protection("user", "owner", true, true, true, true, true,
                    true));
            s.save(enc, false);
            return null;
        });
        session.close();
        // open with the open (user) password only, edit, save
        session = PdfSession.open(enc, "user");
        session.execute(AnnotationService.createNote(0, 100, 100, "after", red(), "me")).get(30, TimeUnit.SECONDS);
        Path out = dir.resolve("enc-edited.pdf");
        on(s -> {
            s.save(out, false);
            return null;
        });
        try (PDDocument d = Loader.loadPDF(out.toFile(), "user")) {
            assertThat(d.isEncrypted()).isTrue();
            assertThat(d.getPage(0).getAnnotations()).anyMatch(a -> "after".equals(a.getContents()));
        }
    }

    @Test
    void savingASignedDocumentKeepsItsSignature() throws Exception {
        Path file = TestPdfs.textDocument(dir, "a.pdf", 1);
        session = PdfSession.open(file, null);
        SignatureService.SigningIdentity id = SignatureService.createSelfSigned("Tester", null, null,
                "pw".toCharArray());
        Path signed = dir.resolve("signed.pdf");
        on(s -> {
            SignatureService.sign(s, id, new SignatureService.SignatureRequest("Tester", "ok", null, null), signed);
            return null;
        });
        // unchanged Save As: still fully valid
        Path copy = dir.resolve("copy.pdf");
        on(s -> {
            s.save(copy, false);
            return null;
        });
        assertThat(on(SignatureService::verify)).extracting(SignatureService.SignatureInfo::status)
                .containsExactly(SignatureService.Status.VALID);
        // edited and saved: the signed revision stays intact
        session.execute(AnnotationService.createNote(0, 100, 100, "later", red(), "me")).get(30, TimeUnit.SECONDS);
        on(s -> {
            s.save(copy, false);
            return null;
        });
        assertThat(on(SignatureService::verify)).extracting(SignatureService.SignatureInfo::status)
                .containsExactly(SignatureService.Status.MODIFIED_AFTER_SIGNING);
    }

    @Test
    void saveKeepsFilePermissions() throws Exception {
        Path file = TestPdfs.textDocument(dir, "private.pdf", 1);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        session = PdfSession.open(file, null);
        session.execute(AnnotationService.createNote(0, 100, 100, "x", red(), "me")).get(30, TimeUnit.SECONDS);
        on(s -> {
            s.save(file, false);
            return null;
        });
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file))).isEqualTo("rw-------");
    }

    // ------------------------------------------------------------------ privacy

    @Test
    void sanitizeRemovesJavaScriptFromBookmarks() throws Exception {
        Path file = TestPdfs.textDocument(dir, "a.pdf", 2);
        try (PDDocument d = Loader.loadPDF(file.toFile())) {
            PDOutlineItem first = d.getDocumentCatalog().getDocumentOutline().getFirstChild();
            first.setAction(new PDActionJavaScript("app.alert('x')"));
            d.save(file.toFile());
        }
        session = PdfSession.open(file, null);
        SanitizeService.Report r = on(s -> SanitizeService.sanitize(s, SanitizeService.Options.ALL));
        assertThat(r.scripts()).isEqualTo(1);
    }

    @Test
    void redactingAFieldRemovesItsValue() throws Exception {
        session = PdfSession.open(TestPdfs.formDocument(dir), null);
        on(s -> RedactionService.apply(s, Map.of(0, List.of(new Box(40, 690, 260, 730))), 72));
        Path out = dir.resolve("redacted.pdf");
        on(s -> {
            s.save(out, false);
            return null;
        });
        try (PDDocument d = Loader.loadPDF(out.toFile())) {
            PDAcroForm form = d.getDocumentCatalog().getAcroForm(null);
            assertThat(form.getField("name")).isNull();
        }
        assertThat(new String(Files.readAllBytes(out), java.nio.charset.StandardCharsets.ISO_8859_1))
                .doesNotContain("initial");
    }

    // ------------------------------------------------------------------ pages

    @Test
    void extractWritesOnlyTheSelectedPages() throws Exception {
        Path file = TestPdfs.textDocument(dir, "a.pdf", 8);
        session = PdfSession.open(file, null);
        Path out = dir.resolve("one.pdf");
        on(s -> {
            PageService.extract(s, List.of(2), out.toFile());
            return null;
        });
        try (PDDocument d = Loader.loadPDF(out.toFile())) {
            assertThat(d.getNumberOfPages()).isEqualTo(1);
            // no page object of the source other than the extracted one may be written
            long pageObjects = d.getDocument().getXrefTable().keySet().stream()
                    .map(k -> d.getDocument().getObjectFromPool(k).getObject())
                    .filter(o -> o instanceof COSDictionary c && COSName.PAGE.equals(c.getCOSName(COSName.TYPE)))
                    .count();
            assertThat(pageObjects).isEqualTo(1);
            assertThat(new PDFTextStripper().getText(d)).contains("Page 3").doesNotContain("Page 4");
        }
    }

    @Test
    void deletedPagesAreNotKeptAliveByBookmarks() throws Exception {
        Path file = TestPdfs.textDocument(dir, "a.pdf", 4);
        session = PdfSession.open(file, null);
        session.execute(PageService.delete(List.of(2))).get(30, TimeUnit.SECONDS);
        List<OutlineNode> outline = on(NavigationService::outline);
        assertThat(outline.get(2).destination() == null || outline.get(2).destination().pageIndex() < 0).isTrue();
        Path out = dir.resolve("deleted.pdf");
        on(s -> {
            s.save(out, false);
            return null;
        });
        try (PDDocument d = Loader.loadPDF(out.toFile())) {
            long pageObjects = d.getDocument().getXrefTable().keySet().stream()
                    .map(k -> d.getDocument().getObjectFromPool(k).getObject())
                    .filter(o -> o instanceof COSDictionary c && COSName.PAGE.equals(c.getCOSName(COSName.TYPE)))
                    .count();
            assertThat(pageObjects).isEqualTo(3);
        }
        session.undo().get(30, TimeUnit.SECONDS);
        assertThat(on(NavigationService::outline).get(2).destination().pageIndex()).isEqualTo(2);
    }

    @Test
    void movingPagesKeepsInheritedRotationAndSize() throws Exception {
        // pages 3-4 inherit /Rotate 90 and a MediaBox from an intermediate page-tree node
        Path file = dir.resolve("nested.pdf");
        try (PDDocument d = new PDDocument()) {
            d.addPage(new PDPage(PDRectangle.A4));
            d.addPage(new PDPage(PDRectangle.A4));
            COSDictionary root = d.getPages().getCOSObject();
            COSDictionary node = new COSDictionary();
            node.setItem(COSName.TYPE, COSName.PAGES);
            node.setItem(COSName.PARENT, root);
            node.setInt(COSName.ROTATE, 90);
            node.setItem(COSName.MEDIA_BOX, new PDRectangle(400, 300).getCOSArray());
            COSArray kids = new COSArray();
            for (int i = 0; i < 2; i++) {
                COSDictionary p = new COSDictionary();
                p.setItem(COSName.TYPE, COSName.PAGE);
                p.setItem(COSName.PARENT, node);
                kids.add(p);
            }
            node.setItem(COSName.KIDS, kids);
            node.setItem(COSName.COUNT, COSInteger.get(2));
            root.getCOSArray(COSName.KIDS).add(node);
            root.setInt(COSName.COUNT, 4);
            d.save(file.toFile());
        }
        session = PdfSession.open(file, null);
        session.execute(PageService.move(List.of(3), 0)).get(30, TimeUnit.SECONDS);
        on(s -> {
            assertThat(s.document().getPage(0).getRotation()).isEqualTo(90);
            assertThat(s.document().getPage(0).getMediaBox().getWidth()).isEqualTo(400);
            assertThat(s.document().getPage(3).getRotation()).isEqualTo(90); // the untouched sibling
            return null;
        });
        session.undo().get(30, TimeUnit.SECONDS);
        on(s -> {
            assertThat(s.document().getPage(3).getRotation()).isEqualTo(90);
            assertThat(s.document().getPage(3).getMediaBox().getWidth()).isEqualTo(400);
            return null;
        });
    }

    // ------------------------------------------------------------------ forms and comments

    @Test
    void checkboxWithExportValueCanBeChecked() throws Exception {
        session = PdfSession.open(TestPdfs.checkboxWithExportValue(dir), null);
        FieldInfo f = on(s -> FormService.fieldsForPage(s, 0)).get(0);
        assertThat(f.onValue()).isEqualTo("Export Me");
        session.execute(FormService.setValue(f.id(), f.onValue())).get(30, TimeUnit.SECONDS);
        assertThat(on(s -> FormService.fieldsForPage(s, 0)).get(0).isChecked()).isTrue();
    }

    @Test
    void undoingATextBoxColourChangeRestoresIt() throws Exception {
        session = PdfSession.open(TestPdfs.textDocument(dir, "a.pdf", 1), null);
        session.execute(AnnotationService.createFreeText(0, 100, 500, "Box", red(), "me")).get(30, TimeUnit.SECONDS);
        AnnotationInfo box = on(s -> AnnotationService.list(s, 0)).stream()
                .filter(a -> "Box".equals(a.contents())).findFirst().orElseThrow();
        String before = on(s -> ((org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationFreeText)
                box.annotation()).getDefaultAppearance());
        session.execute(AnnotationService.update(box, null, new float[] {0, 0, 1})).get(30, TimeUnit.SECONDS);
        session.undo().get(30, TimeUnit.SECONDS);
        String after = on(s -> ((org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationFreeText)
                box.annotation()).getDefaultAppearance());
        assertThat(after).isEqualTo(before);
    }

    // ------------------------------------------------------------------ text

    @Test
    void textShownWithTheQuoteOperatorIsEditable() throws Exception {
        Path file = dir.resolve("quote.pdf");
        try (PDDocument d = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            d.addPage(page);
            var res = new org.apache.pdfbox.pdmodel.PDResources();
            COSName f = res.add(new org.apache.pdfbox.pdmodel.font.PDType1Font(
                    org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA));
            page.setResources(res);
            var stream = new org.apache.pdfbox.pdmodel.common.PDStream(d);
            try (var o = stream.createOutputStream()) {
                o.write(("BT /" + f.getName() + " 20 Tf 24 TL 72 760 Td (Line one) Tj (Line two) ' ET").getBytes());
            }
            page.setContents(stream);
            d.save(file.toFile());
        }
        session = PdfSession.open(file, null);
        List<TextEditService.TextRun> runs = on(s -> TextEditService.runs(s, 0));
        assertThat(runs).extracting(TextEditService.TextRun::text).containsExactly("Line one", "Line two");
    }
}
