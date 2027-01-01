package com.edom.alarm.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.R;
import com.edom.alarm.core.challenge.MathChallenge;
import com.edom.alarm.core.challenge.RingingKeyPolicy;
import com.edom.alarm.core.scheduler.AlarmAudioGate;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupDocument;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupFormatException;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.ImportMode;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import com.edom.alarm.core.scheduler.CrescendoPolicy;
import com.edom.alarm.core.scheduler.DirectBootStorage;
import com.edom.alarm.core.scheduler.RingTimeoutPolicy;
import com.edom.alarm.core.scheduler.SnoozePolicy;
import com.edom.alarm.ui.HolidaySyncCoordinator.SyncSnapshot;
import com.edom.alarm.ui.SettingsSnoozeBinding.OptionList;
import com.edom.alarm.ui.SettingsSnoozeBinding.SpinnerSelectionGuard;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Full-screen categorized settings screen with immediate auto-save.
 * Groups preferences into Alarm Behavior, General, and Advanced cards.
 */
public final class SettingsActivity extends Activity {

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

    public static final String EXTRA_LANGUAGE_CHANGED = "com.edom.alarm.EXTRA_LANGUAGE_CHANGED";
    public static final String EXTRA_ADVANCE_CHANGED = "com.edom.alarm.EXTRA_ADVANCE_CHANGED";
    public static final String EXTRA_BACKUP_RESTORED = "com.edom.alarm.EXTRA_BACKUP_RESTORED";

    private static final int REQUEST_CODE_EXPORT_BACKUP = 3001;
    private static final int REQUEST_CODE_IMPORT_BACKUP = 3002;

    private static final String STATE_INITIAL_LANGUAGE = "initial_language";
    private static final String STATE_ADVANCE_CHANGED = "advance_changed";
    private static final String STATE_BACKUP_RESTORED = "backup_restored";
    private static final String STATE_HOLIDAY_DIALOG_OPEN = "holiday_dialog_open";
    private static final String STATE_HOLIDAY_DIALOG_DRAFT = "holiday_dialog_draft";
    private static final String STATE_OBSERVED_TRANSFER_ID = "observed_transfer_id";

    private final SpinnerSelectionGuard mSnoozeMinutesGuard = new SpinnerSelectionGuard();
    private final SpinnerSelectionGuard mSnoozeLimitGuard = new SpinnerSelectionGuard();
    private final SpinnerSelectionGuard mCrescendoGuard = new SpinnerSelectionGuard();
    private final SpinnerSelectionGuard mRingTimeoutGuard = new SpinnerSelectionGuard();
    private final SpinnerSelectionGuard mVolumeKeyGuard = new SpinnerSelectionGuard();

    private AlarmApplication mApplication;
    private AlarmAudioGate mAudioGate;
    private BackupTransferCoordinator mBackupCoordinator;
    private HolidaySyncState mHolidaySyncState;
    private SharedPreferences mPrefs;

    private Switch mSwAdvance;
    private View mLayoutAdvanceWindow;
    private RadioGroup mRgAdvanceTime;
    private Spinner mSpSnoozeMinutes;
    private Spinner mSpSnoozeLimit;
    private Spinner mSpCrescendoDefault;
    private Spinner mSpRingTimeout;
    private Switch mSwPowerDismiss;
    private Spinner mSpVolumeKeyAction;
    private Switch mSwMathChallenge;
    private View mLayoutMathDifficulty;
    private RadioGroup mRgMathDifficulty;
    private Switch mSwDeleteExpired;
    private TextView mStatusBanner;
    private TextView mTvHolidaySyncSummary;
    private RadioGroup mRgLanguage;
    private RadioButton mRbLangSystem;
    private RadioButton mRbLangZh;
    private RadioButton mRbLangEn;
    private View mBtnExportJson;
    private View mBtnImportJson;

    private HolidaySyncDialog mHolidaySyncDialog;
    private Dialog mBackupDialog;
    private String mInitialLanguage;
    private long mObservedTransferId;
    private boolean mAdvanceChanged;
    private boolean mBackupRestored;
    private boolean mBindingViews;

    private final Runnable mRenderAlarm = () -> findViewById(R.id.settings_active_alarm)
            .setVisibility(mAudioGate.isRinging() ? View.VISIBLE : View.GONE);
    private final Runnable mRenderBackupState = this::renderBackupState;
    private final Runnable mRenderHolidaySyncRow = this::renderHolidaySyncRowSummary;

    static void openForResult(Activity activity, int requestCode) {
        activity.startActivityForResult(new Intent(activity, SettingsActivity.class), requestCode);
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LocalizationManager.wrapContext(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        mApplication = AlarmApplication.from(this);
        mAudioGate = mApplication.audioGate();
        mBackupCoordinator = mApplication.backupCoordinator();
        mHolidaySyncState = mApplication.holidaySync();
        mPrefs = DirectBootStorage.alarmPreferences(this);

        if (savedInstanceState != null) {
            mInitialLanguage = savedInstanceState.getString(
                    STATE_INITIAL_LANGUAGE, LocalizationManager.getLanguage(this));
            mAdvanceChanged = savedInstanceState.getBoolean(STATE_ADVANCE_CHANGED, false);
            mBackupRestored = savedInstanceState.getBoolean(STATE_BACKUP_RESTORED, false);
            mObservedTransferId = savedInstanceState.getLong(STATE_OBSERVED_TRANSFER_ID, 0L);
        } else {
            mInitialLanguage = LocalizationManager.getLanguage(this);
            if (!mBackupCoordinator.isInFlight()) {
                mBackupCoordinator.clearPendingOutcome();
                mBackupCoordinator.clearPendingConfirmation();
                mBackupCoordinator.clearPendingScheduleRetry();
            }
        }

        findViewById(R.id.settings_back).setOnClickListener(v -> finish());
        findViewById(R.id.settings_active_alarm)
                .setOnClickListener(v -> RingingActivity.openCurrent(this));

        // Alarm Behavior controls
        mSwAdvance = findViewById(R.id.sw_advance_notification);
        mLayoutAdvanceWindow = findViewById(R.id.layout_advance_window);
        mRgAdvanceTime = findViewById(R.id.rg_advance_time);
        mSpSnoozeMinutes = findViewById(R.id.sp_snooze_minutes);
        mSpSnoozeLimit = findViewById(R.id.sp_snooze_limit);
        mSpCrescendoDefault = findViewById(R.id.sp_crescendo_default);
        mSpRingTimeout = findViewById(R.id.sp_ring_timeout_minutes);
        mSpVolumeKeyAction = findViewById(R.id.sp_volume_key_action);
        mSpSnoozeMinutes.setSaveEnabled(false);
        mSpSnoozeLimit.setSaveEnabled(false);
        mSpCrescendoDefault.setSaveEnabled(false);
        mSpRingTimeout.setSaveEnabled(false);
        mSpVolumeKeyAction.setSaveEnabled(false);
        mSwPowerDismiss = findViewById(R.id.sw_power_button_dismiss);
        mSwMathChallenge = findViewById(R.id.sw_math_challenge);
        mLayoutMathDifficulty = findViewById(R.id.layout_math_difficulty);
        mRgMathDifficulty = findViewById(R.id.rg_math_difficulty);
        mSwDeleteExpired = findViewById(R.id.sw_delete_expired_alarms);
        mStatusBanner = findViewById(R.id.tv_status_banner);

        // General controls
        mRgLanguage = findViewById(R.id.rg_language);
        mRbLangSystem = findViewById(R.id.rb_lang_system);
        mRbLangZh = findViewById(R.id.rb_lang_zh);
        mRbLangEn = findViewById(R.id.rb_lang_en);
        TextView tvVersion = findViewById(R.id.tv_settings_version);
        String version = AppVersionUtils.getFormattedVersion(this);
        tvVersion.setText(version);
        View rowVersionUpdates = findViewById(R.id.row_version_updates);
        rowVersionUpdates.setContentDescription(getString(R.string.settings_version_entry, version));
        rowVersionUpdates.setOnClickListener(v -> AppUpdateActivity.open(this));
        AccessibilityHelper.applyButtonRole(
                rowVersionUpdates, getString(R.string.action_open_updates));

        // Advanced controls
        mTvHolidaySyncSummary = findViewById(R.id.tv_holiday_sync_summary);
        findViewById(R.id.row_holiday_sync).setOnClickListener(v -> openHolidaySyncDialog(null));
        mBtnExportJson = findViewById(R.id.btn_export_json);
        mBtnImportJson = findViewById(R.id.btn_import_json);
        mBtnExportJson.setOnClickListener(v -> startExportBackup());
        mBtnImportJson.setOnClickListener(v -> startImportBackup());
        updateBackupButtonsEnabled();
        findViewById(R.id.row_alarm_reliability)
                .setOnClickListener(v -> AlarmReliabilityActivity.open(this));
        bindConditionalOemOptimization();

        bindPreferences();
        attachAutoSaveListeners();
        updateResultIntent();

        if (savedInstanceState != null
                && savedInstanceState.getBoolean(STATE_HOLIDAY_DIALOG_OPEN, false)) {
            openHolidaySyncDialog(savedInstanceState.getBundle(STATE_HOLIDAY_DIALOG_DRAFT));
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        mBackupCoordinator.observe(mRenderBackupState);
        mHolidaySyncState.observe(mRenderHolidaySyncRow);
    }

    @Override
    protected void onResume() {
        super.onResume();
        mAudioGate.observe(mRenderAlarm);
        updateBackupButtonsEnabled();
        renderHolidaySyncRowSummary();
    }

    @Override
    protected void onRestoreInstanceState(Bundle savedInstanceState) {
        mBindingViews = true;
        try {
            super.onRestoreInstanceState(savedInstanceState);
        } finally {
            mBindingViews = false;
        }
    }

    @Override
    protected void onPause() {
        mAudioGate.remove(mRenderAlarm);
        super.onPause();
    }

    @Override
    protected void onStop() {
        mHolidaySyncState.remove(mRenderHolidaySyncRow);
        mBackupCoordinator.remove(mRenderBackupState);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (mHolidaySyncDialog != null) {
            HolidaySyncDialog dialog = mHolidaySyncDialog;
            mHolidaySyncDialog = null;
            if (dialog.isShowing()) {
                dialog.dismiss();
            }
        }
        dismissBackupDialog();
        super.onDestroy();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_INITIAL_LANGUAGE, mInitialLanguage);
        outState.putBoolean(STATE_ADVANCE_CHANGED, mAdvanceChanged);
        outState.putBoolean(STATE_BACKUP_RESTORED, mBackupRestored);
        long transferId = mBackupCoordinator.isInFlight()
                ? mBackupCoordinator.activeTransferId()
                : mObservedTransferId;
        outState.putLong(STATE_OBSERVED_TRANSFER_ID, transferId);
        if (mHolidaySyncDialog != null && mHolidaySyncDialog.isShowing()) {
            outState.putBoolean(STATE_HOLIDAY_DIALOG_OPEN, true);
            outState.putBundle(STATE_HOLIDAY_DIALOG_DRAFT, mHolidaySyncDialog.onSaveInstanceState());
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_CODE_EXPORT_BACKUP && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            handleExportBackupResult(data.getData());
        } else if (requestCode == REQUEST_CODE_IMPORT_BACKUP && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            handleImportBackupResult(data.getData());
        }
    }

    private void bindPreferences() {
        mBindingViews = true;
        try {
            boolean advEnabled = mPrefs.getBoolean(KEY_ADVANCE_ENABLED, true);
            mSwAdvance.setChecked(advEnabled);
            mLayoutAdvanceWindow.setVisibility(advEnabled ? View.VISIBLE : View.GONE);

            int advMinutes = mPrefs.getInt(KEY_ADVANCE_MINUTES, 30);
            if (advMinutes == 15) {
                mRgAdvanceTime.check(R.id.rb_adv_15);
            } else if (advMinutes == 45) {
                mRgAdvanceTime.check(R.id.rb_adv_45);
            } else if (advMinutes == 60) {
                mRgAdvanceTime.check(R.id.rb_adv_60);
            } else {
                mRgAdvanceTime.check(R.id.rb_adv_30);
            }

            populateSnooze(
                    mSpSnoozeMinutes,
                    mSnoozeMinutesGuard,
                    SettingsSnoozeBinding.buildIntervalOptions(
                            mPrefs.getInt(SnoozePolicy.KEY_MINUTES, SnoozePolicy.DEFAULT_MINUTES)),
                    true);
            populateSnooze(
                    mSpSnoozeLimit,
                    mSnoozeLimitGuard,
                    SettingsSnoozeBinding.buildLimitOptions(
                            mPrefs.getInt(SnoozePolicy.KEY_LIMIT, SnoozePolicy.DEFAULT_LIMIT)),
                    false);
            populateCrescendo(
                    mSpCrescendoDefault,
                    mCrescendoGuard,
                    SettingsSnoozeBinding.buildCrescendoOptions(
                            mPrefs.getInt(
                                    CrescendoPolicy.KEY_CRESCENDO_SECONDS,
                                    CrescendoPolicy.DEFAULT_SECONDS)));
            populateSnooze(
                    mSpRingTimeout,
                    mRingTimeoutGuard,
                    SettingsSnoozeBinding.buildRingTimeoutOptions(RingTimeoutPolicy.minutes(this)),
                    true);

            mSwPowerDismiss.setChecked(
                    mPrefs.getBoolean(KEY_POWER_DISMISS, DEFAULT_POWER_DISMISS));
            populateVolumeKeyAction(
                    mSpVolumeKeyAction,
                    mVolumeKeyGuard,
                    SettingsSnoozeBinding.buildVolumeKeyOptions(readVolumeKeyAction()));
            boolean mathEnabled = mPrefs.getBoolean(
                    KEY_MATH_CHALLENGE_ENABLED, DEFAULT_MATH_CHALLENGE_ENABLED);
            mSwMathChallenge.setChecked(mathEnabled);
            mLayoutMathDifficulty.setVisibility(mathEnabled ? View.VISIBLE : View.GONE);
            int mathDifficulty = MathChallenge.normalizeDifficulty(
                    mPrefs.getInt(
                            KEY_MATH_CHALLENGE_DIFFICULTY, DEFAULT_MATH_CHALLENGE_DIFFICULTY));
            if (mathDifficulty == MathChallenge.DIFFICULTY_MEDIUM) {
                mRgMathDifficulty.check(R.id.rb_math_medium);
            } else {
                mRgMathDifficulty.check(R.id.rb_math_easy);
            }
            mSwDeleteExpired.setChecked(
                    mPrefs.getBoolean(KEY_DELETE_EXPIRED_ALARMS, DEFAULT_DELETE_EXPIRED_ALARMS));

            String currentLang = LocalizationManager.getLanguage(this);
            if (LocalizationManager.LANG_ZH.equals(currentLang)) {
                mRbLangZh.setChecked(true);
            } else if (LocalizationManager.LANG_EN.equals(currentLang)) {
                mRbLangEn.setChecked(true);
            } else {
                mRbLangSystem.setChecked(true);
            }
        } finally {
            mBindingViews = false;
        }
    }

    private void attachAutoSaveListeners() {
        mSwAdvance.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (mBindingViews) {
                return;
            }
            mLayoutAdvanceWindow.setVisibility(isChecked ? View.VISIBLE : View.GONE);
            mPrefs.edit().putBoolean(KEY_ADVANCE_ENABLED, isChecked).apply();
            onAdvanceNotificationPreferenceChanged();
        });

        mRgAdvanceTime.setOnCheckedChangeListener((group, checkedId) -> {
            if (mBindingViews) {
                return;
            }
            int selectedMinutes = 30;
            if (checkedId == R.id.rb_adv_15) {
                selectedMinutes = 15;
            } else if (checkedId == R.id.rb_adv_45) {
                selectedMinutes = 45;
            } else if (checkedId == R.id.rb_adv_60) {
                selectedMinutes = 60;
            }
            int currentMinutes = mPrefs.getInt(KEY_ADVANCE_MINUTES, 30);
            if (selectedMinutes != currentMinutes) {
                mPrefs.edit().putInt(KEY_ADVANCE_MINUTES, selectedMinutes).apply();
                onAdvanceNotificationPreferenceChanged();
            }
        });

        attachSpinnerUserInteractionTracker(mSpSnoozeMinutes, mSnoozeMinutesGuard);
        mSpSnoozeMinutes.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                Integer selected = mSnoozeMinutesGuard.onItemSelected(position, mBindingViews);
                if (selected != null
                        && selected != mPrefs.getInt(SnoozePolicy.KEY_MINUTES, SnoozePolicy.DEFAULT_MINUTES)) {
                    mPrefs.edit().putInt(SnoozePolicy.KEY_MINUTES, selected).apply();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        attachSpinnerUserInteractionTracker(mSpSnoozeLimit, mSnoozeLimitGuard);
        mSpSnoozeLimit.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                Integer selected = mSnoozeLimitGuard.onItemSelected(position, mBindingViews);
                if (selected != null
                        && selected != mPrefs.getInt(SnoozePolicy.KEY_LIMIT, SnoozePolicy.DEFAULT_LIMIT)) {
                    mPrefs.edit().putInt(SnoozePolicy.KEY_LIMIT, selected).apply();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        attachSpinnerUserInteractionTracker(mSpCrescendoDefault, mCrescendoGuard);
        mSpCrescendoDefault.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                Integer selected = mCrescendoGuard.onItemSelected(position, mBindingViews);
                if (selected != null
                        && selected != mPrefs.getInt(
                                CrescendoPolicy.KEY_CRESCENDO_SECONDS,
                                CrescendoPolicy.DEFAULT_SECONDS)) {
                    mPrefs.edit().putInt(CrescendoPolicy.KEY_CRESCENDO_SECONDS, selected).apply();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        attachSpinnerUserInteractionTracker(mSpRingTimeout, mRingTimeoutGuard);
        mSpRingTimeout.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                Integer selected = mRingTimeoutGuard.onItemSelected(position, mBindingViews);
                if (selected != null
                        && selected != mPrefs.getInt(
                                RingTimeoutPolicy.KEY_MINUTES,
                                RingTimeoutPolicy.DEFAULT_MINUTES)) {
                    mPrefs.edit().putInt(RingTimeoutPolicy.KEY_MINUTES, selected).apply();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        mSwPowerDismiss.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (mBindingViews) {
                return;
            }
            mPrefs.edit().putBoolean(KEY_POWER_DISMISS, isChecked).apply();
        });

        attachSpinnerUserInteractionTracker(mSpVolumeKeyAction, mVolumeKeyGuard);
        mSpVolumeKeyAction.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                Integer selected = mVolumeKeyGuard.onItemSelected(position, mBindingViews);
                if (selected != null) {
                    String actionPref = SettingsSnoozeBinding.volumeActionAt(selected).toPreference();
                    if (!actionPref.equals(readVolumeKeyAction().toPreference())) {
                        mPrefs.edit().putString(KEY_VOLUME_KEY_ACTION, actionPref).apply();
                    }
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        mSwMathChallenge.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (mBindingViews) {
                return;
            }
            mLayoutMathDifficulty.setVisibility(isChecked ? View.VISIBLE : View.GONE);
            mPrefs.edit().putBoolean(KEY_MATH_CHALLENGE_ENABLED, isChecked).apply();
        });

        mRgMathDifficulty.setOnCheckedChangeListener((group, checkedId) -> {
            if (mBindingViews) {
                return;
            }
            int selectedDifficulty = checkedId == R.id.rb_math_medium
                    ? MathChallenge.DIFFICULTY_MEDIUM
                    : MathChallenge.DIFFICULTY_EASY;
            int currentDifficulty = MathChallenge.normalizeDifficulty(
                    mPrefs.getInt(
                            KEY_MATH_CHALLENGE_DIFFICULTY, DEFAULT_MATH_CHALLENGE_DIFFICULTY));
            if (selectedDifficulty != currentDifficulty) {
                mPrefs.edit().putInt(KEY_MATH_CHALLENGE_DIFFICULTY, selectedDifficulty).apply();
            }
        });

        mSwDeleteExpired.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (mBindingViews) {
                return;
            }
            mPrefs.edit().putBoolean(KEY_DELETE_EXPIRED_ALARMS, isChecked).apply();
        });

        mRgLanguage.setOnCheckedChangeListener((group, checkedId) -> {
            if (mBindingViews) {
                return;
            }
            String selectedLang = LocalizationManager.LANG_SYSTEM;
            if (checkedId == R.id.rb_lang_zh) {
                selectedLang = LocalizationManager.LANG_ZH;
            } else if (checkedId == R.id.rb_lang_en) {
                selectedLang = LocalizationManager.LANG_EN;
            }
            String currentLang = LocalizationManager.getLanguage(this);
            if (!selectedLang.equals(currentLang)) {
                LocalizationManager.setLanguage(this, selectedLang);
                updateResultIntent();
                recreate();
            }
        });
    }

    private void onAdvanceNotificationPreferenceChanged() {
        mAdvanceChanged = true;
        mApplication.reconciler().rescheduleAdvanceNotifications();
        updateResultIntent();
    }

    private void updateResultIntent() {
        String currentLang = LocalizationManager.getLanguage(this);
        boolean languageChanged = !currentLang.equals(mInitialLanguage);
        Intent result = new Intent()
                .putExtra(EXTRA_LANGUAGE_CHANGED, languageChanged)
                .putExtra(EXTRA_ADVANCE_CHANGED, mAdvanceChanged)
                .putExtra(EXTRA_BACKUP_RESTORED, mBackupRestored);
        setResult(RESULT_OK, result);
    }

    private void bindConditionalOemOptimization() {
        View layoutOem = findViewById(R.id.layout_oem_settings);
        View rowOem = findViewById(R.id.row_oem_optimization);
        TextView tvTitle = findViewById(R.id.tv_oem_settings_title);
        TextView tvSubtitle = findViewById(R.id.tv_oem_settings_subtitle);

        if (OemPermissionHelper.isVivoOrIqoo()) {
            layoutOem.setVisibility(View.VISIBLE);
            tvTitle.setText(R.string.oem_settings_title);
            tvSubtitle.setText(R.string.oem_settings_btn);
            rowOem.setOnClickListener(v -> OemPermissionHelper.openOriginOsBackgroundSettings(this));
        } else if (OemPermissionHelper.isSamsung()) {
            layoutOem.setVisibility(View.VISIBLE);
            tvTitle.setText(R.string.oem_settings_samsung_title);
            tvSubtitle.setText(R.string.oem_settings_samsung_btn);
            rowOem.setOnClickListener(v -> OemPermissionHelper.openSamsungBackgroundSettings(this));
        } else {
            layoutOem.setVisibility(View.GONE);
        }
    }

    private void openHolidaySyncDialog(Bundle draft) {
        if (mHolidaySyncDialog != null && mHolidaySyncDialog.isShowing()) {
            return;
        }
        HolidaySyncDialog dialog = new HolidaySyncDialog(this);
        mHolidaySyncDialog = dialog;
        dialog.setOwnerActivity(this);
        dialog.setOnDismissListener(d -> {
            if (mHolidaySyncDialog == d) {
                mHolidaySyncDialog = null;
            }
            renderHolidaySyncRowSummary();
        });
        dialog.show();
        if (draft != null) {
            dialog.onRestoreInstanceState(draft);
        }
    }

    private void renderHolidaySyncRowSummary() {
        if (mTvHolidaySyncSummary == null) {
            return;
        }
        SyncSnapshot snapshot = HolidaySyncManager.getSyncSnapshot(this);
        String yearRange = snapshot.yearRangeText();
        if (yearRange.isEmpty()) {
            mTvHolidaySyncSummary.setText(R.string.holiday_sync_coverage_empty);
            return;
        }
        if (snapshot.hasFailure()) {
            mTvHolidaySyncSummary.setText(
                    getString(R.string.calendar_rules_footer_failed, yearRange));
            return;
        }
        String coverage = getString(
                R.string.holiday_sync_coverage_counts,
                yearRange,
                snapshot.holidayCount,
                snapshot.workdayCount);
        String syncDetail = snapshot.hasSynced()
                ? getString(
                        R.string.holiday_sync_last_synced,
                        formatSyncTimestamp(this, snapshot.lastSyncTimeMs))
                : getString(R.string.holiday_sync_never_synced);
        mTvHolidaySyncSummary.setText(coverage + "\n" + syncDetail);
    }

    static String formatSyncTimestamp(Context context, long timestampMs) {
        Locale locale = LocalizationManager.getTargetLocale(context);
        SimpleDateFormat sdf = "zh".equals(locale.getLanguage())
                ? new SimpleDateFormat("M月d日 HH:mm", locale)
                : new SimpleDateFormat("MMM d, HH:mm", locale);
        return sdf.format(new Date(timestampMs));
    }

    private static final class BackupImportReadOutcome {
        final BackupDocument document;
        final List<StoredAlarm> existingSnapshot;

        BackupImportReadOutcome(BackupDocument document, List<StoredAlarm> existingSnapshot) {
            this.document = document;
            this.existingSnapshot = existingSnapshot;
        }
    }

    private static final class BackupImportApplyOutcome {
        final BackupDocument document;
        final AlarmBackupStorage.ImportResult result;
        final BackupTransferCoordinator.ReconcileOutcome reconcileOutcome;

        BackupImportApplyOutcome(
                BackupDocument document,
                AlarmBackupStorage.ImportResult result,
                BackupTransferCoordinator.ReconcileOutcome reconcileOutcome) {
            this.document = document;
            this.result = result;
            this.reconcileOutcome = reconcileOutcome;
        }
    }

    private static final class BackupScheduleRetryOutcome {
        final BackupTransferCoordinator.PendingScheduleRetry context;
        final BackupTransferCoordinator.ReconcileOutcome reconcileOutcome;

        BackupScheduleRetryOutcome(
                BackupTransferCoordinator.PendingScheduleRetry context,
                BackupTransferCoordinator.ReconcileOutcome reconcileOutcome) {
            this.context = context;
            this.reconcileOutcome = reconcileOutcome;
        }
    }

    private boolean isUiActive() {
        return !isFinishing() && !isDestroyed();
    }

    private void startExportBackup() {
        if (mBackupCoordinator.isInFlight()) {
            return;
        }
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        intent.putExtra(Intent.EXTRA_TITLE, AlarmBackupStorage.suggestedFileName());
        try {
            startActivityForResult(intent, REQUEST_CODE_EXPORT_BACKUP);
        } catch (ActivityNotFoundException unavailable) {
            AccessibilityFeedback.showBannerError(mStatusBanner, R.string.backup_picker_unavailable);
        }
    }

    private void startImportBackup() {
        if (mBackupCoordinator.isInFlight()) {
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES,
                new String[]{"application/json", "text/plain", "application/octet-stream"});
        try {
            startActivityForResult(intent, REQUEST_CODE_IMPORT_BACKUP);
        } catch (ActivityNotFoundException unavailable) {
            AccessibilityFeedback.showBannerError(mStatusBanner, R.string.backup_picker_unavailable);
        }
    }

    private void handleExportBackupResult(Uri destinationUri) {
        Context appContext = getApplicationContext();
        boolean started = mBackupCoordinator.startExport(
                () -> {
                    String json = AlarmBackupStorage.exportJson(appContext, mApplication.alarmStore());
                    AlarmBackupStorage.writeUtf8(appContext, destinationUri, json);
                },
                this::isUiActive,
                exported -> {
                    mObservedTransferId = 0L;
                    handleExportBackupCompleted(exported);
                });
        if (started) {
            mObservedTransferId = mBackupCoordinator.activeTransferId();
        }
    }

    private void handleExportBackupCompleted(boolean exported) {
        if (!isUiActive()) {
            return;
        }
        if (exported) {
            AccessibilityFeedback.showBannerStatus(mStatusBanner, R.string.backup_export_success);
        } else {
            AccessibilityFeedback.showBannerError(mStatusBanner, R.string.backup_export_failed);
        }
    }

    private void handleImportBackupResult(Uri sourceUri) {
        Context appContext = getApplicationContext();
        boolean started = mBackupCoordinator.startImportRead(
                () -> {
                    BackupDocument document = AlarmBackupStorage.readAndValidate(appContext, sourceUri);
                    List<StoredAlarm> existingSnapshot = mApplication.alarmStore().loadAll();
                    return new BackupImportReadOutcome(document, existingSnapshot);
                },
                this::isUiActive,
                new BackupTransferCoordinator.ImportReadCallback<BackupImportReadOutcome>() {
                    @Override
                    public void onSuccess(BackupImportReadOutcome outcome) {
                        mObservedTransferId = 0L;
                        handleImportReadSuccess(outcome);
                    }

                    @Override
                    public void onError(Exception error) {
                        mObservedTransferId = 0L;
                        handleImportReadError(error);
                    }
                });
        if (started) {
            mObservedTransferId = mBackupCoordinator.activeTransferId();
        }
    }

    private void handleImportReadSuccess(BackupImportReadOutcome outcome) {
        if (!isUiActive() || outcome == null || outcome.document == null) {
            return;
        }
        if (!outcome.existingSnapshot.isEmpty()) {
            mBackupCoordinator.setPendingConfirmation(
                    new BackupTransferCoordinator.PendingImportConfirmation(
                            outcome.document, outcome.existingSnapshot, false));
            renderPendingBackupDialog();
        } else {
            applyBackupImport(outcome.document, ImportMode.REPLACE, outcome.existingSnapshot);
        }
    }

    private void handleImportReadError(Exception error) {
        int errorRes;
        if (error instanceof BackupFormatException) {
            BackupFormatException invalid = (BackupFormatException) error;
            if (invalid.reason == BackupFormatException.Reason.UNSUPPORTED_VERSION) {
                errorRes = R.string.backup_import_unsupported_version;
            } else if (invalid.reason == BackupFormatException.Reason.PAYLOAD_TOO_LARGE) {
                errorRes = R.string.backup_import_too_large;
            } else {
                errorRes = R.string.backup_import_invalid_json;
            }
        } else {
            errorRes = R.string.backup_import_read_failed;
        }
        showImportError(errorRes);
    }

    private void showPendingConfirmationDialog(
            BackupTransferCoordinator.PendingImportConfirmation pending) {
        if (!isUiActive() || pending == null) {
            return;
        }
        dismissBackupDialog();
        int messageRes = pending.concurrentChangeDetected
                ? R.string.backup_import_conflict_message
                : R.string.backup_import_mode_message;
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.backup_import_mode_title)
                .setMessage(getString(messageRes, pending.document.alarms.size()))
                .setPositiveButton(R.string.backup_import_merge, (d, which) -> {
                    mBackupCoordinator.clearPendingConfirmation();
                    applyBackupImport(
                            pending.document, ImportMode.MERGE, pending.expectedExisting);
                })
                .setNegativeButton(R.string.backup_import_replace, (d, which) -> {
                    mBackupCoordinator.clearPendingConfirmation();
                    applyBackupImport(
                            pending.document, ImportMode.REPLACE, pending.expectedExisting);
                })
                .setNeutralButton(
                        R.string.cancel, (d, which) -> mBackupCoordinator.clearPendingConfirmation())
                .setOnCancelListener(d -> mBackupCoordinator.clearPendingConfirmation())
                .create();
        showBackupDialog(dialog);
    }

    private void showPendingScheduleRetryDialog(
            BackupTransferCoordinator.PendingScheduleRetry pending) {
        if (!isUiActive() || pending == null) {
            return;
        }
        dismissBackupDialog();
        AlarmConfirmDialog dialog = new AlarmConfirmDialog.Builder(this)
                .setTitle(R.string.backup_import_schedule_incomplete_title)
                .setMessage(buildScheduleIncompleteMessage(pending))
                .setPositiveButton(R.string.backup_import_retry_schedule, () -> {
                    mBackupCoordinator.clearPendingScheduleRetry();
                    retryBackupScheduling(pending);
                })
                .setNegativeButton(
                        R.string.cancel, () -> mBackupCoordinator.clearPendingScheduleRetry())
                .create();
        dialog.setOnCancelListener(d -> mBackupCoordinator.clearPendingScheduleRetry());
        showBackupDialog(dialog);
    }

    private String buildScheduleIncompleteMessage(
            BackupTransferCoordinator.PendingScheduleRetry pending) {
        String message = getString(
                R.string.backup_import_schedule_incomplete_message, pending.importedAlarmCount);
        if (pending.ringtoneFallbackCount > 0) {
            message = message + "\n" + getString(
                    R.string.backup_import_ringtone_fallback, pending.ringtoneFallbackCount);
        }
        return message;
    }

    private void applyBackupImport(
            BackupDocument document, ImportMode mode, List<StoredAlarm> expectedExisting) {
        Context appContext = getApplicationContext();
        boolean started = mBackupCoordinator.startImportApply(
                () -> {
                    AlarmBackupStorage.ImportResult importResult = AlarmBackupStorage.applyImport(
                            appContext,
                            mApplication.alarmStore(),
                            mApplication.registrationGateway(),
                            document,
                            mode,
                            expectedExisting);
                    if (importResult.conflictDetected) {
                        return new BackupImportApplyOutcome(document, importResult, null);
                    }
                    BackupTransferCoordinator.ReconcileOutcome reconcileOutcome =
                            BackupTransferCoordinator.runPostCommitReconcile(
                                    () -> mApplication.reconciler()
                                            .reconcile(ReconcileReason.BACKUP_RESTORED),
                                    () -> mApplication.ringtoneUriPermissionManager()
                                            .pruneUnreferencedPermissions(
                                                    mApplication.alarmStore().loadAll()));
                    return new BackupImportApplyOutcome(document, importResult, reconcileOutcome);
                },
                this::isUiActive,
                new BackupTransferCoordinator.ImportApplyCallback<BackupImportApplyOutcome>() {
                    @Override
                    public void onSuccess(BackupImportApplyOutcome outcome) {
                        mObservedTransferId = 0L;
                        handleImportApplySuccess(outcome);
                    }

                    @Override
                    public void onError(RuntimeException error) {
                        mObservedTransferId = 0L;
                        showImportError(R.string.backup_import_apply_failed);
                    }
                });
        if (started) {
            mObservedTransferId = mBackupCoordinator.activeTransferId();
        }
    }

    private void retryBackupScheduling(BackupTransferCoordinator.PendingScheduleRetry context) {
        boolean started = mBackupCoordinator.startScheduleRetry(
                () -> {
                    BackupTransferCoordinator.ReconcileOutcome reconcileOutcome =
                            BackupTransferCoordinator.runPostCommitReconcile(
                                    () -> mApplication.reconciler()
                                            .reconcile(ReconcileReason.BACKUP_RESTORED),
                                    () -> mApplication.ringtoneUriPermissionManager()
                                            .pruneUnreferencedPermissions(
                                                    mApplication.alarmStore().loadAll()));
                    return new BackupScheduleRetryOutcome(context, reconcileOutcome);
                },
                this::isUiActive,
                new BackupTransferCoordinator.ImportApplyCallback<BackupScheduleRetryOutcome>() {
                    @Override
                    public void onSuccess(BackupScheduleRetryOutcome outcome) {
                        mObservedTransferId = 0L;
                        handleScheduleRetrySuccess(outcome);
                    }

                    @Override
                    public void onError(RuntimeException error) {
                        mObservedTransferId = 0L;
                        handleScheduleRetryFailure(context);
                    }
                });
        if (started) {
            mObservedTransferId = mBackupCoordinator.activeTransferId();
        }
    }

    private void handleImportApplySuccess(BackupImportApplyOutcome outcome) {
        if (!isUiActive() || outcome == null || outcome.result == null) {
            return;
        }
        AlarmBackupStorage.ImportResult result = outcome.result;
        if (result.conflictDetected) {
            mBackupCoordinator.setPendingConfirmation(
                    new BackupTransferCoordinator.PendingImportConfirmation(
                            outcome.document, result.latestExistingAlarms, true));
            renderPendingBackupDialog();
            return;
        }
        if (result.holidayUrlChanged) {
            HolidaySyncManager.checkAndSyncAuto(
                    this,
                    () -> mApplication.reconciler()
                            .reconcile(ReconcileReason.HOLIDAY_RULES_CHANGED));
        }
        mBackupRestored = true;
        mAdvanceChanged = true;
        updateResultIntent();
        boolean scheduleComplete =
                outcome.reconcileOutcome != null && outcome.reconcileOutcome.complete;
        if (scheduleComplete) {
            mBackupCoordinator.clearPendingScheduleRetry();
            String message = getString(R.string.backup_import_success, result.importedAlarmCount);
            if (result.ringtoneFallbackCount > 0) {
                message = message + "\n" + getString(
                        R.string.backup_import_ringtone_fallback, result.ringtoneFallbackCount);
            }
            AccessibilityFeedback.showBannerStatus(mStatusBanner, message);
            if (result.languageChanged) {
                recreate();
                return;
            }
            bindPreferences();
            return;
        }

        int failedAlarmCount =
                outcome.reconcileOutcome != null ? outcome.reconcileOutcome.failedAlarmCount : 0;
        BackupTransferCoordinator.PendingScheduleRetry retry =
                new BackupTransferCoordinator.PendingScheduleRetry(
                        result.importedAlarmCount, result.ringtoneFallbackCount, failedAlarmCount);
        mBackupCoordinator.setPendingScheduleRetry(retry);
        AccessibilityFeedback.showBannerError(
                mStatusBanner, buildScheduleIncompleteMessage(retry));
        if (result.languageChanged) {
            recreate();
            return;
        }
        bindPreferences();
        renderPendingBackupDialog();
    }

    private void handleScheduleRetrySuccess(BackupScheduleRetryOutcome outcome) {
        if (!isUiActive() || outcome == null) {
            return;
        }
        if (outcome.reconcileOutcome != null && outcome.reconcileOutcome.complete) {
            mBackupCoordinator.clearPendingScheduleRetry();
            AccessibilityFeedback.showBannerStatus(
                    mStatusBanner, R.string.backup_import_schedule_retry_success);
            return;
        }
        int failedAlarmCount =
                outcome.reconcileOutcome != null ? outcome.reconcileOutcome.failedAlarmCount : 0;
        BackupTransferCoordinator.PendingScheduleRetry nextRetry =
                new BackupTransferCoordinator.PendingScheduleRetry(
                        outcome.context.importedAlarmCount,
                        outcome.context.ringtoneFallbackCount,
                        failedAlarmCount);
        handleScheduleRetryFailure(nextRetry);
    }

    private void handleScheduleRetryFailure(
            BackupTransferCoordinator.PendingScheduleRetry retry) {
        if (!isUiActive() || retry == null) {
            return;
        }
        mBackupCoordinator.setPendingScheduleRetry(retry);
        AccessibilityFeedback.showBannerError(
                mStatusBanner, buildScheduleIncompleteMessage(retry));
        renderPendingBackupDialog();
    }

    private void renderBackupState() {
        boolean inFlight = mBackupCoordinator.isInFlight();
        if (inFlight) {
            long activeId = mBackupCoordinator.activeTransferId();
            if (activeId > 0L) {
                mObservedTransferId = activeId;
            }
        }
        updateBackupButtonsEnabled();
        if (inFlight || !isUiActive()) {
            return;
        }
        if (mObservedTransferId > 0L) {
            BackupTransferCoordinator.PendingOutcome outcome =
                    mBackupCoordinator.consumePendingOutcome(mObservedTransferId);
            if (outcome != null) {
                mObservedTransferId = 0L;
                handlePendingBackupOutcome(outcome);
            }
        }
        renderPendingBackupDialog();
    }

    private void renderPendingBackupDialog() {
        if (!isUiActive() || mBackupCoordinator.isInFlight()) {
            return;
        }
        if (mBackupDialog != null && mBackupDialog.isShowing()) {
            return;
        }
        BackupTransferCoordinator.PendingImportConfirmation pendingConfirmation =
                mBackupCoordinator.pendingConfirmation();
        if (pendingConfirmation != null) {
            showPendingConfirmationDialog(pendingConfirmation);
            return;
        }
        BackupTransferCoordinator.PendingScheduleRetry pendingScheduleRetry =
                mBackupCoordinator.pendingScheduleRetry();
        if (pendingScheduleRetry != null) {
            showPendingScheduleRetryDialog(pendingScheduleRetry);
        }
    }

    private void handlePendingBackupOutcome(BackupTransferCoordinator.PendingOutcome outcome) {
        if (outcome.kind == BackupTransferCoordinator.TransferKind.EXPORT) {
            handleExportBackupCompleted(outcome.exportSuccess);
        } else if (outcome.kind == BackupTransferCoordinator.TransferKind.IMPORT_READ) {
            if (outcome.error != null) {
                handleImportReadError(outcome.error);
            } else if (outcome.result instanceof BackupImportReadOutcome) {
                handleImportReadSuccess((BackupImportReadOutcome) outcome.result);
            }
        } else if (outcome.kind == BackupTransferCoordinator.TransferKind.IMPORT_APPLY) {
            if (outcome.error != null) {
                showImportError(R.string.backup_import_apply_failed);
            } else if (outcome.result instanceof BackupImportApplyOutcome) {
                handleImportApplySuccess((BackupImportApplyOutcome) outcome.result);
            }
        } else if (outcome.kind == BackupTransferCoordinator.TransferKind.SCHEDULE_RETRY) {
            if (outcome.result instanceof BackupScheduleRetryOutcome) {
                handleScheduleRetrySuccess((BackupScheduleRetryOutcome) outcome.result);
            }
        }
    }

    private void updateBackupButtonsEnabled() {
        boolean enabled = mBackupCoordinator == null || !mBackupCoordinator.isInFlight();
        if (mBtnExportJson != null) {
            mBtnExportJson.setEnabled(enabled);
        }
        if (mBtnImportJson != null) {
            mBtnImportJson.setEnabled(enabled);
        }
    }

    private void showImportError(int messageRes) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        dismissBackupDialog();
        AlarmConfirmDialog dialog = new AlarmConfirmDialog.Builder(this)
                .setTitle(R.string.backup_import_failed_title)
                .setMessage(messageRes)
                .setPositiveButton(R.string.confirm, null)
                .create();
        showBackupDialog(dialog);
    }

    private void showBackupDialog(Dialog dialog) {
        mBackupDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (mBackupDialog == d) {
                mBackupDialog = null;
            }
        });
        dialog.show();
    }

    private void dismissBackupDialog() {
        if (mBackupDialog != null) {
            Dialog dialog = mBackupDialog;
            mBackupDialog = null;
            if (dialog.isShowing()) {
                dialog.dismiss();
            }
        }
    }

    private void attachSpinnerUserInteractionTracker(
            Spinner spinner, SpinnerSelectionGuard guard) {
        spinner.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_DOWN) {
                guard.onUserInteraction();
            }
            return false;
        });
        spinner.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                            || keyCode == KeyEvent.KEYCODE_ENTER
                            || keyCode == KeyEvent.KEYCODE_SPACE
                            || keyCode == KeyEvent.KEYCODE_DPAD_UP
                            || keyCode == KeyEvent.KEYCODE_DPAD_DOWN)) {
                guard.onUserInteraction();
            }
            return false;
        });
        spinner.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public boolean performAccessibilityAction(View host, int action, Bundle args) {
                if (action == AccessibilityNodeInfo.ACTION_CLICK) {
                    guard.onUserInteraction();
                }
                return super.performAccessibilityAction(host, action, args);
            }
        });
    }

    private void populateSnooze(
            Spinner spinner,
            SpinnerSelectionGuard guard,
            OptionList options,
            boolean minutes) {
        int[] values = options.values;
        String[] labels = new String[values.length];
        for (int i = 0; i < values.length; i++) {
            int value = values[i];
            if (minutes) {
                labels[i] = getString(R.string.snooze_mins, value);
            } else if (value <= 1) {
                labels[i] = getString(value < 0 ? R.string.snooze_unlimited
                        : value == 0 ? R.string.snooze_off : R.string.snooze_once);
            } else {
                labels[i] = getString(R.string.snooze_times, value);
            }
        }
        guard.bind(options);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(options.selectedIndex, false);
    }

    private void populateCrescendo(
            Spinner spinner,
            SpinnerSelectionGuard guard,
            OptionList options) {
        int[] values = options.values;
        String[] labels = new String[values.length];
        for (int i = 0; i < values.length; i++) {
            int value = values[i];
            labels[i] = value == CrescendoPolicy.OFF_SECONDS
                    ? getString(R.string.crescendo_off)
                    : getString(R.string.crescendo_seconds, value);
        }
        guard.bind(options);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(options.selectedIndex, false);
    }

    private RingingKeyPolicy.VolumeAction readVolumeKeyAction() {
        String raw;
        try {
            raw = mPrefs.getString(KEY_VOLUME_KEY_ACTION, DEFAULT_VOLUME_KEY_ACTION);
        } catch (ClassCastException ignored) {
            raw = DEFAULT_VOLUME_KEY_ACTION;
        }
        return RingingKeyPolicy.VolumeAction.fromPreference(raw);
    }

    private void populateVolumeKeyAction(
            Spinner spinner,
            SpinnerSelectionGuard guard,
            OptionList options) {
        String[] labels = {
                getString(R.string.volume_action_snooze),
                getString(R.string.volume_action_dismiss),
                getString(R.string.volume_action_volume),
                getString(R.string.volume_action_none)
        };
        guard.bind(options);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(options.selectedIndex, false);
    }
}
