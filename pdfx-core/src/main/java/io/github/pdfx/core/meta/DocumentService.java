package io.github.pdfx.core.meta;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.undo.Command;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDDocumentNameDictionary;
import org.apache.pdfbox.pdmodel.common.PDNameTreeNode;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification;
import org.apache.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.graphics.optionalcontent.PDOptionalContentGroup;
import org.apache.pdfbox.pdmodel.graphics.optionalcontent.PDOptionalContentProperties;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationFileAttachment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Document properties, metadata, attachments and layers. Worker-only. */
public final class DocumentService {

    private static final Logger LOG = LoggerFactory.getLogger(DocumentService.class);

    /** Editable metadata fields. */
    public record Metadata(String title, String author, String subject, String keywords) {
    }

    /** Ordered key/value pairs for the properties dialog. */
    public record Properties(Metadata metadata, Map<String, String> description, List<String> fonts) {
    }

    /** @param pageIndex -1 for document-level attachments */
    public record Attachment(String name, String description, long size, int pageIndex, Object handle) {
    }

    public record Layer(String name, boolean visible, Object handle) {
    }

    private DocumentService() {
    }

    public static Properties properties(PdfSession s) {
        PDDocument doc = s.document();
        PDDocumentInformation info = doc.getDocumentInformation();
        Metadata meta = new Metadata(nz(info.getTitle()), nz(info.getAuthor()), nz(info.getSubject()),
                nz(info.getKeywords()));
        Map<String, String> d = new LinkedHashMap<>();
        Path file = s.file();
        d.put("File", file.toString());
        try {
            d.put("File size", humanSize(Files.size(file)));
        } catch (IOException e) {
            d.put("File size", "?");
        }
        d.put("Creator", nz(info.getCreator()));
        d.put("Producer", nz(info.getProducer()));
        d.put("Created", date(info.getCreationDate()));
        d.put("Modified", date(info.getModificationDate()));
        d.put("PDF version", String.valueOf(doc.getVersion()));
        d.put("Pages", String.valueOf(doc.getNumberOfPages()));
        if (doc.getNumberOfPages() > 0) {
            PDRectangle box = doc.getPage(0).getCropBox();
            d.put("Page size", String.format(java.util.Locale.ROOT, "%.0f x %.0f pt (%.1f x %.1f mm)", box.getWidth(),
                    box.getHeight(), box.getWidth() * 25.4 / 72, box.getHeight() * 25.4 / 72));
        }
        var markInfo = doc.getDocumentCatalog().getMarkInfo();
        d.put("Tagged PDF", markInfo != null && markInfo.isMarked() ? "Yes" : "No");
        PdfSession.Permissions p = s.permissions();
        d.put("Security", p.encrypted() ? "Password encrypted" + (p.owner() ? " (owner access)" : " (restricted)") : "None");
        if (p.encrypted()) {
            d.put("Printing", yes(p.canPrint()));
            d.put("Copying", yes(p.canCopy()));
            d.put("Changing", yes(p.canModify()));
            d.put("Commenting", yes(p.canAnnotate()));
            d.put("Form filling", yes(p.canFillForms()));
            d.put("Page assembly", yes(p.canAssemble()));
        }
        try {
            d.put("Signatures", String.valueOf(doc.getSignatureDictionaries().size()));
        } catch (RuntimeException e) {
            d.put("Signatures", "?");
        }
        return new Properties(meta, d, fonts(doc));
    }

    private static List<String> fonts(PDDocument doc) {
        TreeSet<String> names = new TreeSet<>();
        int pageNo = 0;
        for (PDPage page : doc.getPages()) {
            if (pageNo++ > 500 || names.size() > 500) {
                break; // keep the dialog fast on huge files
            }
            PDResources res = page.getResources();
            if (res == null) {
                continue;
            }
            for (COSName n : res.getFontNames()) {
                try {
                    PDFont f = res.getFont(n);
                    if (f != null) {
                        names.add(f.getName() + (f.isEmbedded() ? " (embedded)" : "") + " - " + f.getSubType());
                    }
                } catch (IOException | RuntimeException e) {
                    LOG.debug("bad font {}", n, e);
                }
            }
        }
        return new ArrayList<>(names);
    }

    public static Command setMetadata(Metadata m) {
        return new Command() {
            private Metadata old;
            private Calendar oldModified;

            @Override
            public String name() {
                return "Change Document Properties";
            }

            @Override
            public void execute(PdfSession s) {
                PDDocumentInformation info = s.document().getDocumentInformation();
                if (old == null) {
                    old = new Metadata(info.getTitle(), info.getAuthor(), info.getSubject(), info.getKeywords());
                    oldModified = info.getModificationDate();
                }
                write(info, m);
                info.setModificationDate(Calendar.getInstance());
                s.changed(PdfSession.Change.METADATA);
            }

            @Override
            public void undo(PdfSession s) {
                PDDocumentInformation info = s.document().getDocumentInformation();
                write(info, old);
                info.setModificationDate(oldModified);
                s.changed(PdfSession.Change.METADATA);
            }

            private void write(PDDocumentInformation info, Metadata v) {
                info.setTitle(emptyToNull(v.title()));
                info.setAuthor(emptyToNull(v.author()));
                info.setSubject(emptyToNull(v.subject()));
                info.setKeywords(emptyToNull(v.keywords()));
            }
        };
    }

    // ------------------------------------------------------------------ attachments

    public static List<Attachment> attachments(PdfSession s) {
        PDDocument doc = s.document();
        List<Attachment> out = new ArrayList<>();
        try {
            PDDocumentNameDictionary names = doc.getDocumentCatalog().getNames();
            if (names != null && names.getEmbeddedFiles() != null) {
                collect(names.getEmbeddedFiles(), out, 0);
            }
        } catch (IOException | RuntimeException e) {
            LOG.debug("cannot read embedded files", e);
        }
        int i = 0;
        for (PDPage page : doc.getPages()) {
            try {
                for (PDAnnotation a : page.getAnnotations()) {
                    if (a instanceof PDAnnotationFileAttachment fa
                            && fa.getFile() instanceof PDComplexFileSpecification spec) {
                        out.add(toAttachment(spec, i));
                    }
                }
            } catch (IOException | RuntimeException e) {
                LOG.debug("cannot read annotations on page {}", i, e);
            }
            i++;
        }
        return out;
    }

    private static void collect(PDNameTreeNode<PDComplexFileSpecification> node, List<Attachment> out, int depth) throws IOException {
        if (depth > 32) {
            return;
        }
        Map<String, PDComplexFileSpecification> names = node.getNames();
        if (names != null) {
            for (PDComplexFileSpecification spec : names.values()) {
                out.add(toAttachment(spec, -1));
            }
        }
        List<PDNameTreeNode<PDComplexFileSpecification>> kids = node.getKids();
        if (kids != null) {
            for (PDNameTreeNode<PDComplexFileSpecification> kid : kids) {
                collect(kid, out, depth + 1);
            }
        }
    }

    private static Attachment toAttachment(PDComplexFileSpecification spec, int page) {
        PDEmbeddedFile ef = embedded(spec);
        String name = spec.getFilename();
        if (name == null) {
            name = spec.getFileUnicode() != null ? spec.getFileUnicode() : "attachment";
        }
        long size = ef == null ? -1 : ef.getSize();
        return new Attachment(name, spec.getFileDescription(), size, page, spec);
    }

    private static PDEmbeddedFile embedded(PDComplexFileSpecification spec) {
        PDEmbeddedFile ef = spec.getEmbeddedFileUnicode();
        if (ef == null) {
            ef = spec.getEmbeddedFile();
        }
        if (ef == null) {
            ef = spec.getEmbeddedFileDos();
        }
        if (ef == null) {
            ef = spec.getEmbeddedFileMac();
        }
        if (ef == null) {
            ef = spec.getEmbeddedFileUnix();
        }
        return ef;
    }

    public static void saveAttachment(Attachment a, Path target) throws IOException {
        PDEmbeddedFile ef = embedded((PDComplexFileSpecification) a.handle());
        if (ef == null) {
            throw new IOException("Attachment has no embedded data");
        }
        Files.write(target, ef.toByteArray());
    }

    // ------------------------------------------------------------------ layers

    public static List<Layer> layers(PdfSession s) {
        PDOptionalContentProperties oc = s.document().getDocumentCatalog().getOCProperties();
        List<Layer> out = new ArrayList<>();
        if (oc == null) {
            return out;
        }
        for (PDOptionalContentGroup g : oc.getOptionalContentGroups()) {
            out.add(new Layer(g.getName() == null ? "(unnamed)" : g.getName(), oc.isGroupEnabled(g), g));
        }
        return out;
    }

    /** Toggles visibility for viewing. Note: this changes the default state stored in the file. */
    public static void setLayerVisible(PdfSession s, Layer layer, boolean visible) {
        PDOptionalContentProperties oc = s.document().getDocumentCatalog().getOCProperties();
        if (oc != null) {
            oc.setGroupEnabled((PDOptionalContentGroup) layer.handle(), visible);
            s.changed(PdfSession.Change.LAYERS);
        }
    }

    // ------------------------------------------------------------------ helpers

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String emptyToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static String yes(boolean b) {
        return b ? "Allowed" : "Not allowed";
    }

    private static String date(Calendar c) {
        return c == null ? "" : DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(c.getTime());
    }

    public static String humanSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format(java.util.Locale.ROOT, "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format(java.util.Locale.ROOT, "%.1f MB", mb);
        }
        return String.format(java.util.Locale.ROOT, "%.2f GB", mb / 1024.0);
    }
}
