package io.github.pdfx.core.samples;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.sign.SignatureService;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDDocumentNameDictionary;
import org.apache.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.PageMode;
import org.apache.pdfbox.pdmodel.common.PDPageLabelRange;
import org.apache.pdfbox.pdmodel.common.PDPageLabels;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification;
import org.apache.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.color.PDColor;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceRGB;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.graphics.optionalcontent.PDOptionalContentGroup;
import org.apache.pdfbox.pdmodel.graphics.optionalcontent.PDOptionalContentProperties;
import org.apache.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionGoTo;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationHighlight;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationText;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitWidthDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDCheckBox;
import org.apache.pdfbox.pdmodel.interactive.form.PDComboBox;
import org.apache.pdfbox.pdmodel.interactive.form.PDListBox;
import org.apache.pdfbox.pdmodel.interactive.form.PDRadioButton;
import org.apache.pdfbox.pdmodel.interactive.form.PDSignatureField;
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField;

/**
 * Builds a set of realistic sample documents that exercise the viewer and editor: several kinds of
 * fillable forms and complex documents (report with navigation, charts, layers, attachments; a
 * password-protected and a digitally signed contract).
 */
public final class SampleFactory {

    /** A generated sample. */
    public record Sample(Path file, String title, String description, String password) {
    }

    private static final PDFont REGULAR = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    private static final PDFont BOLD = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
    private static final PDFont ITALIC = new PDType1Font(Standard14Fonts.FontName.HELVETICA_OBLIQUE);
    private static final float[] BRAND = {0.12f, 0.31f, 0.75f};
    private static final float[] DARK = {0.12f, 0.14f, 0.18f};
    private static final float[] MUTED = {0.42f, 0.45f, 0.5f};
    private static final float[] LINE = {0.78f, 0.8f, 0.84f};

    private SampleFactory() {
    }

    /** The samples that {@link #createAll} produces in {@code dir} (without creating anything). */
    public static List<Sample> describe(Path dir) {
        return List.of(
                new Sample(dir.resolve("01 Job Application Form.pdf"), "Job application form",
                        "Fillable form: text fields, dropdown, radio buttons, checkboxes, list, comments box, "
                                + "signature", null),
                new Sample(dir.resolve("02 Customer Survey.pdf"), "Customer survey",
                        "Rating scales (radio buttons), multiple-choice checkboxes and free-text answers", null),
                new Sample(dir.resolve("03 Membership Registration.pdf"), "Membership registration",
                        "Two-page form with address, payment choice and consent checkboxes", null),
                new Sample(dir.resolve("04 Annual Report 2026.pdf"), "Annual report",
                        "Cover, clickable contents, bookmarks, tables, charts, images, landscape page, "
                                + "a hideable layer, an attached spreadsheet and comments", null),
                new Sample(dir.resolve("05 Service Agreement.pdf"), "Service agreement",
                        "Two-page contract ready to be signed", null),
                new Sample(dir.resolve("06 Confidential (password open).pdf"), "Password-protected document",
                        "Opens with the password \"open\"; copying is not allowed", "open"),
                new Sample(dir.resolve("07 Signed Agreement.pdf"), "Digitally signed agreement",
                        "Signed with a self-signed digital ID: shows a valid signature banner", null));
    }

    /** True if every sample file exists in {@code dir}. */
    public static boolean present(Path dir) {
        return describe(dir).stream().allMatch(x -> Files.isRegularFile(x.file()));
    }

    /** Creates all samples in {@code dir} (created if needed) and returns them in display order. */
    public static List<Sample> createAll(Path dir) throws IOException {
        Files.createDirectories(dir);
        List<Sample> out = describe(dir);
        jobApplication(out.get(0).file());
        survey(out.get(1).file());
        registration(out.get(2).file());
        annualReport(out.get(3).file());
        contract(out.get(4).file());
        protectedCopy(out.get(4).file(), out.get(5).file());
        signedCopy(out.get(4).file(), out.get(6).file());
        return out;
    }

    // ==================================================================================== forms

    static Path jobApplication(Path target) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            info(doc, "Job Application", "PDFx Samples", "Employment application form");
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            Form f = new Form(doc);
            try (Canvas c = new Canvas(doc, page)) {
                c.banner("Job Application", "Please complete all sections. Fields marked * are required.");
                float y = 700;
                c.section(y, "1. Personal details");
                y -= 46;
                f.text(c, page, "fullName", "Full name *", 50, y, 300, true);
                f.text(c, page, "dateOfBirth", "Date of birth", 370, y, 175, false);
                y -= 48;
                f.text(c, page, "email", "Email address *", 50, y, 300, true);
                f.text(c, page, "phone", "Phone", 370, y, 175, false);
                y -= 48;
                f.text(c, page, "address", "Street address", 50, y, 495, false);
                y -= 60;
                c.section(y, "2. Position");
                y -= 46;
                f.combo(c, page, "position", "Position applied for *", 50, y, 300,
                        List.of("Please choose…", "Software Engineer", "Product Designer", "Sales Manager",
                                "Customer Support", "Accountant"));
                f.text(c, page, "startDate", "Earliest start date", 370, y, 175, false);
                y -= 50;
                c.label(50, y + 14, "Employment type *");
                f.radio(c, page, "employment", 50, y - 6, List.of("Full-time", "Part-time", "Contract"));
                y -= 44;
                c.label(50, y + 14, "Where did you hear about us?");
                f.checkboxes(c, page, List.of("heardWebsite", "heardFriend", "heardSocial", "heardFair"), 50, y - 6,
                        List.of("Website", "A friend", "Social media", "Job fair"));
                y -= 48;
                c.section(y, "3. Skills and experience");
                y -= 34;
                f.list(c, page, "languages", "Languages (choose several)", 50, y - 46, 170, 58,
                        List.of("English", "German", "French", "Spanish", "Urdu", "Arabic", "Chinese"));
                f.multiline(c, page, "experience", "Relevant experience", 240, y - 46, 305, 58);
                y -= 100;
                c.section(y, "4. Declaration");
                y -= 22;
                c.paragraph(50, y, 495, 9.5f, "I confirm that the information given in this form is true and "
                        + "complete. I understand that any false statement may lead to my application being rejected.");
                y -= 36;
                f.checkbox(c, page, "confirm", 50, y, "I agree to the processing of my personal data *");
                y -= 42;
                f.text(c, page, "signDate", "Date", 50, y, 150, false);
                f.signature(c, page, "applicantSignature", "Signature", 230, y, 315);
                c.footer("PDFx sample · Job Application", 1, 1);
            }
            f.finish();
            doc.save(target.toFile());
        }
        return target;
    }

    static Path survey(Path target) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            info(doc, "Customer Satisfaction Survey", "PDFx Samples", "Survey with rating scales");
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            Form f = new Form(doc);
            try (Canvas c = new Canvas(doc, page)) {
                c.banner("Customer Satisfaction Survey", "It takes about two minutes. Thank you for your feedback!");
                float y = 700;
                String[] questions = {"How satisfied are you with our product overall?",
                    "How easy was it to get started?", "How helpful was our support team?",
                    "How likely are you to recommend us to a friend?"};
                List<String> scale = List.of("Very poor", "Poor", "Okay", "Good", "Excellent");
                c.section(y, "Ratings");
                y -= 26;
                for (int q = 0; q < questions.length; q++) {
                    c.text(BOLD, 10.5f, DARK, 50, y, (q + 1) + ". " + questions[q]);
                    f.radio(c, page, "q" + (q + 1), 64, y - 26, scale);
                    y -= 56;
                }
                c.section(y, "Which features do you use?");
                y -= 30;
                f.checkboxes(c, page, List.of("featView", "featEdit", "featForms", "featSign"), 50, y,
                        List.of("Viewing", "Editing", "Forms", "Signing"));
                y -= 26;
                f.checkboxes(c, page, List.of("featOrganize", "featProtect", "featComments", "featOther"), 50, y,
                        List.of("Organize pages", "Passwords", "Comments", "Other"));
                y -= 44;
                c.section(y, "Anything else?");
                y -= 30;
                f.multiline(c, page, "comments", "Your comments", 50, y - 80, 495, 92);
                y -= 136;
                f.text(c, page, "surveyName", "Name (optional)", 50, y, 240, false);
                f.text(c, page, "surveyEmail", "Email (optional)", 305, y, 240, false);
                c.footer("PDFx sample · Customer Survey", 1, 1);
            }
            f.finish();
            doc.save(target.toFile());
        }
        return target;
    }

    static Path registration(Path target) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            info(doc, "Membership Registration", "PDFx Samples", "Two-page registration form");
            Form f = new Form(doc);
            PDPage p1 = new PDPage(PDRectangle.A4);
            PDPage p2 = new PDPage(PDRectangle.A4);
            doc.addPage(p1);
            doc.addPage(p2);
            try (Canvas c = new Canvas(doc, p1)) {
                c.banner("Membership Registration", "City Sports Club · Page 1 of 2");
                float y = 700;
                c.section(y, "Member");
                y -= 46;
                f.combo(c, p1, "title", "Title", 50, y, 90, List.of("", "Mr", "Ms", "Mx", "Dr"));
                f.text(c, p1, "firstName", "First name *", 155, y, 190, true);
                f.text(c, p1, "lastName", "Last name *", 360, y, 185, true);
                y -= 48;
                f.text(c, p1, "street", "Street and number", 50, y, 330, false);
                f.text(c, p1, "zip", "Postcode", 395, y, 150, false);
                y -= 48;
                f.text(c, p1, "city", "City", 50, y, 230, false);
                f.combo(c, p1, "country", "Country", 295, y, 250,
                        List.of("Germany", "Austria", "Switzerland", "Pakistan", "United Kingdom", "Other"));
                y -= 60;
                c.section(y, "Membership type");
                y -= 34;
                f.radio(c, p1, "plan", 50, y, List.of("Basic (€19/month)", "Plus (€29/month)", "Family (€49/month)"));
                y -= 44;
                c.label(50, y + 14, "Interests");
                f.checkboxes(c, p1, List.of("swim", "gym", "tennis", "yoga"), 50, y - 6,
                        List.of("Swimming", "Gym", "Tennis", "Yoga"));
                c.footer("PDFx sample · Registration", 1, 2);
            }
            try (Canvas c = new Canvas(doc, p2)) {
                c.banner("Membership Registration", "Page 2 of 2");
                float y = 700;
                c.section(y, "Payment");
                y -= 34;
                f.radio(c, p2, "payment", 50, y, List.of("Direct debit", "Bank transfer", "Card"));
                y -= 48;
                f.text(c, p2, "iban", "IBAN (for direct debit)", 50, y, 330, false);
                f.text(c, p2, "bic", "BIC", 395, y, 150, false);
                y -= 60;
                c.section(y, "Consent");
                y -= 26;
                f.checkbox(c, p2, "terms", 50, y, "I accept the membership terms *");
                y -= 24;
                f.checkbox(c, p2, "newsletter", 50, y, "Send me the monthly newsletter");
                y -= 24;
                f.checkbox(c, p2, "photos", 50, y, "Photos of me may be used in club publications");
                y -= 50;
                f.text(c, p2, "regDate", "Date", 50, y, 150, false);
                f.signature(c, p2, "memberSignature", "Signature of member", 230, y, 315);
                c.footer("PDFx sample · Registration", 2, 2);
            }
            f.finish();
            doc.save(target.toFile());
        }
        return target;
    }

    // ==================================================================================== report

    static Path annualReport(Path target) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            info(doc, "Northwind Annual Report 2026", "Northwind Ltd. (fictional)",
                    "Sample report with navigation, charts, layers and attachments");
            doc.getDocumentInformation().setKeywords("annual report, sample, charts, PDFx");
            PDOptionalContentProperties ocp = new PDOptionalContentProperties();
            PDOptionalContentGroup draft = new PDOptionalContentGroup("Draft watermark");
            ocp.addGroup(draft);
            doc.getDocumentCatalog().setOCProperties(ocp);

            PDPage cover = new PDPage(PDRectangle.A4);
            PDPage toc = new PDPage(PDRectangle.A4);
            PDPage summary = new PDPage(PDRectangle.A4);
            PDPage finance = new PDPage(PDRectangle.A4);
            PDPage ops = new PDPage(PDRectangle.A4);
            PDPage appendix = new PDPage(new PDRectangle(PDRectangle.A4.getHeight(), PDRectangle.A4.getWidth()));
            for (PDPage p : List.of(cover, toc, summary, finance, ops, appendix)) {
                doc.addPage(p);
            }
            int total = 6;

            // ---- cover
            try (Canvas c = new Canvas(doc, cover)) {
                c.fill(new float[] {0.09f, 0.2f, 0.5f}, 0, 520, 595, 322);
                c.fill(BRAND, 0, 500, 595, 20);
                c.logo(50, 740, 34);
                c.text(BOLD, 14, new float[] {1, 1, 1}, 96, 748, "NORTHWIND");
                c.text(BOLD, 40, new float[] {1, 1, 1}, 50, 640, "Annual Report");
                c.text(REGULAR, 40, new float[] {0.75f, 0.85f, 1f}, 50, 596, "2026");
                c.text(REGULAR, 13, new float[] {0.85f, 0.9f, 1f}, 50, 560,
                        "Growing responsibly · Results, operations and outlook");
                c.paragraph(50, 440, 495, 11, "This is a sample document generated by PDFx. It shows the kinds of "
                        + "content a real-world PDF contains: a clickable table of contents and bookmarks, page labels "
                        + "(this cover is page i), tables, vector charts, images, a landscape appendix, an optional "
                        + "layer you can hide, an attached spreadsheet and review comments. All figures are "
                        + "fictional.");
                c.text(REGULAR, 10, MUTED, 50, 80, "Northwind Ltd. · 1 Harbour Street · Example City");
            }

            // ---- table of contents (links added after layout)
            String[][] entries = {{"1", "Executive summary", "1"}, {"2", "Financial results", "2"},
                {"3", "Operations", "3"}, {"A", "Appendix A – Regional data", "4"}};
            PDPage[] targets = {summary, finance, ops, appendix};
            try (Canvas c = new Canvas(doc, toc)) {
                c.text(BOLD, 26, DARK, 50, 760, "Contents");
                c.rule(50, 748, 545);
                float y = 710;
                for (int k = 0; k < entries.length; k++) {
                    c.text(BOLD, 13, BRAND, 50, y, entries[k][0]);
                    c.text(REGULAR, 13, DARK, 80, y, entries[k][1]);
                    c.dots(80 + REGULAR.getStringWidth(entries[k][1]) / 1000 * 13 + 8, 520, y);
                    c.text(REGULAR, 13, DARK, 530, y, entries[k][2]);
                    link(toc, new PDRectangle(48, y - 5, 500, 20), targets[k]);
                    y -= 34;
                }
                c.paragraph(50, y - 10, 495, 10, "Tip: click an entry to jump to it, or open the Bookmarks panel. "
                        + "Page numbers in the toolbar follow the document's page labels.");
                c.footer("Northwind Annual Report 2026", 2, total);
            }

            // ---- executive summary
            String keySentence = "Revenue grew 18% to €42.6 million, our best year so far.";
            float keyY;
            try (Canvas c = new Canvas(doc, summary)) {
                c.watermark(draft);
                c.chapter("1", "Executive summary");
                float y = c.paragraph(50, 700, 495, 11, "2026 was a year of strong, balanced growth. We expanded into "
                        + "two new regions, launched three products and continued to reduce the energy used per unit "
                        + "produced. Customer satisfaction reached a record level.");
                keyY = y - 22;
                c.text(BOLD, 12, DARK, 50, keyY, keySentence);
                y = c.paragraph(50, keyY - 26, 495, 11, "Operating margin improved by 2.1 percentage points thanks to "
                        + "automation in our two largest plants. Net cash increased to €9.8 million, which allows us to "
                        + "fund next year's investment plan without new debt.");
                c.text(BOLD, 14, DARK, 50, y - 30, "Highlights");
                String[] highlights = {"18% revenue growth", "2 new regions: Nordics and Iberia",
                    "Customer satisfaction 4.6 / 5", "Energy per unit -12%"};
                float hy = y - 56;
                for (String h : highlights) {
                    c.fill(BRAND, 52, hy + 2, 5, 5);
                    c.text(REGULAR, 11, DARK, 66, hy, h);
                    hy -= 20;
                }
                c.footer("Northwind Annual Report 2026", 3, total);
            }
            float keyWidth = BOLD.getStringWidth(keySentence) / 1000 * 12;
            highlight(doc, summary, 50, keyY, keyWidth, 12, "Key result for the board presentation");
            note(doc, summary, 520, 690, "Please double-check the energy figure with the plant managers. – Anna");

            // ---- financial results: table + bar chart + pie chart
            try (Canvas c = new Canvas(doc, finance)) {
                c.watermark(draft);
                c.chapter("2", "Financial results");
                String[][] table = {{"€ million", "2023", "2024", "2025", "2026"},
                    {"Revenue", "28.1", "31.9", "36.1", "42.6"}, {"Gross profit", "11.0", "12.8", "14.9", "18.1"},
                    {"Operating profit", "3.2", "3.9", "4.6", "6.3"}, {"Net income", "2.1", "2.6", "3.1", "4.5"},
                    {"Employees", "310", "338", "362", "401"}};
                c.table(50, 690, new float[] {175, 80, 80, 80, 80}, table);
                c.text(BOLD, 13, DARK, 50, 500, "Revenue by year (€ million)");
                c.barChart(50, 300, 260, 180, new String[] {"2023", "2024", "2025", "2026"},
                        new float[] {28.1f, 31.9f, 36.1f, 42.6f});
                c.text(BOLD, 13, DARK, 340, 500, "Revenue by region");
                c.pieChart(440, 390, 80, new float[] {46, 27, 15, 12},
                        new String[] {"Central 46%", "West 27%", "Nordics 15%", "Iberia 12%"});
                c.footer("Northwind Annual Report 2026", 4, total);
            }

            // ---- operations: image + external link
            PDImageXObject photo = LosslessFactory.createFromImage(doc, landscapeImage(640, 360));
            try (Canvas c = new Canvas(doc, ops)) {
                c.watermark(draft);
                c.chapter("3", "Operations");
                c.image(photo, 50, 440, 495, 278);
                c.text(ITALIC, 9.5f, MUTED, 50, 426, "Figure 1: The new plant in the Nordics region (generated image).");
                float y = c.paragraph(50, 396, 495, 11, "Both new plants run on 100% renewable electricity. Together "
                        + "with process improvements this lowered the energy used per unit by 12%. Our sustainability "
                        + "report has more details:");
                c.text(REGULAR, 11, BRAND, 50, y - 20, "https://example.org/northwind/sustainability");
                PDAnnotationLink web = new PDAnnotationLink();
                web.setRectangle(new PDRectangle(48, y - 24, 260, 16));
                PDActionURI uri = new PDActionURI();
                uri.setURI("https://example.org/northwind/sustainability");
                web.setAction(uri);
                noBorder(web);
                ops.getAnnotations().add(web);
                c.footer("Northwind Annual Report 2026", 5, total);
            }

            // ---- landscape appendix
            try (Canvas c = new Canvas(doc, appendix)) {
                c.text(BOLD, 22, DARK, 50, 540, "Appendix A – Regional data");
                c.rule(50, 528, 792);
                String[][] t = {{"Region", "Revenue", "Growth", "Customers", "Employees", "Plants", "Energy/unit"},
                    {"Central", "19.6", "+11%", "1,240", "182", "2", "0.82"},
                    {"West", "11.5", "+14%", "860", "104", "1", "0.79"},
                    {"Nordics", "6.4", "new", "310", "61", "1", "0.61"},
                    {"Iberia", "5.1", "new", "295", "54", "0", "—"},
                    {"Total", "42.6", "+18%", "2,705", "401", "4", "0.74"}};
                c.table(50, 490, new float[] {150, 100, 90, 110, 100, 80, 100}, t);
                c.footer("Northwind Annual Report 2026", 6, total);
            }

            // ---- page labels: i, ii, then 1, 2, …
            PDPageLabels labels = new PDPageLabels(doc);
            PDPageLabelRange roman = new PDPageLabelRange();
            roman.setStyle(PDPageLabelRange.STYLE_ROMAN_LOWER);
            labels.setLabelItem(0, roman);
            PDPageLabelRange arabic = new PDPageLabelRange();
            arabic.setStyle(PDPageLabelRange.STYLE_DECIMAL);
            labels.setLabelItem(2, arabic);
            doc.getDocumentCatalog().setPageLabels(labels);

            // ---- bookmarks
            PDDocumentOutline outline = new PDDocumentOutline();
            doc.getDocumentCatalog().setDocumentOutline(outline);
            bookmark(outline, "Cover", cover);
            bookmark(outline, "Contents", toc);
            PDOutlineItem s1 = bookmark(outline, "1  Executive summary", summary);
            bookmark(s1, "Highlights", summary);
            PDOutlineItem s2 = bookmark(outline, "2  Financial results", finance);
            bookmark(s2, "Key figures table", finance);
            bookmark(s2, "Charts", finance);
            bookmark(outline, "3  Operations", ops);
            bookmark(outline, "Appendix A – Regional data", appendix);
            s1.openNode();
            s2.openNode();
            doc.getDocumentCatalog().setPageMode(PageMode.USE_OUTLINES);

            // ---- attachment
            attach(doc, "regional-data.csv", "Regional data (spreadsheet)",
                    "Region,Revenue,Growth,Customers\nCentral,19.6,11%,1240\nWest,11.5,14%,860\n"
                            + "Nordics,6.4,new,310\nIberia,5.1,new,295\n");
            doc.save(target.toFile());
        }
        return target;
    }

    // ==================================================================================== contract

    static Path contract(Path target) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            info(doc, "Service Agreement", "PDFx Samples", "Sample contract");
            PDPage p1 = new PDPage(PDRectangle.A4);
            PDPage p2 = new PDPage(PDRectangle.A4);
            doc.addPage(p1);
            doc.addPage(p2);
            String[][] clauses = {
                {"1. Services", "The Provider will deliver the software development and support services described in "
                        + "Annex 1 with the care of a diligent professional."},
                {"2. Term", "This agreement starts on 1 January 2027 and runs for twelve months. It renews for another "
                        + "twelve months unless either party gives notice at least 60 days before the end of the term."},
                {"3. Fees", "The Client pays a monthly fee of €4,500 plus VAT, invoiced at the start of each month and "
                        + "payable within 14 days."},
                {"4. Confidentiality", "Both parties keep confidential all information marked as confidential or "
                        + "that should reasonably be understood to be confidential, during the term and for three "
                        + "years after it ends."},
                {"5. Liability", "Liability for slight negligence is limited to the fees paid in the twelve months "
                        + "before the event giving rise to the claim. This does not apply to injury to life, body or "
                        + "health."},
                {"6. Data protection", "The Provider processes personal data only on documented instructions from "
                        + "the Client and in accordance with applicable data protection law."}};
            try (Canvas c = new Canvas(doc, p1)) {
                c.text(BOLD, 22, DARK, 50, 770, "Service Agreement");
                c.text(REGULAR, 11, MUTED, 50, 750, "between Example Client GmbH (\"Client\") and PDFx Services Ltd. "
                        + "(\"Provider\")");
                c.rule(50, 738, 545);
                float y = 712;
                for (int k = 0; k < 4; k++) {
                    c.text(BOLD, 12, DARK, 50, y, clauses[k][0]);
                    y = c.paragraph(50, y - 18, 495, 11, clauses[k][1]) - 22;
                }
                c.footer("Service Agreement", 1, 2);
            }
            try (Canvas c = new Canvas(doc, p2)) {
                float y = 770;
                for (int k = 4; k < clauses.length; k++) {
                    c.text(BOLD, 12, DARK, 50, y, clauses[k][0]);
                    y = c.paragraph(50, y - 18, 495, 11, clauses[k][1]) - 22;
                }
                y -= 40;
                c.text(BOLD, 12, DARK, 50, y, "Signatures");
                y -= 70;
                c.stroke(LINE, 50, y, 260, y);
                c.stroke(LINE, 300, y, 545, y);
                c.text(REGULAR, 10, MUTED, 50, y - 14, "Client · place, date");
                c.text(REGULAR, 10, MUTED, 300, y - 14, "Provider · place, date");
                c.footer("Service Agreement", 2, 2);
            }
            doc.save(target.toFile());
        }
        return target;
    }

    static Path protectedCopy(Path source, Path target) throws IOException {
        try (PDDocument doc = org.apache.pdfbox.Loader.loadPDF(source.toFile())) {
            doc.getDocumentInformation().setTitle("Confidential Service Agreement");
            AccessPermission ap = new AccessPermission();
            ap.setCanExtractContent(false);
            ap.setCanModify(false);
            StandardProtectionPolicy policy = new StandardProtectionPolicy("owner", "open", ap);
            policy.setEncryptionKeyLength(256);
            doc.protect(policy);
            doc.save(target.toFile());
        }
        return target;
    }

    static Path signedCopy(Path source, Path target) throws IOException {
        Path work = target.resolveSibling(".signing-" + target.getFileName());
        Files.copy(source, work, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        try (PdfSession s = PdfSession.open(work, null)) {
            SignatureService.SigningIdentity id = SignatureService.createSelfSigned("Alex Example (sample ID)",
                    "alex@example.org", null, null);
            s.submit(Priority.EDIT, x -> {
                SignatureService.sign(x, id, new SignatureService.SignatureRequest(null, "I agree to this contract",
                        "Example City", "alex@example.org"), target);
                return null;
            }).get(2, TimeUnit.MINUTES);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException
                 | InterruptedException e) {
            throw new IOException("Could not sign the sample: " + e.getMessage(), e);
        } catch (java.security.GeneralSecurityException e) {
            throw new IOException(e.getMessage(), e);
        } finally {
            Files.deleteIfExists(work);
        }
        return target;
    }

    // ==================================================================================== helpers

    private static void info(PDDocument doc, String title, String author, String subject) {
        PDDocumentInformation i = doc.getDocumentInformation();
        i.setTitle(title);
        i.setAuthor(author);
        i.setSubject(subject);
        i.setCreator("PDFx sample generator");
        i.setCreationDate(Calendar.getInstance());
        doc.getDocumentCatalog().setLanguage("en");
    }

    private static PDOutlineItem bookmark(org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
                                                  parent, String title, PDPage page) {
        PDOutlineItem item = new PDOutlineItem();
        item.setTitle(title);
        PDPageFitWidthDestination d = new PDPageFitWidthDestination();
        d.setPage(page);
        d.setTop((int) page.getMediaBox().getUpperRightY());
        item.setDestination(d);
        parent.addLast(item);
        return item;
    }

    private static void link(PDPage on, PDRectangle rect, PDPage target) throws IOException {
        PDAnnotationLink l = new PDAnnotationLink();
        l.setRectangle(rect);
        PDPageXYZDestination d = new PDPageXYZDestination();
        d.setPage(target);
        d.setTop((int) target.getMediaBox().getUpperRightY());
        PDActionGoTo go = new PDActionGoTo();
        go.setDestination(d);
        l.setAction(go);
        noBorder(l);
        on.getAnnotations().add(l);
    }

    private static void noBorder(PDAnnotationLink l) {
        PDBorderStyleDictionary b = new PDBorderStyleDictionary();
        b.setWidth(0);
        l.setBorderStyle(b);
    }

    private static void highlight(PDDocument doc, PDPage page, float x, float baseline, float width, float size,
                                  String comment) throws IOException {
        PDAnnotationHighlight h = new PDAnnotationHighlight();
        float top = baseline + size * 0.95f;
        float bottom = baseline - size * 0.25f;
        h.setQuadPoints(new float[] {x, top, x + width, top, x, bottom, x + width, bottom});
        h.setRectangle(new PDRectangle(x, bottom, width, top - bottom));
        h.setColor(new PDColor(new float[] {1f, 0.9f, 0.2f}, PDDeviceRGB.INSTANCE));
        h.setTitlePopup("Anna (Finance)");
        h.setContents(comment);
        h.setPrinted(true);
        h.constructAppearances(doc);
        page.getAnnotations().add(h);
    }

    private static void note(PDDocument doc, PDPage page, float x, float y, String text) throws IOException {
        PDAnnotationText n = new PDAnnotationText();
        n.setName(PDAnnotationText.NAME_COMMENT);
        n.setRectangle(new PDRectangle(x, y - 20, 20, 20));
        n.setContents(text);
        n.setTitlePopup("Anna (Finance)");
        n.setColor(new PDColor(new float[] {1f, 0.83f, 0.3f}, PDDeviceRGB.INSTANCE));
        n.setPrinted(true);
        n.constructAppearances(doc);
        page.getAnnotations().add(n);
    }

    private static void attach(PDDocument doc, String name, String description, String content) throws IOException {
        PDComplexFileSpecification spec = new PDComplexFileSpecification();
        spec.setFile(name);
        spec.setFileUnicode(name);
        spec.setFileDescription(description);
        PDEmbeddedFile ef = new PDEmbeddedFile(doc, new java.io.ByteArrayInputStream(
                content.getBytes(StandardCharsets.UTF_8)));
        ef.setSubtype("text/csv");
        ef.setSize(content.getBytes(StandardCharsets.UTF_8).length);
        ef.setCreationDate(Calendar.getInstance());
        spec.setEmbeddedFile(ef);
        spec.setEmbeddedFileUnicode(ef);
        PDEmbeddedFilesNameTreeNode tree = new PDEmbeddedFilesNameTreeNode();
        tree.setNames(Map.of(name, spec));
        PDDocumentNameDictionary names = new PDDocumentNameDictionary(doc.getDocumentCatalog());
        names.setEmbeddedFiles(tree);
        doc.getDocumentCatalog().setNames(names);
    }

    /** A procedural "landscape photo": sky gradient, sun, hills and a building. */
    private static BufferedImage landscapeImage(int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = img.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
        g.setPaint(new java.awt.GradientPaint(0, 0, new java.awt.Color(120, 170, 235), 0, h * 0.6f,
                new java.awt.Color(225, 238, 252)));
        g.fillRect(0, 0, w, h);
        g.setColor(new java.awt.Color(255, 214, 120));
        g.fillOval((int) (w * 0.75), (int) (h * 0.12), 60, 60);
        g.setColor(new java.awt.Color(86, 150, 98));
        g.fillOval(-100, (int) (h * 0.55), (int) (w * 0.8), h);
        g.setColor(new java.awt.Color(62, 125, 80));
        g.fillOval((int) (w * 0.35), (int) (h * 0.6), w, h);
        g.setColor(new java.awt.Color(235, 238, 243));
        g.fillRect((int) (w * 0.42), (int) (h * 0.45), 170, 90);
        g.setColor(new java.awt.Color(60, 80, 120));
        for (int k = 0; k < 6; k++) {
            g.fillRect((int) (w * 0.42) + 14 + k * 26, (int) (h * 0.45) + 18, 16, 22);
        }
        g.setColor(new java.awt.Color(170, 178, 190));
        g.fillRect((int) (w * 0.42) + 140, (int) (h * 0.45) - 50, 14, 50);
        g.dispose();
        return img;
    }

    // ==================================================================================== drawing

    /** Small drawing helper on top of PDPageContentStream. */
    private static final class Canvas implements AutoCloseable {
        private final PDDocument doc;
        private final PDPage page;
        private final PDPageContentStream cs;

        Canvas(PDDocument doc, PDPage page) throws IOException {
            this.doc = doc;
            this.page = page;
            this.cs = new PDPageContentStream(doc, page);
        }

        @Override
        public void close() throws IOException {
            cs.close();
        }

        void text(PDFont font, float size, float[] color, float x, float y, String s) throws IOException {
            cs.beginText();
            cs.setFont(font, size);
            cs.setNonStrokingColor(color[0], color[1], color[2]);
            cs.newLineAtOffset(x, y);
            cs.showText(s);
            cs.endText();
        }

        void label(float x, float y, String s) throws IOException {
            text(REGULAR, 9, MUTED, x, y, s);
        }

        /** Word-wrapped paragraph; returns the baseline of the last line. */
        float paragraph(float x, float y, float width, float size, String s) throws IOException {
            String[] words = s.split(" ");
            StringBuilder line = new StringBuilder();
            float leading = size * 1.45f;
            for (String w : words) {
                String candidate = line.isEmpty() ? w : line + " " + w;
                if (REGULAR.getStringWidth(candidate) / 1000 * size > width && !line.isEmpty()) {
                    text(REGULAR, size, DARK, x, y, line.toString());
                    y -= leading;
                    line = new StringBuilder(w);
                } else {
                    line = new StringBuilder(candidate);
                }
            }
            if (!line.isEmpty()) {
                text(REGULAR, size, DARK, x, y, line.toString());
            }
            return y;
        }

        void fill(float[] c, float x, float y, float w, float h) throws IOException {
            cs.setNonStrokingColor(c[0], c[1], c[2]);
            cs.addRect(x, y, w, h);
            cs.fill();
        }

        void stroke(float[] c, float x1, float y1, float x2, float y2) throws IOException {
            cs.setStrokingColor(c[0], c[1], c[2]);
            cs.setLineWidth(0.8f);
            cs.moveTo(x1, y1);
            cs.lineTo(x2, y2);
            cs.stroke();
        }

        void rule(float x1, float y, float x2) throws IOException {
            stroke(LINE, x1, y, x2, y);
        }

        void dots(float x1, float x2, float y) throws IOException {
            cs.setNonStrokingColor(LINE[0], LINE[1], LINE[2]);
            for (float x = x1; x < x2; x += 6) {
                cs.addRect(x, y + 2, 1.2f, 1.2f);
            }
            cs.fill();
        }

        void banner(String title, String subtitle) throws IOException {
            fill(BRAND, 0, 772, page.getMediaBox().getWidth(), 70);
            logo(50, 790, 30);
            text(BOLD, 22, new float[] {1, 1, 1}, 92, 800, title);
            text(REGULAR, 10, MUTED, 50, 750, subtitle);
        }

        void section(float y, String title) throws IOException {
            text(BOLD, 12.5f, BRAND, 50, y, title);
            stroke(LINE, 50, y - 6, 545, y - 6);
        }

        void chapter(String number, String title) throws IOException {
            text(BOLD, 34, BRAND, 50, 750, number);
            text(BOLD, 24, DARK, 90, 752, title);
            rule(50, 734, 545);
        }

        void footer(String left, int pageNo, int total) throws IOException {
            float w = page.getMediaBox().getWidth();
            rule(50, 48, w - 50);
            text(REGULAR, 8.5f, MUTED, 50, 34, left);
            String right = "Page " + pageNo + " of " + total;
            text(REGULAR, 8.5f, MUTED, w - 50 - REGULAR.getStringWidth(right) / 1000 * 8.5f, 34, right);
        }

        /** Simple geometric company mark (fictional). */
        void logo(float x, float y, float size) throws IOException {
            cs.setNonStrokingColor(1f, 1f, 1f);
            circle(x + size / 2, y + size / 2, size / 2);
            cs.fill();
            cs.setNonStrokingColor(BRAND[0], BRAND[1], BRAND[2]);
            cs.moveTo(x + size * 0.25f, y + size * 0.25f);
            cs.lineTo(x + size * 0.5f, y + size * 0.78f);
            cs.lineTo(x + size * 0.75f, y + size * 0.25f);
            cs.closePath();
            cs.fill();
        }

        void circle(float cx, float cy, float r) throws IOException {
            float k = 0.5523f * r;
            cs.moveTo(cx + r, cy);
            cs.curveTo(cx + r, cy + k, cx + k, cy + r, cx, cy + r);
            cs.curveTo(cx - k, cy + r, cx - r, cy + k, cx - r, cy);
            cs.curveTo(cx - r, cy - k, cx - k, cy - r, cx, cy - r);
            cs.curveTo(cx + k, cy - r, cx + r, cy - k, cx + r, cy);
            cs.closePath();
        }

        /** Semi-transparent diagonal "DRAFT" on an optional content layer. */
        void watermark(PDOptionalContentGroup layer) throws IOException {
            cs.beginMarkedContent(COSName.OC, layer);
            cs.saveGraphicsState();
            PDExtendedGraphicsState gs = new PDExtendedGraphicsState();
            gs.setNonStrokingAlphaConstant(0.12f);
            cs.setGraphicsStateParameters(gs);
            cs.beginText();
            cs.setFont(BOLD, 110);
            cs.setNonStrokingColor(0.8f, 0.1f, 0.1f);
            cs.setTextMatrix(org.apache.pdfbox.util.Matrix.getRotateInstance(Math.toRadians(40), 120, 230));
            cs.showText("DRAFT");
            cs.endText();
            cs.restoreGraphicsState();
            cs.endMarkedContent();
        }

        void table(float x, float y, float[] widths, String[][] rows) throws IOException {
            float rowH = 24;
            float total = 0;
            for (float w : widths) {
                total += w;
            }
            for (int r = 0; r < rows.length; r++) {
                float ry = y - r * rowH;
                if (r == 0) {
                    fill(new float[] {0.93f, 0.95f, 0.99f}, x, ry - rowH + 7, total, rowH);
                } else if (r == rows.length - 1 && rows[r][0].equals("Total")) {
                    fill(new float[] {0.97f, 0.97f, 0.98f}, x, ry - rowH + 7, total, rowH);
                }
                float cx = x;
                for (int c = 0; c < rows[r].length; c++) {
                    PDFont f = r == 0 || c == 0 ? BOLD : REGULAR;
                    float size = 10.5f;
                    String s = rows[r][c];
                    float tw = f.getStringWidth(s) / 1000 * size;
                    float tx = c == 0 ? cx + 6 : cx + widths[c] - tw - 8; // numbers right-aligned
                    text(f, size, r == 0 ? BRAND : DARK, tx, ry - 10, s);
                    cx += widths[c];
                }
                stroke(LINE, x, ry - rowH + 7, x + total, ry - rowH + 7);
            }
        }

        void barChart(float x, float y, float w, float h, String[] labels, float[] values) throws IOException {
            float max = 0;
            for (float v : values) {
                max = Math.max(max, v);
            }
            float niceMax = (float) (Math.ceil(max / 10) * 10);
            for (int k = 0; k <= 4; k++) {
                float gy = y + h * k / 4;
                stroke(LINE, x + 30, gy, x + w, gy);
                text(REGULAR, 8, MUTED, x, gy - 3, String.valueOf((int) (niceMax * k / 4)));
            }
            float slot = (w - 30) / values.length;
            for (int k = 0; k < values.length; k++) {
                float bh = h * values[k] / niceMax;
                float bx = x + 30 + k * slot + slot * 0.2f;
                float[] col = k == values.length - 1 ? BRAND : new float[] {0.55f, 0.66f, 0.9f};
                fill(col, bx, y, slot * 0.6f, bh);
                text(BOLD, 8.5f, DARK, bx + 2, y + bh + 4, String.valueOf(values[k]));
                text(REGULAR, 9, MUTED, bx + 6, y - 14, labels[k]);
            }
        }

        void pieChart(float cx, float cy, float r, float[] values, String[] labels) throws IOException {
            float[][] colors = {BRAND, {0.36f, 0.6f, 0.95f}, {0.1f, 0.6f, 0.45f}, {0.95f, 0.62f, 0.2f}};
            float total = 0;
            for (float v : values) {
                total += v;
            }
            double start = Math.PI / 2;
            for (int k = 0; k < values.length; k++) {
                double sweep = 2 * Math.PI * values[k] / total;
                cs.setNonStrokingColor(colors[k][0], colors[k][1], colors[k][2]);
                cs.moveTo(cx, cy);
                int steps = Math.max(2, (int) Math.ceil(sweep / (Math.PI / 2)));
                double step = sweep / steps;
                cs.lineTo((float) (cx + r * Math.cos(start)), (float) (cy + r * Math.sin(start)));
                for (int s = 0; s < steps; s++) {
                    double a0 = start - s * step;
                    double a1 = a0 - step;
                    double kk = 4.0 / 3 * Math.tan(step / 4) * r;
                    cs.curveTo((float) (cx + r * Math.cos(a0) + kk * Math.sin(a0)),
                            (float) (cy + r * Math.sin(a0) - kk * Math.cos(a0)),
                            (float) (cx + r * Math.cos(a1) - kk * Math.sin(a1)),
                            (float) (cy + r * Math.sin(a1) + kk * Math.cos(a1)),
                            (float) (cx + r * Math.cos(a1)), (float) (cy + r * Math.sin(a1)));
                }
                cs.closePath();
                cs.fill();
                start -= sweep;
            }
            float ly = cy - r - 26;
            for (int k = 0; k < labels.length; k++) {
                float lx = cx - r + (k % 2) * 105;
                float yy = ly - (k / 2) * 18;
                fill(colors[k], lx, yy, 9, 9);
                text(REGULAR, 9.5f, DARK, lx + 14, yy + 1, labels[k]);
            }
        }

        void image(PDImageXObject img, float x, float y, float w, float h) throws IOException {
            cs.drawImage(img, x, y, w, h);
            cs.setStrokingColor(LINE[0], LINE[1], LINE[2]);
            cs.setLineWidth(0.6f);
            cs.addRect(x, y, w, h);
            cs.stroke();
        }

        PDDocument doc() {
            return doc;
        }
    }

    // ==================================================================================== forms

    /** Creates AcroForm fields with proper appearances (usable in any PDF viewer). */
    private static final class Form {
        private final PDDocument doc;
        private final PDAcroForm form;

        Form(PDDocument doc) {
            this.doc = doc;
            this.form = new PDAcroForm(doc);
            doc.getDocumentCatalog().setAcroForm(form);
            PDResources dr = new PDResources();
            dr.put(COSName.HELV, REGULAR);
            dr.put(COSName.getPDFName("ZaDb"), new PDType1Font(Standard14Fonts.FontName.ZAPF_DINGBATS));
            form.setDefaultResources(dr);
            form.setDefaultAppearance("/Helv 0 Tf 0 g");
        }

        private PDAnnotationWidget widget(org.apache.pdfbox.pdmodel.interactive.form.PDTerminalField field,
                                          PDPage page, float x, float y, float w, float h) throws IOException {
            PDAnnotationWidget widget = field.getWidgets().get(0);
            widget.setRectangle(new PDRectangle(x, y, w, h));
            widget.setPage(page);
            widget.setPrinted(true);
            page.getAnnotations().add(widget);
            return widget;
        }

        void text(Canvas c, PDPage page, String name, String label, float x, float y, float w, boolean required)
                throws IOException {
            c.label(x, y + 26, label);
            c.fill(new float[] {0.97f, 0.98f, 1f}, x, y, w, 22);
            c.stroke(LINE, x, y, x + w, y);
            PDTextField tf = new PDTextField(form);
            tf.setPartialName(name);
            tf.setDefaultAppearance("/Helv 11 Tf 0 g");
            tf.setRequired(required);
            form.getFields().add(tf);
            widget(tf, page, x, y, w, 22);
        }

        void multiline(Canvas c, PDPage page, String name, String label, float x, float y, float w, float h)
                throws IOException {
            c.label(x, y + h + 4, label);
            c.fill(new float[] {0.97f, 0.98f, 1f}, x, y, w, h);
            c.stroke(LINE, x, y, x + w, y);
            PDTextField tf = new PDTextField(form);
            tf.setPartialName(name);
            tf.setMultiline(true);
            tf.setDefaultAppearance("/Helv 10 Tf 0 g");
            form.getFields().add(tf);
            widget(tf, page, x, y, w, h);
        }

        void combo(Canvas c, PDPage page, String name, String label, float x, float y, float w, List<String> options)
                throws IOException {
            c.label(x, y + 26, label);
            c.fill(new float[] {0.97f, 0.98f, 1f}, x, y, w, 22);
            c.stroke(LINE, x, y, x + w, y);
            PDComboBox cb = new PDComboBox(form);
            cb.setPartialName(name);
            cb.setOptions(options);
            cb.setDefaultAppearance("/Helv 11 Tf 0 g");
            form.getFields().add(cb);
            widget(cb, page, x, y, w, 22);
            cb.setValue(options.get(0));
        }

        void list(Canvas c, PDPage page, String name, String label, float x, float y, float w, float h,
                  List<String> options) throws IOException {
            c.label(x, y + h + 4, label);
            c.fill(new float[] {0.97f, 0.98f, 1f}, x, y, w, h);
            PDListBox lb = new PDListBox(form);
            lb.setPartialName(name);
            lb.setOptions(options);
            lb.setMultiSelect(true);
            lb.setDefaultAppearance("/Helv 10 Tf 0 g");
            form.getFields().add(lb);
            widget(lb, page, x, y, w, h);
            lb.setValue(List.of());
        }

        void checkbox(Canvas c, PDPage page, String name, float x, float y, String label) throws IOException {
            PDCheckBox cb = new PDCheckBox(form);
            cb.setPartialName(name);
            form.getFields().add(cb);
            PDAnnotationWidget w = widget(cb, page, x, y, 13, 13);
            buttonAppearance(w, "Yes", false);
            c.text(REGULAR, 10.5f, DARK, x + 20, y + 2, label);
        }

        void checkboxes(Canvas c, PDPage page, List<String> names, float x, float y, List<String> labels)
                throws IOException {
            float cx = x;
            for (int k = 0; k < names.size(); k++) {
                checkbox(c, page, names.get(k), cx, y, labels.get(k));
                cx += 28 + REGULAR.getStringWidth(labels.get(k)) / 1000 * 10.5f + 22;
            }
        }

        void radio(Canvas c, PDPage page, String name, float x, float y, List<String> options) throws IOException {
            PDRadioButton rb = new PDRadioButton(form);
            rb.setPartialName(name);
            List<PDAnnotationWidget> widgets = new ArrayList<>();
            float cx = x;
            for (int k = 0; k < options.size(); k++) {
                PDAnnotationWidget w = new PDAnnotationWidget();
                w.setRectangle(new PDRectangle(cx, y, 13, 13));
                w.setPage(page);
                w.setPrinted(true);
                buttonAppearance(w, "opt" + k, true);
                widgets.add(w);
                page.getAnnotations().add(w);
                c.text(REGULAR, 10.5f, DARK, cx + 19, y + 2, options.get(k));
                cx += 28 + REGULAR.getStringWidth(options.get(k)) / 1000 * 10.5f + 18;
            }
            rb.setWidgets(widgets);
            for (PDAnnotationWidget w : widgets) {
                w.getCOSObject().setItem(COSName.PARENT, rb);
            }
            rb.setExportValues(null);
            form.getFields().add(rb);
        }

        void signature(Canvas c, PDPage page, String name, String label, float x, float y, float w) throws IOException {
            c.label(x, y + 30, label);
            c.fill(new float[] {0.99f, 0.97f, 0.93f}, x, y - 8, w, 32);
            c.stroke(LINE, x, y - 8, x + w, y - 8);
            PDSignatureField sf = new PDSignatureField(form);
            sf.setPartialName(name);
            form.getFields().add(sf);
            widget(sf, page, x, y - 8, w, 32);
        }

        /** On / Off appearances for a checkbox (check mark) or radio button (dot). */
        private void buttonAppearance(PDAnnotationWidget w, String onName, boolean round) throws IOException {
            PDRectangle r = w.getRectangle();
            float s = r.getWidth();
            PDAppearanceStream on = new PDAppearanceStream(doc);
            PDAppearanceStream off = new PDAppearanceStream(doc);
            for (PDAppearanceStream ap : List.of(on, off)) {
                ap.setBBox(new PDRectangle(s, s));
                ap.setResources(new PDResources());
                try (PDPageContentStream cs = new PDPageContentStream(doc, ap)) {
                    cs.setStrokingColor(0.45f, 0.5f, 0.58f);
                    cs.setNonStrokingColor(1f, 1f, 1f);
                    cs.setLineWidth(1);
                    if (round) {
                        roundPath(cs, s / 2, s / 2, s / 2 - 0.5f);
                    } else {
                        cs.addRect(0.5f, 0.5f, s - 1, s - 1);
                    }
                    cs.fillAndStroke();
                    if (ap == on) {
                        cs.setNonStrokingColor(BRAND[0], BRAND[1], BRAND[2]);
                        cs.setStrokingColor(BRAND[0], BRAND[1], BRAND[2]);
                        if (round) {
                            roundPath(cs, s / 2, s / 2, s * 0.25f);
                            cs.fill();
                        } else {
                            cs.setLineWidth(1.8f);
                            cs.moveTo(s * 0.22f, s * 0.52f);
                            cs.lineTo(s * 0.42f, s * 0.28f);
                            cs.lineTo(s * 0.8f, s * 0.75f);
                            cs.stroke();
                        }
                    }
                }
            }
            PDAppearanceDictionary apd = new PDAppearanceDictionary();
            COSDictionary normal = new COSDictionary();
            normal.setItem(COSName.getPDFName(onName), on);
            normal.setItem(COSName.Off, off);
            apd.getCOSObject().setItem(COSName.N, normal);
            w.setAppearance(apd);
            w.getCOSObject().setItem(COSName.AS, COSName.Off);
        }

        private static void roundPath(PDPageContentStream cs, float cx, float cy, float r) throws IOException {
            float k = 0.5523f * r;
            cs.moveTo(cx + r, cy);
            cs.curveTo(cx + r, cy + k, cx + k, cy + r, cx, cy + r);
            cs.curveTo(cx - k, cy + r, cx - r, cy + k, cx - r, cy);
            cs.curveTo(cx - r, cy - k, cx - k, cy - r, cx, cy - r);
            cs.curveTo(cx + k, cy - r, cx + r, cy - k, cx + r, cy);
            cs.closePath();
        }

        void finish() {
            // nothing to do: appearances are created per field
        }
    }
}
