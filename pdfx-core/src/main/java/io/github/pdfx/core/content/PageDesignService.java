package io.github.pdfx.core.content;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.edit.FontMatcher;
import io.github.pdfx.core.edit.PageContentSnapshot;
import io.github.pdfx.core.edit.TextEditService;
import io.github.pdfx.core.geom.Box;
import io.github.pdfx.core.undo.Command;
import java.io.IOException;
import java.nio.file.Path;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSFloat;
import org.apache.pdfbox.cos.COSInteger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdfparser.PDFStreamParser;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState;

/**
 * Page design, as in Acrobat's Edit panel: headers and footers (with page numbers, date, file name),
 * watermarks, backgrounds and cropping. Headers, footers, watermarks and backgrounds are written as
 * pagination artifacts ({@code /Artifact <</Type /Pagination /Subtype /Watermark ...>> BDC}) marked as
 * PDFx's, so they are skipped by screen readers and can be updated or removed later. Each operation is one
 * undoable command over all affected pages. Worker-only.
 */
public final class PageDesignService {

    public enum Kind { HEADER_FOOTER, WATERMARK, BACKGROUND }

    private static final COSName ARTIFACT = COSName.getPDFName("Artifact");
    private static final COSName MARK = COSName.getPDFName("PDFxDesign");

    /**
     * Header and footer texts (any may be empty). Placeholders: {page}, {pages}, {label}, {date}, {file}.
     *
     * @param margin distance from the page edge in points
     */
    public record HeaderFooter(String headerLeft, String headerCenter, String headerRight, String footerLeft,
                               String footerCenter, String footerRight, String family, double size, float[] rgb,
                               double margin) {
        public static HeaderFooter pageNumbers(String format) {
            return new HeaderFooter("", "", "", "", format, "", "Arial", 10, new float[] {0.25f, 0.25f, 0.25f}, 30);
        }

        /** This header/footer with the non-empty places of {@code other} (e.g. page numbers added). */
        public HeaderFooter merge(HeaderFooter other) {
            return new HeaderFooter(pick(other.headerLeft, headerLeft), pick(other.headerCenter, headerCenter),
                    pick(other.headerRight, headerRight), pick(other.footerLeft, footerLeft),
                    pick(other.footerCenter, footerCenter), pick(other.footerRight, footerRight), family, size, rgb,
                    margin);
        }

        private static String pick(String a, String b) {
            return a != null && !a.isBlank() ? a : b == null ? "" : b;
        }

        String toJson() {
            java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("hl", headerLeft);
            m.put("hc", headerCenter);
            m.put("hr", headerRight);
            m.put("fl", footerLeft);
            m.put("fc", footerCenter);
            m.put("fr", footerRight);
            m.put("font", family);
            m.put("size", size);
            m.put("rgb", List.of(rgb[0], rgb[1], rgb[2]));
            m.put("margin", margin);
            return Json.write(m);
        }

        @SuppressWarnings("unchecked")
        static HeaderFooter fromJson(String json) {
            try {
                java.util.Map<String, Object> m = (java.util.Map<String, Object>) Json.parse(json);
                List<Object> c = (List<Object>) m.getOrDefault("rgb", List.of(0, 0, 0));
                return new HeaderFooter(str(m, "hl"), str(m, "hc"), str(m, "hr"), str(m, "fl"), str(m, "fc"),
                        str(m, "fr"), str(m, "font"), TextStyle.num(m.get("size")),
                        new float[] {TextStyle.num(c.get(0)), TextStyle.num(c.get(1)), TextStyle.num(c.get(2))},
                        TextStyle.num(m.get("margin")));
            } catch (RuntimeException e) {
                return null;
            }
        }

        private static String str(java.util.Map<String, Object> m, String k) {
            return m.get(k) instanceof String v ? v : "";
        }
    }

    private static final COSName SETTINGS = COSName.getPDFName("PDFxSettings");

    /** The file name of the document being designed (set while a design command runs). */
    private static final ThreadLocal<String> FILE_NAME = new ThreadLocal<>();

    /** The PDFx header & footer settings of a page, or null if it has none (document thread). */
    public static HeaderFooter currentHeaderFooter(PdfSession s, int pageIndex) throws IOException {
        List<Object> tokens = new PDFStreamParser(s.page(pageIndex)).parse();
        for (int[] r : ranges(tokens, Kind.HEADER_FOOTER)) {
            if (tokens.get(r[0] + 1) instanceof COSDictionary d && d.getDictionaryObject(SETTINGS)
                    instanceof org.apache.pdfbox.cos.COSString str) {
                return HeaderFooter.fromJson(str.getString());
            }
        }
        return null;
    }

    /**
     * @param text      the watermark text (ignored if {@code image} is given)
     * @param image     image file bytes, or null
     * @param scale     image width as a fraction of the page width
     * @param rotation  degrees counter-clockwise, as displayed
     * @param behind    draw behind the page content (like a background) instead of on top
     */
    public record Watermark(String text, byte[] image, String family, double size, float[] rgb, double opacity,
                            double rotation, boolean behind, double scale) {
    }

    private PageDesignService() {
    }

    // ------------------------------------------------------------------ commands

    public static Command headerFooter(List<Integer> pages, HeaderFooter hf) {
        return headerFooter(pages, hf, false);
    }

    /**
     * @param add keep what the pages already have in the other places (page numbers added to an existing
     *            header & footer); otherwise the new settings replace the old ones
     */
    public static Command headerFooter(List<Integer> pages, HeaderFooter hf, boolean add) {
        return new DesignCommand(add ? "Add Page Numbers" : "Add Header & Footer", pages, Kind.HEADER_FOOTER) {
            private final java.util.Map<String, PDFont> fonts = new java.util.HashMap<>();

            @Override
            List<Object> draw(PDDocument doc, PDPage page, int index, int count) throws IOException {
                return draw(doc, page, index, count, (String) null);
            }

            @Override
            List<Object> draw(PDDocument doc, PDPage page, int index, int count, String previous) throws IOException {
                HeaderFooter old = previous == null ? null : HeaderFooter.fromJson(previous);
                HeaderFooter use = add && old != null ? old.merge(hf) : hf;
                String text = String.join(" ", use.headerLeft(), use.headerCenter(), use.headerRight(),
                        use.footerLeft(), use.footerCenter(), use.footerRight()) + "0123456789";
                PDFont font = fonts.get(use.family());
                if (font == null || !canEncode(font, text)) {
                    font = font(doc, use.family(), text);
                    fonts.put(use.family(), font);
                }
                settings = use.toJson();
                return headerFooterTokens(doc, page, index, count, use, font);
            }

            @Override
            void done(PDDocument doc) {
                fonts.values().forEach(f -> TextEditService.finishSubset(doc, f));
            }
        };
    }

    private static boolean canEncode(PDFont font, String text) {
        try {
            font.encode(text);
            return true;
        } catch (IOException | IllegalArgumentException e) {
            return false;
        }
    }

    public static Command watermark(List<Integer> pages, Watermark wm) {
        return new DesignCommand("Add Watermark", pages, Kind.WATERMARK) {
            private PDFont font;
            private PDImageXObject image;

            @Override
            List<Object> draw(PDDocument doc, PDPage page, int index, int count) throws IOException {
                if (wm.image() != null && image == null) {
                    image = PDImageXObject.createFromByteArray(doc, wm.image(), "watermark");
                } else if (wm.image() == null && font == null) {
                    font = font(doc, wm.family(), wm.text());
                }
                return watermarkTokens(page, wm, font, image);
            }

            @Override
            boolean behind() {
                return wm.behind();
            }

            @Override
            void done(PDDocument doc) {
                if (font != null) {
                    TextEditService.finishSubset(doc, font);
                }
            }
        };
    }

    public static Command background(List<Integer> pages, float[] rgb, double opacity) {
        return new DesignCommand("Add Background", pages, Kind.BACKGROUND) {
            @Override
            List<Object> draw(PDDocument doc, PDPage page, int index, int count) throws IOException {
                List<Object> t = new ArrayList<>();
                PDRectangle c = page.getCropBox();
                t.add(op("q"));
                alpha(t, page, opacity);
                nums(t, rgb[0], rgb[1], rgb[2]);
                t.add(op("rg"));
                nums(t, c.getLowerLeftX(), c.getLowerLeftY(), c.getWidth(), c.getHeight());
                t.add(op("re"));
                t.add(op("f"));
                t.add(op("Q"));
                return t;
            }

            @Override
            boolean behind() {
                return true;
            }
        };
    }

    /** Removes PDFx headers/footers, watermarks or backgrounds from the pages. */
    public static Command remove(List<Integer> pages, Kind kind) {
        return new DesignCommand("Remove " + switch (kind) {
            case HEADER_FOOTER -> "Header & Footer";
            case WATERMARK -> "Watermark";
            case BACKGROUND -> "Background";
        }, pages, kind) {
            @Override
            List<Object> draw(PDDocument doc, PDPage page, int index, int count) {
                return null; // only remove
            }
        };
    }

    /**
     * Crops pages by margins (points, as displayed: top, right, bottom, left) from the current crop box.
     * The page content stays in the file; only the visible area changes (as in Acrobat).
     */
    public static Command crop(List<Integer> pages, double top, double right, double bottom, double left) {
        return new Command() {
            private final Map<Integer, PDRectangle> old = new HashMap<>();

            @Override
            public String name() {
                return "Crop Pages";
            }

            @Override
            public void execute(PdfSession s) {
                old.clear();
                for (int i : pages) {
                    PDPage p = s.page(i);
                    PDRectangle c = p.getCropBox();
                    old.put(i, p.getCOSObject().getDictionaryObject(COSName.CROP_BOX) == null ? null : c);
                    // margins as displayed -> PDF sides
                    double[] m = switch (((p.getRotation() % 360) + 360) % 360) {
                        // which displayed side each PDF side (top, right, bottom, left) appears on
                        case 90 -> new double[] {right, bottom, left, top};
                        case 180 -> new double[] {bottom, left, top, right};
                        case 270 -> new double[] {left, top, right, bottom};
                        default -> new double[] {top, right, bottom, left};
                    };
                    // m = {top, right, bottom, left} in PDF orientation
                    float x1 = (float) (c.getLowerLeftX() + m[3]);
                    float y1 = (float) (c.getLowerLeftY() + m[2]);
                    float x2 = (float) (c.getUpperRightX() - m[1]);
                    float y2 = (float) (c.getUpperRightY() - m[0]);
                    if (x2 - x1 < 36 || y2 - y1 < 36) {
                        // nothing is changed when one page is too small for the margins
                        undo(s);
                        throw new IllegalArgumentException("The margins leave too little of page " + (i + 1)
                                + ". Make them smaller.");
                    }
                    p.setCropBox(new PDRectangle(x1, y1, x2 - x1, y2 - y1));
                }
                s.pagesChanged();
            }

            @Override
            public void undo(PdfSession s) {
                for (Map.Entry<Integer, PDRectangle> e : old.entrySet()) {
                    PDPage p = s.page(e.getKey());
                    if (e.getValue() == null) {
                        p.getCOSObject().removeItem(COSName.CROP_BOX);
                    } else {
                        p.setCropBox(e.getValue());
                    }
                }
                s.pagesChanged();
            }
        };
    }

    /** True if any of the pages has PDFx page design of this kind (for "Update / Remove" in the UI). */
    public static boolean has(PdfSession s, Kind kind) throws IOException {
        for (int i = 0; i < s.pageCount(); i++) {
            List<Object> tokens = new PDFStreamParser(s.page(i)).parse();
            if (!ranges(tokens, kind).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ the shared command

    private abstract static class DesignCommand implements Command {
        private final String name;
        private final List<Integer> pages;
        private final Kind kind;
        private final List<PageContentSnapshot> snapshots = new ArrayList<>();

        DesignCommand(String name, List<Integer> pages, Kind kind) {
            this.name = name;
            this.pages = List.copyOf(pages);
            this.kind = kind;
        }

        /** The content for one page, or null to only remove the existing design of this kind. */
        abstract List<Object> draw(PDDocument doc, PDPage page, int index, int count) throws IOException;

        /** As {@link #draw(PDDocument, PDPage, int, int)}, knowing the settings of the design it replaces. */
        List<Object> draw(PDDocument doc, PDPage page, int index, int count, String previous) throws IOException {
            return draw(doc, page, index, count);
        }

        /** Settings stored with the design (to update it later), or null. */
        String settings;

        boolean behind() {
            return kind == Kind.BACKGROUND;
        }

        void done(PDDocument doc) {
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public void execute(PdfSession s) throws IOException {
            PDDocument doc = s.document();
            snapshots.clear();
            int count = doc.getNumberOfPages();
            FILE_NAME.set(s.file() == null ? null : s.file().getFileName().toString());
            try {
                for (int i : pages) {
                    PDPage page = doc.getPage(i);
                    snapshots.add(PageContentSnapshot.begin(page));
                    List<Object> tokens = new ArrayList<>(new PDFStreamParser(page).parse());
                    // replace the previous design of this kind (applying it again updates it)
                    List<int[]> old = ranges(tokens, kind);
                    String previous = null;
                    for (int[] r : old) {
                        if (tokens.get(r[0] + 1) instanceof COSDictionary d
                                && d.getDictionaryObject(SETTINGS) instanceof org.apache.pdfbox.cos.COSString str) {
                            previous = str.getString();
                        }
                    }
                    for (int k = old.size() - 1; k >= 0; k--) {
                        int[] r = old.get(k);
                        tokens.subList(r[0], r[1] + 1).clear();
                    }
                    settings = null;
                    List<Object> body = draw(doc, page, i, count, previous);
                    if (body == null) {
                        PageContentSnapshot.writeContent(doc, page, tokens, null);
                        continue;
                    }
                    List<Object> marked = mark(kind, body, settings);
                    if (behind()) {
                        List<Object> all = new ArrayList<>(marked);
                        all.add(op("q"));
                        all.addAll(tokens);
                        all.add(op("Q"));
                        PageContentSnapshot.writeContent(doc, page, all, null);
                    } else {
                        PageContentSnapshot.writeContent(doc, page, tokens, marked);
                    }
                    BlockService.removeUnused(page); // the replaced design's font or image
                }
                done(doc);
            } catch (IOException | RuntimeException e) {
                undoPages(s);
                throw e;
            } finally {
                FILE_NAME.remove();
            }
            for (int i : pages) {
                s.pageTextChanged(i);
            }
        }

        private void undoPages(PdfSession s) {
            for (int k = snapshots.size() - 1; k >= 0; k--) {
                snapshots.get(k).restore();
            }
            snapshots.clear();
        }

        @Override
        public void undo(PdfSession s) {
            undoPages(s);
            for (int i : pages) {
                s.pageTextChanged(i);
            }
        }
    }

    private static List<Object> mark(Kind kind, List<Object> body, String settings) {
        COSDictionary props = new COSDictionary();
        if (settings != null) {
            props.setItem(SETTINGS, new org.apache.pdfbox.cos.COSString(settings));
        }
        props.setItem(COSName.TYPE, COSName.getPDFName("Pagination"));
        props.setItem(COSName.SUBTYPE, COSName.getPDFName(switch (kind) {
            case HEADER_FOOTER -> "Header";
            case WATERMARK -> "Watermark";
            case BACKGROUND -> "Background";
        }));
        props.setItem(MARK, COSName.getPDFName(kind.name()));
        List<Object> t = new ArrayList<>();
        t.add(ARTIFACT);
        t.add(props);
        t.add(op("BDC"));
        t.addAll(body);
        t.add(op("EMC"));
        return t;
    }

    /** Token ranges [BDC tag index, EMC index] of PDFx page design of a kind. */
    static List<int[]> ranges(List<Object> tokens, Kind kind) {
        List<int[]> out = new ArrayList<>();
        for (int i = 2; i < tokens.size(); i++) {
            if (tokens.get(i) instanceof Operator op && "BDC".equals(op.getName()) && ARTIFACT.equals(tokens.get(i - 2))
                    && tokens.get(i - 1) instanceof COSDictionary d
                    && COSName.getPDFName(kind.name()).equals(d.getCOSName(MARK))) {
                int depth = 0;
                for (int k = i; k < tokens.size(); k++) {
                    if (tokens.get(k) instanceof Operator o) {
                        if ("BDC".equals(o.getName()) || "BMC".equals(o.getName())) {
                            depth++;
                        } else if ("EMC".equals(o.getName()) && --depth == 0) {
                            out.add(new int[] {i - 2, k});
                            i = k;
                            break;
                        }
                    }
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ drawing

    private static PDFont font(PDDocument doc, String family, String text) throws IOException {
        Face face = FontCatalog.face(family, false, false);
        if (face == null || !face.canShow(text)) {
            for (FileFace w : FontCatalog.wideCoverage()) {
                if (w.canShow(text)) {
                    face = w;
                    break;
                }
            }
        }
        return face != null ? face.pdfFont(doc) : new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    }

    /** Fills in {page}, {pages}, {label}, {date} and {file}. */
    static String expand(String s, int index, int count, String label, String file) {
        if (s == null) {
            return "";
        }
        return s.replace("{page}", String.valueOf(index + 1)).replace("{pages}", String.valueOf(count))
                .replace("{label}", label == null ? String.valueOf(index + 1) : label)
                .replace("{date}", DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date()))
                .replace("{file}", file == null ? "" : file);
    }

    private static List<Object> headerFooterTokens(PDDocument doc, PDPage page, int index, int count,
                                                   HeaderFooter hf, PDFont font) throws IOException {
        int rot = ((page.getRotation() % 360) + 360) % 360;
        Box crop = box(page.getCropBox());
        double w = rot == 90 || rot == 270 ? crop.height() : crop.width();
        double h = rot == 90 || rot == 270 ? crop.width() : crop.height();
        double[] tl = BlockGeometry.topLeft(rot, crop);
        double[] m = BlockGeometry.matrix(rot, tl[0], tl[1]);
        String label = null;
        try {
            var labels = doc.getDocumentCatalog().getPageLabels();
            if (labels != null) {
                label = labels.getLabelsByPageIndices()[index];
            }
        } catch (IOException | RuntimeException ignored) {
            // no labels
        }
        // {file}: the document's file name (as Acrobat), else its title
        String file = FILE_NAME.get() != null ? FILE_NAME.get() : doc.getDocumentInformation().getTitle();
        PDResources res = resources(page);
        COSName fontName = unique(res, "PXHF");
        res.put(fontName, font);
        List<Object> t = new ArrayList<>();
        t.add(op("q"));
        nums(t, m[0], m[1], m[2], m[3], m[4], m[5]);
        t.add(op("cm"));
        t.add(op("BT"));
        for (String o : new String[] {"Tc", "Tw", "Ts", "Tr"}) {
            t.add(COSInteger.ZERO);
            t.add(op(o));
        }
        t.add(COSInteger.get(100));
        t.add(op("Tz"));
        t.add(fontName);
        t.add(new COSFloat((float) hf.size()));
        t.add(op("Tf"));
        nums(t, hf.rgb()[0], hf.rgb()[1], hf.rgb()[2]);
        t.add(op("rg"));
        double asc = TextLayout.ascent(font) * hf.size();
        double headerBase = hf.margin() + asc;
        double footerBase = h - hf.margin();
        String[][] cells = {{hf.headerLeft(), hf.headerCenter(), hf.headerRight()},
            {hf.footerLeft(), hf.footerCenter(), hf.footerRight()}};
        for (int row = 0; row < 2; row++) {
            for (int col = 0; col < 3; col++) {
                String s = expand(cells[row][col], index, count, label, file);
                if (s.isBlank()) {
                    continue;
                }
                double tw = TextLayout.width(font, s, hf.size());
                double x = col == 0 ? hf.margin() : col == 1 ? (w - tw) / 2 : w - hf.margin() - tw;
                double y = -(row == 0 ? headerBase : footerBase);
                nums(t, 1, 0, 0, 1, x, y);
                t.add(op("Tm"));
                t.add(new COSString(font.encode(s)));
                if (font.willBeSubset()) {
                    s.codePoints().forEach(font::addToSubset);
                }
                t.add(op("Tj"));
            }
        }
        t.add(op("ET"));
        t.add(op("Q"));
        return t;
    }

    private static List<Object> watermarkTokens(PDPage page, Watermark wm, PDFont font, PDImageXObject image)
            throws IOException {
        int rot = ((page.getRotation() % 360) + 360) % 360;
        Box crop = box(page.getCropBox());
        double w = rot == 90 || rot == 270 ? crop.height() : crop.width();
        double h = rot == 90 || rot == 270 ? crop.width() : crop.height();
        double[] tl = BlockGeometry.topLeft(rot, crop);
        double[] m = BlockGeometry.matrix(rot, tl[0], tl[1]);
        List<Object> t = new ArrayList<>();
        t.add(op("q"));
        alpha(t, page, wm.opacity());
        nums(t, m[0], m[1], m[2], m[3], m[4], m[5]);
        t.add(op("cm"));
        // to the centre of the page (block space: y downwards is negative), then rotate
        double a = Math.toRadians(wm.rotation());
        nums(t, Math.cos(a), Math.sin(a), -Math.sin(a), Math.cos(a), w / 2, -h / 2);
        t.add(op("cm"));
        if (image != null) {
            double iw = w * Math.max(0.05, Math.min(1, wm.scale()));
            double ih = iw * image.getHeight() / Math.max(1, image.getWidth());
            PDResources res = resources(page);
            COSName name = unique(res, "PXWM");
            res.put(name, image);
            nums(t, iw, 0, 0, ih, -iw / 2, -ih / 2);
            t.add(op("cm"));
            t.add(name);
            t.add(op("Do"));
        } else {
            String text = wm.text() == null ? "" : wm.text();
            PDResources res = resources(page);
            COSName fontName = unique(res, "PXWF");
            res.put(fontName, font);
            double tw = TextLayout.width(font, text, wm.size());
            t.add(op("BT"));
            for (String o : new String[] {"Tc", "Tw", "Ts", "Tr"}) {
                t.add(COSInteger.ZERO);
                t.add(op(o));
            }
            t.add(COSInteger.get(100));
            t.add(op("Tz"));
            t.add(fontName);
            t.add(new COSFloat((float) wm.size()));
            t.add(op("Tf"));
            nums(t, wm.rgb()[0], wm.rgb()[1], wm.rgb()[2]);
            t.add(op("rg"));
            nums(t, 1, 0, 0, 1, -tw / 2, -wm.size() * 0.35);
            t.add(op("Tm"));
            t.add(new COSString(font.encode(text)));
            if (font.willBeSubset()) {
                text.codePoints().forEach(font::addToSubset);
            }
            t.add(op("Tj"));
            t.add(op("ET"));
        }
        t.add(op("Q"));
        return t;
    }

    private static void alpha(List<Object> t, PDPage page, double opacity) {
        if (opacity >= 0.999) {
            return;
        }
        PDExtendedGraphicsState gs = new PDExtendedGraphicsState();
        gs.setNonStrokingAlphaConstant((float) opacity);
        gs.setStrokingAlphaConstant((float) opacity);
        PDResources res = resources(page);
        COSName name = COSName.getPDFName("PXDGS" + Math.round(opacity * 100));
        res.put(name, gs);
        t.add(name);
        t.add(op("gs"));
    }

    private static PDResources resources(PDPage page) {
        PDResources res = page.getResources();
        if (res == null) {
            res = new PDResources();
            page.setResources(res);
        }
        return res;
    }

    private static COSName unique(PDResources res, String base) {
        java.util.Set<String> taken = new java.util.HashSet<>();
        res.getFontNames().forEach(n -> taken.add(n.getName()));
        res.getXObjectNames().forEach(n -> taken.add(n.getName()));
        int i = 1;
        while (taken.contains(base + i)) {
            i++;
        }
        return COSName.getPDFName(base + i);
    }

    private static Box box(PDRectangle r) {
        return new Box(r.getLowerLeftX(), r.getLowerLeftY(), r.getUpperRightX(), r.getUpperRightY());
    }

    private static Operator op(String n) {
        return Operator.getOperator(n);
    }

    private static void nums(List<Object> t, double... v) {
        for (double d : v) {
            t.add(new COSFloat((float) d));
        }
    }
}
