package io.github.pdfx.core;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.forms.FieldInfo;
import io.github.pdfx.core.forms.FieldKind;
import io.github.pdfx.core.forms.FormDesignService;
import io.github.pdfx.core.forms.FormDesignService.Props;
import io.github.pdfx.core.forms.FormDesignService.Type;
import io.github.pdfx.core.forms.FormService;
import io.github.pdfx.core.geom.Box;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FormDesignTest {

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

    private void run(io.github.pdfx.core.undo.Command c) throws Exception {
        session.execute(c).get(30, TimeUnit.SECONDS);
    }

    private List<FieldInfo> fields() throws Exception {
        return on(s -> FormService.fieldsForPage(s, 0));
    }

    @Test
    void everyFieldTypeCanBeCreatedFilledAndSaved() throws Exception {
        session = PdfSession.open(TestPdfs.textDocument(dir, "a.pdf", 1), null);
        run(FormDesignService.add(0, Type.TEXT, new Box(72, 600, 272, 622), Props.defaults(Type.TEXT, "name")));
        run(FormDesignService.add(0, Type.CHECKBOX, new Box(72, 560, 86, 574), Props.defaults(Type.CHECKBOX, "agree")));
        run(FormDesignService.add(0, Type.RADIO, new Box(72, 520, 86, 534),
                Props.defaults(Type.RADIO, "size").withExportValue("S")));
        run(FormDesignService.add(0, Type.RADIO, new Box(120, 520, 134, 534),
                Props.defaults(Type.RADIO, "size").withExportValue("L")));
        run(FormDesignService.add(0, Type.DROPDOWN, new Box(72, 480, 272, 500), Props.defaults(Type.DROPDOWN, "pick")));
        run(FormDesignService.add(0, Type.LIST, new Box(72, 400, 272, 460), Props.defaults(Type.LIST, "list")));
        run(FormDesignService.add(0, Type.BUTTON, new Box(300, 600, 380, 622), Props.defaults(Type.BUTTON, "go")));
        run(FormDesignService.add(0, Type.SIGNATURE, new Box(300, 520, 480, 560), Props.defaults(Type.SIGNATURE, "sig")));
        run(FormDesignService.add(0, Type.DATE, new Box(300, 480, 400, 500), Props.defaults(Type.DATE, "when")));

        List<FieldInfo> f = fields();
        assertThat(f).extracting(FieldInfo::kind).contains(FieldKind.TEXT, FieldKind.CHECKBOX, FieldKind.RADIO,
                FieldKind.COMBO, FieldKind.LIST, FieldKind.PUSH_BUTTON, FieldKind.SIGNATURE);
        assertThat(f.stream().filter(x -> x.fullName().equals("size")).count()).isEqualTo(2); // one group
        boolean hasForm = on(FormService::hasForm);
        assertThat(hasForm).isTrue();

        FieldInfo name = f.stream().filter(x -> x.fullName().equals("name")).findFirst().orElseThrow();
        FieldInfo agree = f.stream().filter(x -> x.fullName().equals("agree")).findFirst().orElseThrow();
        FieldInfo large = f.stream().filter(x -> x.fullName().equals("size") && "L".equals(x.onValue()))
                .findFirst().orElseThrow();
        run(FormService.setValue(name.id(), "Jane"));
        run(FormService.setValue(agree.id(), agree.onValue()));
        run(FormService.setValue(large.id(), "L"));

        Path out = dir.resolve("form.pdf");
        on(s -> {
            s.save(out, false);
            return null;
        });
        try (PDDocument d = Loader.loadPDF(out.toFile())) {
            PDAcroForm form = d.getDocumentCatalog().getAcroForm();
            assertThat(form.getField("name").getValueAsString()).isEqualTo("Jane");
            assertThat(form.getField("agree").getValueAsString()).isEqualTo("Yes");
            assertThat(form.getField("size").getValueAsString()).isEqualTo("L");
            var when = (org.apache.pdfbox.pdmodel.interactive.form.PDTextField) form.getField("when");
            assertThat(FormDesignService.isDate(when)).isTrue();
            assertThat(FormDesignService.dateFormat(when)).isEqualTo("dd.mm.yyyy");
        }
    }

    @Test
    void propertiesMoveDeleteAndUndo() throws Exception {
        session = PdfSession.open(TestPdfs.textDocument(dir, "a.pdf", 1), null);
        run(FormDesignService.add(0, Type.DROPDOWN, new Box(72, 480, 272, 500), Props.defaults(Type.DROPDOWN, "pick")));
        Props p = on(s -> FormDesignService.widgets(s, 0)).get(0).props();
        Props changed = new Props("country", "Your country", true, false, 11, p.textColor(), p.borderColor(),
                p.fillColor(), List.of("Germany | DE", "Pakistan | PK"), "DE", false, 0, false, false, true, false, null,
                null, null);
        run(FormDesignService.update(0, "pick", changed));
        FieldInfo f = fields().get(0);
        assertThat(f.fullName()).isEqualTo("country");
        assertThat(f.required()).isTrue();
        assertThat(f.options()).containsExactly("Germany", "Pakistan");
        assertThat(f.exportValues()).containsExactly("DE", "PK");
        run(FormDesignService.setRect(0, "country", 0, new Box(100, 300, 300, 330)));
        assertThat(fields().get(0).rect().y1()).isEqualTo(300, org.assertj.core.api.Assertions.within(0.01));
        run(FormDesignService.delete(0, "country", 0));
        assertThat(fields()).isEmpty();
        session.undo().get(30, TimeUnit.SECONDS);
        assertThat(fields()).extracting(FieldInfo::fullName).containsExactly("country");
        session.undo().get(30, TimeUnit.SECONDS);
        session.undo().get(30, TimeUnit.SECONDS);
        assertThat(fields()).extracting(FieldInfo::fullName).containsExactly("pick");
    }
}
