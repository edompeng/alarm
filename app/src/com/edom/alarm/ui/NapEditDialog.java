package com.edom.alarm.ui;

import android.content.Context;
import android.os.Bundle;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;
import com.edom.alarm.core.scheduler.NapDuration;
import com.edom.alarm.R;

/**
 * Quick-edit dialog for customizing an individual Quick Nap slot (value + unit).
 * Triggered by long-pressing a Quick Nap button on the dashboard.
 */
public class NapEditDialog extends AlarmDialog {

    public interface OnNapSlotUpdatedListener {
        void onNapSlotUpdated(int slotIndex, int newValue, String newUnit);
    }

    private static final String STATE_DURATION_TEXT = "duration_text";
    private static final String STATE_UNIT_POSITION = "unit_position";

    private final int mSlotIndex;
    private final int mCurrentVal;
    private final String mCurrentUnit;
    private final OnNapSlotUpdatedListener mListener;
    private EditText mEtDuration;
    private Spinner mSpUnit;

    public NapEditDialog(Context context, int slotIndex, int currentVal, String currentUnit, OnNapSlotUpdatedListener listener) {
        super(context);
        mSlotIndex = slotIndex;
        mCurrentVal = currentVal;
        mCurrentUnit = currentUnit != null ? currentUnit : SettingsActivity.UNIT_MINUTES;
        mListener = listener;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.dialog_nap_edit);

        TextView tvTitle = findViewById(R.id.tv_nap_edit_title);
        String title = getContext().getString(R.string.nap_title_number, mSlotIndex);
        tvTitle.setText(title);
        applyDialogTitle(title, tvTitle);

        mEtDuration = findViewById(R.id.et_nap_duration);
        mEtDuration.setText(String.valueOf(mCurrentVal));

        mSpUnit = findViewById(R.id.sp_nap_unit);
        String[] units = new String[]{
                getContext().getString(R.string.unit_minutes),
                getContext().getString(R.string.unit_hours)
        };
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                getContext(), android.R.layout.simple_spinner_item, units);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        mSpUnit.setAdapter(adapter);
        mSpUnit.setSelection(SettingsActivity.UNIT_HOURS.equals(mCurrentUnit) ? 1 : 0);

        findViewById(R.id.btn_cancel_nap_edit).setOnClickListener(v -> dismiss());

        findViewById(R.id.btn_save_nap_edit).setOnClickListener(v -> {
            int val = readDuration(mEtDuration, mSpUnit);
            if (val == 0) return;
            String unit = mSpUnit.getSelectedItemPosition() == 1
                    ? SettingsActivity.UNIT_HOURS : SettingsActivity.UNIT_MINUTES;

            if (mListener != null) {
                mListener.onNapSlotUpdated(mSlotIndex, val, unit);
            }
            dismiss();
        });
    }

    @Override
    public Bundle onSaveInstanceState() {
        Bundle state = super.onSaveInstanceState();
        if (mEtDuration != null) {
            state.putString(STATE_DURATION_TEXT, mEtDuration.getText().toString());
        }
        if (mSpUnit != null) {
            state.putInt(STATE_UNIT_POSITION, mSpUnit.getSelectedItemPosition());
        }
        return state;
    }

    @Override
    public void onRestoreInstanceState(Bundle state) {
        super.onRestoreInstanceState(state);
        if (mEtDuration != null && state.containsKey(STATE_DURATION_TEXT)) {
            String text = state.getString(STATE_DURATION_TEXT, "");
            mEtDuration.setText(text);
            mEtDuration.setSelection(text.length());
        }
        if (mSpUnit != null && state.containsKey(STATE_UNIT_POSITION)) {
            int pos = state.getInt(STATE_UNIT_POSITION, 0);
            if (pos >= 0 && pos < mSpUnit.getCount()) {
                mSpUnit.setSelection(pos);
            }
        }
    }

    static int readDuration(EditText field, Spinner unit) {
        boolean hours = unit.getSelectedItemPosition() == 1;
        int value = NapDuration.parse(field.getText().toString(), hours);
        if (value == 0) {
            AccessibilityFeedback.showFieldError(
                    field,
                    field.getContext().getString(
                            hours ? R.string.nap_invalid_hours : R.string.nap_invalid_minutes,
                            hours ? NapDuration.MAX_HOURS : NapDuration.MAX_MINUTES));
            field.selectAll();
        } else {
            field.setError(null);
        }
        return value;
    }
}
