package io.github.pdfx.core.forms;

import io.github.pdfx.core.geom.Box;
import java.util.List;

/**
 * One form widget (a field can have several widgets, e.g. radio buttons). Immutable UI model.
 *
 * @param id           stable id within the session: "fieldName#widgetIndex"
 * @param value        current value as string ("Off" for unchecked buttons); list boxes use '\n' separated values
 * @param onValue      for checkboxes / radio buttons: the export state of this widget
 * @param options      display values for choice fields
 * @param exportValues export values for choice fields (same size as options)
 * @param fontSize     0 = auto
 * @param dateFormat   for date fields: the date pattern (e.g. "dd.mm.yyyy"), otherwise null
 */
public record FieldInfo(String id, String fullName, FieldKind kind, int pageIndex, Box rect, String value,
                        String onValue, List<String> options, List<String> exportValues, boolean readOnly,
                        boolean required, boolean multiline, boolean password, int maxLength, boolean comb,
                        boolean editableCombo, boolean multiSelect, float fontSize, String tooltip, int alignment,
                        String dateFormat) {

    public boolean isChecked() {
        return onValue != null && onValue.equals(value);
    }
}
