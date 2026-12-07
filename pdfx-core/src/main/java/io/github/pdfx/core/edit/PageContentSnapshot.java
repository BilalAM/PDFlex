package io.github.pdfx.core.edit;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdfwriter.ContentStreamWriter;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDStream;

/**
 * Captures a page's /Contents and /Resources before a content edit so that undo can restore the exact
 * original objects. Editing happens on a private copy of the resources (with private sub-dictionaries).
 */
public final class PageContentSnapshot {

    private final PDPage page;
    private final COSBase contents;
    private final COSBase resources;

    private PageContentSnapshot(PDPage page) {
        this.page = page;
        this.contents = page.getCOSObject().getItem(COSName.CONTENTS);
        this.resources = page.getCOSObject().getItem(COSName.RESOURCES);
    }

    /** Snapshots the page and gives it private resources that edits may modify. */
    public static PageContentSnapshot begin(PDPage page) {
        PageContentSnapshot s = new PageContentSnapshot(page);
        COSDictionary src = page.getResources() != null ? page.getResources().getCOSObject() : new COSDictionary();
        COSDictionary copy = new COSDictionary(src);
        // private sub-dictionaries: pages often share one /Resources (or inherit it from the page tree), and
        // an edit must never add to or remove from another page's fonts, images or graphics states
        for (COSName kind : new COSName[] {COSName.FONT, COSName.XOBJECT, COSName.EXT_G_STATE, COSName.PROPERTIES,
            COSName.COLORSPACE, COSName.PATTERN, COSName.SHADING}) {
            if (src.getDictionaryObject(kind) instanceof COSDictionary sub) {
                copy.setItem(kind, new COSDictionary(sub));
            }
        }
        // through PDPage so that its cached PDResources is replaced too (PDPageContentStream uses it)
        page.setResources(new PDResources(copy));
        return s;
    }

    /** True if the content ends with open q's or a non-identity CTM at page level. */
    static boolean leaksState(List<Object> tokens) {
        int depth = 0;
        boolean cmAtTop = false;
        for (Object t : tokens) {
            if (t instanceof org.apache.pdfbox.contentstream.operator.Operator op) {
                switch (op.getName()) {
                    case "q" -> depth++;
                    case "Q" -> depth = Math.max(0, depth - 1);
                    // a page-level transform, clip or graphics state would apply to appended content too
                    case "cm", "gs", "W", "W*" -> cmAtTop |= depth == 0;
                    default -> {
                        // no effect on the saved state
                    }
                }
            }
        }
        return depth != 0 || cmAtTop;
    }

    public void restore() {
        COSDictionary d = page.getCOSObject();
        d.setItem(COSName.CONTENTS, contents);
        if (resources instanceof COSDictionary r) {
            page.setResources(new PDResources(r));
        } else {
            page.setResources(null); // inherited resources again
            if (resources != null) {
                d.setItem(COSName.RESOURCES, resources); // e.g. an indirect reference
            }
        }
    }

    /**
     * Replaces the page content with {@code tokens} and optionally appends more content. The original is
     * wrapped in q/Q only if it would leak graphics state (unbalanced q/Q or a leftover CTM) into the
     * appended part, so repeated edits do not keep nesting.
     */
    public static void writeContent(PDDocument doc, PDPage page, List<Object> tokens, List<Object> appended)
            throws IOException {
        boolean isolate = appended != null && !appended.isEmpty() && leaksState(tokens);
        PDStream main = new PDStream(doc);
        try (OutputStream out = main.createOutputStream(COSName.FLATE_DECODE)) {
            ContentStreamWriter w = new ContentStreamWriter(out);
            if (isolate) {
                w.writeTokens(org.apache.pdfbox.contentstream.operator.Operator.getOperator("q"));
            }
            w.writeTokens(tokens);
            if (isolate) {
                w.writeTokens(org.apache.pdfbox.contentstream.operator.Operator.getOperator("Q"));
            }
        }
        if (appended == null || appended.isEmpty()) {
            page.setContents(main);
            return;
        }
        PDStream extra = new PDStream(doc);
        try (OutputStream out = extra.createOutputStream(COSName.FLATE_DECODE)) {
            new ContentStreamWriter(out).writeTokens(appended);
        }
        COSArray arr = new COSArray();
        arr.add(main.getCOSObject());
        arr.add(extra.getCOSObject());
        page.getCOSObject().setItem(COSName.CONTENTS, arr);
    }
}
