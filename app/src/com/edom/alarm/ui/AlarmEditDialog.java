package com.edom.alarm.ui;

import android.content.Context;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.TimePicker;
import android.widget.ToggleButton;
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.R;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Calendar;

public class AlarmEditDialog extends AlarmDialog {

    public interface OnAlarmSavedListener {
        void onAlarmSaved(AlarmListAdapter.AlarmItemModel item);
        void onAlarmDeleted(AlarmListAdapter.AlarmItemModel item);
    }

    private final AlarmListAdapter.AlarmItemModel mExistingItem;
    private final OnAlarmSavedListener mListener;

    private TimePicker mTpTime;
    private EditText mEtLabel;
    private RadioGroup mRgRepeat;
    private LinearLayout mLayoutCustomDays;
    private ToggleButton[] mDayButtons;
    private TextView mPreview;
    private boolean mApplyingPreset;
    private final Runnable mRefreshPreview = this::updatePreview;
    private TextView mTvRingtoneName;
    private Button mBtnPickRingtone;
    private android.widget.Switch mSwVibrate;
    private Button mBtnDelete;

    private String mSelectedRingtoneUri;
    private String mSelectedRingtoneTitle;

    public AlarmEditDialog(Context context, AlarmListAdapter.AlarmItemModel existingItem,
                           OnAlarmSavedListener listener) {
        super(context);
        mExistingItem = existingItem;
        mListener = listener;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.dialog_alarm_edit);

        TextView tvTitle = findViewById(R.id.tv_dialog_title);
        mTpTime = findViewById(R.id.tp_time);
        mEtLabel = findViewById(R.id.et_alarm_label);
        mRgRepeat = findViewById(R.id.rg_repeat_mode);
        mLayoutCustomDays = findViewById(R.id.layout_custom_days);
        mBtnDelete = findViewById(R.id.btn_delete_alarm);
        mTvRingtoneName = findViewById(R.id.tv_ringtone_name);
        mBtnPickRingtone = findViewById(R.id.btn_pick_ringtone);
        mSwVibrate = findViewById(R.id.sw_alarm_vibrate);

        mPreview = findViewById(R.id.tv_schedule_preview);
        // Persisted bit zero is Sunday, independent of the Monday-first visual order.
        mDayButtons = new ToggleButton[] {
                findViewById(R.id.tb_sun), findViewById(R.id.tb_mon), findViewById(R.id.tb_tue),
                findViewById(R.id.tb_wed), findViewById(R.id.tb_thu), findViewById(R.id.tb_fri),
                findViewById(R.id.tb_sat)
        };

        mTpTime.setIs24HourView(true);

        String defaultSoundTitle = getContext().getString(R.string.default_alarm_sound);

        if (mExistingItem != null) {
            tvTitle.setText(R.string.edit_alarm);
            mTpTime.setHour(mExistingItem.hour);
            mTpTime.setMinute(mExistingItem.minute);
            mEtLabel.setText(mExistingItem.label);

            if (mExistingItem.repeatMode == 2) {
                mRgRepeat.check(R.id.rb_repeat_workdays);
            } else if (mExistingItem.repeatMode == 1) {
                mRgRepeat.check(R.id.rb_repeat_custom);
                mLayoutCustomDays.setVisibility(View.VISIBLE);
                setDaysBitmask(mExistingItem.daysBitmask);
            } else {
                mRgRepeat.check(R.id.rb_repeat_once);
            }

            mSelectedRingtoneUri = mExistingItem.ringtoneUri;
            mSelectedRingtoneTitle = mSelectedRingtoneUri == null || mExistingItem.ringtoneTitle == null
                    ? defaultSoundTitle : mExistingItem.ringtoneTitle;
            mTvRingtoneName.setText(mSelectedRingtoneTitle);
            mSwVibrate.setChecked(mExistingItem.vibrateEnabled);

            mBtnDelete.setVisibility(View.VISIBLE);
            mBtnDelete.setOnClickListener(v -> {
                new android.app.AlertDialog.Builder(getContext())
                        .setTitle(R.string.delete_alarm)
                        .setMessage(R.string.delete_alarm_confirm)
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.delete, (dialog, which) -> {
                            if (mListener != null) {
                                mListener.onAlarmDeleted(mExistingItem);
                            }
                            dismiss();
                        }).show();
            });
        } else {
            tvTitle.setText(R.string.add_alarm_title);
            Calendar now = Calendar.getInstance();
            now.add(Calendar.HOUR_OF_DAY, 1);
            mTpTime.setHour(now.get(Calendar.HOUR_OF_DAY));
            mTpTime.setMinute(0);
            mRgRepeat.check(R.id.rb_repeat_once);

            mSelectedRingtoneUri = null;
            mSelectedRingtoneTitle = defaultSoundTitle;
            mTvRingtoneName.setText(mSelectedRingtoneTitle);
            mSwVibrate.setChecked(true);
        }

        mBtnPickRingtone.setOnClickListener(v -> showRingtonePickerDialog());

        mRgRepeat.setOnCheckedChangeListener((group, checkedId) -> {
            mLayoutCustomDays.setVisibility(checkedId == R.id.rb_repeat_custom
                    ? View.VISIBLE : View.GONE);
            updatePreview();
        });
        findViewById(R.id.btn_repeat_weekdays).setOnClickListener(v -> setDaysBitmask(0x3E));
        findViewById(R.id.btn_repeat_weekends).setOnClickListener(v -> setDaysBitmask(0x41));
        findViewById(R.id.btn_repeat_daily).setOnClickListener(v -> setDaysBitmask(0x7F));
        for (ToggleButton day : mDayButtons) {
            day.setOnCheckedChangeListener((button, checked) -> {
                if (!mApplyingPreset) updatePreview();
            });
        }
        mTpTime.setOnTimeChangedListener((picker, hour, minute) -> updatePreview());
        findViewById(R.id.btn_cancel_alarm).setOnClickListener(v -> dismiss());
        findViewById(R.id.btn_save_alarm).setOnClickListener(v -> saveAlarm());
    }

    private void showRingtonePickerDialog() {
        final java.util.List<String> titles = new java.util.ArrayList<>();
        final java.util.List<String> uris = new java.util.ArrayList<>();

        String defaultSoundTitle = getContext().getString(R.string.default_alarm_sound);
        titles.add(defaultSoundTitle);
        android.net.Uri defaultUri = android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM);
        uris.add(defaultUri != null ? defaultUri.toString() : "");

        android.database.Cursor cursor = null;
        try {
            android.media.RingtoneManager rm = new android.media.RingtoneManager(getContext());
            rm.setType(android.media.RingtoneManager.TYPE_ALARM);
            cursor = rm.getCursor();
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    String title = cursor.getString(android.media.RingtoneManager.TITLE_COLUMN_INDEX);
                    android.net.Uri uri = rm.getRingtoneUri(cursor.getPosition());
                    if (title != null && uri != null) {
                        titles.add(title);
                        uris.add(uri.toString());
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }

        if (titles.size() <= 1) {
            titles.add(getContext().getString(R.string.ringtone_classic_bell));
            uris.add("content://settings/system/alarm_alert");
            titles.add(getContext().getString(R.string.ringtone_digital_beep));
            uris.add("content://settings/system/alarm_alert");
        }

        CharSequence[] items = titles.toArray(new CharSequence[0]);
        new android.app.AlertDialog.Builder(getContext())
                .setTitle(getContext().getString(R.string.select_alarm_sound))
                .setItems(items, (dialog, which) -> {
                    mSelectedRingtoneTitle = titles.get(which);
                    mSelectedRingtoneUri = uris.get(which);
                    mTvRingtoneName.setText(mSelectedRingtoneTitle);
                })
                .setNegativeButton(getContext().getString(R.string.cancel), null)
                .show();
    }

    @Override
    protected void onStart() {
        super.onStart();
        updatePreview();
    }

    @Override
    protected void onStop() {
        mPreview.removeCallbacks(mRefreshPreview);
        super.onStop();
    }

    private void updatePreview() {
        long now = System.currentTimeMillis();
        mPreview.removeCallbacks(mRefreshPreview);
        mPreview.postDelayed(mRefreshPreview, 60_000L - now % 60_000L);
        AlarmListAdapter.AlarmItemModel draft = readDraft();
        if (draft == null) {
            mPreview.setText(R.string.choose_repeat_days);
            return;
        }
        StoredAlarm alarm = draft.toStoredAlarm();
        if (!alarm.enabled) {
            mPreview.setText(R.string.edit_disabled);
            return;
        }
        long trigger = alarm.nextTriggerAtMs;
        if (trigger <= 0L || alarm.occurrenceId.isEmpty()) {
            trigger = AlarmApplication.from(getContext()).nextOccurrenceCalculator()
                    .calculateNextTriggerAtMs(alarm, Instant.ofEpochMilli(now), ZoneId.systemDefault());
        }
        if (trigger <= now) {
            mPreview.setText(trigger == 0L ? R.string.edit_skipped : R.string.alarm_changed_retry);
            return;
        }
        String when = RingCountdownFormatter.date(getContext(), now, trigger)
                + " " + RingCountdownFormatter.time(getContext(), trigger);
        mPreview.setText(getContext().getString(R.string.next_ring_summary,
                getContext().getString(R.string.next_alarm), when));
    }

    private AlarmListAdapter.AlarmItemModel readDraft() {
        int hour = mTpTime.getHour();
        int minute = mTpTime.getMinute();
        String label = mEtLabel.getText().toString().trim();
        if (label.isEmpty()) {
            label = getContext().getString(R.string.default_alarm_label);
        }

        int repeatMode = 0; // default once
        int daysBitmask = 0;

        int checkedId = mRgRepeat.getCheckedRadioButtonId();
        if (checkedId == R.id.rb_repeat_workdays) {
            repeatMode = 2; // Statutory workdays
        } else if (checkedId == R.id.rb_repeat_custom) {
            repeatMode = 1;
            daysBitmask = getDaysBitmask();
            if (daysBitmask == 0) {
                return null;
            }
        }

        long id = mExistingItem != null ? mExistingItem.id : System.currentTimeMillis();
        // Editing must not re-enable an alarm the user deliberately switched off.
        boolean isEnabled = mExistingItem == null || mExistingItem.isEnabled;

        AlarmListAdapter.AlarmItemModel item = new AlarmListAdapter.AlarmItemModel(
                id, hour, minute, isEnabled, repeatMode, daysBitmask, label,
                // Choosing a clock time or repeat pattern converts a duration into
                // a regular alarm. Label/sound-only edits preserve nap seconds.
                mExistingItem != null && mExistingItem.isQuickNap && repeatMode == 0
                        && hour == mExistingItem.hour && minute == mExistingItem.minute,
                mSelectedRingtoneUri,
                mSelectedRingtoneTitle,
                mSwVibrate.isChecked(),
                mExistingItem != null ? mExistingItem.skippedDates : new java.util.ArrayList<>()
        );

        item.original = mExistingItem == null ? null : mExistingItem.original;
        return item;
    }

    private void saveAlarm() {
        mTpTime.clearFocus();
        AlarmListAdapter.AlarmItemModel item = readDraft();
        if (item == null) {
            android.widget.Toast.makeText(getContext(), R.string.choose_repeat_days,
                    android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        if (mListener != null) {
            mListener.onAlarmSaved(item);
        }
        dismiss();
    }

    private int getDaysBitmask() {
        int mask = 0;
        for (int i = 0; i < mDayButtons.length; i++) {
            if (mDayButtons[i].isChecked()) mask |= (1 << i);
        }
        return mask;
    }

    private void setDaysBitmask(int mask) {
        mApplyingPreset = true;
        for (int i = 0; i < mDayButtons.length; i++) {
            mDayButtons[i].setChecked((mask & (1 << i)) != 0);
        }
        mApplyingPreset = false;
        if (isShowing()) updatePreview();
    }
}
