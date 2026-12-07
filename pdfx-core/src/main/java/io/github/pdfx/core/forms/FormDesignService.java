package io.github.pdfx.core.forms;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.geom.Box;
import io.github.pdfx.core.undo.Command;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.color.PDColor;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceRGB;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionJavaScript;
import org.apache.pdfbox.pdmodel.interactive.action.PDFormFieldAdditionalActions;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceCharacteristicsDictionary;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDButton;
import org.apache.pdfbox.pdmodel.interactive.form.PDCheckBox;
import org.apache.pdfbox.pdmodel.interactive.form.PDChoice;
import org.apache.pdfbox.pdmodel.interactive.form.PDComboBox;
import org.apache.pdfbox.pdmodel.interactive.form.PDField;
import org.apache.pdfbox.pdmodel.interactive.form.PDListBox;
import org.apache.pdfbox.pdmodel.interactive.form.PDPushButton;
import org.apache.pdfbox.pdmodel.interactive.form.PDRadioButton;
import org.apache.pdfbox.pdmodel.interactive.form.PDSignatureField;
import org.apache.pdfbox.pdmodel.interactive.form.PDTerminalField;
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField;

/**
 * Creating and changing form fields ("Prepare a form"): text fields, check boxes, radio buttons, dropdowns,
 * list boxes, buttons, signature and date fields, with their properties (name, tooltip, required, read-only,
 * font size, colours, items, default value, ...). Fields get proper widgets and appearances so they work in
 * any PDF viewer. Every change is an undoable command. Worker-only.
 */
public final class FormDesignService {

    public enum Type { TEXT, CHECKBOX, RADIO, DROPDOWN, LIST, BUTTON, SIGNATURE, DATE }

    /** Look and behaviour of a field. Colours are RGB 0..1 (null = none). */
    public record Props(String name, String tooltip, boolean required, boolean readOnly, double fontSize,
                        float[] textColor, float[] borderColor, float[] fillColor, List<String> items,
                        String defaultValue, boolean multiline, int maxLength, boolean comb, boolean password,
                        boolean editable, boolean multiSelect, String exportValue, String label, String dateFormat) {
        public Props {
            items = items == null ? List.of() : List.copyOf(items);
            fontSize = fontSize < 0 ? 0 : fontSize;
        }

        /** Sensible defaults for a new field of a type, named {@code name}. */
        public static Props defaults(Type type, String name) {
            return new Props(name, "", false, false, type == Type.BUTTON ? 11 : 0, new float[] {0, 0, 0},
                    new float[] {0.55f, 0.55f, 0.6f}, type == Type.BUTTON ? new float[] {0.9f, 0.92f, 0.95f} : null,
                    type == Type.DROPDOWN || type == Type.LIST ? List.of("Option 1", "Option 2", "Option 3")
                            : List.of(), "", false, 0, false, false, false, false,
                    type == Type.RADIO ? "Choice1" : "Yes", type == Type.BUTTON ? "Button" : "",
                    type == Type.DATE ? "dd.mm.yyyy" : null);
        }

        public Props withName(String n) {
            return new Props(n, tooltip, required, readOnly, fontSize, textColor, borderColor, fillColor, items,
                    defaultValue, multiline, maxLength, comb, password, editable, multiSelect, exportValue, label,
                    dateFormat);
        }

        public Props withExportValue(String v) {
            return new Props(name, tooltip, required, readOnly, fontSize, textColor, borderColor, fillColor, items,
                    defaultValue, multiline, maxLength, comb, password, editable, multiSelect, v, label, dateFormat);
        }
    }

    /** A field widget as shown in form design mode. */
    public record DesignWidget(String fieldName, Type type, int pageIndex, Box rect, int widgetIndex, Props props) {
    }

    private FormDesignService() {
    }

    // ------------------------------------------------------------------ reading

    public static List<DesignWidget> widgets(PdfSession s, int pageIndex) throws IOException {
        List<DesignWidget> out = new ArrayList<>();
        PDAcroForm form = s.document().getDocumentCatalog().getAcroForm(null);
        if (form == null) {
            return out;
        }
        PDPage page = s.page(pageIndex);
        Set<COSDictionary> onPage = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        for (PDAnnotation a : page.getAnnotations()) {
            onPage.add(a.getCOSObject());
        }
        for (PDField f : form.getFieldTree()) {
            if (!(f instanceof PDTerminalField t)) {
                continue;
            }
            List<PDAnnotationWidget> ws = t.getWidgets();
            for (int i = 0; i < ws.size(); i++) {
                PDAnnotationWidget w = ws.get(i);
                if (!onPage.contains(w.getCOSObject()) || w.getRectangle() == null) {
                    continue;
                }
                PDRectangle r = w.getRectangle();
                out.add(new DesignWidget(t.getFullyQualifiedName(), typeOf(t), pageIndex,
                        new Box(r.getLowerLeftX(), r.getLowerLeftY(), r.getUpperRightX(), r.getUpperRightY()), i,
                        props(t, w)));
            }
        }
        return out;
    }

    static Type typeOf(PDTerminalField f) {
        if (f instanceof PDTextField tf) {
            return isDate(tf) ? Type.DATE : Type.TEXT;
        }
        if (f instanceof PDCheckBox) {
            return Type.CHECKBOX;
        }
        if (f instanceof PDRadioButton) {
            return Type.RADIO;
        }
        if (f instanceof PDComboBox) {
            return Type.DROPDOWN;
        }
        if (f instanceof PDListBox) {
            return Type.LIST;
        }
        if (f instanceof PDSignatureField) {
            return Type.SIGNATURE;
        }
        return Type.BUTTON;
    }

    /** A text field with a date format action (Acrobat's AFDate_FormatEx). */
    public static boolean isDate(PDTextField f) {
        String js = dateScript(f);
        return js != null && js.contains("AFDate_");
    }

    static String dateScript(PDTerminalField f) {
        if (f.getCOSObject().getDictionaryObject(COSName.AA) instanceof COSDictionary aa
                && aa.getDictionaryObject(COSName.F) instanceof COSDictionary fmt
                && fmt.getDictionaryObject(COSName.JS) instanceof COSString js) {
            return js.getString();
        }
        return null;
    }

    /** The date pattern of a date field ("dd.mm.yyyy"), or null. */
    public static String dateFormat(PDTerminalField f) {
        String js = dateScript(f);
        if (js == null) {
            return null;
        }
        int a = js.indexOf('"');
        int b = a < 0 ? -1 : js.indexOf('"', a + 1);
        return a >= 0 && b > a ? js.substring(a + 1, b) : null;
    }

    private static Props props(PDTerminalField f, PDAnnotationWidget w) {
        PDAppearanceCharacteristicsDictionary mk = w.getAppearanceCharacteristics();
        float[] border = mk == null ? null : rgb(mk.getBorderColour());
        float[] fill = mk == null ? null : rgb(mk.getBackground());
        double size = 0;
        float[] text = {0, 0, 0};
        String da = f.getCOSObject().getString(COSName.DA);
        if (da != null) {
            String[] p = da.trim().split("\\s+");
            for (int i = 1; i < p.length; i++) {
                if (p[i].equals("Tf")) {
                    size = parse(p[i - 1]);
                }
                if (p[i].equals("rg") && i >= 3) {
                    text = new float[] {(float) parse(p[i - 3]), (float) parse(p[i - 2]), (float) parse(p[i - 1])};
                }
                if (p[i].equals("g") && i >= 1) {
                    float g = (float) parse(p[i - 1]);
                    text = new float[] {g, g, g};
                }
            }
        }
        List<String> items = List.of();
        boolean editable = false;
        boolean multi = false;
        if (f instanceof PDChoice c) {
            List<String> d = c.getOptionsDisplayValues();
            List<String> e = c.getOptionsExportValues();
            List<String> l = new ArrayList<>();
            for (int i = 0; i < d.size(); i++) {
                String ex = i < e.size() ? e.get(i) : d.get(i);
                l.add(ex.equals(d.get(i)) ? d.get(i) : d.get(i) + " | " + ex);
            }
            items = l;
            editable = c instanceof PDComboBox cb && cb.isEdit();
            multi = c instanceof PDListBox lb && lb.isMultiSelect();
        }
        boolean multiline = false;
        boolean comb = false;
        boolean password = false;
        int max = 0;
        if (f instanceof PDTextField tf) {
            multiline = tf.isMultiline();
            comb = tf.isComb();
            password = tf.isPassword();
            max = Math.max(0, tf.getMaxLen());
        }
        String export = null;
        if (f instanceof PDButton b && !(f instanceof PDPushButton)) {
            for (String n : onStates(w)) {
                export = n;
            }
        }
        String label = mk == null ? null : mk.getNormalCaption();
        String def = f.getCOSObject().getDictionaryObject(COSName.DV) instanceof COSString dv ? dv.getString() : "";
        return new Props(f.getPartialName(), f.getAlternateFieldName() == null ? "" : f.getAlternateFieldName(),
                f.isRequired(), f.isReadOnly(), size, text, border, fill, items, def, multiline, max, comb, password,
                editable, multi, export, label, dateFormat(f));
    }

    private static double parse(String s) {
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static float[] rgb(PDColor c) {
        if (c == null || c.getComponents().length == 0) {
            return null;
        }
        float[] v = c.getComponents();
        return v.length >= 3 ? new float[] {v[0], v[1], v[2]} : new float[] {v[0], v[0], v[0]};
    }

    private static List<String> onStates(PDAnnotationWidget w) {
        List<String> out = new ArrayList<>();
        PDAppearanceDictionary ap = w.getAppearance();
        if (ap != null && ap.getNormalAppearance() != null && ap.getNormalAppearance().isSubDictionary()) {
            for (COSName n : ap.getNormalAppearance().getSubDictionary().keySet()) {
                if (!COSName.Off.equals(n)) {
                    out.add(n.getName());
                }
            }
        }
        return out;
    }

    /** A field name that is not used yet: "Text1", "Text2", ... */
    public static String uniqueName(PdfSession s, Type type) {
        String base = switch (type) {
            case TEXT -> "Text";
            case CHECKBOX -> "Check Box";
            case RADIO -> "Group";
            case DROPDOWN -> "Dropdown";
            case LIST -> "List Box";
            case BUTTON -> "Button";
            case SIGNATURE -> "Signature";
            case DATE -> "Date";
        };
        Set<String> taken = names(s.document());
        int i = 1;
        while (taken.contains(base + i)) {
            i++;
        }
        return base + i;
    }

    private static Set<String> names(PDDocument doc) {
        Set<String> out = new HashSet<>();
        PDAcroForm form = doc.getDocumentCatalog().getAcroForm(null);
        if (form != null) {
            for (PDField f : form.getFieldTree()) {
                out.add(f.getFullyQualifiedName());
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ commands

    /**
     * Adds a field with one widget at {@code rect} (PDF space). For radio buttons, a field name that exists
     * adds another button to that group (with its own export value).
     */
    public static Command add(int pageIndex, Type type, Box rect, Props props) {
        return new FormCommand("Add " + label(type), pageIndex) {
            @Override
            void change(PdfSession s, Snapshot snap) throws IOException {
                PDDocument doc = s.document();
                PDPage page = doc.getPage(pageIndex);
                PDAcroForm form = acroForm(doc, snap);
                snap.array(form.getCOSObject().getCOSArray(COSName.FIELDS));
                snap.dict(page.getCOSObject());
                COSArray annots = page.getCOSObject().getCOSArray(COSName.ANNOTS);
                if (annots != null) {
                    snap.array(annots);
                }
                PDTerminalField existing = type == Type.RADIO && form.getField(props.name()) instanceof PDRadioButton rb
                        ? rb : null;
                if (existing == null && form.getField(props.name()) != null) {
                    throw new IllegalArgumentException("A field named \"" + props.name()
                            + "\" exists already. Give the new field another name.");
                }
                PDTerminalField field = existing != null ? existing : create(form, type);
                PDAnnotationWidget widget;
                if (existing != null) {
                    snap.dict(existing.getCOSObject());
                    COSArray kids = existing.getCOSObject().getCOSArray(COSName.KIDS);
                    if (kids == null) {
                        // a radio field whose only widget is merged with it: split them
                        throw new IllegalStateException("This radio group cannot get more buttons");
                    }
                    snap.array(kids);
                    widget = new PDAnnotationWidget();
                    widget.getCOSObject().setItem(COSName.PARENT, existing.getCOSObject());
                    kids.add(widget.getCOSObject());
                } else {
                    field.setPartialName(props.name());
                    if (type == Type.RADIO) {
                        // radio buttons are kids of the group field (more can be added later)
                        widget = new PDAnnotationWidget();
                        widget.getCOSObject().setItem(COSName.PARENT, field.getCOSObject());
                        COSArray kids = new COSArray();
                        kids.add(widget.getCOSObject());
                        field.getCOSObject().setItem(COSName.KIDS, kids);
                        field.getCOSObject().removeItem(COSName.RECT);
                    } else {
                        widget = field.getWidgets().get(0);
                    }
                    form.getFields().add(field);
                }
                widget.setRectangle(new PDRectangle((float) rect.x1(), (float) rect.y1(), (float) rect.width(),
                        (float) rect.height()));
                widget.setPage(page);
                widget.setPrinted(true);
                int rot = ((page.getRotation() % 360) + 360) % 360;
                if (rot != 0) {
                    PDAppearanceCharacteristicsDictionary mk = mk(widget);
                    mk.setRotation(rot); // upright on a rotated page
                }
                List<PDAnnotation> list = new ArrayList<>(page.getAnnotations());
                list.add(widget);
                page.setAnnotations(list);
                apply(doc, form, field, props, type, existing != null ? widget : null);
            }
        };
    }

    /** Changes a field's properties (all of its widgets). */
    public static Command update(int pageIndex, String fieldName, Props props) {
        return new FormCommand("Change Field Properties", pageIndex) {
            @Override
            void change(PdfSession s, Snapshot snap) throws IOException {
                PDDocument doc = s.document();
                PDAcroForm form = acroForm(doc, snap);
                PDTerminalField f = terminal(form, fieldName);
                snapField(snap, f);
                if (!props.name().equals(f.getPartialName())) {
                    if (names(doc).contains(fullName(f, props.name()))) {
                        throw new IllegalArgumentException("A field named \"" + props.name() + "\" already exists");
                    }
                    f.setPartialName(props.name());
                }
                apply(doc, form, f, props, typeOf(f), null);
            }
        };
    }

    /** "ChoiceN" that no button of the radio group has yet. Worker-only. */
    public static String nextRadioValue(PdfSession s, String fieldName) {
        PDAcroForm form = s.document().getDocumentCatalog().getAcroForm(null);
        java.util.Set<String> used = new java.util.HashSet<>();
        if (form != null && form.getField(fieldName) instanceof PDTerminalField f) {
            for (PDAnnotationWidget w : f.getWidgets()) {
                used.addAll(onStates(w));
            }
        }
        int n = 1;
        while (used.contains("Choice" + n)) {
            n++;
        }
        return "Choice" + n;
    }

    /** Moves or resizes one widget of a field to {@code rect} (PDF space). */
    public static Command setRect(int pageIndex, String fieldName, int widgetIndex, Box rect) {
        return new FormCommand("Move Field", pageIndex) {
            @Override
            void change(PdfSession s, Snapshot snap) throws IOException {
                PDDocument doc = s.document();
                PDAcroForm form = acroForm(doc, snap);
                PDTerminalField f = terminal(form, fieldName);
                snapField(snap, f);
                PDAnnotationWidget w = f.getWidgets().get(widgetIndex);
                w.setRectangle(new PDRectangle((float) rect.x1(), (float) rect.y1(), (float) rect.width(),
                        (float) rect.height()));
                Props p = props(f, w);
                appearance(doc, form, f, typeOf(f), p);
            }
        };
    }

    /** Deletes one widget; the field goes too when it has no widgets left. */
    public static Command delete(int pageIndex, String fieldName, int widgetIndex) {
        return new FormCommand("Delete Field", pageIndex) {
            @Override
            void change(PdfSession s, Snapshot snap) throws IOException {
                PDDocument doc = s.document();
                PDAcroForm form = acroForm(doc, snap);
                PDTerminalField f = terminal(form, fieldName);
                snapField(snap, f);
                PDAnnotationWidget w = f.getWidgets().get(widgetIndex);
                PDPage page = doc.getPage(pageIndex);
                snap.dict(page.getCOSObject());
                List<PDAnnotation> list = new ArrayList<>(page.getAnnotations());
                list.removeIf(a -> a.getCOSObject() == w.getCOSObject());
                page.setAnnotations(list);
                COSArray kids = f.getCOSObject().getCOSArray(COSName.KIDS);
                boolean fieldGone = kids == null || kids.size() <= 1;
                if (kids != null && kids.size() > 1) {
                    snap.array(kids);
                    for (int i = kids.size() - 1; i >= 0; i--) {
                        if (kids.getObject(i) == w.getCOSObject()) {
                            kids.remove(i);
                        }
                    }
                }
                if (fieldGone) {
                    COSDictionary parent = f.getCOSObject().getCOSDictionary(COSName.PARENT);
                    COSArray from = parent != null ? parent.getCOSArray(COSName.KIDS)
                            : form.getCOSObject().getCOSArray(COSName.FIELDS);
                    if (from != null) {
                        snap.array(from);
                        for (int i = from.size() - 1; i >= 0; i--) {
                            if (from.getObject(i) == f.getCOSObject()) {
                                from.remove(i);
                            }
                        }
                    }
                }
            }
        };
    }

    private static String label(Type t) {
        return switch (t) {
            case TEXT -> "Text Field";
            case CHECKBOX -> "Check Box";
            case RADIO -> "Radio Button";
            case DROPDOWN -> "Dropdown";
            case LIST -> "List Box";
            case BUTTON -> "Button";
            case SIGNATURE -> "Signature Field";
            case DATE -> "Date Field";
        };
    }

    private static String fullName(PDTerminalField f, String partial) {
        String full = f.getFullyQualifiedName();
        int dot = full.lastIndexOf('.');
        return dot < 0 ? partial : full.substring(0, dot + 1) + partial;
    }

    private static PDTerminalField terminal(PDAcroForm form, String name) {
        if (form.getField(name) instanceof PDTerminalField t) {
            return t;
        }
        throw new IllegalStateException("The field \"" + name + "\" no longer exists");
    }

    private static void snapField(Snapshot snap, PDTerminalField f) {
        snap.dict(f.getCOSObject());
        for (PDAnnotationWidget w : f.getWidgets()) {
            snap.dict(w.getCOSObject());
            if (w.getCOSObject().getDictionaryObject(COSName.MK) instanceof COSDictionary mk) {
                snap.dict(mk);
            }
        }
    }

    private static PDTerminalField create(PDAcroForm form, Type type) {
        return switch (type) {
            case TEXT, DATE -> new PDTextField(form);
            case CHECKBOX -> new PDCheckBox(form);
            case RADIO -> new PDRadioButton(form);
            case DROPDOWN -> new PDComboBox(form);
            case LIST -> new PDListBox(form);
            case BUTTON -> new PDPushButton(form);
            case SIGNATURE -> new PDSignatureField(form);
        };
    }

    /** The form, created with default resources (Helvetica, ZapfDingbats) if needed. */
    private static PDAcroForm acroForm(PDDocument doc, Snapshot snap) {
        COSDictionary catalog = doc.getDocumentCatalog().getCOSObject();
        snap.dict(catalog);
        PDAcroForm form = doc.getDocumentCatalog().getAcroForm(null);
        if (form == null) {
            form = new PDAcroForm(doc);
            form.getCOSObject().setItem(COSName.FIELDS, new COSArray());
            doc.getDocumentCatalog().setAcroForm(form);
        }
        snap.dict(form.getCOSObject());
        PDResources dr = form.getDefaultResources();
        if (dr == null) {
            dr = new PDResources();
            form.setDefaultResources(dr);
        }
        snap.dict(dr.getCOSObject());
        if (dr.getCOSObject().getDictionaryObject(COSName.FONT) instanceof COSDictionary fonts) {
            snap.dict(fonts);
        }
        try {
            if (dr.getFont(COSName.HELV) == null) {
                dr.put(COSName.HELV, new PDType1Font(Standard14Fonts.FontName.HELVETICA));
            }
            if (dr.getFont(COSName.ZA_DB) == null) {
                dr.put(COSName.ZA_DB, new PDType1Font(Standard14Fonts.FontName.ZAPF_DINGBATS));
            }
        } catch (IOException e) {
            dr.put(COSName.HELV, new PDType1Font(Standard14Fonts.FontName.HELVETICA));
        }
        if (form.getDefaultAppearance() == null || form.getDefaultAppearance().isEmpty()) {
            form.setDefaultAppearance("/Helv 0 Tf 0 g");
        }
        if (form.getCOSObject().getCOSArray(COSName.FIELDS) == null) {
            form.getCOSObject().setItem(COSName.FIELDS, new COSArray());
        }
        return form;
    }

    private static PDAppearanceCharacteristicsDictionary mk(PDAnnotationWidget w) {
        PDAppearanceCharacteristicsDictionary mk = w.getAppearanceCharacteristics();
        if (mk == null) {
            mk = new PDAppearanceCharacteristicsDictionary(new COSDictionary());
            w.setAppearanceCharacteristics(mk);
        }
        return mk;
    }

    private static PDColor color(float[] c) {
        return c == null ? null : new PDColor(c, PDDeviceRGB.INSTANCE);
    }

    /** Writes the properties into the field and (re)builds the appearances. */
    private static void apply(PDDocument doc, PDAcroForm form, PDTerminalField f, Props p, Type type,
                              PDAnnotationWidget onlyWidget) throws IOException {
        f.setAlternateFieldName(p.tooltip() == null || p.tooltip().isBlank() ? null : p.tooltip());
        f.setRequired(p.required());
        f.setReadOnly(p.readOnly());
        float[] tc = p.textColor() == null ? new float[] {0, 0, 0} : p.textColor();
        String da = String.format(Locale.ROOT, "/Helv %s Tf %.3f %.3f %.3f rg",
                p.fontSize() <= 0 ? "0" : String.format(Locale.ROOT, "%.1f", p.fontSize()), tc[0], tc[1], tc[2]);
        if (!(f instanceof PDButton) || f instanceof PDPushButton) {
            f.getCOSObject().setString(COSName.DA, da);
        }
        for (PDAnnotationWidget w : f.getWidgets()) {
            if (onlyWidget != null && w.getCOSObject() != onlyWidget.getCOSObject()) {
                continue;
            }
            PDAppearanceCharacteristicsDictionary mk = mk(w);
            if (p.borderColor() != null) {
                mk.setBorderColour(color(p.borderColor()));
            } else {
                mk.getCOSObject().removeItem(COSName.BC); // no border
            }
            if (p.fillColor() != null) {
                mk.setBackground(color(p.fillColor()));
            } else {
                mk.getCOSObject().removeItem(COSName.BG);
            }
            PDBorderStyleDictionary bs = new PDBorderStyleDictionary();
            bs.setWidth(p.borderColor() == null ? 0 : 1);
            w.setBorderStyle(bs);
            if (type == Type.BUTTON) {
                mk.setNormalCaption(p.label() == null ? "" : p.label());
            }
        }
        switch (f) {
            case PDTextField tf -> {
                tf.setMultiline(p.multiline());
                tf.setPassword(p.password());
                tf.setComb(p.comb() && p.maxLength() > 0);
                tf.setMaxLen(p.maxLength() > 0 ? p.maxLength() : -1);
                if (p.maxLength() <= 0) {
                    tf.getCOSObject().removeItem(COSName.MAX_LEN);
                }
                if (type == Type.DATE) {
                    String fmt = p.dateFormat() == null || !p.dateFormat().matches("[dmyHhMstT .,/:\\-]{1,30}")
                            ? "dd.mm.yyyy" : p.dateFormat(); // only date letters: it goes into a script
                    PDFormFieldAdditionalActions aa = new PDFormFieldAdditionalActions();
                    aa.setF(new PDActionJavaScript("AFDate_FormatEx(\"" + fmt + "\");"));
                    aa.setK(new PDActionJavaScript("AFDate_KeystrokeEx(\"" + fmt + "\");"));
                    tf.getCOSObject().setItem(COSName.AA, aa.getCOSObject());
                }
                if (p.defaultValue() != null && !p.defaultValue().isEmpty()) {
                    tf.getCOSObject().setItem(COSName.DV, new COSString(p.defaultValue()));
                } else {
                    tf.getCOSObject().removeItem(COSName.DV);
                }
                if (tf.getValue() == null || tf.getValue().isEmpty()) {
                    tf.getCOSObject().setItem(COSName.V, new COSString(p.defaultValue() == null ? "" : p.defaultValue()));
                }
            }
            case PDChoice c -> {
                List<String> display = new ArrayList<>();
                List<String> export = new ArrayList<>();
                for (String item : p.items()) {
                    // "Shown text | export value"; a "=" alone (as in "1+1=2") is part of the text
                    int sep = item.indexOf(" | ");
                    display.add(sep < 0 ? item : item.substring(0, sep).strip());
                    export.add(sep < 0 ? item : item.substring(sep + 3).strip());
                }
                if (display.equals(export)) {
                    c.setOptions(display);
                } else {
                    c.setOptions(export, display);
                }
                if (c instanceof PDComboBox cb) {
                    cb.setEdit(p.editable());
                }
                if (c instanceof PDListBox lb) {
                    lb.setMultiSelect(p.multiSelect());
                }
                String def = p.defaultValue() == null ? "" : p.defaultValue();
                List<String> current = c.getValue();
                if (!def.isEmpty() && export.contains(def)) {
                    c.getCOSObject().setItem(COSName.DV, new COSString(def));
                    if (current.isEmpty()) {
                        c.getCOSObject().setItem(COSName.V, new COSString(def));
                    }
                } else {
                    c.getCOSObject().removeItem(COSName.DV); // no default (any more)
                    if (!current.isEmpty() && !export.containsAll(current)) {
                        c.getCOSObject().removeItem(COSName.V); // the selected item was removed from the list
                    }
                }
            }
            default -> {
                // buttons: appearance states below
            }
        }
        appearance(doc, form, f, type, p, onlyWidget);
    }

    private static void appearance(PDDocument doc, PDAcroForm form, PDTerminalField f, Type type, Props p)
            throws IOException {
        appearance(doc, form, f, type, p, null);
    }

    /**
     * Builds the appearances of the widgets of a field.
     *
     * @param onlyWidget the widget whose properties were edited (a radio button's own value), or null
     */
    private static void appearance(PDDocument doc, PDAcroForm form, PDTerminalField f, Type type, Props p,
                                   PDAnnotationWidget onlyWidget) throws IOException {
        switch (type) {
            case CHECKBOX, RADIO -> {
                List<PDAnnotationWidget> ws = f.getWidgets();
                String requested = p.exportValue() == null || p.exportValue().isBlank() ? null
                        : p.exportValue().strip();
                for (int i = 0; i < ws.size(); i++) {
                    PDAnnotationWidget w = ws.get(i);
                    List<String> states = onStates(w);
                    String old = states.isEmpty() ? null : states.get(0);
                    // a check box's value applies to all its widgets; a radio button's only to the one edited
                    boolean mine = type == Type.CHECKBOX || ws.size() == 1
                            || (onlyWidget != null && w.getCOSObject() == onlyWidget.getCOSObject());
                    String on = requested != null && mine ? requested : old != null ? old
                            : type == Type.RADIO ? "Choice" + (i + 1) : "Yes";
                    buttonAppearance(doc, w, type, on, p);
                    if (old != null && !old.equals(on)) {
                        // renamed: a checked box stays checked under its new value
                        COSBase v = f.getCOSObject().getDictionaryObject(COSName.V);
                        if (v instanceof COSName n && n.getName().equals(old)) {
                            f.getCOSObject().setItem(COSName.V, COSName.getPDFName(on));
                            w.getCOSObject().setItem(COSName.AS, COSName.getPDFName(on));
                        } else {
                            w.getCOSObject().setItem(COSName.AS, COSName.Off);
                        }
                    }
                }
                if (f instanceof PDButton b && b.getCOSObject().getDictionaryObject(COSName.V) == null) {
                    b.getCOSObject().setItem(COSName.V, COSName.Off);
                }
            }
            case BUTTON -> {
                for (PDAnnotationWidget w : f.getWidgets()) {
                    pushAppearance(doc, w, p);
                }
            }
            case SIGNATURE -> {
                for (PDAnnotationWidget w : f.getWidgets()) {
                    signatureAppearance(doc, w, p);
                }
            }
            default -> {
                // a new appearance for the widget's current size (the old one would be stretched)
                for (PDAnnotationWidget w : f.getWidgets()) {
                    w.getCOSObject().removeItem(COSName.AP);
                }
                try {
                    form.refreshAppearances(List.of(f));
                } catch (IOException | RuntimeException e) {
                    // e.g. a value the default font cannot show: viewers will build it
                    form.setNeedAppearances(true);
                }
            }
        }
    }

    private static PDAppearanceStream stream(PDDocument doc, PDAnnotationWidget w) {
        PDRectangle r = w.getRectangle();
        PDAppearanceStream ap = new PDAppearanceStream(doc);
        ap.setBBox(new PDRectangle(r.getWidth(), r.getHeight()));
        ap.setResources(new PDResources());
        return ap;
    }

    private static void frame(PDPageContentStream cs, PDRectangle bbox, Props p, boolean round) throws IOException {
        float w = bbox.getWidth();
        float h = bbox.getHeight();
        if (p.fillColor() != null) {
            cs.setNonStrokingColor(p.fillColor()[0], p.fillColor()[1], p.fillColor()[2]);
            shape(cs, w, h, round);
            cs.fill();
        }
        if (p.borderColor() != null) {
            cs.setStrokingColor(p.borderColor()[0], p.borderColor()[1], p.borderColor()[2]);
            cs.setLineWidth(1);
            shape(cs, w, h, round);
            cs.stroke();
        }
    }

    private static void shape(PDPageContentStream cs, float w, float h, boolean round) throws IOException {
        if (!round) {
            cs.addRect(0.5f, 0.5f, w - 1, h - 1);
            return;
        }
        float cx = w / 2;
        float cy = h / 2;
        float r = Math.min(w, h) / 2 - 0.5f;
        float k = 0.5523f * r;
        cs.moveTo(cx + r, cy);
        cs.curveTo(cx + r, cy + k, cx + k, cy + r, cx, cy + r);
        cs.curveTo(cx - k, cy + r, cx - r, cy + k, cx - r, cy);
        cs.curveTo(cx - r, cy - k, cx - k, cy - r, cx, cy - r);
        cs.curveTo(cx + k, cy - r, cx + r, cy - k, cx + r, cy);
        cs.closePath();
    }

    /** On and off appearances of a check box (✔) or radio button (●). */
    private static void buttonAppearance(PDDocument doc, PDAnnotationWidget w, Type type, String on, Props p)
            throws IOException {
        boolean round = type == Type.RADIO;
        PDAppearanceStream off = stream(doc, w);
        try (PDPageContentStream cs = new PDPageContentStream(doc, off)) {
            frame(cs, off.getBBox(), p, round);
        }
        PDAppearanceStream onAp = stream(doc, w);
        PDType1Font zadb = new PDType1Font(Standard14Fonts.FontName.ZAPF_DINGBATS);
        float bw = onAp.getBBox().getWidth();
        float bh = onAp.getBBox().getHeight();
        try (PDPageContentStream cs = new PDPageContentStream(doc, onAp)) {
            frame(cs, onAp.getBBox(), p, round);
            float[] c = p.textColor() == null ? new float[] {0, 0, 0} : p.textColor();
            cs.setNonStrokingColor(c[0], c[1], c[2]);
            if (round) {
                float r = Math.min(bw, bh) * 0.22f;
                float cx = bw / 2;
                float cy = bh / 2;
                float k = 0.5523f * r;
                cs.moveTo(cx + r, cy);
                cs.curveTo(cx + r, cy + k, cx + k, cy + r, cx, cy + r);
                cs.curveTo(cx - k, cy + r, cx - r, cy + k, cx - r, cy);
                cs.curveTo(cx - r, cy - k, cx - k, cy - r, cx, cy - r);
                cs.curveTo(cx + k, cy - r, cx + r, cy - k, cx + r, cy);
                cs.fill();
            } else {
                float size = Math.min(bw, bh) * 0.78f;
                String check = "✔";
                float tw = zadb.getStringWidth(check) / 1000 * size;
                cs.beginText();
                cs.setFont(zadb, size);
                cs.newLineAtOffset((bw - tw) / 2, (bh - size * 0.7f) / 2);
                cs.showText(check);
                cs.endText();
            }
        }
        COSDictionary n = new COSDictionary();
        n.setItem(COSName.getPDFName(on), onAp);
        n.setItem(COSName.Off, off);
        PDAppearanceDictionary apd = new PDAppearanceDictionary();
        apd.getCOSObject().setItem(COSName.N, n);
        w.setAppearance(apd);
        COSName as = w.getCOSObject().getCOSName(COSName.AS);
        if (as == null || (!as.getName().equals(on) && !COSName.Off.equals(as))) {
            w.getCOSObject().setItem(COSName.AS, COSName.Off);
        }
        PDAppearanceCharacteristicsDictionary mk = mk(w);
        mk.getCOSObject().setString(COSName.CA, round ? "l" : "4"); // ZapfDingbats glyphs (Acrobat convention)
    }

    private static void pushAppearance(PDDocument doc, PDAnnotationWidget w, Props p) throws IOException {
        PDAppearanceStream ap = stream(doc, w);
        PDType1Font helv = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
        float bw = ap.getBBox().getWidth();
        float bh = ap.getBBox().getHeight();
        String label = p.label() == null ? "" : p.label();
        float size = p.fontSize() > 0 ? (float) p.fontSize() : Math.min(12, bh * 0.55f);
        try (PDPageContentStream cs = new PDPageContentStream(doc, ap)) {
            frame(cs, ap.getBBox(), p, false);
            if (!label.isEmpty()) {
                float[] c = p.textColor() == null ? new float[] {0, 0, 0} : p.textColor();
                float tw = helv.getStringWidth(label) / 1000 * size;
                cs.beginText();
                cs.setFont(helv, size);
                cs.setNonStrokingColor(c[0], c[1], c[2]);
                cs.newLineAtOffset((bw - tw) / 2, (bh - size * 0.7f) / 2);
                cs.showText(label);
                cs.endText();
            }
        }
        PDAppearanceDictionary apd = new PDAppearanceDictionary();
        apd.setNormalAppearance(ap);
        w.setAppearance(apd);
    }

    private static void signatureAppearance(PDDocument doc, PDAnnotationWidget w, Props p) throws IOException {
        PDAppearanceStream ap = stream(doc, w);
        PDType1Font helv = new PDType1Font(Standard14Fonts.FontName.HELVETICA_OBLIQUE);
        float bw = ap.getBBox().getWidth();
        float bh = ap.getBBox().getHeight();
        try (PDPageContentStream cs = new PDPageContentStream(doc, ap)) {
            cs.setNonStrokingColor(1f, 0.98f, 0.9f);
            cs.addRect(0, 0, bw, bh);
            cs.fill();
            cs.setStrokingColor(0.75f, 0.6f, 0.3f);
            cs.setLineWidth(1);
            cs.moveTo(6, bh * 0.28f);
            cs.lineTo(bw - 6, bh * 0.28f);
            cs.stroke();
            float size = Math.min(10, bh * 0.3f);
            cs.beginText();
            cs.setFont(helv, size);
            cs.setNonStrokingColor(0.55f, 0.45f, 0.25f);
            cs.newLineAtOffset(8, bh * 0.28f + 4);
            cs.showText("Sign here");
            cs.endText();
        }
        PDAppearanceDictionary apd = new PDAppearanceDictionary();
        apd.setNormalAppearance(ap);
        w.setAppearance(apd);
    }

    // ------------------------------------------------------------------ undo support

    /** Shallow copies of the dictionaries and arrays a command changes; restoring puts them back. */
    static final class Snapshot {
        private final Map<COSDictionary, Map<COSName, COSBase>> dicts = new IdentityHashMap<>();
        private final Map<COSArray, List<COSBase>> arrays = new IdentityHashMap<>();

        void dict(COSDictionary d) {
            if (d != null && !dicts.containsKey(d)) {
                Map<COSName, COSBase> copy = new LinkedHashMap<>();
                for (Map.Entry<COSName, COSBase> e : d.entrySet()) {
                    copy.put(e.getKey(), e.getValue());
                }
                dicts.put(d, copy);
            }
        }

        void array(COSArray a) {
            if (a != null && !arrays.containsKey(a)) {
                List<COSBase> copy = new ArrayList<>();
                for (int i = 0; i < a.size(); i++) {
                    copy.add(a.get(i));
                }
                arrays.put(a, copy);
            }
        }

        void restore() {
            for (Map.Entry<COSDictionary, Map<COSName, COSBase>> e : dicts.entrySet()) {
                COSDictionary d = e.getKey();
                for (COSName k : new ArrayList<>(d.keySet())) {
                    d.removeItem(k);
                }
                e.getValue().forEach(d::setItem);
            }
            for (Map.Entry<COSArray, List<COSBase>> e : arrays.entrySet()) {
                e.getKey().clear();
                e.getValue().forEach(e.getKey()::add);
            }
        }
    }

    private abstract static class FormCommand implements Command {
        private final String name;
        private final int pageIndex;
        private Snapshot snapshot;

        FormCommand(String name, int pageIndex) {
            this.name = name;
            this.pageIndex = pageIndex;
        }

        abstract void change(PdfSession s, Snapshot snap) throws IOException;

        @Override
        public String name() {
            return name;
        }

        @Override
        public void execute(PdfSession s) throws IOException {
            snapshot = new Snapshot();
            try {
                change(s, snapshot);
            } catch (IOException | RuntimeException e) {
                snapshot.restore();
                s.formsChanged(pageIndex);
                throw e;
            }
            s.formsChanged(pageIndex);
        }

        @Override
        public void undo(PdfSession s) {
            snapshot.restore();
            s.formsChanged(pageIndex);
        }
    }
}
