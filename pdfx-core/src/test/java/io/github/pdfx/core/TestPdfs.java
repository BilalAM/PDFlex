package io.github.pdfx.core;

import java.io.IOException;
import java.nio.file.Path;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDCheckBox;
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField;

/** Generates small PDFs for tests. */
public final class TestPdfs {

    private TestPdfs() {
    }

    /** {@code pages} Letter pages, each with "Page N" at (72, 700) and "Hello World café" at (72, 650). */
    public static Path textDocument(Path dir, String name, int pages) throws IOException {
        Path file = dir.resolve(name);
        try (PDDocument doc = new PDDocument()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (int i = 0; i < pages; i++) {
                PDPage page = new PDPage(PDRectangle.LETTER);
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.beginText();
                    cs.setFont(font, 24);
                    cs.newLineAtOffset(72, 700);
                    cs.showText("Page " + (i + 1));
                    cs.endText();
                    cs.beginText();
                    cs.setFont(font, 12);
                    cs.newLineAtOffset(72, 650);
                    cs.showText("Hello World café");
                    cs.endText();
                }
            }
            PDDocumentOutline outline = new PDDocumentOutline();
            doc.getDocumentCatalog().setDocumentOutline(outline);
            for (int i = 0; i < pages; i++) {
                PDOutlineItem item = new PDOutlineItem();
                item.setTitle("Chapter " + (i + 1));
                PDPageFitDestination dest = new PDPageFitDestination();
                dest.setPage(doc.getPage(i));
                item.setDestination(dest);
                outline.addLast(item);
            }
            PDAnnotationLink link = new PDAnnotationLink();
            link.setRectangle(new PDRectangle(72, 640, 100, 20));
            PDActionURI uri = new PDActionURI();
            uri.setURI("https://example.org");
            link.setAction(uri);
            doc.getPage(0).getAnnotations().add(link);
            doc.save(file.toFile());
        }
        return file;
    }

    /** One page with a text field "name" and a checkbox "agree". */
    public static Path formDocument(Path dir) throws IOException {
        Path file = dir.resolve("form.pdf");
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            PDAcroForm form = new PDAcroForm(doc);
            doc.getDocumentCatalog().setAcroForm(form);
            PDResources dr = new PDResources();
            dr.put(COSName.HELV, new PDType1Font(Standard14Fonts.FontName.HELVETICA));
            form.setDefaultResources(dr);
            form.setDefaultAppearance("/Helv 0 Tf 0 g");

            PDTextField tf = new PDTextField(form);
            tf.setPartialName("name");
            tf.setDefaultAppearance("/Helv 12 Tf 0 0 0 rg");
            form.getFields().add(tf);
            PDAnnotationWidget w = tf.getWidgets().get(0);
            w.setRectangle(new PDRectangle(50, 700, 200, 24));
            w.setPage(page);
            w.setPrinted(true);
            page.getAnnotations().add(w);
            tf.setValue("initial");

            PDCheckBox cb = new PDCheckBox(form);
            cb.setPartialName("agree");
            form.getFields().add(cb);
            PDAnnotationWidget cw = cb.getWidgets().get(0);
            cw.setRectangle(new PDRectangle(50, 650, 16, 16));
            cw.setPage(page);
            cw.setPrinted(true);
            PDAppearanceDictionary apd = new PDAppearanceDictionary();
            COSDictionary normal = new COSDictionary();
            normal.setItem(COSName.getPDFName("Yes"), box(doc, true));
            normal.setItem(COSName.Off, box(doc, false));
            apd.getCOSObject().setItem(COSName.N, normal);
            cw.setAppearance(apd);
            cw.getCOSObject().setItem(COSName.AS, COSName.Off);
            page.getAnnotations().add(cw);
            doc.save(file.toFile());
        }
        return file;
    }

    /** One page with a checkbox "opt" whose on-state is named "0" and whose /Opt export value is "Export Me". */
    public static Path checkboxWithExportValue(Path dir) throws IOException {
        Path file = dir.resolve("opt.pdf");
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            PDAcroForm form = new PDAcroForm(doc);
            doc.getDocumentCatalog().setAcroForm(form);
            PDCheckBox cb = new PDCheckBox(form);
            cb.setPartialName("opt");
            cb.setExportValues(java.util.List.of("Export Me"));
            form.getFields().add(cb);
            PDAnnotationWidget cw = cb.getWidgets().get(0);
            cw.setRectangle(new PDRectangle(50, 650, 16, 16));
            cw.setPage(page);
            PDAppearanceDictionary apd = new PDAppearanceDictionary();
            COSDictionary normal = new COSDictionary();
            normal.setItem(COSName.getPDFName("0"), box(doc, true));
            normal.setItem(COSName.Off, box(doc, false));
            apd.getCOSObject().setItem(COSName.N, normal);
            cw.setAppearance(apd);
            cw.getCOSObject().setItem(COSName.AS, COSName.Off);
            page.getAnnotations().add(cw);
            doc.save(file.toFile());
        }
        return file;
    }

    private static PDAppearanceStream box(PDDocument doc, boolean filled) throws IOException {
        PDAppearanceStream s = new PDAppearanceStream(doc);
        s.setBBox(new PDRectangle(16, 16));
        s.setResources(new PDResources());
        try (PDPageContentStream cs = new PDPageContentStream(doc, s)) {
            cs.addRect(1, 1, 14, 14);
            if (filled) {
                cs.fill();
            } else {
                cs.stroke();
            }
        }
        return s;
    }
}
