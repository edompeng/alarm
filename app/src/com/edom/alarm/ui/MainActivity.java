package com.edom.alarm.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import com.edom.alarm.R;
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.core.scheduler.AlarmAudioGate;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupDocument;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupFormatException;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.ImportMode;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReport;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import com.edom.alarm.core.scheduler.ExpiredAlarmPolicy;
import com.edom.alarm.core.scheduler.NapDuration;
import com.edom.alarm.core.scheduler.AlarmScheduleStore;
import com.edom.alarm.core.scheduler.SharedPreferencesAlarmScheduleStore;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;

/**
 * Main dashboard for Android Smart Alarm.
 * Displays configured alarms with statutory workday recognition,
 * TimePicker creation/edit dialog, card list with On/Off toggles,
 * customizable quick nap triggers, settings navigation, and vacation mode.
 */
public class MainActivity extends Activity {

    private static final String PREFS_NAME = "smart_alarm_prefs";
    private static final int REQUEST_CODE_EXPORT_BACKUP = 2002;
    private static final int REQUEST_CODE_IMPORT_BACKUP = 2003;
    private ListView mAlarmListView;
    private TextView mTvEmpty;
    private TextView mAlarmsTitle;
    private TextView mNextAlarmTitle;
    private TextView mNextAlarmTime;
    private TextView mNextAlarmDate;
    private AlarmListAdapter mAdapter;
    private static final String EDITOR_STATE = "alarm_editor";
    private AlarmEditDialog mEditor;
    private final List<AlarmListAdapter.AlarmItemModel> mAlarms = new ArrayList<>();
    private AlarmApplication mApplication;
    private AlarmScheduleStore mAlarmStore;
    private AlarmProtectionPresenter mProtectionPresenter;

    private boolean mFirstResume = true;
    private static final long COUNTDOWN_REFRESH_INTERVAL_MS = 30_000L;
    private final Handler mCountdownHandler = new Handler(Looper.getMainLooper());
    private final Runnable mListRefresh = this::loadAlarms;
    private final Runnable mShowMissed = () -> mProtectionPresenter.presentPendingMissedOutcomes();
    private final SharedPreferences.OnSharedPreferenceChangeListener mAlarmChanges =
            (preferences, key) -> {
                if (SharedPreferencesAlarmScheduleStore.ALARMS_KEY.equals(key)) {
                    // Alarm broadcasts can fire while the dashboard stays in the foreground.
                    mCountdownHandler.removeCallbacks(mListRefresh);
                    mCountdownHandler.post(mListRefresh);
                } else if (SharedPreferencesAlarmScheduleStore.MISSED_OUTCOMES_KEY.equals(key)) {
                    mCountdownHandler.removeCallbacks(mShowMissed);
                    mCountdownHandler.post(mShowMissed);
                }
            };
    private final Runnable mCountdownRefresh = new Runnable() {
        @Override
        public void run() {
            if (mAdapter != null) {
                refreshNextAlarm();
                mAdapter.notifyDataSetChanged();
            }
            mCountdownHandler.postDelayed(this, COUNTDOWN_REFRESH_INTERVAL_MS);
        }
    };

    private Button mActiveAlarm;
    private final Runnable mRingChanged = this::refreshActiveAlarm;
    private Button mBtnNap1;
    private Button mBtnNap2;
    private Button mBtnNap3;
    private Button mBtnNap4;

    private int mNapSlot1Val = 15;
    private String mNapSlot1Unit = SettingsDialog.UNIT_MINUTES;
    private int mNapSlot2Val = 30;
    private String mNapSlot2Unit = SettingsDialog.UNIT_MINUTES;
    private int mNapSlot3Val = 45;
    private String mNapSlot3Unit = SettingsDialog.UNIT_MINUTES;
    private int mNapSlot4Val = 60;
    private String mNapSlot4Unit = SettingsDialog.UNIT_MINUTES;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LocalizationManager.wrapContext(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LocalizationManager.updateActivityLocale(this);
        setContentView(R.layout.activity_main);

        mApplication = AlarmApplication.from(this);
        mAlarmStore = mApplication.alarmStore();

        mActiveAlarm = findViewById(R.id.btn_active_alarm);
        mActiveAlarm.setOnClickListener(v -> RingingActivity.openCurrent(this));
        mAlarmListView = findViewById(R.id.lv_alarms);
        // Let warning, summary and nap controls scroll with the list on short screens.
        View header = getLayoutInflater().inflate(R.layout.dashboard_header, mAlarmListView, false);
        mAlarmListView.addHeaderView(header, null, false);
        if (getResources().getConfiguration().fontScale > 1.2f
                || getResources().getConfiguration().screenWidthDp < 340) {
            // Keep long localized dates legible over the illustration.
            header.findViewById(R.id.horizon_art).setAlpha(0.25f);
        }
        mTvEmpty = header.findViewById(R.id.tv_empty_alarms);
        mAlarmsTitle = header.findViewById(R.id.alarms_title);
        mNextAlarmTitle = header.findViewById(R.id.next_alarm_title);
        mNextAlarmTime = header.findViewById(R.id.next_alarm_time);
        mNextAlarmDate = header.findViewById(R.id.next_alarm_date);
        mProtectionPresenter = new AlarmProtectionPresenter(
                this,
                header.findViewById(R.id.alarm_protection_warning),
                header.findViewById(R.id.tv_alarm_protection_status),
                header.findViewById(R.id.btn_alarm_protection_fix),
                findViewById(R.id.btn_alarm_protection_help),
                mAlarmStore,
                mApplication.capabilityEvaluator(),
                this::reconcileAndPresent);

        // Header Settings Button and Version
        TextView tvAppVersion = findViewById(R.id.tv_app_version);
        String version = AppVersionUtils.getFormattedVersion(this);
        tvAppVersion.setText(version);
        View versionEntry = findViewById(R.id.app_version_entry);
        versionEntry.setContentDescription(getString(R.string.updates_entry, getString(R.string.app_name), version));
        versionEntry.setOnClickListener(v -> AppUpdateActivity.open(this));

        findViewById(R.id.btn_settings).setOnClickListener(v -> {
            SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
            boolean prevAdvEnabled = prefs.getBoolean(SettingsDialog.KEY_ADVANCE_ENABLED, true);
            int prevAdvMinutes = prefs.getInt(SettingsDialog.KEY_ADVANCE_MINUTES, 30);
            new SettingsDialog(MainActivity.this, languageChanged -> {
                if (languageChanged) {
                    recreate();
                } else {
                    loadNapPresets();
                    updateNapButtons();
                    boolean newAdvEnabled = prefs.getBoolean(SettingsDialog.KEY_ADVANCE_ENABLED, true);
                    int newAdvMinutes = prefs.getInt(SettingsDialog.KEY_ADVANCE_MINUTES, 30);
                    if (newAdvEnabled != prevAdvEnabled || newAdvMinutes != prevAdvMinutes) {
                        rescheduleAllAdvanceNotifications();
                    }
                }
            }, this::onHolidayRulesUpdated, new SettingsDialog.OnBackupActionListener() {
                @Override
                public void onExportBackup() {
                    startExportBackup();
                }

                @Override
                public void onImportBackup() {
                    startImportBackup();
                }
            }).show();
        });

        // Quick Nap Buttons
        mBtnNap1 = header.findViewById(R.id.btn_nap_15);
        mBtnNap2 = header.findViewById(R.id.btn_nap_30);
        mBtnNap3 = header.findViewById(R.id.btn_nap_45);
        mBtnNap4 = header.findViewById(R.id.btn_nap_60);

        setupQuickNapButtons();

        // Add Alarm Button
        findViewById(R.id.btn_add_alarm).setOnClickListener(v -> {
            openEditor(null, null);
        });

        // Initialize Adapter & Listeners
        mAdapter = new AlarmListAdapter(this);
        mAdapter.setOnAlarmToggleListener((item, isChecked) -> {
            if (!isChecked && item.isQuickNap) {
                if (!isCurrent(item)) {
                    return;
                }
                removeAlarm(item.id);
                Toast.makeText(this, R.string.toast_nap_cancelled, Toast.LENGTH_SHORT).show();
                return;
            }
            if (isChecked && item.repeatMode == 0) {
                // Explicitly re-enabling a skipped one-shot starts a new cycle.
                item.skippedDates.clear();
            }
            if (!saveAlarm(item)) {
                return;
            }
            String formattedTime = String.format("%02d:%02d", item.hour, item.minute);
            int toastRes = isChecked ? R.string.toast_alarm_enabled : R.string.toast_alarm_disabled;
            Toast.makeText(this, getString(toastRes, formattedTime), Toast.LENGTH_SHORT).show();
        });

        mAdapter.setOnAlarmClickListener(new AlarmListAdapter.OnAlarmClickListener() {
            @Override
            public void onClick(AlarmListAdapter.AlarmItemModel item) {
                openEditor(item, null);
            }

            @Override
            public void onLongClick(AlarmListAdapter.AlarmItemModel item) {
                CharSequence[] options = new CharSequence[] {
                    getString(R.string.vacation_mode),
                    getString(R.string.edit_alarm),
                    getString(R.string.delete_alarm)
                };

                new AlertDialog.Builder(MainActivity.this)
                        .setTitle(item.label != null && !item.label.isEmpty() ? item.label : getString(R.string.alarm_options))
                        .setItems(options, (dialog, which) -> {
                            if (which == 0) {
                                // Vacation Mode
                                new VacationCalendarDialog(
                                        MainActivity.this, item, MainActivity.this::applyVacationResult)
                                        .show();
                            } else if (which == 1) {
                                // Edit Alarm
                                openEditor(item, null);
                            } else if (which == 2) {
                                // Delete Alarm
                                new AlertDialog.Builder(MainActivity.this)
                                        .setTitle(getString(R.string.delete_alarm))
                                        .setMessage(R.string.delete_alarm_confirm)
                                        .setPositiveButton(getString(R.string.confirm), (d, w) -> deleteAlarm(item))
                                        .setNegativeButton(getString(R.string.cancel), null)
                                        .show();
                            }
                        })
                        .show();
            }
        });

        mAdapter.setOnVacationBadgeClickListener(item -> {
            new VacationCalendarDialog(
                    MainActivity.this, item, MainActivity.this::applyVacationResult).show();
        });

        mAlarmListView.setAdapter(mAdapter);

        loadNapPresets();
        updateNapButtons();
        ReconcileReport report = mApplication.reconciler().reconcile(ReconcileReason.APP_LAUNCH);
        loadAlarms();
        mProtectionPresenter.present(report);
        if (savedInstanceState != null && savedInstanceState.containsKey(EDITOR_STATE)) {
            restoreEditor(savedInstanceState.getBundle(EDITOR_STATE));
        }
        HolidaySyncManager.checkAndSyncAuto(this, this::onHolidayRulesUpdated);
    }

    private void openEditor(AlarmListAdapter.AlarmItemModel item, Bundle draft) {
        if (mEditor != null && mEditor.isShowing()) return;
        AlarmEditDialog editor = new AlarmEditDialog(this, item, mSavedListener);
        mEditor = editor;
        editor.setOwnerActivity(this);
        editor.setOnDismissListener(dialog -> {
            if (mEditor == editor) mEditor = null;
        });
        editor.show();
        if (draft != null) editor.onRestoreInstanceState(draft);
    }

    private void restoreEditor(Bundle draft) {
        long id = draft.getLong(AlarmEditDialog.ORIGINAL_ID, -1L);
        if (id < 0L) {
            openEditor(null, draft);
            return;
        }
        for (AlarmListAdapter.AlarmItemModel item : mAlarms) {
            if (item.id == id && AlarmEditDialog.sameOccurrence(draft, item.original)) {
                openEditor(item, draft);
                return;
            }
        }
        // A ring or snooze while the picker was open may have replaced the original.
        Toast.makeText(this, R.string.alarm_changed_retry, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (mEditor != null && mEditor.isShowing()) {
            out.putBundle(EDITOR_STATE, mEditor.onSaveInstanceState());
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == RingtonePickerActivity.PICK_SOUND && resultCode == RESULT_OK
                && data != null && mEditor != null && mEditor.isShowing()) {
            mEditor.applyRingtone(data.getStringExtra(RingtonePickerActivity.EXTRA_SELECTED_URI),
                    data.getStringExtra(RingtonePickerActivity.EXTRA_SELECTED_TITLE));
        } else if (requestCode == REQUEST_CODE_EXPORT_BACKUP && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            handleExportBackupResult(data.getData());
        } else if (requestCode == REQUEST_CODE_IMPORT_BACKUP && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            handleImportBackupResult(data.getData());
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
            String json = AlarmBackupStorage.exportJson(this, mAlarmStore);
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
                    this, mAlarmStore, mApplication.registrationGateway(), document, mode);
            ReconcileReport report = mApplication.reconciler()
                    .reconcile(ReconcileReason.BACKUP_RESTORED);
            if (result.holidayUrlChanged) {
                HolidaySyncManager.checkAndSyncAuto(this, this::onHolidayRulesUpdated);
            }
            Toast.makeText(this,
                    getString(R.string.backup_import_success, result.importedAlarmCount),
                    Toast.LENGTH_LONG).show();
            if (result.languageChanged) {
                recreate();
                return;
            }
            loadNapPresets();
            updateNapButtons();
            loadAlarms();
            mProtectionPresenter.present(report);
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

    @Override
    protected void onDestroy() {
        if (mEditor != null) mEditor.dismiss();
        mProtectionPresenter.dispose();
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        mApplication.audioGate().observe(mRingChanged);
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .registerOnSharedPreferenceChangeListener(mAlarmChanges);
        if (mFirstResume) {
            mFirstResume = false;
        } else {
            reconcileAndPresent();
        }
        mProtectionPresenter.presentPendingMissedOutcomes();
        mCountdownHandler.removeCallbacks(mCountdownRefresh);
        mCountdownHandler.postDelayed(mCountdownRefresh, COUNTDOWN_REFRESH_INTERVAL_MS);
    }

    @Override
    protected void onPause() {
        mApplication.audioGate().remove(mRingChanged);
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .unregisterOnSharedPreferenceChangeListener(mAlarmChanges);
        mCountdownHandler.removeCallbacks(mListRefresh);
        mCountdownHandler.removeCallbacks(mShowMissed);
        super.onPause();
        mCountdownHandler.removeCallbacks(mCountdownRefresh);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == AlarmProtectionPresenter.REQUEST_CODE_POST_NOTIFICATIONS) {
            reconcileAndPresent();
        }
    }

    private void setupQuickNapButtons() {
        mBtnNap1.setOnClickListener(v -> triggerQuickNapBySlot(1, mNapSlot1Val, mNapSlot1Unit));
        mBtnNap2.setOnClickListener(v -> triggerQuickNapBySlot(2, mNapSlot2Val, mNapSlot2Unit));
        mBtnNap3.setOnClickListener(v -> triggerQuickNapBySlot(3, mNapSlot3Val, mNapSlot3Unit));
        mBtnNap4.setOnClickListener(v -> triggerQuickNapBySlot(4, mNapSlot4Val, mNapSlot4Unit));

        mBtnNap1.setOnLongClickListener(v -> { openNapEdit(1, mNapSlot1Val, mNapSlot1Unit); return true; });
        mBtnNap2.setOnLongClickListener(v -> { openNapEdit(2, mNapSlot2Val, mNapSlot2Unit); return true; });
        mBtnNap3.setOnLongClickListener(v -> { openNapEdit(3, mNapSlot3Val, mNapSlot3Unit); return true; });
        mBtnNap4.setOnLongClickListener(v -> { openNapEdit(4, mNapSlot4Val, mNapSlot4Unit); return true; });
    }

    private void openNapEdit(int slotIndex, int currentVal, String currentUnit) {
        new NapEditDialog(this, slotIndex, currentVal, currentUnit, (idx, newVal, newUnit) -> {
            SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
            SharedPreferences.Editor edit = prefs.edit();
            if (idx == 1) {
                edit.putInt(SettingsDialog.KEY_NAP_SLOT_1_VAL, newVal);
                edit.putString(SettingsDialog.KEY_NAP_SLOT_1_UNIT, newUnit);
            } else if (idx == 2) {
                edit.putInt(SettingsDialog.KEY_NAP_SLOT_2_VAL, newVal);
                edit.putString(SettingsDialog.KEY_NAP_SLOT_2_UNIT, newUnit);
            } else if (idx == 3) {
                edit.putInt(SettingsDialog.KEY_NAP_SLOT_3_VAL, newVal);
                edit.putString(SettingsDialog.KEY_NAP_SLOT_3_UNIT, newUnit);
            } else if (idx == 4) {
                edit.putInt(SettingsDialog.KEY_NAP_SLOT_4_VAL, newVal);
                edit.putString(SettingsDialog.KEY_NAP_SLOT_4_UNIT, newUnit);
            }
            edit.apply();
            loadNapPresets();
            updateNapButtons();
            Toast.makeText(this, R.string.toast_save_success, Toast.LENGTH_SHORT).show();
        }).show();
    }

    private void loadNapPresets() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        mNapSlot1Val = prefs.getInt(SettingsDialog.KEY_NAP_SLOT_1_VAL, 15);
        mNapSlot1Unit = prefs.getString(SettingsDialog.KEY_NAP_SLOT_1_UNIT, SettingsDialog.UNIT_MINUTES);
        mNapSlot2Val = prefs.getInt(SettingsDialog.KEY_NAP_SLOT_2_VAL, 30);
        mNapSlot2Unit = prefs.getString(SettingsDialog.KEY_NAP_SLOT_2_UNIT, SettingsDialog.UNIT_MINUTES);
        mNapSlot3Val = prefs.getInt(SettingsDialog.KEY_NAP_SLOT_3_VAL, 45);
        mNapSlot3Unit = prefs.getString(SettingsDialog.KEY_NAP_SLOT_3_UNIT, SettingsDialog.UNIT_MINUTES);
        mNapSlot4Val = prefs.getInt(SettingsDialog.KEY_NAP_SLOT_4_VAL, 60);
        mNapSlot4Unit = prefs.getString(SettingsDialog.KEY_NAP_SLOT_4_UNIT, SettingsDialog.UNIT_MINUTES);
    }

    private void updateNapButtons() {
        mBtnNap1.setText(formatNapButtonText(mNapSlot1Val, mNapSlot1Unit));
        mBtnNap2.setText(formatNapButtonText(mNapSlot2Val, mNapSlot2Unit));
        mBtnNap3.setText(formatNapButtonText(mNapSlot3Val, mNapSlot3Unit));
        mBtnNap4.setText(formatNapButtonText(mNapSlot4Val, mNapSlot4Unit));
    }

    private String formatNapButtonText(int val, String unit) {
        String unitSuffix = SettingsDialog.UNIT_HOURS.equals(unit) ? getString(R.string.unit_hr_short) : getString(R.string.unit_min_short);
        return val + unitSuffix;
    }

    private void triggerQuickNapBySlot(int slotIndex, int val, String unit) {
        boolean hours = SettingsDialog.UNIT_HOURS.equals(unit);
        if ((!hours && !SettingsDialog.UNIT_MINUTES.equals(unit)) || !NapDuration.valid(val, hours)) {
            Toast.makeText(this, R.string.nap_preset_invalid, Toast.LENGTH_LONG).show();
            openNapEdit(slotIndex, val, unit);
            return;
        }
        long nowMs = System.currentTimeMillis();
        long triggerMs = NapDuration.triggerAt(nowMs, val, hours);
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(triggerMs);
        int hour = cal.get(Calendar.HOUR_OF_DAY);
        int minute = cal.get(Calendar.MINUTE);

        long id = nowMs;
        while (mAlarmStore.findById(id) != null) {
            id++;
        }
        String unitLabel = formatNapButtonText(val, unit);
        AlarmListAdapter.AlarmItemModel napItem = new AlarmListAdapter.AlarmItemModel(
                id,
                hour,
                minute,
                true,
                0, // Ring once
                0,
                getString(R.string.quick_nap) + " (" + unitLabel + ")",
                true, // isQuickNap
                null,
                getString(R.string.default_alarm_sound),
                true,
                new ArrayList<>()
        );

        StoredAlarm nap = napItem.toStoredAlarm().withOccurrence(triggerMs, 1L);
        mAlarmStore.save(nap);
        if (!confirmRegistration(nap, reconcileAlarmAndPresent(nap.id))) {
            return;
        }
        for (int index = 0; index < mAlarms.size(); index++) {
            if (mAlarms.get(index).id == nap.id) {
                int position = index + mAlarmListView.getHeaderViewsCount();
                if (position > mAlarmListView.getLastVisiblePosition()) {
                    mAlarmListView.setSelection(position);
                }
                break;
            }
        }
        String when = RingCountdownFormatter.date(this, nowMs, triggerMs)
                + " " + RingCountdownFormatter.time(this, triggerMs);
        Toast.makeText(this, getString(R.string.toast_nap_scheduled, when), Toast.LENGTH_SHORT).show();
    }

    private final AlarmEditDialog.OnAlarmSavedListener mSavedListener = new AlarmEditDialog.OnAlarmSavedListener() {
        @Override
        public void onAlarmSaved(AlarmListAdapter.AlarmItemModel item) {
            if (!saveAlarm(item)) {
                return;
            }

            // Report the schedule that was actually persisted (holidays, repeat mode,
            // and skip dates included) instead of a hand-rolled next-day estimate.
            StoredAlarm persisted = mAlarmStore.findById(item.id);
            long triggerAtMs = persisted != null ? persisted.nextTriggerAtMs : 0L;
            long nowMs = System.currentTimeMillis();
            if (persisted != null && persisted.enabled && triggerAtMs > nowMs) {
                Toast.makeText(MainActivity.this,
                        getString(R.string.toast_alarm_ring_in,
                                RingCountdownFormatter.format(MainActivity.this, triggerAtMs - nowMs)),
                        Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(MainActivity.this, R.string.toast_save_success, Toast.LENGTH_SHORT)
                        .show();
            }
        }

        @Override
        public void onAlarmDeleted(AlarmListAdapter.AlarmItemModel item) {
            deleteAlarm(item);
        }
    };

    private void deleteAlarm(AlarmListAdapter.AlarmItemModel item) {
        if (!isCurrent(item)) {
            return;
        }
        removeAlarm(item.id);
        Toast.makeText(this, R.string.toast_delete_success, Toast.LENGTH_SHORT).show();
    }

    /**
     * Applies the vacation calendar result. When every remaining occurrence is
     * skipped the alarm can never ring again, so its switch is turned off.
     */
    private void applyVacationResult(
            long alarmId, List<String> skippedDates, boolean hasFutureRing) {
        AlarmListAdapter.AlarmItemModel target = null;
        for (AlarmListAdapter.AlarmItemModel candidate : mAlarms) {
            if (candidate.id == alarmId) {
                target = candidate;
                break;
            }
        }
        if (target == null || !isCurrent(target)) {
            return;
        }
        target.skippedDates = new ArrayList<>(skippedDates);
        if (!hasFutureRing
                && (target.isQuickNap || ExpiredAlarmPolicy.shouldDeleteExpired(this))) {
            // Nothing can ring anymore: honor the "delete expired alarms" policy.
            removeAlarm(target.id);
            Toast.makeText(this, R.string.toast_alarm_deleted_no_dates, Toast.LENGTH_SHORT).show();
            return;
        }
        if (!hasFutureRing) {
            target.isEnabled = false;
        }
        if (!saveAlarm(target)) {
            return;
        }
        Toast.makeText(this,
                hasFutureRing ? R.string.toast_skips_saved : R.string.toast_alarm_disabled_no_dates,
                Toast.LENGTH_SHORT).show();
    }

    private void loadAlarms() {
        mCountdownHandler.removeCallbacks(mListRefresh);
        mAlarms.clear();
        for (StoredAlarm alarm : mAlarmStore.loadAll()) {
            mAlarms.add(toViewModel(alarm));
        }
        sortAlarms();
        updateView();
    }

    private void removeAlarm(long id) {
        mAlarmStore.delete(id);
        reconcileAlarmAndPresent(id);
    }

    private boolean isCurrent(AlarmListAdapter.AlarmItemModel item) {
        StoredAlarm existing = mAlarmStore.findById(item.id);
        StoredAlarm original = item.original;
        boolean current = original == null ? existing == null : existing != null
                && existing.enabled == original.enabled
                && existing.occurrenceId.equals(original.occurrenceId)
                && existing.lastClaimedOccurrenceId.equals(original.lastClaimedOccurrenceId);
        if (!current) {
            // The alarm may have rung, been snoozed, or been removed while editing.
            loadAlarms();
            Toast.makeText(this, R.string.alarm_changed_retry, Toast.LENGTH_LONG).show();
            return false;
        }
        return true;
    }

    private boolean saveAlarm(AlarmListAdapter.AlarmItemModel item) {
        if (!isCurrent(item)) {
            return false;
        }
        StoredAlarm updated = item.toStoredAlarm();
        mAlarmStore.save(updated);
        if (updated.enabled && updated.occurrenceId.isEmpty()) {
            cancelAlarmInSystem(updated.id);
        }
        return confirmRegistration(updated, reconcileAlarmAndPresent(updated.id));
    }

    private boolean confirmRegistration(StoredAlarm alarm, ReconcileReport report) {
        if (alarm.enabled && (!report.completed || report.failedAlarmIds.contains(alarm.id))) {
            mAlarmListView.setSelection(0);
            Toast.makeText(this, R.string.registration_not_saved, Toast.LENGTH_LONG).show();
            return false;
        }
        return true;
    }

    private void sortAlarms() {
        // Include the date and pending snooze so the first enabled row matches the dashboard.
        Collections.sort(mAlarms, (a, b) -> {
            long first = a.isEnabled && a.nextTriggerAtMs > 0L ? a.nextTriggerAtMs : Long.MAX_VALUE;
            long second = b.isEnabled && b.nextTriggerAtMs > 0L ? b.nextTriggerAtMs : Long.MAX_VALUE;
            int byTrigger = Long.compare(first, second);
            return byTrigger != 0 ? byTrigger
                    : Integer.compare(a.hour * 60 + a.minute, b.hour * 60 + b.minute);
        });
    }

    private void updateView() {
        mAdapter.setItems(mAlarms);
        mAlarmsTitle.setText(getString(R.string.alarms_count, mAlarms.size()));
        mTvEmpty.setVisibility(mAlarms.isEmpty() ? View.VISIBLE : View.GONE);
        refreshNextAlarm();
    }

    private void refreshActiveAlarm() {
        AlarmAudioGate.Ring active = mApplication.audioGate().currentRing();
        mActiveAlarm.setVisibility(active == null ? View.GONE : View.VISIBLE);
        if (active != null) {
            mActiveAlarm.setText(getString(R.string.active_ring_action,
                    RingCountdownFormatter.time(this, active.triggerAtMs)));
        }
    }

    private void refreshNextAlarm() {
        long now = System.currentTimeMillis();
        long first = 0L;
        for (AlarmListAdapter.AlarmItemModel alarm : mAlarms) {
            if (alarm.isEnabled && alarm.nextTriggerAtMs > now
                    && (first == 0L || alarm.nextTriggerAtMs < first)) {
                first = alarm.nextTriggerAtMs;
            }
        }
        if (first == 0L) {
            mNextAlarmTitle.setText(R.string.next_alarm);
            mNextAlarmTime.setTextSize(25);
            mNextAlarmTime.setText(mAlarms.isEmpty() ? R.string.no_upcoming : R.string.next_disabled);
            mNextAlarmDate.setText(R.string.ready_to_start);
            return;
        }
        mNextAlarmTitle.setText(getString(R.string.next_ring_summary, getString(R.string.next_alarm),
                RingCountdownFormatter.date(this, now, first)));
        mNextAlarmTime.setTextSize(48);
        mNextAlarmTime.setText(RingCountdownFormatter.time(this, first));
        mNextAlarmDate.setText(getString(R.string.ring_in_short,
                RingCountdownFormatter.format(this, first - now)));
    }

    private void rescheduleAllAdvanceNotifications() {
        mApplication.reconciler().rescheduleAdvanceNotifications();
    }

    private void cancelAlarmInSystem(long id) {
        mApplication.registrationGateway().cancel(id);
        mApplication.registrationGateway().cancelAdvanceNotification(id);
    }

    private void onHolidayRulesUpdated() {
        ReconcileReport report = mApplication.reconciler().reconcile(ReconcileReason.HOLIDAY_RULES_CHANGED);
        if (!isFinishing() && !isDestroyed()) {
            loadAlarms();
            mProtectionPresenter.present(report);
        }
    }

    private ReconcileReport reconcileAndPresent() {
        ReconcileReport report = mApplication.reconciler().reconcile(ReconcileReason.APP_RESUME);
        loadAlarms();
        mProtectionPresenter.present(report);
        return report;
    }

    private ReconcileReport reconcileAlarmAndPresent(long alarmId) {
        ReconcileReport report = mApplication.reconciler().reconcileAlarm(alarmId);
        loadAlarms();
        mProtectionPresenter.present(report);
        return report;
    }

    private AlarmListAdapter.AlarmItemModel toViewModel(StoredAlarm alarm) {
        AlarmListAdapter.AlarmItemModel item = new AlarmListAdapter.AlarmItemModel(
                alarm.id, alarm.hour, alarm.minute, alarm.enabled, alarm.repeatMode,
                alarm.daysBitmask, alarm.label, alarm.quickNap, alarm.ringtoneUri,
                alarm.ringtoneTitle, alarm.vibrateEnabled, new ArrayList<>(alarm.skippedDates));
        item.original = alarm;
        item.nextTriggerAtMs = alarm.nextTriggerAtMs;
        return item;
    }
}
