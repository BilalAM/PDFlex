package io.github.pdfx.core.forms;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.geom.Box;
import io.github.pdfx.core.undo.Command;
import io.github.pdfx.core.undo.CompoundCommand;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.fdf.FDFDocument;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceEntry;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** AcroForm support: read fields, fill, reset, flatten, FDF import/export. Worker-only unless noted. */
public final class FormService {

    private static final Logger LOG = LoggerFactory.getLogger(FormService.class);
    private static final String MODEL_KEY = "forms.model";

    private record WidgetRef(String id, PDTerminalField field, PDAnnotationWidget widget, int pageIndex) {
    }

    private static final class Model {
        final PDAcroForm form;
        final Map<Integer, List<WidgetRef>> byPage = new HashMap<>();
        final Map<String, WidgetRef> byId = new LinkedHashMap<>();
        final Map<String, PDTerminalField> fields = new LinkedHashMap<>();

        Model(PDAcroForm form) {
            this.form = form;
        }
    }

    private FormService() {
    }

    private static Model model(PdfSession s) {
        return s.attribute(MODEL_KEY, () -> build(s));
    }

    private static Model build(PdfSession s) {
        PDDocument doc = s.document();
        PDAcroForm form = doc.getDocumentCatalog().getAcroForm();
        Model m = new Model(form);
        if (form == null) {
            return m;
        }
        Map<COSDictionary, Integer> pageOfWidget = new IdentityHashMap<>();
        int i = 0;
        Map<COSBase, Integer> annotOrder = new java.util.IdentityHashMap<>();
        for (PDPage page : doc.getPages()) {
            try {
                int k = 0;
                for (PDAnnotation a : page.getAnnotations()) {
                    if (a instanceof PDAnnotationWidget) {
                        pageOfWidget.put(a.getCOSObject(), i);
                        annotOrder.put(a.getCOSObject(), k);
                    }
                    k++;
                }
            } catch (IOException e) {
                LOG.debug("cannot read annotations of page {}", i, e);
            }
            i++;
        }
        for (PDField f : form.getFieldTree()) {
            if (!(f instanceof PDTerminalField tf)) {
                continue;
            }
            String name = tf.getFullyQualifiedName();
            if (name == null) {
                continue;
            }
            m.fields.putIfAbsent(name, tf);
            List<PDAnnotationWidget> widgets = tf.getWidgets();
            for (int w = 0; w < widgets.size(); w++) {
                PDAnnotationWidget widget = widgets.get(w);
                Integer page = pageOfWidget.get(widget.getCOSObject());
                if (page == null && widget.getPage() != null) {
                    int idx = doc.getPages().indexOf(widget.getPage());
                    page = idx >= 0 ? idx : null;
                }
                if (page == null) {
                    continue;
                }
                String id = name + "#" + w;
                WidgetRef ref = new WidgetRef(id, tf, widget, page);
                m.byId.put(id, ref);
                m.byPage.computeIfAbsent(page, k -> new ArrayList<>()).add(ref);
                if (kindOf(tf).isInteractive() && !widget.isHidden() && !widget.isNoView()) {
                    s.hiddenAnnotations().add(widget.getCOSObject());
                }
            }
        }
        // the order Tab moves in: the order of the page's annotations (Set Tab Order sorts them)
        for (List<WidgetRef> refs : m.byPage.values()) {
            refs.sort(java.util.Comparator.comparingInt(r -> annotOrder.getOrDefault(r.widget().getCOSObject(),
                    Integer.MAX_VALUE)));
        }
        return m;
    }

    /** True if the document has at least one field a person can fill in (not just signature fields). */
    public static boolean hasForm(PdfSession s) {
        return model(s).fields.values().stream().anyMatch(f -> kindOf(f).isInteractive());
    }

    public static boolean hasXfa(PdfSession s) {
        PDAcroForm form = model(s).form;
        return form != null && form.hasXFA();
    }

    /** Builds the model (and hides interactive widgets from rendering). Call once after open/reload. */
    public static void prepare(PdfSession s) {
        model(s);
    }

    public static List<FieldInfo> fieldsForPage(PdfSession s, int pageIndex) {
        List<WidgetRef> refs = model(s).byPage.getOrDefault(pageIndex, List.of());
        List<FieldInfo> out = new ArrayList<>(refs.size());
        for (WidgetRef r : refs) {
            if (r.widget.isHidden() || r.widget.isNoView()) {
                continue;
            }
            out.add(info(r));
        }
        return out;
    }

    public static List<FieldInfo> allFields(PdfSession s) {
        List<FieldInfo> out = new ArrayList<>();
        for (WidgetRef r : model(s).byId.values()) {
            out.add(info(r));
        }
        return out;
    }

    static FieldKind kindOf(PDTerminalField f) {
        if (f instanceof PDTextField) {
            return FieldKind.TEXT;
        } else if (f instanceof PDCheckBox) {
            return FieldKind.CHECKBOX;
        } else if (f instanceof PDRadioButton) {
            return FieldKind.RADIO;
        } else if (f instanceof PDComboBox) {
            return FieldKind.COMBO;
        } else if (f instanceof PDListBox) {
            return FieldKind.LIST;
        } else if (f instanceof PDPushButton) {
            return FieldKind.PUSH_BUTTON;
        } else if (f instanceof PDSignatureField) {
            return FieldKind.SIGNATURE;
        }
        return FieldKind.PUSH_BUTTON;
    }

    private static FieldInfo info(WidgetRef r) {
        PDTerminalField f = r.field;
        FieldKind kind = kindOf(f);
        PDRectangle rect = r.widget.getRectangle();
        Box box = rect == null ? new Box(0, 0, 0, 0)
                : new Box(rect.getLowerLeftX(), rect.getLowerLeftY(), rect.getUpperRightX(), rect.getUpperRightY());
        String value = currentValue(f);
        String onValue = null;
        List<String> options = List.of();
        List<String> exports = List.of();
        boolean multiline = false, password = false, comb = false, editable = false, multi = false;
        int maxLen = -1;
        float fontSize = 0;
        int q = 0;
        if (f instanceof PDButton b && kind != FieldKind.PUSH_BUTTON) {
            onValue = onState(r.widget);
            // With /Opt the field value is the export value ("Green"), not the appearance name ("1").
            List<String> ex = b.getExportValues();
            int wi = b.getWidgets().indexOf(r.widget);
            if (!ex.isEmpty() && wi >= 0 && wi < ex.size()) {
                onValue = ex.get(wi);
            }
        }
        if (f instanceof PDChoice choice) {
            options = List.copyOf(choice.getOptionsDisplayValues());
            exports = List.copyOf(choice.getOptionsExportValues());
            if (choice instanceof PDComboBox cb) {
                editable = cb.isEdit();
            }
            if (choice instanceof PDListBox lb) {
                multi = lb.isMultiSelect();
            }
        }
        if (f instanceof PDTextField tf) {
            multiline = tf.isMultiline();
            password = tf.isPassword();
            comb = tf.isComb();
            maxLen = tf.getMaxLen();
            fontSize = fontSizeOf(tf.getDefaultAppearance());
            q = tf.getQ();
        }
        return new FieldInfo(r.id, f.getFullyQualifiedName(), kind, r.pageIndex, box, value, onValue, options, exports,
                f.isReadOnly(), f.isRequired(), multiline, password, maxLen, comb, editable, multi, fontSize,
                f.getAlternateFieldName(), q, f instanceof PDTextField t ? FormDesignService.dateFormat(t) : null);
    }

    private static String currentValue(PDTerminalField f) {
        if (f instanceof PDListBox lb) {
            return String.join("\n", lb.getValue());
        }
        if (f instanceof PDComboBox cb) {
            // getValueAsString() would return the list's toString(), e.g. "[Engineer]"
            List<String> v = cb.getValue();
            return v.isEmpty() ? "" : v.get(0);
        }
        if (f instanceof PDButton b && !(f instanceof PDPushButton)) {
            String v = b.getValue();
            return v == null || v.isEmpty() ? "Off" : v;
        }
        String v = f.getValueAsString();
        return v == null ? "" : v;
    }

    /** The "on" appearance state name of a checkbox/radio widget. */
    private static String onState(PDAnnotationWidget w) {
        PDAppearanceDictionary ap = w.getAppearance();
        if (ap != null) {
            PDAppearanceEntry normal = ap.getNormalAppearance();
            if (normal != null && normal.isSubDictionary()) {
                for (COSName n : normal.getSubDictionary().keySet()) {
                    if (!COSName.Off.equals(n)) {
                        return n.getName();
                    }
                }
            }
        }
        return "Yes";
    }

    private static float fontSizeOf(String da) {
        if (da == null) {
            return 0;
        }
        String[] parts = da.trim().split("\\s+");
        for (int i = 1; i < parts.length; i++) {
            if (parts[i].equals("Tf")) {
                try {
                    return Float.parseFloat(parts[i - 1]);
                } catch (NumberFormatException e) {
                    return 0;
                }
            }
        }
        return 0;
    }

    // ------------------------------------------------------------------ editing

    /**
     * Sets a field value. For checkboxes/radios pass the widget's on-value or "Off"; for list boxes pass
     * values separated by '\n'.
     */
    public static Command setValue(String widgetId, String value) {
        return new Command() {
            private String old;

            @Override
            public String name() {
                return "Fill Form Field";
            }

            @Override
            public void execute(PdfSession s) throws IOException {
                WidgetRef r = ref(s, widgetId);
                if (old == null) {
                    old = currentValue(r.field);
                }
                apply(s, r.field, value);
            }

            @Override
            public void undo(PdfSession s) throws IOException {
                apply(s, ref(s, widgetId).field, old);
            }

            @Override
            public boolean mergeWith(Command next) {
                return false;
            }
        };
    }

    private static WidgetRef ref(PdfSession s, String id) {
        WidgetRef r = model(s).byId.get(id);
        if (r == null) {
            throw new IllegalArgumentException("unknown field " + id);
        }
        return r;
    }

    private static void apply(PdfSession s, PDTerminalField f, String value) throws IOException {
        try {
            if (f instanceof PDTextField tf) {
                int max = tf.getMaxLen();
                tf.setValue(value != null && max > 0 && value.length() > max ? value.substring(0, max) : value);
            } else if (f instanceof PDCheckBox cb) {
                if (value == null || "Off".equals(value)) {
                    cb.unCheck();
                } else {
                    cb.setValue(value);
                }
            } else if (f instanceof PDRadioButton rb) {
                rb.setValue(value == null ? "Off" : value);
            } else if (f instanceof PDComboBox cb) {
                cb.setValue(value);
            } else if (f instanceof PDListBox lb) {
                lb.setValue(value == null || value.isEmpty() ? List.of() : Arrays.asList(value.split("\n")));
            }
        } catch (IOException | IllegalArgumentException | UnsupportedOperationException e) {
            // Typically the font cannot encode the characters (ł, ö, Arabic ...): embed an installed font that
            // has them and try again, so the value shows in every viewer, prints and survives flattening
            if (f instanceof org.apache.pdfbox.pdmodel.interactive.form.PDVariableText vt && value != null
                    && !FormFonts.standardCanShow(value) && retryWithUnicodeFont(s, vt, value)) {
                s.changed(PdfSession.Change.FORMS);
                return;
            }
            // Otherwise (e.g. a value not in the list of an editable combo box) store the value and let
            // viewers build the appearance.
            LOG.info("falling back to NeedAppearances for field {}: {}", f.getFullyQualifiedName(), e.getMessage());
            if (f instanceof PDButton) {
                throw e instanceof IOException io ? io : new IOException(e.getMessage(), e);
            }
            f.getCOSObject().setItem(COSName.V, new COSString(value == null ? "" : value));
            // the old appearance would keep showing (and printing) the previous value
            for (PDAnnotationWidget w : f.getWidgets()) {
                w.getCOSObject().removeItem(COSName.AP);
            }
            PDAcroForm form = model(s).form;
            if (form != null) {
                form.setNeedAppearances(true);
            }
        }
        s.changed(PdfSession.Change.FORMS);
    }

    private static boolean retryWithUnicodeFont(PdfSession s, org.apache.pdfbox.pdmodel.interactive.form.PDVariableText f,
                                                String value) {
        try {
            PDAcroForm form = model(s).form;
            if (!FormFonts.useFontFor(s.document(), form, f, value)) {
                return false;
            }
            if (f instanceof PDTextField tf) {
                int max = tf.getMaxLen();
                tf.setValue(max > 0 && value.length() > max ? value.substring(0, max) : value);
            } else if (f instanceof PDComboBox cb) {
                cb.setValue(value);
            } else if (f instanceof PDListBox lb) {
                lb.setValue(value.isEmpty() ? List.of() : Arrays.asList(value.split("\n")));
            }
            return true;
        } catch (IOException | RuntimeException e) {
            LOG.info("no font for field {}: {}", f.getFullyQualifiedName(), e.getMessage());
            return false;
        }
    }

    /** Resets all fields to their default values (undoable). */
    public static Command resetForm() {
        return new Command() {
            private CompoundCommand inner;

            @Override
            public String name() {
                return "Reset Form";
            }

            @Override
            public void execute(PdfSession s) throws Exception {
                if (inner == null) {
                    inner = new CompoundCommand("Reset Form", resetCommands(s));
                }
                inner.execute(s);
            }

            @Override
            public void undo(PdfSession s) throws Exception {
                inner.undo(s);
            }
        };
    }

    private static List<Command> resetCommands(PdfSession s) {
        List<Command> cmds = new ArrayList<>();
        for (Map.Entry<String, WidgetRef> e : model(s).byId.entrySet()) {
            WidgetRef r = e.getValue();
            if (r.field.isReadOnly() || !e.getKey().equals(firstWidgetId(s, r.field))) {
                continue; // one command per field
            }
            FieldKind k = kindOf(r.field);
            if (!k.isInteractive()) {
                continue;
            }
            COSBase dv = null;
            for (COSDictionary d = r.field.getCOSObject(); d != null && dv == null; d = d.getCOSDictionary(COSName.PARENT)) {
                dv = d.getDictionaryObject(COSName.DV); // /DV is inheritable
            }
            String def;
            if (dv instanceof COSString str) {
                def = str.getString();
            } else if (dv instanceof COSName n) {
                def = n.getName();
                if (r.field instanceof PDButton b && !b.getExportValues().isEmpty()) {
                    try {
                        int idx = Integer.parseInt(def); // /Opt: the default names a widget by index
                        if (idx >= 0 && idx < b.getExportValues().size()) {
                            def = b.getExportValues().get(idx);
                        }
                    } catch (NumberFormatException ignored) {
                        // a plain export value
                    }
                }
            } else if (dv instanceof COSArray arr) {
                List<String> vals = new ArrayList<>();
                for (int i = 0; i < arr.size(); i++) {
                    if (arr.getObject(i) instanceof COSString str) {
                        vals.add(str.getString());
                    }
                }
                def = String.join("\n", vals);
            } else {
                def = (k == FieldKind.CHECKBOX || k == FieldKind.RADIO) ? "Off" : "";
            }
            cmds.add(setValue(e.getKey(), def));
        }
        return cmds;
    }

    /** The id of the first widget of {@code field} that is on a page. */
    private static String firstWidgetId(PdfSession s, PDTerminalField field) {
        String best = null;
        int bestIndex = Integer.MAX_VALUE;
        for (Map.Entry<String, WidgetRef> e : model(s).byId.entrySet()) {
            if (e.getValue().field == field) {
                String k = e.getKey();
                int idx = Integer.parseInt(k.substring(k.lastIndexOf('#') + 1));
                if (idx < bestIndex) {
                    bestIndex = idx;
                    best = k;
                }
            }
        }
        return best;
    }

    /** Burns field appearances into page content. Not undoable. */
    public static void flatten(PdfSession s) throws IOException {
        PDAcroForm form = model(s).form;
        if (form == null) {
            return;
        }
        for (PDField f : form.getFieldTree()) {
            try {
                if (f instanceof PDTerminalField t && !(f instanceof PDSignatureField)) {
                    // per field: one field the font cannot show must not stop the rest
                    form.refreshAppearances(List.of(f));
                }
            } catch (IOException | RuntimeException e) {
                LOG.info("cannot regenerate the appearance of {}: {}", f.getFullyQualifiedName(), e.getMessage());
            }
        }
        // signed signature fields stay fields: flattening them would delete the digital signatures
        List<PDField> all = new ArrayList<>();
        for (PDField f : form.getFieldTree()) {
            if (f instanceof PDSignatureField sig && sig.getValue() != null) {
                continue;
            }
            if (f instanceof org.apache.pdfbox.pdmodel.interactive.form.PDNonTerminalField) {
                continue; // its terminal fields are in the tree too
            }
            all.add(f);
        }
        form.flatten(all, false);
        s.hiddenAnnotations().clear();
        s.undoManager().irreversibleChange(s);
        s.pagesChanged();
    }

    public static void exportFdf(PdfSession s, File target) throws IOException {
        PDAcroForm form = model(s).form;
        if (form == null) {
            throw new IOException("Document has no form");
        }
        try (FDFDocument fdf = form.exportFDF()) {
            fdf.save(target);
        }
    }

    /** Imports field values from FDF. Not undoable. */
    public static void importFdf(PdfSession s, File source) throws IOException {
        PDAcroForm form = model(s).form;
        if (form == null) {
            throw new IOException("Document has no form");
        }
        try (FDFDocument fdf = Loader.loadFDF(source)) {
            form.importFDF(fdf);
        }
        s.undoManager().irreversibleChange(s);
        s.changed(PdfSession.Change.FORMS);
    }
}
