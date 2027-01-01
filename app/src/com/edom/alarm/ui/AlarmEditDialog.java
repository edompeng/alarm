package com.edom.alarm.ui;

import android.app.DatePickerDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.TimePicker;
import android.widget.ToggleButton;
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.R;
import com.edom.alarm.core.audio.AlarmAudioCrescendo;
import com.edom.alarm.core.audio.HapticWaveformFactory;
import com.edom.alarm.core.audio.HapticWaveformFactory.VibrationPattern;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import com.edom.alarm.core.scheduler.AlarmRingingService;
import com.edom.alarm.core.scheduler.AlarmRingtoneMode;
import com.edom.alarm.core.scheduler.CrescendoPolicy;
import com.edom.alarm.core.scheduler.DirectBootStorage;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

public class AlarmEditDialog extends AlarmDialog {

    public interface OnAlarmSavedListener {
        boolean onAlarmSaved(AlarmListAdapter.AlarmItemModel item, boolean requiresPersistableGrant);
        void onAlarmDeleted(AlarmListAdapter.AlarmItemModel item);
    }

    static final String ORIGINAL_ID = "original_id";
    private static final String ORIGINAL_OCCURRENCE = "original_occurrence";
    private static final String ORIGINAL_CLAIM = "original_claim";
    private static final String ORIGINAL_ENABLED = "original_enabled";
    private static final String STATE_DELETE_CONFIRM_OPEN = "delete_confirm_open";
    private static final String STATE_SNOOZE_MINUTES_POS = "snooze_minutes_pos";
    private static final String STATE_SNOOZE_LIMIT_POS = "snooze_limit_pos";
    private static final String STATE_CRESCENDO_SECONDS = "state_crescendo_seconds";
    private static final String STATE_TARGET_VOLUME_PERCENT = "state_target_volume_percent";
    private static final String STATE_VIBRATION_PATTERN = "state_vibration_pattern";
    private static final String STATE_VIBRATION_INTENSITY = "state_vibration_intensity";
    private static final String STATE_VIBRATE_ENABLED = "state_vibrate_enabled";
    private static final String STATE_TARGET_DATE = "target_date";
    private static final String STATE_ANCHOR_DATE = "anchor_date";
    private static final String STATE_SKIPPED_DATES = "draft_skipped_dates";
    private static final String STATE_VACATION_DIALOG = "vacation_dialog_state";
    private static final int[] CRESCENDO_OPTIONS_SECONDS = CrescendoPolicy.ALARM_PRESETS_SECONDS;
    private static final VibrationPattern[] VIBRATION_PATTERNS = {
        VibrationPattern.HEARTBEAT,
        VibrationPattern.WAVE,
        VibrationPattern.STACCATO,
        VibrationPattern.CONTINUOUS
    };
    private final AlarmListAdapter.AlarmItemModel mExistingItem;
    private final OnAlarmSavedListener mListener;

    private TimePicker mTpTime;
    private EditText mEtLabel;
    private RadioGroup mRgRepeat;
    private TextView mTvWorkdaysCoverage;
    private LinearLayout mLayoutOnceDate;
    private TextView mTvOnceDate;
    private Button mBtnPickOnceDate;
    private Button mBtnClearOnceDate;
    private LinearLayout mLayoutCustomDays;
    private ToggleButton[] mDayButtons;
    private ToggleButton mBtnMon;
    private TextView mStatusBanner;
    private LinearLayout mLayoutCustomInterval;
    private EditText mEtIntervalDays;
    private TextView mTvAnchorDate;
    private Button mBtnPickAnchorDate;
    private LinearLayout mLayoutSkippedDates;
    private TextView mTvSkippedSummary;
    private Button mBtnClearSkips;
    private Button mBtnManageSkips;
    private TextView mPreview;
    private boolean mApplyingPreset;
    private final Runnable mRefreshPreview = this::updatePreview;
    private TextView mTvRingtoneName;
    private Button mBtnPickRingtone;
    private SeekBar mSbVolume;
    private TextView mTvVolumeValue;
    private TextView mTvCrescendoSummary;
    private Spinner mSpCrescendo;
    private int mGlobalCrescendoSeconds = CrescendoPolicy.DEFAULT_SECONDS;
    private android.widget.Switch mSwVibrate;
    private Spinner mSpSnoozeMinutes;
    private Spinner mSpSnoozeLimit;
    private final List<Integer> mSnoozeMinuteOptions = new ArrayList<>();
    private final List<Integer> mSnoozeLimitOptions = new ArrayList<>();
    private LinearLayout mLayoutVibrationOptions;
    private Spinner mSpVibrationPattern;
    private SeekBar mSbVibrationIntensity;
    private TextView mTvVibrationIntensityValue;
    private Button mBtnDelete;

    private String mSelectedRingtoneUri;
    private String mSelectedRingtoneTitle;
    private String mSelectedTargetDate = "";
    private String mSelectedAnchorDate = "";
    private final List<String> mDraftSkippedDates = new ArrayList<>();
    private int mValidationErrorRes = R.string.choose_repeat_days;
    private boolean mPendingLocalRingtoneGrant;
    private AlarmConfirmDialog mDeleteConfirmDialog;
    private DatePickerDialog mDatePickerDialog;
    private VacationCalendarDialog mVacationDialog;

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
        mTvWorkdaysCoverage = findViewById(R.id.tv_workdays_coverage);
        mLayoutOnceDate = findViewById(R.id.layout_once_date);
        mTvOnceDate = findViewById(R.id.tv_once_date);
        mBtnPickOnceDate = findViewById(R.id.btn_pick_once_date);
        mBtnClearOnceDate = findViewById(R.id.btn_clear_once_date);
        mLayoutCustomDays = findViewById(R.id.layout_custom_days);
        mLayoutCustomInterval = findViewById(R.id.layout_custom_interval);
        mEtIntervalDays = findViewById(R.id.et_interval_days);
        mTvAnchorDate = findViewById(R.id.tv_anchor_date);
        mBtnPickAnchorDate = findViewById(R.id.btn_pick_anchor_date);
        mBtnDelete = findViewById(R.id.btn_delete_alarm);
        mTvRingtoneName = findViewById(R.id.tv_ringtone_name);
        mBtnPickRingtone = findViewById(R.id.btn_pick_ringtone);
        mSbVolume = findViewById(R.id.sb_alarm_volume);
        mTvVolumeValue = findViewById(R.id.tv_alarm_volume_value);
        mTvCrescendoSummary = findViewById(R.id.tv_crescendo_summary);
        mSpCrescendo = findViewById(R.id.sp_crescendo_duration);
        mSwVibrate = findViewById(R.id.sw_alarm_vibrate);
        mLayoutSkippedDates = findViewById(R.id.layout_edit_skipped_dates);
        mTvSkippedSummary = findViewById(R.id.tv_edit_skipped_summary);
        mBtnClearSkips = findViewById(R.id.btn_edit_clear_skips);
        mBtnManageSkips = findViewById(R.id.btn_edit_manage_skips);
        mSpSnoozeMinutes = findViewById(R.id.sp_alarm_snooze_minutes);
        mSpSnoozeLimit = findViewById(R.id.sp_alarm_snooze_limit);
        mLayoutVibrationOptions = findViewById(R.id.layout_vibration_options);
        mSpVibrationPattern = findViewById(R.id.sp_vibration_pattern);
        mSbVibrationIntensity = findViewById(R.id.sb_vibration_intensity);
        mTvVibrationIntensityValue = findViewById(R.id.tv_vibration_intensity_value);

        mGlobalCrescendoSeconds = CrescendoPolicy.normalizeGlobalDefault(
                DirectBootStorage.alarmPreferences(getContext()).getInt(
                        CrescendoPolicy.KEY_CRESCENDO_SECONDS, CrescendoPolicy.DEFAULT_SECONDS));
        setupAudioHapticSpinners();
        mSpCrescendo.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                updateCrescendoSummary(selectedCrescendoSeconds());
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });
        mSbVolume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                updatePercentText(mTvVolumeValue, progress);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        mSbVibrationIntensity.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                updatePercentText(mTvVibrationIntensityValue, progress);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        mSwVibrate.setOnCheckedChangeListener(
                (buttonView, isChecked) -> updateVibrationControlsEnabled(isChecked));

        mPreview = findViewById(R.id.tv_schedule_preview);
        mStatusBanner = findViewById(R.id.tv_status_banner);
        mBtnMon = findViewById(R.id.tb_mon);
        // Persisted bit zero is Sunday, independent of the Monday-first visual order.
        mDayButtons = new ToggleButton[] {
                findViewById(R.id.tb_sun), mBtnMon, findViewById(R.id.tb_tue),
                findViewById(R.id.tb_wed), findViewById(R.id.tb_thu), findViewById(R.id.tb_fri),
                findViewById(R.id.tb_sat)
        };
        int[] dayFullNames = new int[] {
                R.string.day_sun_full, R.string.day_mon_full, R.string.day_tue_full,
                R.string.day_wed_full, R.string.day_thu_full, R.string.day_fri_full,
                R.string.day_sat_full
        };
        for (int i = 0; i < mDayButtons.length; i++) {
            mDayButtons[i].setContentDescription(getContext().getString(dayFullNames[i]));
        }

        mTpTime.setIs24HourView(true);
        String todayIso = LocalDate.now().toString();

        if (mExistingItem != null) {
            CharSequence title = getContext().getString(R.string.edit_alarm);
            tvTitle.setText(title);
            applyDialogTitle(title, tvTitle);
            mTpTime.setHour(mExistingItem.hour);
            mTpTime.setMinute(mExistingItem.minute);
            mEtLabel.setText(AlarmUiFormatter.isDefaultAlarmLabel(mExistingItem.label)
                    ? "" : mExistingItem.label);
            mSelectedTargetDate = mExistingItem.targetDate == null ? "" : mExistingItem.targetDate;
            mSelectedAnchorDate = (mExistingItem.anchorDate != null && !mExistingItem.anchorDate.isEmpty())
                    ? mExistingItem.anchorDate : todayIso;
            mDraftSkippedDates.clear();
            if (mExistingItem.skippedDates != null) {
                mDraftSkippedDates.addAll(mExistingItem.skippedDates);
            }
            int initialInterval = mExistingItem.intervalDays >= AlarmDeliveryModels.MIN_INTERVAL_DAYS
                    && mExistingItem.intervalDays <= AlarmDeliveryModels.MAX_INTERVAL_DAYS
                    ? mExistingItem.intervalDays : 3;
            mEtIntervalDays.setText(String.valueOf(initialInterval));

            if (mExistingItem.repeatMode == AlarmDeliveryModels.REPEAT_STATUTORY_WORKDAYS) {
                mRgRepeat.check(R.id.rb_repeat_workdays);
            } else if (mExistingItem.repeatMode == AlarmDeliveryModels.REPEAT_STATUTORY_REST_DAYS) {
                mRgRepeat.check(R.id.rb_repeat_rest_days);
            } else if (mExistingItem.repeatMode == AlarmDeliveryModels.REPEAT_CUSTOM_WEEKDAYS) {
                mRgRepeat.check(R.id.rb_repeat_custom);
                setDaysBitmask(mExistingItem.daysBitmask);
            } else if (mExistingItem.repeatMode == AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL) {
                mRgRepeat.check(R.id.rb_repeat_interval);
            } else {
                mRgRepeat.check(R.id.rb_repeat_once);
            }

            applyRingtone(mExistingItem.ringtoneUri, mExistingItem.ringtoneTitle);
            applyAudioHaptics(
                    mExistingItem.targetVolumePercent,
                    mExistingItem.crescendoSeconds,
                    mExistingItem.vibrateEnabled,
                    mExistingItem.vibrationPattern,
                    mExistingItem.vibrationIntensity);
            populateSnoozeMinutes(mExistingItem.snoozeIntervalMinutes);
            populateSnoozeLimits(mExistingItem.snoozeMaxCount);

            mBtnDelete.setVisibility(View.VISIBLE);
            mBtnDelete.setOnClickListener(v -> showDeleteConfirmation());
        } else {
            CharSequence title = getContext().getString(R.string.add_alarm_title);
            tvTitle.setText(title);
            applyDialogTitle(title, tvTitle);
            Calendar now = Calendar.getInstance();
            now.add(Calendar.HOUR_OF_DAY, 1);
            mTpTime.setHour(now.get(Calendar.HOUR_OF_DAY));
            mTpTime.setMinute(0);
            mSelectedTargetDate = "";
            mSelectedAnchorDate = todayIso;
            mDraftSkippedDates.clear();
            mEtIntervalDays.setText("3");
            mRgRepeat.check(R.id.rb_repeat_once);

            applyRingtone(null, null);
            applyAudioHaptics(
                    AlarmAudioCrescendo.DEFAULT_TARGET_VOLUME_PERCENT,
                    CrescendoPolicy.USE_GLOBAL_DEFAULT,
                    true,
                    HapticWaveformFactory.DEFAULT_VIBRATION_PATTERN.name(),
                    HapticWaveformFactory.DEFAULT_VIBRATION_INTENSITY);
            populateSnoozeMinutes(null);
            populateSnoozeLimits(null);
        }

        updateRepeatSectionVisibility(mRgRepeat.getCheckedRadioButtonId());
        updateDateLabels();
        updateSkippedDatesUi();

        mBtnManageSkips.setOnClickListener(v -> openSkippedDatesCalendar(null));
        mBtnClearSkips.setOnClickListener(v -> {
            mDraftSkippedDates.clear();
            updateSkippedDatesUi();
            updatePreview();
        });

        mBtnPickOnceDate.setOnClickListener(v -> showDatePicker(mSelectedTargetDate, true, picked -> {
            mSelectedTargetDate = picked;
            AccessibilityFeedback.clearBanner(mStatusBanner);
            updateDateLabels();
            updatePreview();
        }));
        mBtnClearOnceDate.setOnClickListener(v -> {
            mSelectedTargetDate = "";
            AccessibilityFeedback.clearBanner(mStatusBanner);
            updateDateLabels();
            updatePreview();
        });
        mBtnPickAnchorDate.setOnClickListener(v -> showDatePicker(mSelectedAnchorDate, false, picked -> {
            mSelectedAnchorDate = picked;
            AccessibilityFeedback.clearBanner(mStatusBanner);
            updateDateLabels();
            updatePreview();
        }));

        mEtIntervalDays.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                if (isShowing()) {
                    mEtIntervalDays.setError(null);
                    AccessibilityFeedback.clearBanner(mStatusBanner);
                    updatePreview();
                }
            }
        });

        mBtnPickRingtone.setOnClickListener(v -> {
            Intent picker = new Intent(getContext(), RingtonePickerActivity.class)
                    .putExtra(RingtonePickerActivity.EXTRA_SELECTED_URI, mSelectedRingtoneUri)
                    .putExtra(RingtonePickerActivity.EXTRA_REQUIRES_PERSISTABLE_GRANT,
                            mPendingLocalRingtoneGrant);
            if (mPendingLocalRingtoneGrant && mSelectedRingtoneUri != null) {
                picker.setData(Uri.parse(mSelectedRingtoneUri));
                picker.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            }
            getOwnerActivity().startActivityForResult(picker, RingtonePickerActivity.PICK_SOUND);
        });

        mRgRepeat.setOnCheckedChangeListener((group, checkedId) -> {
            updateRepeatSectionVisibility(checkedId);
            updateWorkdaysCoverage();
            mEtIntervalDays.setError(null);
            AccessibilityFeedback.clearBanner(mStatusBanner);
            updatePreview();
        });
        updateWorkdaysCoverage();
        findViewById(R.id.btn_repeat_weekdays).setOnClickListener(v -> setDaysBitmask(0x3E));
        findViewById(R.id.btn_repeat_weekends).setOnClickListener(v -> setDaysBitmask(0x41));
        findViewById(R.id.btn_repeat_daily).setOnClickListener(v -> setDaysBitmask(0x7F));
        for (ToggleButton day : mDayButtons) {
            day.setOnCheckedChangeListener((button, checked) -> {
                if (checked) {
                    AccessibilityFeedback.clearBanner(mStatusBanner);
                }
                if (!mApplyingPreset) updatePreview();
            });
        }
        mTpTime.setOnTimeChangedListener((picker, hour, minute) -> updatePreview());
        findViewById(R.id.btn_cancel_alarm).setOnClickListener(v -> dismiss());
        findViewById(R.id.btn_save_alarm).setOnClickListener(v -> saveAlarm());
    }

    private interface OnDatePickedListener {
        void onDatePicked(String isoDate);
    }

    private void showDatePicker(String initialIso, boolean restrictToTodayOrFuture,
                                OnDatePickedListener listener) {
        dismissDatePicker();
        LocalDate initial = LocalDate.now();
        if (initialIso != null && !initialIso.isEmpty()) {
            try {
                initial = LocalDate.parse(initialIso);
            } catch (DateTimeParseException ignored) {
                // Fall back to today.
            }
        }
        DatePickerDialog dialog = new DatePickerDialog(
                getContext(),
                (view, year, month, dayOfMonth) -> {
                    String iso = LocalDate.of(year, month + 1, dayOfMonth).toString();
                    listener.onDatePicked(iso);
                },
                initial.getYear(),
                initial.getMonthValue() - 1,
                initial.getDayOfMonth());
        if (restrictToTodayOrFuture) {
            long startOfTodayMs = LocalDate.now().atStartOfDay(ZoneId.systemDefault())
                    .toInstant().toEpochMilli();
            dialog.getDatePicker().setMinDate(startOfTodayMs);
        }
        mDatePickerDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (mDatePickerDialog == d) {
                mDatePickerDialog = null;
            }
        });
        dialog.show();
    }

    private void dismissDatePicker() {
        if (mDatePickerDialog != null) {
            DatePickerDialog dialog = mDatePickerDialog;
            mDatePickerDialog = null;
            if (dialog.isShowing()) {
                dialog.dismiss();
            }
        }
    }

    private void updateRepeatSectionVisibility(int checkedId) {
        mLayoutOnceDate.setVisibility(checkedId == R.id.rb_repeat_once ? View.VISIBLE : View.GONE);
        mLayoutCustomDays.setVisibility(checkedId == R.id.rb_repeat_custom ? View.VISIBLE : View.GONE);
        mLayoutCustomInterval.setVisibility(checkedId == R.id.rb_repeat_interval ? View.VISIBLE : View.GONE);
        boolean showSkippedDates = checkedId != R.id.rb_repeat_once;
        if (mLayoutSkippedDates != null) {
            mLayoutSkippedDates.setVisibility(showSkippedDates ? View.VISIBLE : View.GONE);
        }
    }

    private void updateSkippedDatesUi() {
        if (mTvSkippedSummary == null || mBtnClearSkips == null) {
            return;
        }
        Context context = getContext();
        int count = mDraftSkippedDates.size();
        mTvSkippedSummary.setText(AlarmSkipUiPolicy.formatSkipCount(
                count,
                LocalizationManager.getTargetLocale(context),
                context.getString(R.string.edit_skips_none),
                context.getString(R.string.edit_skips_one),
                context.getString(R.string.edit_skips_many)));
        mBtnClearSkips.setVisibility(count > 0 ? View.VISIBLE : View.GONE);
    }

    private void openSkippedDatesCalendar(Bundle savedCalendarState) {
        dismissVacationDialog();
        AlarmListAdapter.AlarmItemModel draft = readDraft();
        if (draft == null) {
            int errorRes = mValidationErrorRes != 0
                    ? mValidationErrorRes : R.string.choose_repeat_days;
            showError(errorRes);
            return;
        }
        if (!AlarmSkipUiPolicy.supportsSkipControls(draft.repeatMode, draft.isQuickNap)) {
            return;
        }
        VacationCalendarDialog dialog = new VacationCalendarDialog(
                getContext(),
                draft,
                (alarmId, skippedDates, hasFutureRing) -> {
                    mDraftSkippedDates.clear();
                    if (skippedDates != null) {
                        mDraftSkippedDates.addAll(skippedDates);
                    }
                    updateSkippedDatesUi();
                    updatePreview();
                });
        mVacationDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (mVacationDialog == d) {
                mVacationDialog = null;
            }
        });
        dialog.show();
        if (savedCalendarState != null) {
            dialog.onRestoreInstanceState(savedCalendarState);
        }
    }

    private void dismissVacationDialog() {
        if (mVacationDialog != null) {
            VacationCalendarDialog dialog = mVacationDialog;
            mVacationDialog = null;
            if (dialog.isShowing()) {
                dialog.dismiss();
            }
        }
    }

    private void updateDateLabels() {
        if (mSelectedTargetDate == null || mSelectedTargetDate.isEmpty()) {
            mTvOnceDate.setText(R.string.once_date_auto);
            mBtnClearOnceDate.setVisibility(View.GONE);
        } else {
            mTvOnceDate.setText(getContext().getString(
                    R.string.once_date_selected, formatIsoDate(mSelectedTargetDate)));
            mBtnClearOnceDate.setVisibility(View.VISIBLE);
        }
        String anchor = (mSelectedAnchorDate == null || mSelectedAnchorDate.isEmpty())
                ? LocalDate.now().toString() : mSelectedAnchorDate;
        mSelectedAnchorDate = anchor;
        mTvAnchorDate.setText(getContext().getString(
                R.string.interval_anchor_date_label, formatIsoDate(anchor)));
    }

    private String formatIsoDate(String isoDate) {
        try {
            LocalDate parsed = LocalDate.parse(isoDate);
            Locale locale = LocalizationManager.getTargetLocale(getContext());
            String pattern = "zh".equals(locale.getLanguage()) ? "yyyy年M月d日" : "MMM d, yyyy";
            return parsed.format(DateTimeFormatter.ofPattern(pattern, locale));
        } catch (DateTimeParseException ignored) {
            return isoDate;
        }
    }

    void applyRingtone(String uri, String title) {
        applyRingtone(uri, title, false);
    }

    void applyRingtone(String uri, String title, boolean requiresPersistableGrant) {
        if (AlarmRingtoneMode.isSilent(uri)) {
            mSelectedRingtoneUri = AlarmRingingService.SILENT_RINGTONE_URI;
            mSelectedRingtoneTitle = getContext().getString(R.string.ringtone_silent);
            mPendingLocalRingtoneGrant = false;
            mTvRingtoneName.setText(mSelectedRingtoneTitle);
            return;
        }
        Uri defaultUri = Settings.System.DEFAULT_ALARM_ALERT_URI;
        String defaultUriString = defaultUri == null ? null : defaultUri.toString();
        mSelectedRingtoneUri = AlarmRingtoneMode.resolveStorageUri(uri, defaultUriString);
        boolean systemDefault = mSelectedRingtoneUri == null;
        mPendingLocalRingtoneGrant = !systemDefault && requiresPersistableGrant;
        mSelectedRingtoneTitle = systemDefault || title == null || title.isEmpty()
                ? getContext().getString(R.string.default_alarm_sound) : title;
        mTvRingtoneName.setText(mSelectedRingtoneTitle);
    }

    @Override
    public Bundle onSaveInstanceState() {
        Bundle state = super.onSaveInstanceState();
        if (mExistingItem != null) {
            writeOccurrence(state, mExistingItem.original);
        }
        state.putString(RingtonePickerActivity.EXTRA_SELECTED_URI, mSelectedRingtoneUri);
        state.putString(RingtonePickerActivity.EXTRA_SELECTED_TITLE, mSelectedRingtoneTitle);
        state.putString(STATE_TARGET_DATE, mSelectedTargetDate);
        state.putString(STATE_ANCHOR_DATE, mSelectedAnchorDate);
        state.putStringArrayList(STATE_SKIPPED_DATES, new ArrayList<>(mDraftSkippedDates));
        if (mVacationDialog != null && mVacationDialog.isShowing()) {
            state.putBundle(STATE_VACATION_DIALOG, mVacationDialog.onSaveInstanceState());
        }
        state.putBoolean(RingtonePickerActivity.EXTRA_REQUIRES_PERSISTABLE_GRANT,
                mPendingLocalRingtoneGrant);
        state.putInt(STATE_TARGET_VOLUME_PERCENT, mSbVolume.getProgress());
        state.putInt(STATE_CRESCENDO_SECONDS, selectedCrescendoSeconds());
        state.putBoolean(STATE_VIBRATE_ENABLED, mSwVibrate.isChecked());
        state.putString(STATE_VIBRATION_PATTERN, selectedVibrationPattern());
        state.putInt(STATE_VIBRATION_INTENSITY, mSbVibrationIntensity.getProgress());
        state.putBoolean(STATE_DELETE_CONFIRM_OPEN,
                mDeleteConfirmDialog != null && mDeleteConfirmDialog.isShowing());
        if (mSpSnoozeMinutes != null) {
            state.putInt(STATE_SNOOZE_MINUTES_POS, mSpSnoozeMinutes.getSelectedItemPosition());
        }
        if (mSpSnoozeLimit != null) {
            state.putInt(STATE_SNOOZE_LIMIT_POS, mSpSnoozeLimit.getSelectedItemPosition());
        }
        return state;
    }

    static void writeOccurrence(Bundle state, StoredAlarm original) {
        if (state == null || original == null) {
            return;
        }
        state.putLong(ORIGINAL_ID, original.id);
        state.putString(ORIGINAL_OCCURRENCE, original.occurrenceId);
        state.putString(ORIGINAL_CLAIM, original.lastClaimedOccurrenceId);
        state.putBoolean(ORIGINAL_ENABLED, original.enabled);
    }

    static boolean sameOccurrence(Bundle state, StoredAlarm alarm) {
        return state != null && alarm != null
                && alarm.enabled == state.getBoolean(ORIGINAL_ENABLED)
                && alarm.occurrenceId.equals(state.getString(ORIGINAL_OCCURRENCE))
                && alarm.lastClaimedOccurrenceId.equals(state.getString(ORIGINAL_CLAIM));
    }

    @Override
    public void onRestoreInstanceState(Bundle state) {
        super.onRestoreInstanceState(state);
        applyRingtone(state.getString(RingtonePickerActivity.EXTRA_SELECTED_URI),
                state.getString(RingtonePickerActivity.EXTRA_SELECTED_TITLE),
                state.getBoolean(RingtonePickerActivity.EXTRA_REQUIRES_PERSISTABLE_GRANT, false));
        applyAudioHaptics(
                state.getInt(STATE_TARGET_VOLUME_PERCENT,
                        AlarmAudioCrescendo.DEFAULT_TARGET_VOLUME_PERCENT),
                state.getInt(STATE_CRESCENDO_SECONDS,
                        CrescendoPolicy.USE_GLOBAL_DEFAULT),
                state.getBoolean(STATE_VIBRATE_ENABLED, mSwVibrate.isChecked()),
                state.getString(STATE_VIBRATION_PATTERN,
                        HapticWaveformFactory.DEFAULT_VIBRATION_PATTERN.name()),
                state.getInt(STATE_VIBRATION_INTENSITY,
                        HapticWaveformFactory.DEFAULT_VIBRATION_INTENSITY));
        mSelectedTargetDate = state.getString(STATE_TARGET_DATE, "");
        mSelectedAnchorDate = state.getString(STATE_ANCHOR_DATE, LocalDate.now().toString());
        ArrayList<String> restoredSkips = state.getStringArrayList(STATE_SKIPPED_DATES);
        if (restoredSkips != null) {
            mDraftSkippedDates.clear();
            mDraftSkippedDates.addAll(restoredSkips);
        }
        updateRepeatSectionVisibility(mRgRepeat.getCheckedRadioButtonId());
        updateWorkdaysCoverage();
        updateDateLabels();
        updateSkippedDatesUi();
        restoreSpinnerSelection(mSpSnoozeMinutes, state, STATE_SNOOZE_MINUTES_POS);
        restoreSpinnerSelection(mSpSnoozeLimit, state, STATE_SNOOZE_LIMIT_POS);
        updatePreview();
        Bundle vacationState = state.getBundle(STATE_VACATION_DIALOG);
        if (vacationState != null) {
            openSkippedDatesCalendar(vacationState);
        }
        if (mExistingItem != null && state.getBoolean(STATE_DELETE_CONFIRM_OPEN, false)) {
            showDeleteConfirmation();
        }
    }

    private void showDeleteConfirmation() {
        if (mExistingItem == null || (mDeleteConfirmDialog != null && mDeleteConfirmDialog.isShowing())) {
            return;
        }
        AlarmConfirmDialog dialog = new AlarmConfirmDialog.Builder(getContext())
                .setTitle(R.string.delete_alarm)
                .setMessage(R.string.delete_alarm_confirm)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.delete, () -> {
                    if (mListener != null) {
                        mListener.onAlarmDeleted(mExistingItem);
                    }
                    dismiss();
                })
                .setDestructive(true)
                .show();
        mDeleteConfirmDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (mDeleteConfirmDialog == d) {
                mDeleteConfirmDialog = null;
            }
        });
    }

    private void dismissDeleteConfirmation() {
        if (mDeleteConfirmDialog != null) {
            AlarmConfirmDialog dialog = mDeleteConfirmDialog;
            mDeleteConfirmDialog = null;
            if (dialog.isShowing()) {
                dialog.dismiss();
            }
        }
    }

    @Override
    public void dismiss() {
        dismissDatePicker();
        dismissVacationDialog();
        dismissDeleteConfirmation();
        super.dismiss();
    }

    @Override
    protected void onStart() {
        super.onStart();
        updateWorkdaysCoverage();
        updatePreview();
    }

    private void updateWorkdaysCoverage() {
        if (mTvWorkdaysCoverage == null || mRgRepeat == null) {
            return;
        }
        int checkedId = mRgRepeat.getCheckedRadioButtonId();
        if (checkedId != R.id.rb_repeat_workdays && checkedId != R.id.rb_repeat_rest_days) {
            mTvWorkdaysCoverage.setVisibility(View.GONE);
            return;
        }
        mTvWorkdaysCoverage.setVisibility(View.VISIBLE);
        Context context = getContext();
        HolidaySyncCoordinator.SyncSnapshot snapshot = HolidaySyncManager.getSyncSnapshot(context);
        String yearRange = snapshot.yearRangeText();
        if (yearRange.isEmpty()) {
            mTvWorkdaysCoverage.setText(R.string.edit_workdays_coverage_empty);
            mTvWorkdaysCoverage.setTextColor(context.getColor(R.color.warning_text));
        } else if (snapshot.hasFailure()) {
            mTvWorkdaysCoverage.setText(context.getString(
                    R.string.edit_workdays_coverage_failed, yearRange));
            mTvWorkdaysCoverage.setTextColor(context.getColor(R.color.warning_text));
        } else if (snapshot.hasSynced()) {
            String dateText = VacationCalendarDialog.formatShortSyncDate(
                    context, snapshot.lastSyncTimeMs);
            mTvWorkdaysCoverage.setText(context.getString(
                    R.string.edit_workdays_coverage_synced, yearRange, dateText));
            mTvWorkdaysCoverage.setTextColor(context.getColor(R.color.text_secondary));
        } else {
            mTvWorkdaysCoverage.setText(context.getString(
                    R.string.edit_workdays_coverage_baseline, yearRange));
            mTvWorkdaysCoverage.setTextColor(context.getColor(R.color.text_secondary));
        }
    }

    @Override
    protected void onStop() {
        dismissDatePicker();
        dismissVacationDialog();
        dismissDeleteConfirmation();
        mPreview.removeCallbacks(mRefreshPreview);
        super.onStop();
    }

    private void updatePreview() {
        long now = System.currentTimeMillis();
        mPreview.removeCallbacks(mRefreshPreview);
        mPreview.postDelayed(mRefreshPreview, 60_000L - now % 60_000L);
        AlarmListAdapter.AlarmItemModel draft = readDraft();
        if (draft == null) {
            mPreview.setText(mValidationErrorRes != 0
                    ? mValidationErrorRes : R.string.choose_repeat_days);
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
        mValidationErrorRes = 0;
        int hour = mTpTime.getHour();
        int minute = mTpTime.getMinute();
        String label = mEtLabel.getText().toString().trim();

        long id = mExistingItem != null ? mExistingItem.id : System.currentTimeMillis();
        // Editing must not re-enable an alarm the user deliberately switched off.
        boolean isEnabled = mExistingItem == null || mExistingItem.isEnabled;

        int repeatMode = AlarmDeliveryModels.REPEAT_ONCE;
        int daysBitmask = 0;
        String targetDate = "";
        int intervalDays = 0;
        String anchorDate = "";

        int checkedId = mRgRepeat.getCheckedRadioButtonId();
        if (checkedId == R.id.rb_repeat_workdays) {
            repeatMode = AlarmDeliveryModels.REPEAT_STATUTORY_WORKDAYS;
        } else if (checkedId == R.id.rb_repeat_rest_days) {
            repeatMode = AlarmDeliveryModels.REPEAT_STATUTORY_REST_DAYS;
        } else if (checkedId == R.id.rb_repeat_custom) {
            repeatMode = AlarmDeliveryModels.REPEAT_CUSTOM_WEEKDAYS;
            daysBitmask = getDaysBitmask();
            if (daysBitmask == 0) {
                mValidationErrorRes = R.string.choose_repeat_days;
                return null;
            }
        } else if (checkedId == R.id.rb_repeat_interval) {
            repeatMode = AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL;
            intervalDays = parseIntervalDays();
            if (intervalDays < AlarmDeliveryModels.MIN_INTERVAL_DAYS
                    || intervalDays > AlarmDeliveryModels.MAX_INTERVAL_DAYS) {
                mValidationErrorRes = R.string.choose_interval_days;
                return null;
            }
            anchorDate = (mSelectedAnchorDate == null || mSelectedAnchorDate.isEmpty())
                    ? LocalDate.now().toString() : mSelectedAnchorDate;
        } else {
            repeatMode = AlarmDeliveryModels.REPEAT_ONCE;
            targetDate = mSelectedTargetDate == null ? "" : mSelectedTargetDate.trim();
            if (isEnabled && !targetDate.isEmpty()) {
                try {
                    LocalDate parsedTarget = LocalDate.parse(targetDate);
                    ZonedDateTime targetTrigger = ZonedDateTime.of(
                            LocalDateTime.of(parsedTarget, LocalTime.of(hour, minute)),
                            ZoneId.systemDefault());
                    if (!targetTrigger.toInstant().isAfter(Instant.now())) {
                        mValidationErrorRes = R.string.choose_future_date;
                        return null;
                    }
                } catch (DateTimeParseException invalid) {
                    mValidationErrorRes = R.string.choose_future_date;
                    return null;
                }
            }
        }

        AlarmListAdapter.AlarmItemModel item = new AlarmListAdapter.AlarmItemModel(
                id, hour, minute, isEnabled, repeatMode, daysBitmask, label,
                // Choosing a clock time, target date, or repeat pattern converts a duration into
                // a regular alarm. Label/sound-only edits preserve nap seconds.
                mExistingItem != null && mExistingItem.isQuickNap
                        && repeatMode == AlarmDeliveryModels.REPEAT_ONCE
                        && targetDate.isEmpty()
                        && hour == mExistingItem.hour && minute == mExistingItem.minute,
                mSelectedRingtoneUri,
                mSelectedRingtoneTitle,
                mSwVibrate.isChecked(),
                selectedCrescendoSeconds(),
                mSbVolume.getProgress(),
                selectedVibrationPattern(),
                mSbVibrationIntensity.getProgress(),
                repeatMode == AlarmDeliveryModels.REPEAT_ONCE
                        ? new ArrayList<>() : new ArrayList<>(mDraftSkippedDates),
                targetDate,
                intervalDays,
                anchorDate,
                selectedOption(mSpSnoozeMinutes, mSnoozeMinuteOptions),
                selectedOption(mSpSnoozeLimit, mSnoozeLimitOptions)
        );

        item.original = mExistingItem == null ? null : mExistingItem.original;
        return item;
    }

    void showError(int messageRes) {
        AccessibilityFeedback.showBannerError(mStatusBanner, messageRes);
    }

    private int parseIntervalDays() {
        String raw = mEtIntervalDays.getText() == null ? "" : mEtIntervalDays.getText().toString().trim();
        if (raw.isEmpty()) {
            return -1;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException invalid) {
            return -1;
        }
    }

    private void saveAlarm() {
        if (mRgRepeat.getCheckedRadioButtonId() == R.id.rb_repeat_custom && getDaysBitmask() == 0) {
            AccessibilityFeedback.showBannerError(mStatusBanner, R.string.choose_repeat_days);
            AccessibilityFeedback.focusForValidationError(mBtnMon);
            return;
        }
        mTpTime.clearFocus();
        AlarmListAdapter.AlarmItemModel item = readDraft();
        if (item == null) {
            int errorRes = mValidationErrorRes != 0
                    ? mValidationErrorRes : R.string.choose_repeat_days;
            AccessibilityFeedback.showBannerError(mStatusBanner, errorRes);
            if (errorRes == R.string.choose_interval_days) {
                AccessibilityFeedback.showFieldError(
                        mEtIntervalDays, getContext().getString(errorRes));
            } else if (errorRes == R.string.choose_future_date) {
                AccessibilityFeedback.focusForValidationError(mBtnPickOnceDate);
            } else {
                AccessibilityFeedback.focusForValidationError(mBtnMon);
            }
            return;
        }
        mEtIntervalDays.setError(null);
        AccessibilityFeedback.clearBanner(mStatusBanner);
        if (mListener != null && !mListener.onAlarmSaved(item, mPendingLocalRingtoneGrant)) {
            return;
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

    private void populateSnoozeMinutes(Integer selected) {
        int[] presets = {1, 5, 10, 15, 20, 30, 60};
        mSnoozeMinuteOptions.clear();
        List<String> labels = new ArrayList<>();
        mSnoozeMinuteOptions.add(null);
        labels.add(getContext().getString(R.string.snooze_follow_default));
        int selectedIndex = 0;
        for (int value : presets) {
            if (selected != null && selected.intValue() == value) {
                selectedIndex = mSnoozeMinuteOptions.size();
            }
            mSnoozeMinuteOptions.add(value);
            labels.add(getContext().getString(R.string.snooze_mins, value));
        }
        if (selected != null && selectedIndex == 0) {
            selectedIndex = mSnoozeMinuteOptions.size();
            mSnoozeMinuteOptions.add(selected);
            labels.add(getContext().getString(R.string.snooze_mins, selected));
        }
        bindSpinner(mSpSnoozeMinutes, labels, selectedIndex);
    }

    private void populateSnoozeLimits(Integer selected) {
        int[] presets = {0, 1, 2, 3, 5, -1};
        mSnoozeLimitOptions.clear();
        List<String> labels = new ArrayList<>();
        mSnoozeLimitOptions.add(null);
        labels.add(getContext().getString(R.string.snooze_follow_default));
        int selectedIndex = 0;
        for (int value : presets) {
            if (selected != null && selected.intValue() == value) {
                selectedIndex = mSnoozeLimitOptions.size();
            }
            mSnoozeLimitOptions.add(value);
            labels.add(formatSnoozeLimit(value));
        }
        if (selected != null && selectedIndex == 0) {
            selectedIndex = mSnoozeLimitOptions.size();
            mSnoozeLimitOptions.add(selected);
            labels.add(formatSnoozeLimit(selected));
        }
        bindSpinner(mSpSnoozeLimit, labels, selectedIndex);
    }

    private String formatSnoozeLimit(int value) {
        if (value == -1) {
            return getContext().getString(R.string.snooze_unlimited);
        }
        if (value == 0) {
            return getContext().getString(R.string.snooze_off);
        }
        if (value == 1) {
            return getContext().getString(R.string.snooze_once);
        }
        if (value > 1) {
            return getContext().getString(R.string.snooze_times, value);
        }
        return String.valueOf(value);
    }

    private void bindSpinner(Spinner spinner, List<String> labels, int selectedIndex) {
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                getContext(), android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(selectedIndex);
    }

    private static Integer selectedOption(Spinner spinner, List<Integer> options) {
        if (spinner == null || options.isEmpty()) {
            return null;
        }
        int pos = spinner.getSelectedItemPosition();
        return pos >= 0 && pos < options.size() ? options.get(pos) : null;
    }

    private static void restoreSpinnerSelection(Spinner spinner, Bundle state, String key) {
        if (spinner != null && state.containsKey(key)) {
            int pos = state.getInt(key, 0);
            if (pos >= 0 && pos < spinner.getCount()) {
                spinner.setSelection(pos);
            }
        }
    }

    private void setupAudioHapticSpinners() {
        String[] crescendoLabels = new String[CRESCENDO_OPTIONS_SECONDS.length];
        for (int i = 0; i < CRESCENDO_OPTIONS_SECONDS.length; i++) {
            int seconds = CRESCENDO_OPTIONS_SECONDS[i];
            if (seconds == CrescendoPolicy.USE_GLOBAL_DEFAULT) {
                crescendoLabels[i] = getContext().getString(R.string.crescendo_use_global_default);
            } else if (seconds == CrescendoPolicy.OFF_SECONDS) {
                crescendoLabels[i] = getContext().getString(R.string.crescendo_off);
            } else {
                crescendoLabels[i] = getContext().getString(R.string.crescendo_seconds, seconds);
            }
        }
        ArrayAdapter<String> crescendoAdapter = new ArrayAdapter<>(
                getContext(), android.R.layout.simple_spinner_item, crescendoLabels);
        crescendoAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        mSpCrescendo.setAdapter(crescendoAdapter);

        String[] patternLabels = new String[] {
            getContext().getString(R.string.vibration_pattern_heartbeat),
            getContext().getString(R.string.vibration_pattern_wave),
            getContext().getString(R.string.vibration_pattern_staccato),
            getContext().getString(R.string.vibration_pattern_continuous)
        };
        ArrayAdapter<String> patternAdapter = new ArrayAdapter<>(
                getContext(), android.R.layout.simple_spinner_item, patternLabels);
        patternAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        mSpVibrationPattern.setAdapter(patternAdapter);
    }

    private void applyAudioHaptics(
            int targetVolumePercent,
            int crescendoSeconds,
            boolean vibrateEnabled,
            String vibrationPattern,
            int vibrationIntensity) {
        int clampedVolume = AlarmAudioCrescendo.clampVolumePercent(targetVolumePercent);
        mSbVolume.setProgress(clampedVolume);
        updatePercentText(mTvVolumeValue, clampedVolume);

        int normalizedCrescendo = CrescendoPolicy.normalizeAlarmOverride(crescendoSeconds);
        mSpCrescendo.setSelection(crescendoIndexFor(normalizedCrescendo));
        updateCrescendoSummary(normalizedCrescendo);

        mSwVibrate.setChecked(vibrateEnabled);
        updateVibrationControlsEnabled(vibrateEnabled);

        mSpVibrationPattern.setSelection(patternIndexFor(vibrationPattern));

        int clampedIntensity = HapticWaveformFactory.clampIntensityPercent(vibrationIntensity);
        mSbVibrationIntensity.setProgress(clampedIntensity);
        updatePercentText(mTvVibrationIntensityValue, clampedIntensity);
    }

    private void updateVibrationControlsEnabled(boolean enabled) {
        mLayoutVibrationOptions.setVisibility(enabled ? View.VISIBLE : View.GONE);
        mSpVibrationPattern.setEnabled(enabled);
        mSbVibrationIntensity.setEnabled(enabled);
    }

    private void updatePercentText(TextView view, int percent) {
        view.setText(getContext().getString(R.string.percent_format, percent));
    }

    private void updateCrescendoSummary(int selectedSeconds) {
        if (mTvCrescendoSummary == null) {
            return;
        }
        String globalLabel = mGlobalCrescendoSeconds == CrescendoPolicy.OFF_SECONDS
                ? getContext().getString(R.string.crescendo_off)
                : getContext().getString(R.string.crescendo_seconds, mGlobalCrescendoSeconds);
        if (selectedSeconds == CrescendoPolicy.USE_GLOBAL_DEFAULT) {
            mTvCrescendoSummary.setText(getContext().getString(
                    R.string.crescendo_using_global_default, globalLabel));
        } else {
            mTvCrescendoSummary.setText(getContext().getString(
                    R.string.crescendo_overrides_global_default, globalLabel));
        }
    }

    private int selectedCrescendoSeconds() {
        int index = mSpCrescendo.getSelectedItemPosition();
        if (index < 0 || index >= CRESCENDO_OPTIONS_SECONDS.length) {
            return CrescendoPolicy.USE_GLOBAL_DEFAULT;
        }
        return CRESCENDO_OPTIONS_SECONDS[index];
    }

    private String selectedVibrationPattern() {
        int index = mSpVibrationPattern.getSelectedItemPosition();
        if (index < 0 || index >= VIBRATION_PATTERNS.length) {
            return HapticWaveformFactory.DEFAULT_VIBRATION_PATTERN.name();
        }
        return VIBRATION_PATTERNS[index].name();
    }

    private static int crescendoIndexFor(int seconds) {
        int normalized = CrescendoPolicy.normalizeAlarmOverride(seconds);
        if (normalized == CrescendoPolicy.USE_GLOBAL_DEFAULT) {
            return 0;
        }
        int bestIndex = 1;
        int bestDiff = Math.abs(CRESCENDO_OPTIONS_SECONDS[1] - normalized);
        for (int i = 2; i < CRESCENDO_OPTIONS_SECONDS.length; i++) {
            int diff = Math.abs(CRESCENDO_OPTIONS_SECONDS[i] - normalized);
            if (diff < bestDiff) {
                bestDiff = diff;
                bestIndex = i;
            }
        }
        return bestIndex;
    }

    private static int patternIndexFor(String patternName) {
        VibrationPattern target = HapticWaveformFactory.parsePattern(
                HapticWaveformFactory.normalizePatternName(patternName));
        for (int i = 0; i < VIBRATION_PATTERNS.length; i++) {
            if (VIBRATION_PATTERNS[i] == target) {
                return i;
            }
        }
        return VIBRATION_PATTERNS.length - 1;
    }
}
