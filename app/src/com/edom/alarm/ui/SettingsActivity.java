package com.edom.alarm.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.R;
import com.edom.alarm.core.scheduler.AlarmAudioGate;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupDocument;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupFormatException;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.ImportMode;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import com.edom.alarm.core.scheduler.DirectBootStorage;
import com.edom.alarm.core.scheduler.SnoozePolicy;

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

    private static final int[] SNOOZE_INTERVALS = {1, 5, 10, 15, 20, 30, 60};
    private static final int[] SNOOZE_LIMITS = {0, 1, 2, 3, 5, -1};

    private AlarmApplication mApplication;
    private AlarmAudioGate mAudioGate;
    private SharedPreferences mPrefs;

    private Switch mSwAdvance;
    private View mLayoutAdvanceWindow;
    private RadioGroup mRgAdvanceTime;
    private Spinner mSpSnoozeMinutes;
    private Spinner mSpSnoozeLimit;
    private Switch mSwPowerDismiss;
    private Switch mSwDeleteExpired;
    private RadioGroup mRgLanguage;
    private RadioButton mRbLangSystem;
    private RadioButton mRbLangZh;
    private RadioButton mRbLangEn;

    private HolidaySyncDialog mHolidaySyncDialog;
    private String mInitialLanguage;
    private boolean mAdvanceChanged;
    private boolean mBackupRestored;
    private boolean mBindingViews;

    private final Runnable mRenderAlarm = () -> findViewById(R.id.settings_active_alarm)
            .setVisibility(mAudioGate.isRinging() ? View.VISIBLE : View.GONE);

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
        LocalizationManager.updateActivityLocale(this);
        setContentView(R.layout.activity_settings);

        mApplication = AlarmApplication.from(this);
        mAudioGate = mApplication.audioGate();
        mPrefs = DirectBootStorage.alarmPreferences(this);

        if (savedInstanceState != null) {
            mInitialLanguage = savedInstanceState.getString(
                    STATE_INITIAL_LANGUAGE, LocalizationManager.getLanguage(this));
            mAdvanceChanged = savedInstanceState.getBoolean(STATE_ADVANCE_CHANGED, false);
            mBackupRestored = savedInstanceState.getBoolean(STATE_BACKUP_RESTORED, false);
        } else {
            mInitialLanguage = LocalizationManager.getLanguage(this);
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
        mSwPowerDismiss = findViewById(R.id.sw_power_button_dismiss);
        mSwDeleteExpired = findViewById(R.id.sw_delete_expired_alarms);

        // General controls
        mRgLanguage = findViewById(R.id.rg_language);
        mRbLangSystem = findViewById(R.id.rb_lang_system);
        mRbLangZh = findViewById(R.id.rb_lang_zh);
        mRbLangEn = findViewById(R.id.rb_lang_en);
        TextView tvVersion = findViewById(R.id.tv_settings_version);
        tvVersion.setText(AppVersionUtils.getFormattedVersion(this));
        findViewById(R.id.row_version_updates).setOnClickListener(v -> AppUpdateActivity.open(this));

        // Advanced controls
        findViewById(R.id.row_holiday_sync).setOnClickListener(v -> openHolidaySyncDialog(null));
        findViewById(R.id.btn_export_json).setOnClickListener(v -> startExportBackup());
        findViewById(R.id.btn_import_json).setOnClickListener(v -> startImportBackup());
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
    protected void onResume() {
        super.onResume();
        mAudioGate.observe(mRenderAlarm);
    }

    @Override
    protected void onPause() {
        mAudioGate.remove(mRenderAlarm);
        super.onPause();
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
        super.onDestroy();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_INITIAL_LANGUAGE, mInitialLanguage);
        outState.putBoolean(STATE_ADVANCE_CHANGED, mAdvanceChanged);
        outState.putBoolean(STATE_BACKUP_RESTORED, mBackupRestored);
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

            populateSnooze(mSpSnoozeMinutes, SNOOZE_INTERVALS, true,
                    mPrefs.getInt(SnoozePolicy.KEY_MINUTES, SnoozePolicy.DEFAULT_MINUTES));
            populateSnooze(mSpSnoozeLimit, SNOOZE_LIMITS, false,
                    mPrefs.getInt(SnoozePolicy.KEY_LIMIT, SnoozePolicy.DEFAULT_LIMIT));

            mSwPowerDismiss.setChecked(
                    mPrefs.getBoolean(KEY_POWER_DISMISS, DEFAULT_POWER_DISMISS));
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

        mSpSnoozeMinutes.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (mBindingViews || position < 0 || position >= SNOOZE_INTERVALS.length) {
                    return;
                }
                int selected = SNOOZE_INTERVALS[position];
                if (selected != mPrefs.getInt(SnoozePolicy.KEY_MINUTES, SnoozePolicy.DEFAULT_MINUTES)) {
                    mPrefs.edit().putInt(SnoozePolicy.KEY_MINUTES, selected).apply();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        mSpSnoozeLimit.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (mBindingViews || position < 0 || position >= SNOOZE_LIMITS.length) {
                    return;
                }
                int selected = SNOOZE_LIMITS[position];
                if (selected != mPrefs.getInt(SnoozePolicy.KEY_LIMIT, SnoozePolicy.DEFAULT_LIMIT)) {
                    mPrefs.edit().putInt(SnoozePolicy.KEY_LIMIT, selected).apply();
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
        });
        dialog.show();
        if (draft != null) {
            dialog.onRestoreInstanceState(draft);
        }
    }

    private void startExportBackup() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        intent.putExtra(Intent.EXTRA_TITLE, AlarmBackupStorage.suggestedFileName());
        try {
            startActivityForResult(intent, REQUEST_CODE_EXPORT_BACKUP);
        } catch (ActivityNotFoundException unavailable) {
            Toast.makeText(this, R.string.backup_picker_unavailable, Toast.LENGTH_LONG).show();
        }
    }

    private void startImportBackup() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES,
                new String[]{"application/json", "text/plain", "application/octet-stream"});
        try {
            startActivityForResult(intent, REQUEST_CODE_IMPORT_BACKUP);
        } catch (ActivityNotFoundException unavailable) {
            Toast.makeText(this, R.string.backup_picker_unavailable, Toast.LENGTH_LONG).show();
        }
    }

    private void handleExportBackupResult(Uri destinationUri) {
        try {
            String json = AlarmBackupStorage.exportJson(this, mApplication.alarmStore());
            AlarmBackupStorage.writeUtf8(this, destinationUri, json);
            Toast.makeText(this, R.string.backup_export_success, Toast.LENGTH_SHORT).show();
        } catch (Exception failed) {
            Toast.makeText(this, R.string.backup_export_failed, Toast.LENGTH_LONG).show();
        }
    }

    private void handleImportBackupResult(Uri sourceUri) {
        BackupDocument document;
        try {
            document = AlarmBackupStorage.readAndValidate(this, sourceUri);
        } catch (BackupFormatException invalid) {
            int messageRes = invalid.reason == BackupFormatException.Reason.UNSUPPORTED_VERSION
                    ? R.string.backup_import_unsupported_version
                    : R.string.backup_import_invalid_json;
            showImportError(messageRes);
            return;
        } catch (Exception failed) {
            showImportError(R.string.backup_import_read_failed);
            return;
        }
        promptImportMode(document);
    }

    private void promptImportMode(BackupDocument document) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.backup_import_mode_title)
                .setMessage(getString(R.string.backup_import_mode_message, document.alarms.size()))
                .setPositiveButton(R.string.backup_import_merge,
                        (dialog, which) -> applyBackupImport(document, ImportMode.MERGE))
                .setNegativeButton(R.string.backup_import_replace,
                        (dialog, which) -> applyBackupImport(document, ImportMode.REPLACE))
                .setNeutralButton(R.string.cancel, null)
                .show();
    }

    private void applyBackupImport(BackupDocument document, ImportMode mode) {
        try {
            AlarmBackupStorage.ImportResult result = AlarmBackupStorage.applyImport(
                    this,
                    mApplication.alarmStore(),
                    mApplication.registrationGateway(),
                    document,
                    mode);
            mApplication.reconciler().reconcile(ReconcileReason.BACKUP_RESTORED);
            mApplication.ringtoneUriPermissionManager()
                    .pruneUnreferencedPermissions(mApplication.alarmStore().loadAll());
            if (result.holidayUrlChanged) {
                HolidaySyncManager.checkAndSyncAuto(
                        this,
                        () -> mApplication.reconciler()
                                .reconcile(ReconcileReason.HOLIDAY_RULES_CHANGED));
            }
            mBackupRestored = true;
            mAdvanceChanged = true;
            updateResultIntent();
            Toast.makeText(this,
                    getString(R.string.backup_import_success, result.importedAlarmCount),
                    Toast.LENGTH_LONG).show();
            if (result.languageChanged) {
                recreate();
                return;
            }
            bindPreferences();
        } catch (RuntimeException failed) {
            showImportError(R.string.backup_import_read_failed);
        }
    }

    private void showImportError(int messageRes) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.backup_import_failed_title)
                .setMessage(messageRes)
                .setPositiveButton(R.string.confirm, null)
                .show();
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
                labels[i] = getString(R.string.snooze_mins, value);
            } else if (value <= 1) {
                labels[i] = getString(value < 0 ? R.string.snooze_unlimited
                        : value == 0 ? R.string.snooze_off : R.string.snooze_once);
            } else {
                labels[i] = getString(R.string.snooze_times, value);
            }
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(index, false);
    }
}
