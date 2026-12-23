package com.lawson.bpm.designer;

import org.eclipse.swt.widgets.Combo;

/**
 * macOS port: keep the picked value in the Landmark Transaction Builder's dropdowns.
 *
 * LandmarkTransactionBuilderDialog.updateCombo() refills a combo from inside its own
 * selection event: removeAll(), setItems(), select(i). removeAll() blanks the text.
 * On cocoa, NSComboBox takes its selected row back as soon as the items are re-added
 * during that event, so select(i) sees row i already selected and returns early,
 * without putting the text back. The value just picked vanishes.
 *
 * updateCombo() calls this instead of Combo.select(): select as usual, then restore
 * the text if it does not match the selected item.
 */
public final class MacCombo {
    private MacCombo() {}

    public static void select(Combo combo, int index) {
        combo.select(index);
        if (index < 0 || index >= combo.getItemCount()) return;
        String item = combo.getItem(index);
        if (!item.equals(combo.getText())) combo.setText(item);
    }
}
