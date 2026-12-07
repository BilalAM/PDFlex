package io.github.pdfx.core.meta;

import io.github.pdfx.core.document.PdfSession;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import javax.xml.parsers.DocumentBuilderFactory;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSDocument;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentCatalog;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDMetadata;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.PDEncryption;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDField;
import org.apache.pdfbox.pdmodel.interactive.form.PDTerminalField;
import org.apache.pdfbox.pdmodel.interactive.viewerpreferences.PDViewerPreferences;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Collects every piece of metadata a PDF exposes: document info, XMP, catalog settings, structure,
 * security, and an inventory of fonts, images, annotations and form fields. Worker-only.
 */
public final class MetadataService {

    /** @param pages 1-based page numbers where the font is used, e.g. "1-3, 6" */
    public record FontRow(String name, String type, String encoding, boolean embedded, boolean subset, String pages) {
    }

    public record ImageRow(int page, String name, int width, int height, int bitsPerComponent, String colorSpace,
                           String filter, long bytes) {
    }

    /**
     * @param sections ordered "section title" to ordered key/value pairs
     */
    public record Report(Map<String, Map<String, String>> sections, List<FontRow> fonts, List<ImageRow> images,
                         Map<String, String> xmp, String xmpRaw) {
    }

    private static final int MAX_PAGES_SCANNED = 3000;

    private MetadataService() {
    }

    public static Report inspect(PdfSession s) throws IOException {
        PDDocument doc = s.document();
        PDDocumentCatalog catalog = doc.getDocumentCatalog();
        Map<String, Map<String, String>> sections = new LinkedHashMap<>();
        Map<String, String> xmp = new LinkedHashMap<>();
        String xmpRaw = readXmp(catalog, xmp);

        // ---------------------------------------------------------------- document information
        Map<String, String> info = new LinkedHashMap<>();
        PDDocumentInformation di = doc.getDocumentInformation();
        put(info, "Title", di.getTitle());
        put(info, "Author", di.getAuthor());
        put(info, "Subject", di.getSubject());
        put(info, "Keywords", di.getKeywords());
        put(info, "Creator (application)", di.getCreator());
        put(info, "Producer (PDF library)", di.getProducer());
        put(info, "Created", date(di.getCreationDate()));
        put(info, "Modified", date(di.getModificationDate()));
        put(info, "Trapped", di.getTrapped());
        Set<String> standard = Set.of("Title", "Author", "Subject", "Keywords", "Creator", "Producer", "CreationDate",
                "ModDate", "Trapped");
        for (String key : di.getMetadataKeys()) {
            if (!standard.contains(key)) {
                put(info, key + " (custom)", di.getCustomMetadataValue(key));
            }
        }
        sections.put("Document information", info);

        // ---------------------------------------------------------------- file and format
        Map<String, String> file = new LinkedHashMap<>();
        file.put("File name", s.file().getFileName().toString());
        file.put("Location", s.file().getParent() == null ? "" : s.file().getParent().toString());
        try {
            long size = Files.size(s.file());
            file.put("File size", DocumentService.humanSize(size) + "  (" + String.format(Locale.ROOT, "%,d", size)
                    + " bytes)");
            file.put("File modified", DateFormat.getDateTimeInstance().format(
                    new java.util.Date(Files.getLastModifiedTime(s.file()).toMillis())));
        } catch (IOException e) {
            file.put("File size", "?");
        }
        COSDocument cos = doc.getDocument();
        file.put("PDF version", String.valueOf(doc.getVersion()));
        file.put("Header version", String.valueOf(cos.getVersion()));
        file.put("Fast Web View (linearized)", yesNo(safeLinearized(cos)));
        file.put("Cross-reference", cos.isXRefStream() ? "XRef stream (PDF 1.5+)" : "Classic xref table");
        file.put("Indirect objects", String.format(Locale.ROOT, "%,d", cos.getXrefTable().size()));
        byte[] bytes = s.sourceBytes();
        if (bytes != null) {
            int eof = count(bytes, "%%EOF".getBytes(StandardCharsets.ISO_8859_1));
            file.put("Revisions (incremental saves)", eof <= 1 ? "1 (never saved incrementally)" : eof + "");
        }
        COSArray id = cos.getDocumentID();
        if (id != null && id.size() > 0 && id.getObject(0) instanceof COSString first) {
            file.put("Document ID", first.toHexString());
            if (id.size() > 1 && id.getObject(1) instanceof COSString second) {
                file.put("Instance ID", second.toHexString());
            }
        }
        String conformance = conformance(xmp);
        file.put("Conformance", conformance.isEmpty() ? "None declared" : conformance);
        sections.put("File & format", file);

        // ---------------------------------------------------------------- pages
        Map<String, String> pages = new LinkedHashMap<>();
        int n = doc.getNumberOfPages();
        pages.put("Pages", String.valueOf(n));
        Map<String, Integer> sizes = new LinkedHashMap<>();
        Map<Integer, Integer> rotations = new TreeMap<>();
        int i = 0;
        for (PDPage page : doc.getPages()) {
            if (i++ >= MAX_PAGES_SCANNED) {
                break;
            }
            sizes.merge(sizeName(page.getCropBox()), 1, Integer::sum);
            rotations.merge(page.getRotation(), 1, Integer::sum);
        }
        StringBuilder sz = new StringBuilder();
        sizes.forEach((k, v) -> sz.append(sz.isEmpty() ? "" : "\n").append(k).append("  ×").append(v));
        pages.put("Page sizes", sz.toString());
        StringBuilder rot = new StringBuilder();
        rotations.forEach((k, v) -> rot.append(rot.isEmpty() ? "" : ", ").append(k).append("°: ").append(v));
        pages.put("Rotations", rot.toString());
        try {
            var labels = catalog.getPageLabels();
            pages.put("Page labels", labels == null ? "No (numbers 1–" + n + ")" : "Yes (first: "
                    + labels.getLabelsByPageIndices()[0] + ")");
        } catch (IOException | RuntimeException e) {
            pages.put("Page labels", "Unreadable");
        }
        sections.put("Pages", pages);

        // ---------------------------------------------------------------- viewing
        Map<String, String> view = new LinkedHashMap<>();
        put(view, "Language", catalog.getLanguage());
        view.put("Page layout", String.valueOf(catalog.getPageLayout()));
        view.put("Page mode (opens with)", String.valueOf(catalog.getPageMode()));
        PDViewerPreferences vp = catalog.getViewerPreferences();
        if (vp != null) {
            view.put("Show title instead of file name", yesNo(vp.displayDocTitle()));
            view.put("Hide toolbar", yesNo(vp.hideToolbar()));
            view.put("Hide menu bar", yesNo(vp.hideMenubar()));
            view.put("Fit window", yesNo(vp.fitWindow()));
            view.put("Center window", yesNo(vp.centerWindow()));
            put(view, "Reading direction", vp.getReadingDirection());
            put(view, "Print scaling", vp.getPrintScaling());
            put(view, "Duplex", vp.getDuplex());
        } else {
            view.put("Viewer preferences", "None");
        }
        view.put("Opens with action", catalog.getCOSObject().containsKey(COSName.OPEN_ACTION) ? "Yes" : "No");
        sections.put("Viewing", view);

        // ---------------------------------------------------------------- structure & accessibility
        Map<String, String> struct = new LinkedHashMap<>();
        var mark = catalog.getMarkInfo();
        struct.put("Tagged PDF", yesNo(mark != null && mark.isMarked()));
        struct.put("Structure tree", yesNo(catalog.getStructureTreeRoot() != null));
        struct.put("Bookmarks", String.valueOf(countOutline(catalog)));
        var oc = catalog.getOCProperties();
        struct.put("Layers (optional content)", oc == null ? "0" : String.valueOf(oc.getOptionalContentGroups().size()));
        var names = catalog.getNames();
        boolean js = names != null && names.getCOSObject().containsKey(COSName.JAVA_SCRIPT);
        struct.put("Document JavaScript", yesNo(js));
        boolean embedded = names != null && names.getCOSObject().containsKey(COSName.EMBEDDED_FILES);
        struct.put("Embedded files", yesNo(embedded));
        sections.put("Structure", struct);

        // ---------------------------------------------------------------- content inventory
        Map<String, Integer> annots = new TreeMap<>();
        Map<COSBase, FontAcc> fonts = new IdentityHashMap<>();
        List<ImageRow> images = new ArrayList<>();
        Set<COSBase> seenImages = Collections.newSetFromMap(new IdentityHashMap<>());
        i = 0;
        for (PDPage page : doc.getPages()) {
            if (i >= MAX_PAGES_SCANNED) {
                break;
            }
            int pageNo = ++i;
            try {
                for (PDAnnotation a : page.getAnnotations()) {
                    annots.merge(a.getSubtype() == null ? "?" : a.getSubtype(), 1, Integer::sum);
                }
            } catch (IOException | RuntimeException ignored) {
                // unreadable annotations
            }
            scanResources(page.getResources(), pageNo, fonts, images, seenImages, 0);
        }
        Map<String, String> content = new LinkedHashMap<>();
        content.put("Fonts", String.valueOf(fonts.size()));
        content.put("Images", String.valueOf(images.size()));
        int total = annots.values().stream().mapToInt(Integer::intValue).sum();
        content.put("Annotations", String.valueOf(total));
        annots.forEach((k, v) -> content.put("   " + k, String.valueOf(v)));
        PDAcroForm form = catalog.getAcroForm(null);
        if (form != null) {
            Map<String, Integer> kinds = new TreeMap<>();
            for (PDField f : form.getFieldTree()) {
                if (f instanceof PDTerminalField t) {
                    kinds.merge(t.getClass().getSimpleName().replace("PD", ""), 1, Integer::sum);
                }
            }
            content.put("Form fields", String.valueOf(kinds.values().stream().mapToInt(Integer::intValue).sum()));
            kinds.forEach((k, v) -> content.put("   " + k, String.valueOf(v)));
            content.put("XFA form", yesNo(form.hasXFA()));
        } else {
            content.put("Form fields", "0");
        }
        try {
            content.put("Digital signatures", String.valueOf(doc.getSignatureDictionaries().size()));
        } catch (RuntimeException e) {
            content.put("Digital signatures", "?");
        }
        if (n > MAX_PAGES_SCANNED) {
            content.put("Note", "Only the first " + MAX_PAGES_SCANNED + " pages were scanned");
        }
        sections.put("Content", content);

        // ---------------------------------------------------------------- security
        Map<String, String> sec = new LinkedHashMap<>();
        PDEncryption enc = doc.getEncryption();
        if (enc == null || !doc.isEncrypted()) {
            sec.put("Encryption", "None");
        } else {
            COSDictionary e = enc.getCOSObject();
            sec.put("Encryption", "Yes");
            put(sec, "Security handler", e.getNameAsString(COSName.FILTER));
            sec.put("Algorithm", algorithm(enc));
            sec.put("Key length", enc.getLength() + " bits");
            sec.put("Revision", String.valueOf(enc.getRevision()));
            sec.put("Opened with", doc.getCurrentAccessPermission().isOwnerPermission() ? "Owner password (full access)"
                    : "User password (restricted)");
        }
        AccessPermission ap = doc.getCurrentAccessPermission();
        sec.put("Printing", allowed(ap.canPrint()) + (ap.canPrint() && !ap.canPrintFaithful() ? " (low resolution)" : ""));
        sec.put("Changing the document", allowed(ap.canModify()));
        sec.put("Copying content", allowed(ap.canExtractContent()));
        sec.put("Accessibility extraction", allowed(ap.canExtractForAccessibility()));
        sec.put("Commenting", allowed(ap.canModifyAnnotations()));
        sec.put("Form filling", allowed(ap.canFillInForm()));
        sec.put("Page assembly", allowed(ap.canAssembleDocument()));
        sections.put("Security", sec);

        List<FontRow> fontRows = new ArrayList<>();
        for (FontAcc f : fonts.values()) {
            fontRows.add(new FontRow(f.name, f.type, f.encoding, f.embedded, f.subset, ranges(f.pages)));
        }
        fontRows.sort((a, b) -> a.name().compareToIgnoreCase(b.name()));
        return new Report(sections, fontRows, images, xmp, xmpRaw);
    }

    // ------------------------------------------------------------------ helpers

    private static final class FontAcc {
        String name;
        String type;
        String encoding;
        boolean embedded;
        boolean subset;
        final java.util.TreeSet<Integer> pages = new java.util.TreeSet<>();
    }

    private static void scanResources(PDResources res, int page, Map<COSBase, FontAcc> fonts, List<ImageRow> images,
                                      Set<COSBase> seenImages, int depth) {
        if (res == null || depth > 6) {
            return;
        }
        for (COSName fn : res.getFontNames()) {
            try {
                PDFont f = res.getFont(fn);
                if (f == null) {
                    continue;
                }
                FontAcc acc = fonts.computeIfAbsent(f.getCOSObject(), k -> {
                    FontAcc a = new FontAcc();
                    String name = f.getName() == null ? fn.getName() : f.getName();
                    a.name = name;
                    a.subset = name.length() > 7 && name.charAt(6) == '+';
                    a.type = f.getSubType() + (f instanceof PDType0Font t0 && t0.getDescendantFont() != null
                            ? " (" + t0.getDescendantFont().getCOSObject().getNameAsString(COSName.SUBTYPE) + ")" : "");
                    a.embedded = f.isEmbedded();
                    COSBase e = f.getCOSObject().getDictionaryObject(COSName.ENCODING);
                    a.encoding = e instanceof COSName en ? en.getName()
                            : e instanceof COSDictionary ? "Custom (differences)" : "Built-in";
                    return a;
                });
                acc.pages.add(page);
            } catch (IOException | RuntimeException ignored) {
                // broken font entry
            }
        }
        for (COSName xn : res.getXObjectNames()) {
            try {
                PDXObject x = res.getXObject(xn);
                if (x instanceof PDImageXObject img && seenImages.add(img.getCOSObject())) {
                    String cs;
                    try {
                        cs = img.getColorSpace().getName();
                    } catch (IOException | RuntimeException e) {
                        cs = "?";
                    }
                    COSBase filter = img.getCOSObject().getDictionaryObject(COSName.FILTER);
                    String fl = filter instanceof COSName fn ? fn.getName()
                            : filter instanceof COSArray arr ? arr.toString().replace("COSName", "") : "None";
                    images.add(new ImageRow(page, xn.getName(), img.getWidth(), img.getHeight(),
                            img.getBitsPerComponent(), img.isStencil() ? "Stencil mask" : cs, fl,
                            img.getCOSObject().getLength()));
                } else if (x instanceof PDFormXObject form) {
                    scanResources(form.getResources(), page, fonts, images, seenImages, depth + 1);
                }
            } catch (IOException | RuntimeException ignored) {
                // broken XObject
            }
        }
    }

    private static String readXmp(PDDocumentCatalog catalog, Map<String, String> out) {
        PDMetadata meta = catalog.getMetadata();
        if (meta == null) {
            return "";
        }
        String raw;
        try (InputStream in = meta.exportXMPMetadata()) {
            raw = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            return "";
        }
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(false);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setExpandEntityReferences(false);
            org.w3c.dom.Document d = f.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(
                    raw.getBytes(StandardCharsets.UTF_8)));
            collectXmp(d.getDocumentElement(), out);
        } catch (Exception e) {
            out.put("(unparsable)", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
        return raw;
    }

    private static void collectXmp(Element el, Map<String, String> out) {
        String tag = el.getTagName();
        NamedNodeMap attrs = el.getAttributes();
        if ("rdf:Description".equals(tag)) {
            for (int i = 0; i < attrs.getLength(); i++) {
                Node a = attrs.item(i);
                String n = a.getNodeName();
                if (!n.startsWith("xmlns") && !n.startsWith("rdf:")) {
                    append(out, n, a.getNodeValue());
                }
            }
        }
        NodeList kids = el.getChildNodes();
        boolean hasElementChildren = false;
        for (int i = 0; i < kids.getLength(); i++) {
            if (kids.item(i) instanceof Element) {
                hasElementChildren = true;
                break;
            }
        }
        boolean structural = tag.startsWith("rdf:") || tag.startsWith("x:") || tag.equals("x:xmpmeta");
        if (!hasElementChildren) {
            String text = el.getTextContent() == null ? "" : el.getTextContent().strip();
            if (!text.isEmpty() && !structural) {
                append(out, tag, text);
            }
            return;
        }
        // property with an rdf:Seq / Bag / Alt: join its list items under the property name
        if (!structural) {
            List<String> items = new ArrayList<>();
            collectListItems(el, items);
            if (!items.isEmpty()) {
                append(out, tag, String.join("; ", items));
                return;
            }
        }
        for (int i = 0; i < kids.getLength(); i++) {
            if (kids.item(i) instanceof Element child) {
                collectXmp(child, out);
            }
        }
    }

    private static void collectListItems(Element el, List<String> items) {
        NodeList kids = el.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            if (kids.item(i) instanceof Element child) {
                if ("rdf:li".equals(child.getTagName())) {
                    String t = child.getTextContent() == null ? "" : child.getTextContent().strip();
                    if (!t.isEmpty()) {
                        items.add(t);
                    }
                } else if (child.getTagName().startsWith("rdf:")) {
                    collectListItems(child, items);
                }
            }
        }
    }

    private static void append(Map<String, String> out, String key, String value) {
        out.merge(key, value, (a, b) -> a.equals(b) ? a : a + "; " + b);
    }

    private static String conformance(Map<String, String> xmp) {
        List<String> parts = new ArrayList<>();
        String a = xmp.get("pdfaid:part");
        if (a != null) {
            parts.add("PDF/A-" + a + xmp.getOrDefault("pdfaid:conformance", "").toLowerCase(Locale.ROOT));
        }
        String ua = xmp.get("pdfuaid:part");
        if (ua != null) {
            parts.add("PDF/UA-" + ua);
        }
        String x = xmp.get("pdfxid:GTS_PDFXVersion");
        if (x != null) {
            parts.add(x);
        }
        return String.join(", ", parts);
    }

    private static boolean safeLinearized(COSDocument cos) {
        try {
            return cos.getLinearizedDictionary() != null;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String algorithm(PDEncryption enc) {
        COSDictionary e = enc.getCOSObject();
        if (e.getDictionaryObject(COSName.CF) instanceof COSDictionary cf
                && cf.getDictionaryObject(COSName.STD_CF) instanceof COSDictionary std) {
            String cfm = std.getNameAsString(COSName.CFM);
            if ("AESV3".equals(cfm)) {
                return "AES-256";
            }
            if ("AESV2".equals(cfm)) {
                return "AES-128";
            }
            if ("V2".equals(cfm)) {
                return "RC4";
            }
        }
        return enc.getVersion() >= 4 ? "AES / RC4 (V" + enc.getVersion() + ")" : "RC4";
    }

    private static int countOutline(PDDocumentCatalog catalog) {
        var outline = catalog.getDocumentOutline();
        if (outline == null) {
            return 0;
        }
        int[] c = {0};
        countItems(outline, c, 0);
        return c[0];
    }

    private static void countItems(org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode node,
                                   int[] c, int depth) {
        if (depth > 50 || c[0] > 100_000) {
            return;
        }
        for (var item : node.children()) {
            c[0]++;
            countItems(item, c, depth + 1);
        }
    }

    static String sizeName(PDRectangle r) {
        double wmm = r.getWidth() * 25.4 / 72;
        double hmm = r.getHeight() * 25.4 / 72;
        String name = "";
        double[][] known = {{210, 297}, {148, 210}, {297, 420}, {215.9, 279.4}, {215.9, 355.6}, {279.4, 431.8}};
        String[] names = {"A4", "A5", "A3", "Letter", "Legal", "Tabloid"};
        for (int k = 0; k < known.length; k++) {
            double a = Math.min(wmm, hmm);
            double b = Math.max(wmm, hmm);
            if (Math.abs(a - known[k][0]) < 2 && Math.abs(b - known[k][1]) < 2) {
                name = names[k] + (wmm > hmm ? " landscape" : "") + ", ";
            }
        }
        return String.format(Locale.ROOT, "%s%.0f × %.0f mm (%.0f × %.0f pt)", name, wmm, hmm, r.getWidth(),
                r.getHeight());
    }

    private static String ranges(java.util.TreeSet<Integer> pages) {
        StringBuilder sb = new StringBuilder();
        Integer start = null;
        Integer prev = null;
        for (int p : pages) {
            if (start == null) {
                start = p;
            } else if (p != prev + 1) {
                sb.append(sb.isEmpty() ? "" : ", ").append(start.equals(prev) ? "" + start : start + "–" + prev);
                start = p;
            }
            prev = p;
        }
        if (start != null) {
            sb.append(sb.isEmpty() ? "" : ", ").append(start.equals(prev) ? "" + start : start + "–" + prev);
        }
        return sb.toString();
    }

    private static int count(byte[] hay, byte[] needle) {
        int c = 0;
        outer:
        for (int i = 0; i <= hay.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) {
                    continue outer;
                }
            }
            c++;
        }
        return c;
    }

    private static void put(Map<String, String> m, String k, String v) {
        m.put(k, v == null || v.isBlank() ? "—" : v.strip());
    }

    private static String yesNo(boolean b) {
        return b ? "Yes" : "No";
    }

    private static String allowed(boolean b) {
        return b ? "Allowed" : "Not allowed";
    }

    private static String date(Calendar c) {
        return c == null ? null : DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT).format(c.getTime());
    }
}
