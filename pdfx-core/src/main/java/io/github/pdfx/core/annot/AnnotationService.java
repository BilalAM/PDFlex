package io.github.pdfx.core.annot;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.geom.Box;
import io.github.pdfx.core.undo.Command;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.UUID;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.color.PDColor;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceRGB;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationCircle;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationFreeText;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationHighlight;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationInk;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLine;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationPolygon;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationPolyline;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationPopup;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationRubberStamp;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationSquare;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationSquareCircle;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationSquiggly;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationStrikeout;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationText;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationUnderline;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary;

/**
 * Creates, lists and edits annotations. Methods returning {@link Command} are meant for
 * {@link PdfSession#execute(Command)}; all other methods are worker-only.
 */
public final class AnnotationService {

    /** Standard stamp names (PDF 32000-1, 12.5.6.12) plus display text. */
    public enum StampType {
        APPROVED("Approved", "APPROVED", true),
        NOT_APPROVED("NotApproved", "NOT APPROVED", false),
        DRAFT("Draft", "DRAFT", false),
        FINAL("Final", "FINAL", true),
        CONFIDENTIAL("Confidential", "CONFIDENTIAL", false),
        FOR_COMMENT("ForComment", "FOR COMMENT", true),
        EXPERIMENTAL("Experimental", "EXPERIMENTAL", true),
        EXPIRED("Expired", "EXPIRED", false),
        SOLD("Sold", "SOLD", true),
        DEPARTMENTAL("Departmental", "DEPARTMENTAL", true);

        final String pdfName;
        final String text;
        final boolean positive;

        StampType(String pdfName, String text, boolean positive) {
            this.pdfName = pdfName;
            this.text = text;
            this.positive = positive;
        }

        public String text() {
            return text;
        }
    }

    private AnnotationService() {
    }

    // ------------------------------------------------------------------ listing

    public static List<AnnotationInfo> list(PdfSession session, int pageIndex) throws IOException {
        PDPage page = session.page(pageIndex);
        List<AnnotationInfo> out = new ArrayList<>();
        for (PDAnnotation a : page.getAnnotations()) {
            if (a instanceof PDAnnotationLink || a instanceof PDAnnotationWidget || a instanceof PDAnnotationPopup) {
                continue;
            }
            boolean reply = a.getCOSObject().containsKey(org.apache.pdfbox.cos.COSName.IRT);
            if ((a.isHidden() || a.isNoView()) && !reply) {
                continue;
            }
            out.add(info(pageIndex, a));
        }
        return out;
    }

    public static AnnotationInfo info(int pageIndex, PDAnnotation a) {
        PDRectangle r = a.getRectangle();
        Box rect = r == null ? new Box(0, 0, 0, 0)
                : new Box(r.getLowerLeftX(), r.getLowerLeftY(), r.getUpperRightX(), r.getUpperRightY());
        String author = a instanceof PDAnnotationMarkup m ? m.getTitlePopup() : null;
        float[] color = null;
        PDColor c = a.getColor();
        if (c != null) {
            float[] comps = c.getComponents();
            if (comps.length == 3) {
                color = comps;
            } else if (comps.length == 1) {
                color = new float[] {comps[0], comps[0], comps[0]};
            } else if (comps.length == 4) {
                // CMYK -> RGB approximation
                color = new float[] {(1 - comps[0]) * (1 - comps[3]), (1 - comps[1]) * (1 - comps[3]),
                    (1 - comps[2]) * (1 - comps[3])};
            }
        }
        String subtype = a.getSubtype();
        Object replyTo = null;
        if (a.getCOSObject().getDictionaryObject(org.apache.pdfbox.cos.COSName.IRT)
                instanceof org.apache.pdfbox.cos.COSDictionary parent) {
            replyTo = parent;
        }
        return new AnnotationInfo(pageIndex, subtype, AnnotationKind.fromSubtype(subtype), author, a.getContents(),
                a.getModifiedDate(), rect, color, a.isLocked() || a.isReadOnly(), a, replyTo);
    }

    // ------------------------------------------------------------------ creation

    /**
     * Text markup over the given quads (PDF space, Acrobat order: TL, TR, BL, BR per quad).
     */
    public static Command createTextMarkup(int pageIndex, AnnotationKind kind, List<double[]> quads, Style style,
                                           String author, String selectedText) {
        if (!kind.isTextMarkup()) {
            throw new IllegalArgumentException(kind + " is not a text markup");
        }
        if (quads.isEmpty()) {
            throw new IllegalArgumentException("no quads");
        }
        return new AddCommand("Add " + kind.displayName(), pageIndex, (doc, page) -> {
            PDAnnotationTextMarkup m = switch (kind) {
                case HIGHLIGHT -> new PDAnnotationHighlight();
                case UNDERLINE -> new PDAnnotationUnderline();
                case STRIKEOUT -> new PDAnnotationStrikeout();
                default -> new PDAnnotationSquiggly();
            };
            float[] qp = new float[quads.size() * 8];
            int i = 0;
            for (double[] q : quads) {
                for (double v : q) {
                    qp[i++] = (float) v;
                }
            }
            m.setQuadPoints(qp);
            m.setRectangle(toRect(Box.ofPoints(toDoubles(qp)).inflate(1)));
            applyCommon(m, style, author);
            if (selectedText != null && !selectedText.isBlank()) {
                m.setContents(selectedText.strip());
            }
            m.constructAppearances(doc);
            return m;
        });
    }

    /** Sticky note whose icon's top-left corner is at (x, y) in PDF space. */
    public static Command createNote(int pageIndex, double x, double y, String text, Style style, String author) {
        return new AddCommand("Add Sticky Note", pageIndex, (doc, page) -> {
            PDAnnotationText note = new PDAnnotationText();
            note.setName(PDAnnotationText.NAME_COMMENT);
            note.setRectangle(toRect(new Box(x, y - 20, x + 20, y)));
            note.setContents(text);
            applyCommon(note, style, author);
            note.setNoRotate(true);
            note.setNoZoom(true);
            note.constructAppearances(doc);
            return note;
        });
    }

    /**
     * Marks an area for redaction (a /Redact annotation, as Acrobat makes): saved with the document and
     * undoable until the marks are applied with {@code RedactionService.applyMarks}.
     */
    public static Command createRedact(int pageIndex, Box area, String author) {
        return new AddCommand("Mark for Redaction", pageIndex, (doc, page) -> {
            COSDictionary d = new COSDictionary();
            d.setItem(COSName.TYPE, COSName.ANNOT);
            d.setName(COSName.SUBTYPE, "Redact");
            PDAnnotation a = PDAnnotation.createAnnotation(d);
            a.setRectangle(new PDRectangle((float) area.x1(), (float) area.y1(), (float) area.width(),
                    (float) area.height()));
            COSArray quad = new COSArray();
            for (double v : new double[] {area.x1(), area.y2(), area.x2(), area.y2(), area.x1(), area.y1(), area.x2(),
                area.y1()}) {
                quad.add(new org.apache.pdfbox.cos.COSFloat((float) v));
            }
            d.setItem(COSName.QUADPOINTS, quad);
            COSArray red = new COSArray();
            red.add(org.apache.pdfbox.cos.COSFloat.ONE);
            red.add(org.apache.pdfbox.cos.COSFloat.ZERO);
            red.add(org.apache.pdfbox.cos.COSFloat.ZERO);
            d.setItem(COSName.C, red); // outline while marked
            COSArray black = new COSArray();
            black.add(org.apache.pdfbox.cos.COSFloat.ZERO);
            black.add(org.apache.pdfbox.cos.COSFloat.ZERO);
            black.add(org.apache.pdfbox.cos.COSFloat.ZERO);
            d.setItem(COSName.getPDFName("IC"), black); // fill once applied
            if (author != null) {
                d.setString(COSName.T, author);
            }
            d.setString(COSName.NM, UUID.randomUUID().toString());
            a.setModifiedDate(Calendar.getInstance());
            return a;
        });
    }

    /** Text box (typewriter style). (x, y) is the top-left corner in PDF space. */
    public static Command createFreeText(int pageIndex, double x, double y, String text, Style style, String author) {
        return new AddCommand("Add Text Box", pageIndex, (doc, page) -> {
            PDAnnotationFreeText ft = new PDAnnotationFreeText();
            float size = style.fontSize() > 0 ? style.fontSize() : 12f;
            float[] c = style.rgb();
            ft.setDefaultAppearance(String.format(java.util.Locale.ROOT, "/Helv %.2f Tf %.3f %.3f %.3f rg", size,
                    c[0], c[1], c[2]));
            ft.setContents(text);
            int rot = rotationOf(page);
            double[] wh = freeTextSize(text, size);
            ft.setRectangle(toRect(displayBox(rot, x, y, wh[0], wh[1])));
            if (rot != 0) {
                // Acrobat's convention: /Rotate makes the text upright on a rotated page
                ft.getCOSObject().setInt(COSName.ROTATE, rot);
            }
            if (author != null) {
                ft.setTitlePopup(author);
            }
            PDBorderStyleDictionary bs = new PDBorderStyleDictionary();
            bs.setWidth(0);
            ft.setBorderStyle(bs);
            ft.setConstantOpacity(style.opacity());
            stamp(ft);
            ft.constructAppearances(doc);
            FreeTextLayout.appearance(doc, ft, size, c);
            return ft;
        });
    }

    /** Freehand drawing. Each stroke is a list of x,y pairs in PDF space. */
    public static Command createInk(int pageIndex, List<double[]> strokes, Style style, String author) {
        return new AddCommand("Add Drawing", pageIndex, (doc, page) -> {
            PDAnnotationInk ink = new PDAnnotationInk();
            float[][] list = new float[strokes.size()][];
            Box bounds = null;
            for (int s = 0; s < strokes.size(); s++) {
                double[] pts = simplify(strokes.get(s), 0.35);
                list[s] = new float[pts.length];
                for (int i = 0; i < pts.length; i++) {
                    list[s][i] = (float) pts[i];
                }
                Box b = Box.ofPoints(pts);
                bounds = bounds == null ? b : bounds.union(b);
            }
            if (bounds == null) {
                throw new IllegalArgumentException("no strokes");
            }
            ink.setInkList(list);
            ink.setRectangle(toRect(bounds.inflate(style.lineWidth() + 1)));
            ink.setBorderStyle(border(style.lineWidth()));
            applyCommon(ink, style, author);
            ink.constructAppearances(doc);
            return ink;
        });
    }

    /** Rectangle or ellipse within {@code box} (PDF space). */
    public static Command createShape(int pageIndex, AnnotationKind kind, Box box, Style style, String author) {
        if (kind != AnnotationKind.SQUARE && kind != AnnotationKind.CIRCLE) {
            throw new IllegalArgumentException(kind.name());
        }
        return new AddCommand("Add " + kind.displayName(), pageIndex, (doc, page) -> {
            PDAnnotationSquareCircle sc = kind == AnnotationKind.SQUARE ? new PDAnnotationSquare() : new PDAnnotationCircle();
            sc.setRectangle(toRect(box));
            sc.setBorderStyle(border(style.lineWidth()));
            if (style.fill() != null) {
                sc.setInteriorColor(rgb(style.fill()));
            }
            applyCommon(sc, style, author);
            sc.constructAppearances(doc);
            return sc;
        });
    }

    /** Line or arrow from (x1,y1) to (x2,y2) in PDF space. */
    public static Command createLine(int pageIndex, double x1, double y1, double x2, double y2, boolean arrow,
                                     Style style, String author) {
        return new AddCommand(arrow ? "Add Arrow" : "Add Line", pageIndex, (doc, page) -> {
            PDAnnotationLine line = new PDAnnotationLine();
            line.setLine(new float[] {(float) x1, (float) y1, (float) x2, (float) y2});
            if (arrow) {
                line.setEndPointEndingStyle(PDAnnotationLine.LE_OPEN_ARROW);
            }
            double pad = style.lineWidth() * 4 + 4;
            line.setRectangle(toRect(new Box(x1, y1, x2, y2).inflate(pad)));
            line.setBorderStyle(border(style.lineWidth()));
            applyCommon(line, style, author);
            line.constructAppearances(doc);
            return line;
        });
    }

    /** Rubber stamp centered at (cx, cy) in PDF space. */
    public static Command createStamp(int pageIndex, double cx, double cy, StampType type, String author) {
        return new AddCommand("Add Stamp", pageIndex, (doc, page) -> {
            PDAnnotationRubberStamp stamp = new PDAnnotationRubberStamp();
            stamp.setName(type.pdfName);
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
            float size = 20;
            float textW = (float) (safeWidth(font, type.text) / 1000.0 * size);
            float w = textW + 24;
            float h = size + 16;
            int rot = rotationOf(page);
            boolean sideways = rot == 90 || rot == 270;
            float rw = sideways ? h : w;
            float rh = sideways ? w : h;
            stamp.setRectangle(toRect(new Box(cx - rw / 2, cy - rh / 2, cx + rw / 2, cy + rh / 2)));
            float[] color = type.positive ? new float[] {0.1f, 0.5f, 0.15f} : new float[] {0.8f, 0.1f, 0.1f};
            stamp.setColor(rgb(color));
            if (author != null) {
                stamp.setTitlePopup(author);
            }
            stamp(stamp);
            PDAppearanceStream ap = new PDAppearanceStream(doc);
            ap.setBBox(new PDRectangle(w, h));
            upright(ap, rot);
            ap.setResources(new PDResources());
            try (PDPageContentStream cs = new PDPageContentStream(doc, ap)) {
                cs.setStrokingColor(color[0], color[1], color[2]);
                cs.setNonStrokingColor(color[0], color[1], color[2]);
                cs.setLineWidth(2.5f);
                roundedRect(cs, 2, 2, w - 4, h - 4, 6);
                cs.stroke();
                cs.beginText();
                cs.setFont(font, size);
                cs.newLineAtOffset((w - textW) / 2, (h - size * 0.72f) / 2);
                cs.showText(type.text);
                cs.endText();
            }
            setNormalAppearance(stamp, ap);
            return stamp;
        });
    }

    /** Image stamp (e.g. a scanned signature) filling {@code box} (PDF space). */
    public static Command createImageStamp(int pageIndex, Box box, byte[] imageBytes, String author) {
        return new AddCommand("Add Image", pageIndex, (doc, page) -> {
            PDImageXObject img = PDImageXObject.createFromByteArray(doc, imageBytes, "image");
            PDAnnotationRubberStamp stamp = new PDAnnotationRubberStamp();
            stamp.setName("Image");
            stamp.setRectangle(toRect(box));
            if (author != null) {
                stamp.setTitlePopup(author);
            }
            stamp(stamp);
            int rot = rotationOf(page);
            boolean sideways = rot == 90 || rot == 270;
            // the box is in PDF space; the image is drawn upright in display orientation
            float w = (float) (sideways ? box.height() : box.width());
            float h = (float) (sideways ? box.width() : box.height());
            PDAppearanceStream ap = new PDAppearanceStream(doc);
            ap.setBBox(new PDRectangle(w, h));
            upright(ap, rot);
            ap.setResources(new PDResources());
            try (PDPageContentStream cs = new PDPageContentStream(doc, ap)) {
                cs.drawImage(img, 0, 0, w, h);
            }
            setNormalAppearance(stamp, ap);
            return stamp;
        });
    }

    /**
     * Adds a reply to a comment (threaded discussion). The reply is a Text annotation with /IRT pointing at
     * the parent and an empty appearance, so viewers list it with the parent but do not draw an icon.
     */
    public static Command reply(AnnotationInfo parent, String text, String author) {
        return new AddCommand("Reply", parent.pageIndex(), (doc, page) -> {
            PDAnnotationText r = new PDAnnotationText();
            r.setInReplyTo(parent.annotation());
            r.setReplyType(PDAnnotationMarkup.RT_REPLY);
            r.setName(PDAnnotationText.NAME_COMMENT);
            Box b = parent.rect();
            r.setRectangle(toRect(new Box(b.x1(), b.y2() - 1, b.x1() + 1, b.y2())));
            r.setContents(text);
            r.setColor(parent.annotation().getColor() != null ? parent.annotation().getColor()
                    : rgb(new float[] {1f, 0.85f, 0f}));
            if (author != null && !author.isBlank()) {
                r.setTitlePopup(author);
            }
            stamp(r);
            PDAppearanceStream empty = new PDAppearanceStream(doc);
            empty.setBBox(new PDRectangle(0, 0));
            empty.setResources(new PDResources());
            setNormalAppearance(r, empty);
            return r;
        });
    }

    // ------------------------------------------------------------------ editing

    /** Deletes an annotation together with its popup and all replies (recursively). */
    public static Command delete(AnnotationInfo info) {
        PDAnnotation target = info.annotation();
        int pageIndex = info.pageIndex();
        return new Command() {
            private PDPage page;
            /** Original list order, restored on undo. */
            private List<PDAnnotation> before;

            @Override
            public String name() {
                return "Delete " + info.displayType();
            }

            @Override
            public void execute(PdfSession s) throws IOException {
                if (page == null) {
                    page = s.page(pageIndex);
                }
                List<PDAnnotation> list = new ArrayList<>(page.getAnnotations());
                if (indexOf(list, target.getCOSObject()) < 0) {
                    throw new IllegalStateException("annotation not found on page");
                }
                before = new ArrayList<>(list);
                java.util.Set<COSBase> doomed = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
                doomed.add(target.getCOSObject());
                boolean grew = true;
                while (grew) { // replies to replies
                    grew = false;
                    for (PDAnnotation a : list) {
                        COSBase irt = a.getCOSObject().getDictionaryObject(org.apache.pdfbox.cos.COSName.IRT);
                        if (irt != null && doomed.contains(irt) && doomed.add(a.getCOSObject())) {
                            grew = true;
                        }
                    }
                }
                for (PDAnnotation a : new ArrayList<>(list)) {
                    if (a instanceof PDAnnotationMarkup m && doomed.contains(a.getCOSObject()) && m.getPopup() != null) {
                        doomed.add(m.getPopup().getCOSObject());
                    }
                }
                list.removeIf(a -> doomed.contains(a.getCOSObject()));
                page.setAnnotations(list);
                notifyPage(s, page);
            }

            @Override
            public void undo(PdfSession s) throws IOException {
                page.setAnnotations(new ArrayList<>(before));
                notifyPage(s, page);
            }
        };
    }

    /** Moves an annotation by (dx, dy) in PDF space; consecutive moves of the same annotation merge. */
    public static Command move(AnnotationInfo info, double dx, double dy) {
        return new MoveCommand(info, dx, dy);
    }

    /** Changes the comment text and/or color. Pass null to keep a value. */
    public static Command update(AnnotationInfo info, String contents, float[] color) {
        return update(info, contents, color, 0);
    }

    /** The text size of a text box (points), or 0 if not a text box. */
    public static float textBoxSize(AnnotationInfo info) {
        return info.annotation() instanceof PDAnnotationFreeText ft ? parseFontSize(ft.getDefaultAppearance()) : 0;
    }

    /** The text colour of a text box (from its /DA), or null. */
    public static float[] textBoxColor(AnnotationInfo info) {
        if (info.annotation() instanceof PDAnnotationFreeText ft && ft.getDefaultAppearance() != null) {
            String[] p = ft.getDefaultAppearance().trim().split("\\s+");
            for (int i = 3; i < p.length; i++) {
                if (p[i].equals("rg")) {
                    try {
                        return new float[] {Float.parseFloat(p[i - 3]), Float.parseFloat(p[i - 2]),
                            Float.parseFloat(p[i - 1])};
                    } catch (NumberFormatException ignored) {
                        return null;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Changes text, colour and (for text boxes) the font size. Pass null / 0 to keep a value.
     */
    public static Command update(AnnotationInfo info, String contents, float[] color, float fontSize) {
        PDAnnotation a = info.annotation();
        return new Command() {
            private String oldContents;
            private PDColor oldColor;
            private String oldDa;
            private PDRectangle oldRect;
            private boolean captured;

            @Override
            public String name() {
                return "Edit " + info.displayType();
            }

            @Override
            public void execute(PdfSession s) throws IOException {
                if (!captured) {
                    oldContents = a.getContents();
                    oldColor = a.getColor();
                    oldRect = a.getRectangle();
                    if (a instanceof PDAnnotationFreeText ft) {
                        oldDa = ft.getDefaultAppearance();
                    }
                    captured = true;
                }
                if (contents != null) {
                    a.setContents(contents);
                    if (a instanceof PDAnnotationFreeText ft && oldRect != null) {
                        refitFreeText(ft, oldRect, contents);
                    }
                }
                if (a instanceof PDAnnotationFreeText ftSize && fontSize > 0 && color == null) {
                    float[] c = textBoxColor(info);
                    c = c == null ? new float[] {0, 0, 0} : c;
                    ftSize.setDefaultAppearance(String.format(java.util.Locale.ROOT, "/Helv %.2f Tf %.3f %.3f %.3f rg",
                            fontSize, c[0], c[1], c[2]));
                    if (oldRect != null) {
                        refitFreeText(ftSize, oldRect, a.getContents() == null ? "" : a.getContents());
                    }
                }
                if (color != null) {
                    if (a instanceof PDAnnotationFreeText ft) {
                        String da = ft.getDefaultAppearance();
                        float size = fontSize > 0 ? fontSize : parseFontSize(da);
                        ft.setDefaultAppearance(String.format(java.util.Locale.ROOT, "/Helv %.2f Tf %.3f %.3f %.3f rg",
                                size, color[0], color[1], color[2]));
                        if (fontSize > 0 && oldRect != null) {
                            refitFreeText(ft, oldRect, a.getContents() == null ? "" : a.getContents());
                        }
                    } else {
                        a.setColor(rgb(color));
                    }
                }
                a.setModifiedDate(Calendar.getInstance());
                refresh(s, a, info, color != null || a instanceof PDAnnotationFreeText);
            }

            @Override
            public void undo(PdfSession s) throws IOException {
                a.setContents(oldContents);
                if (a instanceof PDAnnotationFreeText ft) {
                    if (oldDa != null) {
                        ft.setDefaultAppearance(oldDa);
                    }
                    if (oldRect != null) {
                        ft.setRectangle(oldRect);
                    }
                } else if (color != null) {
                    a.setColor(oldColor);
                }
                refresh(s, a, info, color != null || a instanceof PDAnnotationFreeText);
            }
        };
    }

    /**
     * @param regenerate rebuild the appearance; only when it depends on what changed, so that appearances
     *                   made by other applications (cloudy borders, custom icons) are kept otherwise
     */
    private static void refresh(PdfSession s, PDAnnotation a, AnnotationInfo info, boolean regenerate) {
        if (regenerate && info.kind() != null && info.kind().hasAppearanceHandler()) {
            a.constructAppearances(s.document());
            if (a instanceof PDAnnotationFreeText ft) {
                try {
                    FreeTextLayout.appearance(s.document(), ft, parseFontSize(ft.getDefaultAppearance()),
                            parseColor(ft.getDefaultAppearance()));
                } catch (IOException | RuntimeException e) {
                    // keep PDFBox's appearance
                }
            }
        }
        s.pageContentChanged(info.pageIndex());
    }

    private static float parseFontSize(String da) {
        if (da != null) {
            String[] parts = da.trim().split("\\s+");
            for (int i = 1; i < parts.length; i++) {
                if (parts[i].equals("Tf")) {
                    try {
                        return Float.parseFloat(parts[i - 1]);
                    } catch (NumberFormatException ignored) {
                        break;
                    }
                }
            }
        }
        return 12f;
    }

    // ------------------------------------------------------------------ helpers

    private static int rotationOf(PDPage page) {
        return page == null ? 0 : ((page.getRotation() % 360) + 360) % 360;
    }

    /** Width and height of a text box that fits {@code text} (wrapped at a comfortable width). */
    private static double[] freeTextSize(String text, float size) {
        return FreeTextLayout.size(text, size);
    }

    /** The fill colour of a /DA string ("... r g b rg" or "... g g"), black if none. */
    private static float[] parseColor(String da) {
        if (da != null) {
            String[] p = da.trim().split("\\s+");
            try {
                for (int i = p.length - 1; i >= 0; i--) {
                    if (p[i].equals("rg") && i >= 3) {
                        return new float[] {Float.parseFloat(p[i - 3]), Float.parseFloat(p[i - 2]),
                            Float.parseFloat(p[i - 1])};
                    }
                    if (p[i].equals("g") && i >= 1) {
                        float g = Float.parseFloat(p[i - 1]);
                        return new float[] {g, g, g};
                    }
                }
            } catch (NumberFormatException ignored) {
                // black
            }
        }
        return new float[] {0, 0, 0};
    }

    /**
     * The PDF-space box of a {@code w} x {@code h} box (display size) whose top-left corner, as the page is
     * displayed, is at PDF point (x, y).
     */
    static Box displayBox(int rot, double x, double y, double w, double h) {
        // directions of "right" and "down" on screen, in PDF space
        double rx, ry, dx, dy;
        switch (rot) {
            case 90 -> { rx = 0; ry = 1; dx = 1; dy = 0; }
            case 180 -> { rx = -1; ry = 0; dx = 0; dy = 1; }
            case 270 -> { rx = 0; ry = -1; dx = -1; dy = 0; }
            default -> { rx = 1; ry = 0; dx = 0; dy = -1; }
        }
        double x2 = x + rx * w + dx * h;
        double y2 = y + ry * w + dy * h;
        return new Box(Math.min(x, x2), Math.min(y, y2), Math.max(x, x2), Math.max(y, y2));
    }

    /** The PDF point that is the top-left corner of {@code r} as the page is displayed. */
    static double[] displayTopLeft(int rot, PDRectangle r) {
        return switch (rot) {
            case 90 -> new double[] {r.getLowerLeftX(), r.getLowerLeftY()};
            case 180 -> new double[] {r.getUpperRightX(), r.getLowerLeftY()};
            case 270 -> new double[] {r.getUpperRightX(), r.getUpperRightY()};
            default -> new double[] {r.getLowerLeftX(), r.getUpperRightY()};
        };
    }

    /** Resizes a text box to fit new text, keeping its top-left corner (as displayed) in place. */
    private static void refitFreeText(PDAnnotationFreeText ft, PDRectangle old, String text) {
        int rot = ((ft.getCOSObject().getInt(COSName.ROTATE, 0) % 360) + 360) % 360;
        double[] tl = displayTopLeft(rot, old);
        double[] wh = freeTextSize(text, parseFontSize(ft.getDefaultAppearance()));
        boolean sideways = rot == 90 || rot == 270;
        // never shrink below the size the user gave the box
        double w = Math.max(wh[0], sideways ? old.getHeight() : old.getWidth());
        double h = Math.max(wh[1], 0);
        ft.setRectangle(toRect(displayBox(rot, tl[0], tl[1], w, h)));
    }

    /** Rotates an appearance so it is upright on a page displayed with {@code rot} degrees. */
    private static void upright(PDAppearanceStream ap, int rot) {
        if (rot != 0) {
            ap.setMatrix(java.awt.geom.AffineTransform.getRotateInstance(Math.toRadians(rot)));
        }
    }

    @FunctionalInterface
    private interface Factory {
        PDAnnotation create(PDDocument doc, PDPage page) throws IOException;
    }

    /** Builds the annotation on first execution, then re-adds/removes the same object on redo/undo. */
    private static final class AddCommand implements Command {
        private final String name;
        private final int pageIndex;
        private final Factory factory;
        private PDAnnotation annotation;
        private PDPage page;

        AddCommand(String name, int pageIndex, Factory factory) {
            this.name = name;
            this.pageIndex = pageIndex;
            this.factory = factory;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public void execute(PdfSession s) throws IOException {
            if (annotation == null) {
                page = s.page(pageIndex);
                annotation = factory.create(s.document(), page);
                annotation.setPage(page);
            }
            List<PDAnnotation> list = new ArrayList<>(page.getAnnotations());
            list.add(annotation);
            page.setAnnotations(list);
            notifyPage(s, page);
        }

        @Override
        public void undo(PdfSession s) throws IOException {
            List<PDAnnotation> list = new ArrayList<>(page.getAnnotations());
            int i = indexOf(list, annotation.getCOSObject());
            if (i >= 0) {
                list.remove(i);
            }
            page.setAnnotations(list);
            notifyPage(s, page);
        }
    }

    private static final class MoveCommand implements Command {
        private final AnnotationInfo info;
        private double dx;
        private double dy;

        MoveCommand(AnnotationInfo info, double dx, double dy) {
            this.info = info;
            this.dx = dx;
            this.dy = dy;
        }

        @Override
        public String name() {
            return "Move " + info.displayType();
        }

        @Override
        public void execute(PdfSession s) {
            translate(info.annotation(), dx, dy);
            s.pageContentChanged(info.pageIndex());
        }

        @Override
        public void undo(PdfSession s) {
            translate(info.annotation(), -dx, -dy);
            s.pageContentChanged(info.pageIndex());
        }

        @Override
        public boolean mergeWith(Command next) {
            if (next instanceof MoveCommand m
                    && m.info.annotation().getCOSObject() == info.annotation().getCOSObject()) {
                dx += m.dx;
                dy += m.dy;
                return true;
            }
            return false;
        }
    }

    /**
     * Translates the /Rect and all geometry arrays. The appearance stream is kept: viewers map its BBox
     * onto /Rect, so it moves along without being regenerated (important for third-party appearances).
     */
    static void translate(PDAnnotation a, double dx, double dy) {
        PDRectangle r = a.getRectangle();
        if (r != null) {
            a.setRectangle(new PDRectangle((float) (r.getLowerLeftX() + dx), (float) (r.getLowerLeftY() + dy),
                    r.getWidth(), r.getHeight()));
        }
        if (a instanceof PDAnnotationTextMarkup m && m.getQuadPoints() != null) {
            m.setQuadPoints(shift(m.getQuadPoints(), dx, dy));
        } else if (a instanceof PDAnnotationInk ink && ink.getInkList() != null) {
            float[][] list = ink.getInkList();
            float[][] moved = new float[list.length][];
            for (int i = 0; i < list.length; i++) {
                moved[i] = shift(list[i], dx, dy);
            }
            ink.setInkList(moved);
        } else if (a instanceof PDAnnotationLine line && line.getLine() != null) {
            line.setLine(shift(line.getLine(), dx, dy));
        } else if (a instanceof PDAnnotationPolygon poly && poly.getVertices() != null) {
            poly.setVertices(shift(poly.getVertices(), dx, dy));
        } else if (a instanceof PDAnnotationPolyline poly && poly.getVertices() != null) {
            poly.setVertices(shift(poly.getVertices(), dx, dy));
        } else if (a instanceof PDAnnotationFreeText ft && ft.getCallout() != null) {
            ft.setCallout(shift(ft.getCallout(), dx, dy));
        }
        if (a instanceof PDAnnotationMarkup m && m.getPopup() != null && m.getPopup().getRectangle() != null) {
            PDRectangle pr = m.getPopup().getRectangle();
            m.getPopup().setRectangle(new PDRectangle((float) (pr.getLowerLeftX() + dx),
                    (float) (pr.getLowerLeftY() + dy), pr.getWidth(), pr.getHeight()));
        }
        a.setModifiedDate(Calendar.getInstance());
    }

    private static float[] shift(float[] xy, double dx, double dy) {
        float[] out = xy.clone();
        for (int i = 0; i + 1 < out.length; i += 2) {
            out[i] += (float) dx;
            out[i + 1] += (float) dy;
        }
        return out;
    }

    private static void notifyPage(PdfSession s, PDPage page) {
        int idx = s.indexOf(page);
        if (idx >= 0) {
            s.pageContentChanged(idx);
        }
    }

    static int indexOf(List<PDAnnotation> list, COSBase cos) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).getCOSObject() == cos) {
                return i;
            }
        }
        return -1;
    }

    private static void applyCommon(PDAnnotationMarkup a, Style style, String author) {
        a.setColor(rgb(style.rgb()));
        a.setConstantOpacity(style.opacity());
        if (author != null && !author.isBlank()) {
            a.setTitlePopup(author);
        }
        stamp(a);
    }

    private static void stamp(PDAnnotationMarkup a) {
        Calendar now = Calendar.getInstance();
        a.setCreationDate(now);
        a.setModifiedDate(now);
        a.setAnnotationName(UUID.randomUUID().toString());
        a.setPrinted(true);
    }

    private static void setNormalAppearance(PDAnnotation a, PDAppearanceStream ap) {
        PDAppearanceDictionary apd = new PDAppearanceDictionary();
        apd.setNormalAppearance(ap);
        a.setAppearance(apd);
    }

    private static PDBorderStyleDictionary border(float width) {
        PDBorderStyleDictionary bs = new PDBorderStyleDictionary();
        bs.setWidth(width);
        return bs;
    }

    public static PDColor rgb(float[] c) {
        return new PDColor(new float[] {c[0], c[1], c[2]}, PDDeviceRGB.INSTANCE);
    }

    public static PDRectangle toRect(Box b) {
        return new PDRectangle((float) b.x1(), (float) b.y1(), (float) b.width(), (float) b.height());
    }

    private static double[] toDoubles(float[] f) {
        double[] d = new double[f.length];
        for (int i = 0; i < f.length; i++) {
            d[i] = f[i];
        }
        return d;
    }

    private static double safeWidth(PDType1Font font, String s) {
        try {
            return font.getStringWidth(s);
        } catch (IOException | IllegalArgumentException e) {
            return s.length() * 500.0; // glyph missing in WinAnsi: rough estimate
        }
    }

    private static void roundedRect(PDPageContentStream cs, float x, float y, float w, float h, float r)
            throws IOException {
        float k = 0.5523f * r; // bezier circle approximation
        cs.moveTo(x + r, y);
        cs.lineTo(x + w - r, y);
        cs.curveTo(x + w - r + k, y, x + w, y + r - k, x + w, y + r);
        cs.lineTo(x + w, y + h - r);
        cs.curveTo(x + w, y + h - r + k, x + w - r + k, y + h, x + w - r, y + h);
        cs.lineTo(x + r, y + h);
        cs.curveTo(x + r - k, y + h, x, y + h - r + k, x, y + h - r);
        cs.lineTo(x, y + r);
        cs.curveTo(x, y + r - k, x + r - k, y, x + r, y);
        cs.closePath();
    }

    /** Ramer-Douglas-Peucker simplification of an x,y polyline. */
    static double[] simplify(double[] pts, double epsilon) {
        int n = pts.length / 2;
        if (n <= 2) {
            return pts.clone();
        }
        boolean[] keep = new boolean[n];
        keep[0] = true;
        keep[n - 1] = true;
        java.util.ArrayDeque<int[]> stack = new java.util.ArrayDeque<>();
        stack.push(new int[] {0, n - 1});
        while (!stack.isEmpty()) {
            int[] seg = stack.pop();
            int a = seg[0];
            int b = seg[1];
            double maxD = -1;
            int idx = -1;
            for (int i = a + 1; i < b; i++) {
                double d = segDistance(pts, i, a, b);
                if (d > maxD) {
                    maxD = d;
                    idx = i;
                }
            }
            if (idx >= 0 && maxD > epsilon) {
                keep[idx] = true;
                stack.push(new int[] {a, idx});
                stack.push(new int[] {idx, b});
            }
        }
        int count = 0;
        for (boolean k : keep) {
            if (k) {
                count++;
            }
        }
        double[] out = new double[count * 2];
        int j = 0;
        for (int i = 0; i < n; i++) {
            if (keep[i]) {
                out[j++] = pts[2 * i];
                out[j++] = pts[2 * i + 1];
            }
        }
        return out;
    }

    private static double segDistance(double[] p, int i, int a, int b) {
        double x = p[2 * i], y = p[2 * i + 1];
        double x1 = p[2 * a], y1 = p[2 * a + 1], x2 = p[2 * b], y2 = p[2 * b + 1];
        double dx = x2 - x1, dy = y2 - y1;
        double len2 = dx * dx + dy * dy;
        if (len2 == 0) {
            return Math.hypot(x - x1, y - y1);
        }
        double t = Math.max(0, Math.min(1, ((x - x1) * dx + (y - y1) * dy) / len2));
        return Math.hypot(x - (x1 + t * dx), y - (y1 + t * dy));
    }
}
