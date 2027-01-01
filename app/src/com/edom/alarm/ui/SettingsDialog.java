package com.edom.alarm.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.R;
import com.edom.alarm.core.challenge.MathChallenge;
import com.edom.alarm.core.challenge.RingingKeyPolicy;
import com.edom.alarm.core.scheduler.CrescendoPolicy;
import com.edom.alarm.core.scheduler.DirectBootStorage;
import com.edom.alarm.core.scheduler.RingTimeoutPolicy;
import com.edom.alarm.core.scheduler.SnoozePolicy;
import java.util.ArrayList;
import java.util.List;

/**
 * Dialog for application settings:
 * 1. Interface language selection (Follow System, Simplified Chinese, English)
 * 2. Advance notification toggle and window duration (15m, 30m, 45m, 60m)
 * 3. 4 customizable Quick Nap preset slots (duration + unit: minutes/hours)
 */
public class SettingsDialog extends AlarmDialog {

    public interface OnSettingsSavedListener {
        void onSettingsSaved(boolean languageChanged);
    }

    public interface OnBackupActionListener {
        void onExportBackup();
        void onImportBackup();
    }

    public static final String PREFS_NAME = "smart_alarm_prefs";
    public static final String KEY_ADVANCE_ENABLED = "advance_notif_enabled";
    public static final String KEY_ADVANCE_MINUTES = "advance_notif_minutes";
    public static final String KEY_POWER_DISMISS = "power_button_dismiss_enabled";
    public static final boolean DEFAULT_POWER_DISMISS = RingingSwipeGuard.DEFAULT_POWER_DISMISS;
    public static final String KEY_VOLUME_KEY_ACTION = RingingKeyPolicy.KEY_VOLUME_ACTION;
    public static final String DEFAULT_VOLUME_KEY_ACTION = RingingKeyPolicy.DEFAULT_VOLUME_ACTION;
    public static final String KEY_MATH_CHALLENGE_ENABLED = MathChallenge.KEY_ENABLED;
    public static final boolean DEFAULT_MATH_CHALLENGE_ENABLED = MathChallenge.DEFAULT_ENABLED;
    public static final String KEY_MATH_CHALLENGE_DIFFICULTY = MathChallenge.KEY_DIFFICULTY;
    public static final int DEFAULT_MATH_CHALLENGE_DIFFICULTY = MathChallenge.DEFAULT_DIFFICULTY;
    public static final String KEY_DELETE_EXPIRED_ALARMS = "delete_expired_alarms_enabled";
    public static final boolean DEFAULT_DELETE_EXPIRED_ALARMS = true;

    public static final String KEY_NAP_SLOT_1_VAL = "nap_slot_1_val";
    public static final String KEY_NAP_SLOT_1_UNIT = "nap_slot_1_unit";
    public static final String KEY_NAP_SLOT_2_VAL = "nap_slot_2_val";
    public static final String KEY_NAP_SLOT_2_UNIT = "nap_slot_2_unit";
    public static final String KEY_NAP_SLOT_3_VAL = "nap_slot_3_val";
    public static final String KEY_NAP_SLOT_3_UNIT = "nap_slot_3_unit";
    public static final String KEY_NAP_SLOT_4_VAL = "nap_slot_4_val";
    public static final String KEY_NAP_SLOT_4_UNIT = "nap_slot_4_unit";

    public static final String UNIT_MINUTES = "MINUTES";
    public static final String UNIT_HOURS = "HOURS";

    static final String[] NAP_SLOT_VAL_KEYS = {
            KEY_NAP_SLOT_1_VAL, KEY_NAP_SLOT_2_VAL, KEY_NAP_SLOT_3_VAL, KEY_NAP_SLOT_4_VAL
    };
    static final String[] NAP_SLOT_UNIT_KEYS = {
            KEY_NAP_SLOT_1_UNIT, KEY_NAP_SLOT_2_UNIT, KEY_NAP_SLOT_3_UNIT, KEY_NAP_SLOT_4_UNIT
    };
    static final int[] NAP_SLOT_DEFAULTS = {15, 30, 45, 60};
    static final int NAP_SLOT_COUNT = NAP_SLOT_DEFAULTS.length;

    private static final String STATE_LANGUAGE_ID = "language_id";
    private static final String STATE_ADVANCE_ENABLED = "advance_enabled";
    private static final String STATE_ADVANCE_TIME_ID = "advance_time_id";
    private static final String STATE_POWER_DISMISS = "power_dismiss";
    private static final String STATE_VOLUME_KEY_POS = "volume_key_pos";
    private static final String STATE_MATH_CHALLENGE_ENABLED = "math_challenge_enabled";
    private static final String STATE_MATH_DIFFICULTY_ID = "math_difficulty_id";
    private static final String STATE_DELETE_EXPIRED = "delete_expired";
    private static final String STATE_SNOOZE_MINUTES_POS = "snooze_minutes_pos";
    private static final String STATE_SNOOZE_LIMIT_POS = "snooze_limit_pos";
    private static final String STATE_CRESCENDO_POS = "crescendo_pos";
    private static final String STATE_RING_TIMEOUT_POS = "ring_timeout_pos";
    private static final String[] STATE_NAP_VAL_KEYS = {
            "nap_1_val", "nap_2_val", "nap_3_val", "nap_4_val"
    };
    private static final String[] STATE_NAP_UNIT_KEYS = {
            "nap_1_unit", "nap_2_unit", "nap_3_unit", "nap_4_unit"
    };
    private static final int[] NAP_SLOT_LABEL_RES = {
            R.string.nap_slot_1, R.string.nap_slot_2, R.string.nap_slot_3, R.string.nap_slot_4
    };
    private static final int[] NAP_SLOT_UNIT_DESC_RES = {
            R.string.nap_slot_1_unit_desc,
            R.string.nap_slot_2_unit_desc,
            R.string.nap_slot_3_unit_desc,
            R.string.nap_slot_4_unit_desc
    };
    private static final int[] NAP_SLOT_VAL_VIEW_IDS = {
            R.id.et_nap_slot_1_val, R.id.et_nap_slot_2_val, R.id.et_nap_slot_3_val, R.id.et_nap_slot_4_val
    };
    private static final int[] NAP_SLOT_UNIT_VIEW_IDS = {
            R.id.sp_nap_slot_1_unit, R.id.sp_nap_slot_2_unit, R.id.sp_nap_slot_3_unit, R.id.sp_nap_slot_4_unit
    };
    private static final String STATE_HOLIDAY_SYNC_URL = "holiday_sync_url";
    private static final String STATE_SYNC_ERROR_MESSAGE = "sync_error_message";

    private final Activity mActivity;
    private final OnSettingsSavedListener mListener;
    private final HolidaySyncManager.OnHolidayRulesUpdatedListener mRulesUpdatedListener;
    private final OnBackupActionListener mBackupActionListener;
    private final HolidaySyncState mSyncState;
    private final Runnable mSyncObserver = this::renderSyncState;
    private final BackupTransferCoordinator mBackupCoordinator;
    private final Runnable mBackupObserver = this::renderBackupState;

    private RadioGroup mRgLanguage;
    private Switch mSwAdvance;
    private Switch mSwPowerDismiss;
    private Spinner mSpVolumeKeyAction;
    private Switch mSwMathChallenge;
    private View mLayoutMathDifficulty;
    private RadioGroup mRgMathDifficulty;
    private Switch mSwDeleteExpired;
    private RadioGroup mRgAdvanceTime;
    private Spinner mSpSnoozeMinutes;
    private Spinner mSpSnoozeLimit;
    private Spinner mSpCrescendoDefault;
    private Spinner mSpRingTimeout;
    private final List<Integer> mRingTimeoutOptions = new ArrayList<>();
    private final EditText[] mEtSlotVals = new EditText[NAP_SLOT_COUNT];
    private final Spinner[] mSpSlotUnits = new Spinner[NAP_SLOT_COUNT];
    private EditText mEtHolidaySyncUrl;
    private Button mBtnSyncHolidaysNow;
    private Button mBtnExportJson;
    private Button mBtnImportJson;
    private TextView mStatusBanner;
    private boolean mWasSyncing;
    private AlertDialog mSyncErrorDialog;
    private String mSyncErrorMessage;

    public SettingsDialog(Activity activity, OnSettingsSavedListener listener) {
        this(activity, listener, null, null);
    }

    /**
     * Creates the settings dialog with an optional composition-root callback
     * for reconciling alarms after a successful manual holiday sync.
     */
    public SettingsDialog(
            Activity activity,
            OnSettingsSavedListener listener,
            HolidaySyncManager.OnHolidayRulesUpdatedListener rulesUpdatedListener) {
        this(activity, listener, rulesUpdatedListener, null);
    }

    public SettingsDialog(
            Activity activity,
            OnSettingsSavedListener listener,
            HolidaySyncManager.OnHolidayRulesUpdatedListener rulesUpdatedListener,
            OnBackupActionListener backupActionListener) {
        super(activity);
        mActivity = activity;
        mListener = listener;
        mRulesUpdatedListener = rulesUpdatedListener;
        mBackupActionListener = backupActionListener;
        AlarmApplication application = AlarmApplication.from(activity);
        mSyncState = application.holidaySync();
        mBackupCoordinator = application.backupCoordinator();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.dialog_settings);
        applyDialogTitle(mActivity.getString(R.string.settings), findViewById(R.id.tv_settings_title));

        SharedPreferences prefs = DirectBootStorage.alarmPreferences(mActivity);

        // 1. Language
        mRgLanguage = findViewById(R.id.rg_language);
        RadioButton rbLangSystem = findViewById(R.id.rb_lang_system);
        RadioButton rbLangZh = findViewById(R.id.rb_lang_zh);
        RadioButton rbLangEn = findViewById(R.id.rb_lang_en);

        String currentLang = LocalizationManager.getLanguage(mActivity);
        if (LocalizationManager.LANG_ZH.equals(currentLang)) {
            rbLangZh.setChecked(true);
        } else if (LocalizationManager.LANG_EN.equals(currentLang)) {
            rbLangEn.setChecked(true);
        } else {
            rbLangSystem.setChecked(true);
        }

        // 2. Advance Notification
        mSwAdvance = findViewById(R.id.sw_advance_notification);
        boolean advEnabled = prefs.getBoolean(KEY_ADVANCE_ENABLED, true);
        mSwAdvance.setChecked(advEnabled);

        // Ringing behaviour: allow the power button to stop the current ring
        mSwPowerDismiss = findViewById(R.id.sw_power_button_dismiss);
        mSwPowerDismiss.setChecked(prefs.getBoolean(KEY_POWER_DISMISS, DEFAULT_POWER_DISMISS));

        // Ringing behaviour: volume key action (Snooze, Dismiss, Control volume, Do nothing)
        RingingKeyPolicy.VolumeAction[] volumeActions = {
                RingingKeyPolicy.VolumeAction.SNOOZE,
                RingingKeyPolicy.VolumeAction.DISMISS,
                RingingKeyPolicy.VolumeAction.VOLUME,
                RingingKeyPolicy.VolumeAction.NONE
        };
        String[] volumeLabels = {
                mActivity.getString(R.string.volume_action_snooze),
                mActivity.getString(R.string.volume_action_dismiss),
                mActivity.getString(R.string.volume_action_volume),
                mActivity.getString(R.string.volume_action_none)
        };
        mSpVolumeKeyAction = findViewById(R.id.sp_volume_key_action);
        ArrayAdapter<String> volumeAdapter = new ArrayAdapter<>(
                mActivity, android.R.layout.simple_spinner_item, volumeLabels);
        volumeAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        mSpVolumeKeyAction.setAdapter(volumeAdapter);
        String rawVolumeAction;
        try {
            rawVolumeAction = prefs.getString(KEY_VOLUME_KEY_ACTION, DEFAULT_VOLUME_KEY_ACTION);
        } catch (ClassCastException ignored) {
            rawVolumeAction = DEFAULT_VOLUME_KEY_ACTION;
        }
        RingingKeyPolicy.VolumeAction savedVolumeAction =
                RingingKeyPolicy.VolumeAction.fromPreference(rawVolumeAction);
        int volumeIndex = 0;
        for (int i = 0; i < volumeActions.length; i++) {
            if (volumeActions[i] == savedVolumeAction) {
                volumeIndex = i;
                break;
            }
        }
        mSpVolumeKeyAction.setSelection(volumeIndex);

        // Ringing behaviour: optional math challenge
        mSwMathChallenge = findViewById(R.id.sw_math_challenge);
        mLayoutMathDifficulty = findViewById(R.id.layout_math_difficulty);
        mRgMathDifficulty = findViewById(R.id.rg_math_difficulty);
        boolean mathEnabled = prefs.getBoolean(
                KEY_MATH_CHALLENGE_ENABLED, DEFAULT_MATH_CHALLENGE_ENABLED);
        mSwMathChallenge.setChecked(mathEnabled);
        mLayoutMathDifficulty.setVisibility(mathEnabled ? View.VISIBLE : View.GONE);
        mSwMathChallenge.setOnCheckedChangeListener((view, checked) ->
                mLayoutMathDifficulty.setVisibility(checked ? View.VISIBLE : View.GONE));
        int mathDifficulty = MathChallenge.normalizeDifficulty(
                prefs.getInt(KEY_MATH_CHALLENGE_DIFFICULTY, DEFAULT_MATH_CHALLENGE_DIFFICULTY));
        if (mathDifficulty == MathChallenge.DIFFICULTY_MEDIUM) {
            ((RadioButton) findViewById(R.id.rb_math_medium)).setChecked(true);
        } else {
            ((RadioButton) findViewById(R.id.rb_math_easy)).setChecked(true);
        }
        // Alarm lifecycle: delete alarms that can never ring again
        mSwDeleteExpired = findViewById(R.id.sw_delete_expired_alarms);
        mSwDeleteExpired.setChecked(
                prefs.getBoolean(KEY_DELETE_EXPIRED_ALARMS, DEFAULT_DELETE_EXPIRED_ALARMS));

        mRgAdvanceTime = findViewById(R.id.rg_advance_time);
        int advMinutes = prefs.getInt(KEY_ADVANCE_MINUTES, 30);
        if (advMinutes == 15) {
            ((RadioButton) findViewById(R.id.rb_adv_15)).setChecked(true);
        } else if (advMinutes == 45) {
            ((RadioButton) findViewById(R.id.rb_adv_45)).setChecked(true);
        } else if (advMinutes == 60) {
            ((RadioButton) findViewById(R.id.rb_adv_60)).setChecked(true);
        } else {
            ((RadioButton) findViewById(R.id.rb_adv_30)).setChecked(true);
        }

        int[] intervals = {1, 5, 10, 15, 20, 30, 60};
        int[] limits = {0, 1, 2, 3, 5, -1};
        int[] crescendoPresets = CrescendoPolicy.GLOBAL_PRESETS_SECONDS;
        mSpCrescendoDefault = findViewById(R.id.sp_crescendo_default);
        populateCrescendo(mSpCrescendoDefault, crescendoPresets,
                prefs.getInt(CrescendoPolicy.KEY_CRESCENDO_SECONDS, CrescendoPolicy.DEFAULT_SECONDS));
        mSpSnoozeMinutes = findViewById(R.id.sp_snooze_minutes);
        mSpSnoozeLimit = findViewById(R.id.sp_snooze_limit);
        mSpRingTimeout = findViewById(R.id.sp_ring_timeout_minutes);
        populateSnooze(mSpSnoozeMinutes, intervals, true,
                prefs.getInt(SnoozePolicy.KEY_MINUTES, SnoozePolicy.DEFAULT_MINUTES));
        populateSnooze(mSpSnoozeLimit, limits, false,
                prefs.getInt(SnoozePolicy.KEY_LIMIT, SnoozePolicy.DEFAULT_LIMIT));
        populateRingTimeout(RingTimeoutPolicy.minutes(mActivity));
        mSwAdvance.setOnCheckedChangeListener((view, checked) ->
                mRgAdvanceTime.setVisibility(checked ? View.VISIBLE : View.GONE));
        mRgAdvanceTime.setVisibility(advEnabled ? View.VISIBLE : View.GONE);

        // 3. Quick Nap Preset Slots
        LinearLayout napSlotsContainer = findViewById(R.id.layout_nap_slots);
        String[] unitOptions = new String[]{
                mActivity.getString(R.string.unit_minutes),
                mActivity.getString(R.string.unit_hours)
        };
        ArrayAdapter<String> unitAdapter = new ArrayAdapter<>(mActivity, android.R.layout.simple_spinner_dropdown_item, unitOptions);

        for (int i = 0; i < NAP_SLOT_COUNT; i++) {
            View row = getLayoutInflater().inflate(R.layout.item_nap_slot_row, napSlotsContainer, false);
            TextView tvLabel = row.findViewById(R.id.tv_nap_slot_label);
            EditText etVal = row.findViewById(R.id.et_nap_slot_val);
            Spinner spUnit = row.findViewById(R.id.sp_nap_slot_unit);

            etVal.setId(NAP_SLOT_VAL_VIEW_IDS[i]);
            spUnit.setId(NAP_SLOT_UNIT_VIEW_IDS[i]);
            tvLabel.setText(NAP_SLOT_LABEL_RES[i]);
            tvLabel.setLabelFor(NAP_SLOT_VAL_VIEW_IDS[i]);

            String unitDesc = mActivity.getString(NAP_SLOT_UNIT_DESC_RES[i]);
            spUnit.setContentDescription(unitDesc);
            spUnit.setPrompt(unitDesc);
            spUnit.setAdapter(unitAdapter);

            etVal.setText(String.valueOf(prefs.getInt(NAP_SLOT_VAL_KEYS[i], NAP_SLOT_DEFAULTS[i])));
            spUnit.setSelection(UNIT_HOURS.equals(prefs.getString(NAP_SLOT_UNIT_KEYS[i], UNIT_MINUTES)) ? 1 : 0);

            mEtSlotVals[i] = etVal;
            mSpSlotUnits[i] = spUnit;
            napSlotsContainer.addView(row);
        }

        // 4. Statutory Holiday Remote Sync
        mEtHolidaySyncUrl = findViewById(R.id.et_holiday_sync_url);
        Button btnResetSyncUrl = findViewById(R.id.btn_reset_sync_url);
        mBtnSyncHolidaysNow = findViewById(R.id.btn_sync_holidays_now);
        mStatusBanner = findViewById(R.id.tv_status_banner);

        mEtHolidaySyncUrl.setText(HolidaySyncManager.getSyncUrl(prefs));

        btnResetSyncUrl.setOnClickListener(v -> {
            mEtHolidaySyncUrl.setText(HolidaySyncManager.DEFAULT_SYNC_URL);
            mEtHolidaySyncUrl.setError(null);
            AccessibilityFeedback.clearBanner(mStatusBanner);
        });

        mBtnSyncHolidaysNow.setOnClickListener(v -> {
            String url = mEtHolidaySyncUrl.getText().toString().trim();
            if (url.isEmpty()) {
                String emptyError = mActivity.getString(R.string.toast_sync_url_empty);
                AccessibilityFeedback.showFieldError(mEtHolidaySyncUrl, emptyError);
                AccessibilityFeedback.showBannerError(mStatusBanner, emptyError);
                return;
            }

            if (!HolidayRules.validSubscription(url)) {
                String httpsError = mActivity.getString(R.string.sync_https_required);
                AccessibilityFeedback.showFieldError(mEtHolidaySyncUrl, httpsError);
                AccessibilityFeedback.showBannerError(mStatusBanner, httpsError);
                return;
            }
            mEtHolidaySyncUrl.setError(null);
            AccessibilityFeedback.showBannerStatus(mStatusBanner, R.string.sync_in_progress);
            mSyncState.startSync(url);
        });

        // 5. Backup & restore
        mBtnExportJson = findViewById(R.id.btn_export_json);
        mBtnImportJson = findViewById(R.id.btn_import_json);
        mBtnExportJson.setOnClickListener(v -> {
            if (mBackupCoordinator.isInFlight()) {
                return;
            }
            dismiss();
            if (mBackupActionListener != null) {
                mBackupActionListener.onExportBackup();
            }
        });
        mBtnImportJson.setOnClickListener(v -> {
            if (mBackupCoordinator.isInFlight()) {
                return;
            }
            dismiss();
            if (mBackupActionListener != null) {
                mBackupActionListener.onImportBackup();
            }
        });
        renderBackupState();

        // 6. Alarm Reliability & Background Keep-Alive (universal entry for all devices)
        View layoutOem = findViewById(R.id.layout_oem_settings);
        Button btnOemGuide = findViewById(R.id.btn_oem_whitelist_guide);
        TextView tvOemTitle = findViewById(R.id.tv_oem_settings_title);
        layoutOem.setVisibility(View.VISIBLE);
        if (tvOemTitle != null) {
            tvOemTitle.setText(R.string.alarm_reliability_title);
        }
        btnOemGuide.setText(R.string.alarm_reliability_settings_btn);
        btnOemGuide.setOnClickListener(v -> AlarmReliabilityActivity.open(mActivity));

        View.OnClickListener openUpdates = v -> AppUpdateActivity.open(mActivity);
        findViewById(R.id.btn_updates).setOnClickListener(openUpdates);
        TextView tvSettingsVersion = findViewById(R.id.tv_settings_version);
        String version = AppVersionUtils.getFormattedVersion(mActivity);
        tvSettingsVersion.setText(version);
        tvSettingsVersion.setContentDescription(mActivity.getString(R.string.settings_version_entry, version));
        tvSettingsVersion.setOnClickListener(openUpdates);
        AccessibilityHelper.applyButtonRole(
                tvSettingsVersion, mActivity.getString(R.string.action_open_updates));

        // Buttons
        findViewById(R.id.btn_cancel_settings).setOnClickListener(v -> dismiss());

        findViewById(R.id.btn_save_settings).setOnClickListener(v -> {
            String selectedLang = LocalizationManager.LANG_SYSTEM;
            if (rbLangZh.isChecked()) {
                selectedLang = LocalizationManager.LANG_ZH;
            } else if (rbLangEn.isChecked()) {
                selectedLang = LocalizationManager.LANG_EN;
            }

            int selectedAdvMinutes = 30;
            int advCheckId = mRgAdvanceTime.getCheckedRadioButtonId();
            if (advCheckId == R.id.rb_adv_15) selectedAdvMinutes = 15;
            else if (advCheckId == R.id.rb_adv_45) selectedAdvMinutes = 45;
            else if (advCheckId == R.id.rb_adv_60) selectedAdvMinutes = 60;

            int[] slotValues = new int[NAP_SLOT_COUNT];
            String[] slotUnits = new String[NAP_SLOT_COUNT];
            for (int i = 0; i < NAP_SLOT_COUNT; i++) {
                int duration = NapEditDialog.readDuration(mEtSlotVals[i], mSpSlotUnits[i]);
                if (duration == 0) {
                    return;
                }
                slotValues[i] = duration;
                slotUnits[i] = mSpSlotUnits[i].getSelectedItemPosition() == 1 ? UNIT_HOURS : UNIT_MINUTES;
            }

            String syncUrlToSave = mEtHolidaySyncUrl.getText().toString().trim();
            if (syncUrlToSave.isEmpty()) {
                syncUrlToSave = HolidaySyncManager.DEFAULT_SYNC_URL;
            }

            if (!HolidayRules.validSubscription(syncUrlToSave)) {
                String httpsError = mActivity.getString(R.string.sync_https_required);
                AccessibilityFeedback.showFieldError(mEtHolidaySyncUrl, httpsError);
                AccessibilityFeedback.showBannerError(mStatusBanner, httpsError);
                return;
            }
            mEtHolidaySyncUrl.setError(null);
            boolean langChanged = !selectedLang.equals(currentLang);

            int selectedVolumePos = mSpVolumeKeyAction.getSelectedItemPosition();
            RingingKeyPolicy.VolumeAction selectedVolumeAction =
                    selectedVolumePos >= 0 && selectedVolumePos < volumeActions.length
                            ? volumeActions[selectedVolumePos]
                            : RingingKeyPolicy.VolumeAction.SNOOZE;
            int selectedMathDifficulty =
                    mRgMathDifficulty.getCheckedRadioButtonId() == R.id.rb_math_medium
                            ? MathChallenge.DIFFICULTY_MEDIUM
                            : MathChallenge.DIFFICULTY_EASY;

            SharedPreferences.Editor editor = prefs.edit()
                    .putBoolean(KEY_ADVANCE_ENABLED, mSwAdvance.isChecked())
                    .putInt(KEY_ADVANCE_MINUTES, selectedAdvMinutes)
                    .putInt(CrescendoPolicy.KEY_CRESCENDO_SECONDS,
                            crescendoPresets[mSpCrescendoDefault.getSelectedItemPosition()])
                    .putInt(SnoozePolicy.KEY_MINUTES, intervals[mSpSnoozeMinutes.getSelectedItemPosition()])
                    .putInt(SnoozePolicy.KEY_LIMIT, limits[mSpSnoozeLimit.getSelectedItemPosition()])
                    .putInt(RingTimeoutPolicy.KEY_MINUTES, selectedRingTimeoutMinutes())
                    .putBoolean(KEY_POWER_DISMISS, mSwPowerDismiss.isChecked())
                    .putString(KEY_VOLUME_KEY_ACTION, selectedVolumeAction.toPreference())
                    .putBoolean(KEY_MATH_CHALLENGE_ENABLED, mSwMathChallenge.isChecked())
                    .putInt(KEY_MATH_CHALLENGE_DIFFICULTY, selectedMathDifficulty)
                    .putBoolean(KEY_DELETE_EXPIRED_ALARMS, mSwDeleteExpired.isChecked());
            for (int i = 0; i < NAP_SLOT_COUNT; i++) {
                editor.putInt(NAP_SLOT_VAL_KEYS[i], slotValues[i])
                        .putString(NAP_SLOT_UNIT_KEYS[i], slotUnits[i]);
            }
            editor.apply();
            if (HolidaySyncManager.saveSubscription(prefs, syncUrlToSave)) {
                HolidaySyncManager.checkAndSyncAuto(mActivity, mRulesUpdatedListener);
            }

            if (langChanged) {
                LocalizationManager.setLanguage(mActivity, selectedLang);
            }

            dismiss();

            if (mListener != null) {
                mListener.onSettingsSaved(langChanged);
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        mSyncState.observe(mSyncObserver);
        mBackupCoordinator.observe(mBackupObserver);
    }

    @Override
    protected void onStop() {
        mSyncState.remove(mSyncObserver);
        mBackupCoordinator.remove(mBackupObserver);
        dismissSyncErrorDialog();
        super.onStop();
    }

    @Override
    public void dismiss() {
        dismissSyncErrorDialog();
        super.dismiss();
    }

    @Override
    public Bundle onSaveInstanceState() {
        Bundle state = super.onSaveInstanceState();
        if (mRgLanguage != null) {
            state.putInt(STATE_LANGUAGE_ID, mRgLanguage.getCheckedRadioButtonId());
        }
        if (mSwAdvance != null) {
            state.putBoolean(STATE_ADVANCE_ENABLED, mSwAdvance.isChecked());
        }
        if (mRgAdvanceTime != null) {
            state.putInt(STATE_ADVANCE_TIME_ID, mRgAdvanceTime.getCheckedRadioButtonId());
        }
        if (mSwPowerDismiss != null) {
            state.putBoolean(STATE_POWER_DISMISS, mSwPowerDismiss.isChecked());
        }
        if (mSpVolumeKeyAction != null) {
            state.putInt(STATE_VOLUME_KEY_POS, mSpVolumeKeyAction.getSelectedItemPosition());
        }
        if (mSwMathChallenge != null) {
            state.putBoolean(STATE_MATH_CHALLENGE_ENABLED, mSwMathChallenge.isChecked());
        }
        if (mRgMathDifficulty != null) {
            state.putInt(STATE_MATH_DIFFICULTY_ID, mRgMathDifficulty.getCheckedRadioButtonId());
        }
        if (mSwDeleteExpired != null) {
            state.putBoolean(STATE_DELETE_EXPIRED, mSwDeleteExpired.isChecked());
        }
        if (mSpSnoozeMinutes != null) {
            state.putInt(STATE_SNOOZE_MINUTES_POS, mSpSnoozeMinutes.getSelectedItemPosition());
        }
        if (mSpSnoozeLimit != null) {
            state.putInt(STATE_SNOOZE_LIMIT_POS, mSpSnoozeLimit.getSelectedItemPosition());
        }
        if (mSpCrescendoDefault != null) {
            state.putInt(STATE_CRESCENDO_POS, mSpCrescendoDefault.getSelectedItemPosition());
        }
        if (mSpRingTimeout != null) {
            state.putInt(STATE_RING_TIMEOUT_POS, mSpRingTimeout.getSelectedItemPosition());
        }
        for (int i = 0; i < NAP_SLOT_COUNT; i++) {
            saveNapSlotState(state, mEtSlotVals[i], mSpSlotUnits[i], STATE_NAP_VAL_KEYS[i], STATE_NAP_UNIT_KEYS[i]);
        }
        if (mEtHolidaySyncUrl != null) {
            state.putString(STATE_HOLIDAY_SYNC_URL, mEtHolidaySyncUrl.getText().toString());
        }
        if (mSyncErrorDialog != null && mSyncErrorDialog.isShowing() && mSyncErrorMessage != null) {
            state.putString(STATE_SYNC_ERROR_MESSAGE, mSyncErrorMessage);
        }
        return state;
    }

    @Override
    public void onRestoreInstanceState(Bundle state) {
        super.onRestoreInstanceState(state);
        if (mRgLanguage != null && state.containsKey(STATE_LANGUAGE_ID)) {
            int langId = state.getInt(STATE_LANGUAGE_ID, View.NO_ID);
            if (langId != View.NO_ID) {
                mRgLanguage.check(langId);
            }
        }
        if (mSwAdvance != null && state.containsKey(STATE_ADVANCE_ENABLED)) {
            boolean enabled = state.getBoolean(STATE_ADVANCE_ENABLED, true);
            mSwAdvance.setChecked(enabled);
            if (mRgAdvanceTime != null) {
                mRgAdvanceTime.setVisibility(enabled ? View.VISIBLE : View.GONE);
            }
        }
        if (mRgAdvanceTime != null && state.containsKey(STATE_ADVANCE_TIME_ID)) {
            int advId = state.getInt(STATE_ADVANCE_TIME_ID, View.NO_ID);
            if (advId != View.NO_ID) {
                mRgAdvanceTime.check(advId);
            }
        }
        if (mSwPowerDismiss != null && state.containsKey(STATE_POWER_DISMISS)) {
            mSwPowerDismiss.setChecked(state.getBoolean(STATE_POWER_DISMISS, DEFAULT_POWER_DISMISS));
        }
        restoreSpinnerSelection(mSpVolumeKeyAction, state, STATE_VOLUME_KEY_POS);
        if (mSwMathChallenge != null && state.containsKey(STATE_MATH_CHALLENGE_ENABLED)) {
            boolean mathEnabled = state.getBoolean(
                    STATE_MATH_CHALLENGE_ENABLED, DEFAULT_MATH_CHALLENGE_ENABLED);
            mSwMathChallenge.setChecked(mathEnabled);
            if (mLayoutMathDifficulty != null) {
                mLayoutMathDifficulty.setVisibility(mathEnabled ? View.VISIBLE : View.GONE);
            }
        }
        if (mRgMathDifficulty != null && state.containsKey(STATE_MATH_DIFFICULTY_ID)) {
            int diffId = state.getInt(STATE_MATH_DIFFICULTY_ID, View.NO_ID);
            if (diffId != View.NO_ID) {
                mRgMathDifficulty.check(diffId);
            }
        }
        if (mSwDeleteExpired != null && state.containsKey(STATE_DELETE_EXPIRED)) {
            mSwDeleteExpired.setChecked(
                    state.getBoolean(STATE_DELETE_EXPIRED, DEFAULT_DELETE_EXPIRED_ALARMS));
        }
        restoreSpinnerSelection(mSpSnoozeMinutes, state, STATE_SNOOZE_MINUTES_POS);
        restoreSpinnerSelection(mSpSnoozeLimit, state, STATE_SNOOZE_LIMIT_POS);
        restoreSpinnerSelection(mSpCrescendoDefault, state, STATE_CRESCENDO_POS);
        restoreSpinnerSelection(mSpRingTimeout, state, STATE_RING_TIMEOUT_POS);
        for (int i = 0; i < NAP_SLOT_COUNT; i++) {
            restoreNapSlotState(state, mEtSlotVals[i], mSpSlotUnits[i], STATE_NAP_VAL_KEYS[i], STATE_NAP_UNIT_KEYS[i]);
        }
        if (mEtHolidaySyncUrl != null && state.containsKey(STATE_HOLIDAY_SYNC_URL)) {
            mEtHolidaySyncUrl.setText(state.getString(STATE_HOLIDAY_SYNC_URL, ""));
        }
        if (state.containsKey(STATE_SYNC_ERROR_MESSAGE)) {
            showSyncErrorDialog(state.getString(STATE_SYNC_ERROR_MESSAGE, ""));
        }
    }

    private void renderBackupState() {
        boolean busy = mBackupCoordinator.isInFlight();
        if (mBtnExportJson != null) {
            mBtnExportJson.setEnabled(!busy);
        }
        if (mBtnImportJson != null) {
            mBtnImportJson.setEnabled(!busy);
        }
    }

    private void renderSyncState() {
        if (mBtnSyncHolidaysNow == null) {
            return;
        }
        boolean syncing = mSyncState.isSyncing();
        mBtnSyncHolidaysNow.setEnabled(!syncing);
        mBtnSyncHolidaysNow.setText(mActivity.getString(
                syncing ? R.string.sync_in_progress : R.string.sync_now));
        if (syncing) {
            if (!mWasSyncing) {
                AccessibilityFeedback.showBannerStatus(mStatusBanner, R.string.sync_in_progress);
            }
            mWasSyncing = true;
            return;
        }
        boolean finishedSync = mWasSyncing;
        mWasSyncing = false;
        if (!isShowing() || mActivity.isFinishing() || mActivity.isDestroyed()) {
            return;
        }
        HolidaySyncState.Outcome outcome = mSyncState.consumeOutcome();
        if (outcome == null) {
            if (finishedSync) {
                AccessibilityFeedback.clearBanner(mStatusBanner);
            }
            return;
        }
        if (outcome.success) {
            if (mRulesUpdatedListener != null) {
                mRulesUpdatedListener.onHolidayRulesUpdated();
            }
            String successMsg = mActivity.getString(
                    R.string.sync_success,
                    outcome.holidayCount,
                    outcome.workdayCount);
            AccessibilityFeedback.showBannerStatus(mStatusBanner, successMsg);
        } else {
            AccessibilityFeedback.showBannerError(mStatusBanner, R.string.sync_failed_title);
            showSyncErrorDialog(outcome.errorMessage);
        }
    }

    private void showSyncErrorDialog(String errorMessage) {
        if (mActivity.isFinishing() || mActivity.isDestroyed()
                || (mSyncErrorDialog != null && mSyncErrorDialog.isShowing())) {
            return;
        }
        String safeMessage = errorMessage != null ? errorMessage : "";
        String errorBody = mActivity.getString(R.string.sync_failed_msg, safeMessage);
        AlertDialog dialog = new AlertDialog.Builder(mActivity)
                .setTitle(mActivity.getString(R.string.sync_failed_title))
                .setMessage(errorBody)
                .setPositiveButton(mActivity.getString(R.string.confirm), null)
                .show();
        mSyncErrorDialog = dialog;
        mSyncErrorMessage = safeMessage;
        dialog.setOnDismissListener(d -> {
            if (mSyncErrorDialog == d) {
                mSyncErrorDialog = null;
                mSyncErrorMessage = null;
            }
        });
    }

    private void dismissSyncErrorDialog() {
        if (mSyncErrorDialog != null) {
            AlertDialog dialog = mSyncErrorDialog;
            mSyncErrorDialog = null;
            mSyncErrorMessage = null;
            if (dialog.isShowing()) {
                dialog.dismiss();
            }
        }
    }

    private static void saveNapSlotState(
            Bundle state, EditText valField, Spinner unitSpinner, String valKey, String unitKey) {
        if (valField != null) {
            state.putString(valKey, valField.getText().toString());
        }
        if (unitSpinner != null) {
            state.putInt(unitKey, unitSpinner.getSelectedItemPosition());
        }
    }

    private static void restoreNapSlotState(
            Bundle state, EditText valField, Spinner unitSpinner, String valKey, String unitKey) {
        if (valField != null && state.containsKey(valKey)) {
            valField.setText(state.getString(valKey, ""));
        }
        restoreSpinnerSelection(unitSpinner, state, unitKey);
    }

    private static void restoreSpinnerSelection(Spinner spinner, Bundle state, String key) {
        if (spinner != null && state.containsKey(key)) {
            int pos = state.getInt(key, 0);
            if (pos >= 0 && pos < spinner.getCount()) {
                spinner.setSelection(pos);
            }
        }
    }

    private void populateSnooze(Spinner spinner, int[] values, boolean minutes, int selected) {
        String[] labels = new String[values.length];
        int index = 0;
        boolean found = false;
        int fallback = minutes ? SnoozePolicy.DEFAULT_MINUTES : SnoozePolicy.DEFAULT_LIMIT;
        for (int i = 0; i < values.length; i++) {
            int value = values[i];
            if (value == selected || (!found && value == fallback)) {
                index = i;
                found = value == selected;
            }
            if (minutes) {
                labels[i] = mActivity.getString(R.string.snooze_mins, value);
            } else if (value <= 1) {
                labels[i] = mActivity.getString(value < 0 ? R.string.snooze_unlimited
                        : value == 0 ? R.string.snooze_off : R.string.snooze_once);
            } else {
                labels[i] = mActivity.getString(R.string.snooze_times, value);
            }
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                mActivity, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(index);
    }

    private void populateCrescendo(Spinner spinner, int[] values, int selected) {
        int normalized = CrescendoPolicy.normalizeGlobalDefault(selected);
        String[] labels = new String[values.length];
        int index = 0;
        int bestDiff = Integer.MAX_VALUE;
        for (int i = 0; i < values.length; i++) {
            int value = values[i];
            int diff = Math.abs(value - normalized);
            if (diff < bestDiff) {
                bestDiff = diff;
                index = i;
            }
            labels[i] = value == CrescendoPolicy.OFF_SECONDS
                    ? mActivity.getString(R.string.crescendo_off)
                    : mActivity.getString(R.string.crescendo_seconds, value);
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                mActivity, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(index);
    }

    private void populateRingTimeout(int selectedMinutes) {
        mRingTimeoutOptions.clear();
        List<String> labels = new ArrayList<>();
        int index = 0;
        boolean found = false;
        for (int value : RingTimeoutPolicy.PRESET_MINUTES) {
            if (value == selectedMinutes || (!found && value == RingTimeoutPolicy.DEFAULT_MINUTES)) {
                index = mRingTimeoutOptions.size();
                found = value == selectedMinutes;
            }
            mRingTimeoutOptions.add(value);
            labels.add(mActivity.getString(R.string.snooze_mins, value));
        }
        if (!found) {
            index = mRingTimeoutOptions.size();
            mRingTimeoutOptions.add(selectedMinutes);
            labels.add(mActivity.getString(R.string.snooze_mins, selectedMinutes));
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                mActivity, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        mSpRingTimeout.setAdapter(adapter);
        mSpRingTimeout.setSelection(index);
    }

    private int selectedRingTimeoutMinutes() {
        if (mSpRingTimeout == null || mRingTimeoutOptions.isEmpty()) {
            return RingTimeoutPolicy.DEFAULT_MINUTES;
        }
        int pos = mSpRingTimeout.getSelectedItemPosition();
        return pos >= 0 && pos < mRingTimeoutOptions.size()
                ? mRingTimeoutOptions.get(pos) : RingTimeoutPolicy.DEFAULT_MINUTES;
    }
}
