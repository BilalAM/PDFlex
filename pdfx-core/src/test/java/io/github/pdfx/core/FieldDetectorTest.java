package io.github.pdfx.core;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.forms.FieldDetector;
import io.github.pdfx.core.forms.FieldInfo;
import io.github.pdfx.core.forms.FieldKind;
import io.github.pdfx.core.forms.FormDesignService;
import io.github.pdfx.core.forms.FormService;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FieldDetectorTest {

    @TempDir
    Path dir;

    @Test
    void linesBoxesSquaresAndUnderscoresBecomeFields() throws Exception {
        Path f = dir.resolve("paper.pdf");
        try (PDDocument d = new PDDocument()) {
            PDPage p = new PDPage(PDRectangle.A4);
            d.addPage(p);
            try (PDPageContentStream cs = new PDPageContentStream(d, p)) {
                cs.moveTo(150, 700);
                cs.lineTo(400, 700);
                cs.stroke();                       // a fill-in line
                cs.addRect(150, 600, 250, 24);
                cs.stroke();                       // a box
                cs.addRect(72, 550, 12, 12);
                cs.stroke();                       // a check box
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 11);
                cs.newLineAtOffset(72, 500);
                cs.showText("Signature: ______________");
                cs.endText();
            }
            d.save(f.toFile());
        }
        try (PdfSession s = PdfSession.open(f, null)) {
            List<FieldDetector.Proposal> found = s.submit(Priority.EDIT, x -> FieldDetector.detect(x, 0)).get();
            assertThat(found).extracting(FieldDetector.Proposal::type).containsExactlyInAnyOrder(
                    FormDesignService.Type.TEXT, FormDesignService.Type.TEXT, FormDesignService.Type.CHECKBOX,
                    FormDesignService.Type.TEXT);
            s.execute(s.submit(Priority.EDIT, x -> FieldDetector.addAll(x, found)).get()).get(30, TimeUnit.SECONDS);
            List<FieldInfo> fields = s.submit(Priority.EDIT, x -> FormService.fieldsForPage(x, 0)).get();
            assertThat(fields).hasSize(4);
            assertThat(fields).extracting(FieldInfo::kind).contains(FieldKind.CHECKBOX);
            // running it again finds nothing new
            assertThat(s.submit(Priority.EDIT, x -> FieldDetector.detect(x, 0)).get()).isEmpty();
            s.execute(FieldDetector.tabOrder(FieldDetector.TabOrder.ROWS)).get(30, TimeUnit.SECONDS);
            String tabs = s.submit(Priority.EDIT, x -> x.page(0).getCOSObject().getNameAsString("Tabs")).get();
            assertThat(tabs).isEqualTo("R");
        }
    }
}
