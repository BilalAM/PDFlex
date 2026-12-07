package io.github.pdfx.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.forms.FieldInfo;
import io.github.pdfx.core.forms.FieldKind;
import io.github.pdfx.core.forms.FormService;
import io.github.pdfx.core.meta.DocumentService;
import io.github.pdfx.core.nav.NavigationService;
import io.github.pdfx.core.samples.SampleFactory;
import io.github.pdfx.core.sign.SignatureService;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SamplesTest {

    @TempDir
    Path dir;

    private static <T> T on(PdfSession s, PdfSession.DocTask<T> task) throws Exception {
        return s.submit(Priority.EDIT, task).get(60, TimeUnit.SECONDS);
    }

    private static List<?> list(PdfSession s, PdfSession.DocTask<? extends List<?>> task) throws Exception {
        return s.submit(Priority.EDIT, task).get(60, TimeUnit.SECONDS);
    }

    @Test
    void createsAllSamplesAndTheyBehave() throws Exception {
        List<SampleFactory.Sample> samples = SampleFactory.createAll(dir);
        assertThat(samples).hasSize(7);

        // job application: all field kinds, fillable
        try (PdfSession s = PdfSession.open(samples.get(0).file(), null)) {
            List<FieldInfo> fields = on(s, FormService::allFields);
            Map<FieldKind, Long> kinds = fields.stream().collect(Collectors.groupingBy(FieldInfo::kind,
                    Collectors.counting()));
            assertThat(kinds.keySet()).contains(FieldKind.TEXT, FieldKind.COMBO, FieldKind.RADIO, FieldKind.CHECKBOX,
                    FieldKind.LIST, FieldKind.SIGNATURE);
            assertThat(kinds.get(FieldKind.RADIO)).isEqualTo(3); // three widgets of one group
            FieldInfo partTime = fields.stream().filter(f -> f.kind() == FieldKind.RADIO).toList().get(1);
            s.execute(FormService.setValue(partTime.id(), partTime.onValue())).get();
            FieldInfo combo = fields.stream().filter(f -> f.kind() == FieldKind.COMBO).findFirst().orElseThrow();
            s.execute(FormService.setValue(combo.id(), "Software Engineer")).get();
            FieldInfo name = fields.stream().filter(f -> f.fullName().equals("fullName")).findFirst().orElseThrow();
            s.execute(FormService.setValue(name.id(), "Jane Müller")).get();
            List<FieldInfo> after = on(s, FormService::allFields);
            assertThat(after.stream().filter(f -> f.kind() == FieldKind.RADIO).filter(FieldInfo::isChecked)).hasSize(1);
            assertThat(after.stream().filter(f -> f.fullName().equals("position")).findFirst().orElseThrow().value())
                    .isEqualTo("Software Engineer");
        }
        // survey: four rating groups with five options each
        try (PdfSession s = PdfSession.open(samples.get(1).file(), null)) {
            List<FieldInfo> fields = on(s, FormService::allFields);
            assertThat(fields.stream().filter(f -> f.kind() == FieldKind.RADIO)).hasSize(20);
        }
        // registration: fields on two pages
        try (PdfSession s = PdfSession.open(samples.get(2).file(), null)) {
            assertThat(s.pageCount()).isEqualTo(2);
            assertThat(list(s, x -> FormService.fieldsForPage(x, 1))).isNotEmpty();
        }
        // annual report: navigation, labels, layer, attachment, comments, landscape page
        try (PdfSession s = PdfSession.open(samples.get(3).file(), null)) {
            assertThat(s.pageCount()).isEqualTo(6);
            assertThat(s.pages().get(0).label()).isEqualTo("i");
            assertThat(s.pages().get(2).label()).isEqualTo("1");
            assertThat(s.pages().get(5).cropWidth()).isGreaterThan(s.pages().get(5).cropHeight());
            assertThat(list(s, NavigationService::outline)).hasSize(6);
            assertThat(list(s, x -> NavigationService.links(x, 1))).hasSize(4);
            List<DocumentService.Layer> layers = on(s, DocumentService::layers);
            assertThat(layers).extracting(DocumentService.Layer::name).containsExactly("Draft watermark");
            List<DocumentService.Attachment> att = on(s, DocumentService::attachments);
            assertThat(att).extracting(DocumentService.Attachment::name).containsExactly("regional-data.csv");
            assertThat(list(s, x -> io.github.pdfx.core.annot.AnnotationService.list(x, 2))).hasSize(2);
            assertThat(on(s, x -> x.pageText(3)).text()).contains("Revenue").contains("42.6");
        }
        // protected: needs the password, copying not allowed
        assertThatThrownBy(() -> PdfSession.open(samples.get(5).file(), null))
                .isInstanceOf(InvalidPasswordException.class);
        try (PdfSession s = PdfSession.open(samples.get(5).file(), "open")) {
            assertThat(s.permissions().encrypted()).isTrue();
            assertThat(s.permissions().canCopy()).isFalse();
        }
        // signed: valid signature
        try (PdfSession s = PdfSession.open(samples.get(6).file(), null)) {
            List<SignatureService.SignatureInfo> sigs = on(s, SignatureService::verify);
            assertThat(sigs).singleElement().extracting(SignatureService.SignatureInfo::status)
                    .isEqualTo(SignatureService.Status.VALID);
        }
    }
}
