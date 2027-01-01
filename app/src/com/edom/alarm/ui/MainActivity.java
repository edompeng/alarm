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
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;
import com.edom.alarm.R;
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.core.scheduler.AlarmAudioGate;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupDocument;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupFormatException;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.ImportMode;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReport;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import com.edom.alarm.core.scheduler.AutoBackupRestorePolicy;
import com.edom.alarm.core.scheduler.DirectBootStorage;
import com.edom.alarm.core.scheduler.ExpiredAlarmPolicy;
import com.edom.alarm.core.scheduler.NapDuration;
import com.edom.alarm.core.scheduler.RingtoneUriPermissionManager;
import com.edom.alarm.core.scheduler.AlarmScheduleStore;
import com.edom.alarm.core.scheduler.SharedPreferencesAlarmScheduleStore;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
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

    private static final String TAG = "SmartAlarm:MainActivity";
    private static final int REQUEST_CODE_EXPORT_BACKUP = 2002;
    private static final int REQUEST_CODE_IMPORT_BACKUP = 2003;
    private ListView mAlarmListView;
    private TextView mTvEmpty;
    private TextView mAlarmsTitle;
    private TextView mNextAlarmTitle;
    private TextView mNextAlarmTime;
    private TextView mNextAlarmDate;
    private AlarmListAdapter mAdapter;
    private static final String STATE_ACTIVE_DIALOG = "active_dialog";
    private static final String KEY_DIALOG_TYPE = "dialog_type";
    private static final String KEY_DIALOG_DRAFT = "dialog_draft";
    private static final String KEY_NAP_SLOT = "nap_slot";
    private static final String DIALOG_ALARM_EDIT = "alarm_edit";
    private static final String DIALOG_SETTINGS = "settings";
    private static final String DIALOG_VACATION = "vacation";
    private static final String DIALOG_NAP_CHOOSER = "nap_chooser";
    private static final String DIALOG_NAP_EDIT = "nap_edit";
    private static final String DIALOG_ALARM_OPTIONS = "alarm_options";
    private static final String DIALOG_ALARM_DELETE = "alarm_delete";
    private Dialog mActiveDialog;
    private String mActiveDialogType;
    private StoredAlarm mActiveDialogAlarm;
    private int mActiveNapSlot = -1;
    private final List<AlarmListAdapter.AlarmItemModel> mAlarms = new ArrayList<>();
    private AlarmApplication mApplication;
    private AlarmScheduleStore mAlarmStore;
    private BackupTransferCoordinator mBackupCoordinator;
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
            if (mAdapter != null && hasEnabledAlarm()) {
                long nowMs = System.currentTimeMillis();
                refreshNextAlarm(nowMs);
                mAdapter.updateVisibleCountdowns(mAlarmListView, nowMs);
            }
            mCountdownHandler.postDelayed(this, COUNTDOWN_REFRESH_INTERVAL_MS);
        }
    };

    private boolean hasEnabledAlarm() {
        for (AlarmListAdapter.AlarmItemModel alarm : mAlarms) {
            if (alarm.isEnabled) {
                return true;
            }
        }
        return false;
    }

    private Button mActiveAlarm;
    private TextView mStatusBanner;
    private final Runnable mRingChanged = this::refreshActiveAlarm;
    private final HolidaySyncManager.OnHolidayRulesUpdatedListener mHolidayRulesListener =
            this::onHolidayRulesUpdated;
    private static final int[] NAP_BUTTON_IDS = {
            R.id.btn_nap_15, R.id.btn_nap_30, R.id.btn_nap_45, R.id.btn_nap_60
    };
    private static final int[] NAP_SLOT_LABEL_RES = {
            R.string.nap_slot_1, R.string.nap_slot_2, R.string.nap_slot_3, R.string.nap_slot_4
    };
    private final Button[] mNapButtons = new Button[SettingsDialog.NAP_SLOT_COUNT];
    private final int[] mNapSlotVals = SettingsDialog.NAP_SLOT_DEFAULTS.clone();
    private final String[] mNapSlotUnits = new String[SettingsDialog.NAP_SLOT_COUNT];
    {
        Arrays.fill(mNapSlotUnits, SettingsDialog.UNIT_MINUTES);
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LocalizationManager.wrapContext(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mApplication = AlarmApplication.from(this);
        mApplication.ensureStorageMigrated();
        setContentView(R.layout.activity_main);

        mAlarmStore = mApplication.alarmStore();
        mBackupCoordinator = mApplication.backupCoordinator();

        mActiveAlarm = findViewById(R.id.btn_active_alarm);
        mActiveAlarm.setOnClickListener(v -> RingingActivity.openCurrent(this));
        mStatusBanner = findViewById(R.id.tv_status_banner);
        mAlarmListView = findViewById(R.id.lv_alarms);
        mAlarmListView.setItemsCanFocus(true);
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
        AccessibilityHelper.applyButtonRole(versionEntry, getString(R.string.action_open_updates));

        findViewById(R.id.btn_settings).setOnClickListener(v -> openSettings(null));

        // Quick Nap Buttons
        header.findViewById(R.id.btn_edit_nap_presets)
                .setOnClickListener(v -> openNapSlotChooser(null));
        for (int i = 0; i < SettingsDialog.NAP_SLOT_COUNT; i++) {
            mNapButtons[i] = header.findViewById(NAP_BUTTON_IDS[i]);
        }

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
                AccessibilityFeedback.showBannerStatus(mStatusBanner, R.string.toast_nap_cancelled);
                return;
            }
            if (isChecked && item.repeatMode == 0) {
                // Explicitly re-enabling a skipped or past-date one-shot starts a new cycle.
                item.skippedDates.clear();
                if (item.targetDate != null && !item.targetDate.isEmpty()) {
                    long nowMs = System.currentTimeMillis();
                    long trigger = mApplication.nextOccurrenceCalculator().calculateNextTriggerAtMs(
                            item.toStoredAlarm(), Instant.ofEpochMilli(nowMs), ZoneId.systemDefault());
                    if (trigger <= nowMs) {
                        item.targetDate = "";
                    }
                }
            }
            if (!saveAlarm(item)) {
                return;
            }
            String formattedTime = AlarmUiFormatter.formatClockTime(item.hour, item.minute);
            int statusRes = isChecked ? R.string.toast_alarm_enabled : R.string.toast_alarm_disabled;
            AccessibilityFeedback.showBannerStatus(mStatusBanner, getString(statusRes, formattedTime));
        });

        mAdapter.setOnAlarmClickListener(new AlarmListAdapter.OnAlarmClickListener() {
            @Override
            public void onClick(AlarmListAdapter.AlarmItemModel item) {
                openEditor(item, null);
            }

            @Override
            public void onLongClick(AlarmListAdapter.AlarmItemModel item) {
                openAlarmOptions(item, null);
            }
        });

        mAdapter.setOnVacationBadgeClickListener(item -> openVacationCalendar(item, null));
        mAdapter.setOnSkipNextClickListener(this::skipNextOccurrence);

        mAlarmListView.setAdapter(mAdapter);

        loadNapPresets();
        updateNapButtons();
        ReconcileReport report = reconcileForLifecycle(ReconcileReason.APP_LAUNCH);
        List<StoredAlarm> alarms = loadAlarms();
        mProtectionPresenter.present(report, alarms);
        if (savedInstanceState != null && savedInstanceState.containsKey(STATE_ACTIVE_DIALOG)) {
            restoreActiveDialog(savedInstanceState.getBundle(STATE_ACTIVE_DIALOG));
        }
        HolidaySyncManager.addRulesUpdatedListener(mHolidayRulesListener);
        HolidaySyncManager.checkAndSyncAuto(this, mHolidayRulesListener);
    }

    private void showTrackedDialog(
            String type,
            Dialog dialog,
            StoredAlarm targetAlarm,
            int napSlot,
            Bundle draft) {
        if (mActiveDialog != null && mActiveDialog.isShowing()) {
            if (type.equals(mActiveDialogType)) {
                return;
            }
            Dialog previous = mActiveDialog;
            clearActiveDialog();
            previous.dismiss();
        }
        mActiveDialog = dialog;
        mActiveDialogType = type;
        mActiveDialogAlarm = targetAlarm;
        mActiveNapSlot = napSlot;
        dialog.setOwnerActivity(this);
        dialog.setOnDismissListener(d -> {
            if (mActiveDialog == d) {
                clearActiveDialog();
            }
        });
        dialog.show();
        if (draft != null) {
            dialog.onRestoreInstanceState(draft);
        }
    }

    private void clearActiveDialog() {
        mActiveDialog = null;
        mActiveDialogType = null;
        mActiveDialogAlarm = null;
        mActiveNapSlot = -1;
    }

    private void openEditor(AlarmListAdapter.AlarmItemModel item, Bundle draft) {
        AlarmEditDialog editor = new AlarmEditDialog(this, item, mSavedListener);
        showTrackedDialog(DIALOG_ALARM_EDIT, editor, item != null ? item.original : null, -1, draft);
    }

    private void openSettings(Bundle draft) {
        SharedPreferences prefs = DirectBootStorage.alarmPreferences(this);
        boolean prevAdvEnabled = prefs.getBoolean(SettingsDialog.KEY_ADVANCE_ENABLED, true);
        int prevAdvMinutes = prefs.getInt(SettingsDialog.KEY_ADVANCE_MINUTES, 30);
        SettingsDialog dialog = new SettingsDialog(this, languageChanged -> {
            if (languageChanged) {
                clearActiveDialog();
                recreate();
            } else {
                loadNapPresets();
                updateNapButtons();
                boolean newAdvEnabled = prefs.getBoolean(SettingsDialog.KEY_ADVANCE_ENABLED, true);
                int newAdvMinutes = prefs.getInt(SettingsDialog.KEY_ADVANCE_MINUTES, 30);
                if (newAdvEnabled != prevAdvEnabled || newAdvMinutes != prevAdvMinutes) {
                    rescheduleAllAdvanceNotifications();
                }
                AccessibilityFeedback.showBannerStatus(mStatusBanner, R.string.toast_save_success);
            }
        }, mHolidayRulesListener, new SettingsDialog.OnBackupActionListener() {
            @Override
            public void onExportBackup() {
                startExportBackup();
            }

            @Override
            public void onImportBackup() {
                startImportBackup();
            }
        });
        showTrackedDialog(DIALOG_SETTINGS, dialog, null, -1, draft);
    }

    private void openVacationCalendar(AlarmListAdapter.AlarmItemModel item, Bundle draft) {
        if (item == null || !AlarmSkipUiPolicy.supportsSkipControls(item.repeatMode, item.isQuickNap)) {
            return;
        }
        VacationCalendarDialog dialog = new VacationCalendarDialog(
                this, item, this::applyVacationResult);
        showTrackedDialog(DIALOG_VACATION, dialog, item.original, -1, draft);
    }

    private void openAlarmOptions(AlarmListAdapter.AlarmItemModel item, Bundle draft) {
        long nowMs = System.currentTimeMillis();
        List<AlarmSkipUiPolicy.OverflowAction> actions = AlarmSkipUiPolicy.overflowActions(
                item.repeatMode, item.isQuickNap, item.isEnabled, item.nextTriggerAtMs, nowMs);
        CharSequence[] options = new CharSequence[actions.size()];
        for (int i = 0; i < actions.size(); i++) {
            switch (actions.get(i)) {
                case SKIP_NEXT:
                    boolean nextRingToday = AlarmSkipUiPolicy.isNextRingToday(
                            item.nextTriggerAtMs, nowMs, ZoneId.systemDefault());
                    options[i] = getString(nextRingToday ? R.string.skip_today : R.string.skip_next);
                    break;
                case VACATION_MODE:
                    options[i] = getString(R.string.vacation_mode);
                    break;
                case EDIT_ALARM:
                    options[i] = getString(R.string.edit_alarm);
                    break;
                case DELETE_ALARM:
                    options[i] = getString(R.string.delete_alarm);
                    break;
            }
        }
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(AlarmUiFormatter.isDefaultAlarmLabel(item.label)
                        ? getString(R.string.alarm_options) : item.label.trim())
                .setItems(options, (d, which) -> {
                    if (which < 0 || which >= actions.size()) {
                        return;
                    }
                    switch (actions.get(which)) {
                        case SKIP_NEXT:
                            skipNextOccurrence(item);
                            break;
                        case VACATION_MODE:
                            openVacationCalendar(item, null);
                            break;
                        case EDIT_ALARM:
                            openEditor(item, null);
                            break;
                        case DELETE_ALARM:
                            openDeleteConfirmation(item, null);
                            break;
                    }
                })
                .create();
        showTrackedDialog(DIALOG_ALARM_OPTIONS, dialog, item.original, -1, draft);
    }

    private boolean canSkipNext(AlarmListAdapter.AlarmItemModel item, long nowMs) {
        return item != null && AlarmSkipUiPolicy.canSkipNext(
                item.repeatMode, item.isQuickNap, item.isEnabled, item.nextTriggerAtMs, nowMs);
    }

    private void skipNextOccurrence(AlarmListAdapter.AlarmItemModel item) {
        if (!isCurrent(item)) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        if (!canSkipNext(item, nowMs)) {
            loadAlarms();
            return;
        }
        LocalDate skippedDate = Instant.ofEpochMilli(item.nextTriggerAtMs)
                .atZone(ZoneId.systemDefault())
                .toLocalDate();
        String skippedIso = skippedDate.toString();
        mApplication.registrationGateway().cancelAdvanceNotification(item.id);
        if (!item.skippedDates.contains(skippedIso)) {
            item.skippedDates.add(skippedIso);
        }

        if (!saveAlarm(item)) {
            return;
        }
        StoredAlarm persisted = mAlarmStore.findById(item.id);
        if (persisted != null && persisted.enabled && persisted.nextTriggerAtMs > nowMs) {
            String nextWhen = RingCountdownFormatter.date(this, nowMs, persisted.nextTriggerAtMs)
                    + " " + RingCountdownFormatter.time(this, persisted.nextTriggerAtMs);
            AccessibilityFeedback.showBannerStatus(
                    mStatusBanner,
                    getString(R.string.toast_skip_next_rescheduled, nextWhen));
        } else if (ExpiredAlarmPolicy.shouldDeleteExpired(this)) {
            removeAlarm(item.id);
            AccessibilityFeedback.showBannerStatus(
                    mStatusBanner, R.string.toast_alarm_deleted_no_dates);
        } else if (persisted != null && persisted.enabled) {
            mAlarmStore.save(persisted.withEnabled(false));
            reconcileAlarmAndPresent(item.id);
            AccessibilityFeedback.showBannerStatus(
                    mStatusBanner, R.string.toast_alarm_disabled_no_dates);
        } else {
            AccessibilityFeedback.showBannerStatus(
                    mStatusBanner, R.string.toast_alarm_disabled_no_dates);
        }
    }

    private void openDeleteConfirmation(AlarmListAdapter.AlarmItemModel item, Bundle draft) {
        AlarmConfirmDialog dialog = new AlarmConfirmDialog.Builder(this)
                .setTitle(R.string.delete_alarm)
                .setMessage(R.string.delete_alarm_confirm)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.delete, () -> deleteAlarm(item))
                .setDestructive(true)
                .create();
        showTrackedDialog(DIALOG_ALARM_DELETE, dialog, item.original, -1, draft);
    }

    private AlarmListAdapter.AlarmItemModel findMatchingAlarm(Bundle occurrenceState) {
        if (occurrenceState == null) {
            return null;
        }
        long id = occurrenceState.getLong(AlarmEditDialog.ORIGINAL_ID, -1L);
        if (id < 0L) {
            return null;
        }
        for (AlarmListAdapter.AlarmItemModel item : mAlarms) {
            if (item.id == id && AlarmEditDialog.sameOccurrence(occurrenceState, item.original)) {
                return item;
            }
        }
        return null;
    }

    private void restoreActiveDialog(Bundle dialogState) {
        if (dialogState == null) {
            return;
        }
        String type = dialogState.getString(KEY_DIALOG_TYPE);
        if (type == null) {
            return;
        }
        Bundle draft = dialogState.getBundle(KEY_DIALOG_DRAFT);
        switch (type) {
            case DIALOG_ALARM_EDIT: {
                long id = dialogState.getLong(AlarmEditDialog.ORIGINAL_ID, -1L);
                if (id < 0L) {
                    openEditor(null, draft);
                    return;
                }
                AlarmListAdapter.AlarmItemModel match = findMatchingAlarm(dialogState);
                if (match != null) {
                    openEditor(match, draft);
                } else {
                    // A ring or snooze while the picker was open may have replaced the original.
                    AccessibilityFeedback.showBannerError(mStatusBanner, R.string.alarm_changed_retry);
                }
                return;
            }
            case DIALOG_SETTINGS:
                openSettings(draft);
                return;
            case DIALOG_VACATION: {
                AlarmListAdapter.AlarmItemModel match = findMatchingAlarm(dialogState);
                if (match != null) {
                    openVacationCalendar(match, draft);
                } else {
                    AccessibilityFeedback.showBannerError(mStatusBanner, R.string.alarm_changed_retry);
                }
                return;
            }
            case DIALOG_ALARM_OPTIONS: {
                AlarmListAdapter.AlarmItemModel match = findMatchingAlarm(dialogState);
                if (match != null) {
                    openAlarmOptions(match, draft);
                } else {
                    AccessibilityFeedback.showBannerError(mStatusBanner, R.string.alarm_changed_retry);
                }
                return;
            }
            case DIALOG_ALARM_DELETE: {
                AlarmListAdapter.AlarmItemModel match = findMatchingAlarm(dialogState);
                if (match != null) {
                    openDeleteConfirmation(match, draft);
                } else {
                    AccessibilityFeedback.showBannerError(mStatusBanner, R.string.alarm_changed_retry);
                }
                return;
            }
            case DIALOG_NAP_CHOOSER:
                openNapSlotChooser(draft);
                return;
            case DIALOG_NAP_EDIT: {
                int slotIndex = dialogState.getInt(KEY_NAP_SLOT, -1);
                int slot = slotIndex - 1;
                if (slot >= 0 && slot < SettingsDialog.NAP_SLOT_COUNT) {
                    openNapEdit(slotIndex, mNapSlotVals[slot], mNapSlotUnits[slot], draft);
                }
                return;
            }
            default:
                break;
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (mActiveDialog != null && mActiveDialog.isShowing() && mActiveDialogType != null) {
            Bundle dialogState = new Bundle();
            dialogState.putString(KEY_DIALOG_TYPE, mActiveDialogType);
            dialogState.putBundle(KEY_DIALOG_DRAFT, mActiveDialog.onSaveInstanceState());
            AlarmEditDialog.writeOccurrence(dialogState, mActiveDialogAlarm);
            if (mActiveNapSlot > 0) {
                dialogState.putInt(KEY_NAP_SLOT, mActiveNapSlot);
            }
            out.putBundle(STATE_ACTIVE_DIALOG, dialogState);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == RingtonePickerActivity.PICK_SOUND && resultCode == RESULT_OK
                && data != null && mActiveDialog instanceof AlarmEditDialog && mActiveDialog.isShowing()) {
            ((AlarmEditDialog) mActiveDialog).applyRingtone(
                    data.getStringExtra(RingtonePickerActivity.EXTRA_SELECTED_URI),
                    data.getStringExtra(RingtonePickerActivity.EXTRA_SELECTED_TITLE),
                    data.getBooleanExtra(
                            RingtonePickerActivity.EXTRA_REQUIRES_PERSISTABLE_GRANT, false));
        } else if (requestCode == REQUEST_CODE_EXPORT_BACKUP && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            handleExportBackupResult(data.getData());
        } else if (requestCode == REQUEST_CODE_IMPORT_BACKUP && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            handleImportBackupResult(data.getData());
        }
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
        final AlarmBackupStorage.ImportResult result;
        final ReconcileReport report;

        BackupImportApplyOutcome(AlarmBackupStorage.ImportResult result, ReconcileReport report) {
            this.result = result;
            this.report = report;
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
        mBackupCoordinator.startExport(
                () -> {
                    String json = AlarmBackupStorage.exportJson(appContext, mAlarmStore);
                    AlarmBackupStorage.writeUtf8(appContext, destinationUri, json);
                },
                this::isUiActive,
                exported -> {
                    if (exported) {
                        AccessibilityFeedback.showBannerStatus(
                                mStatusBanner, R.string.backup_export_success);
                    } else {
                        AccessibilityFeedback.showBannerError(
                                mStatusBanner, R.string.backup_export_failed);
                    }
                });
    }

    private void handleImportBackupResult(Uri sourceUri) {
        Context appContext = getApplicationContext();
        mBackupCoordinator.startImportRead(
                () -> {
                    BackupDocument document = AlarmBackupStorage.readAndValidate(appContext, sourceUri);
                    List<StoredAlarm> existingSnapshot = mAlarmStore.loadAll();
                    return new BackupImportReadOutcome(document, existingSnapshot);
                },
                this::isUiActive,
                new BackupTransferCoordinator.ImportReadCallback<BackupImportReadOutcome>() {
                    @Override
                    public void onSuccess(BackupImportReadOutcome outcome) {
                        if (!outcome.existingSnapshot.isEmpty()) {
                            promptImportMode(outcome.document, outcome.existingSnapshot, false);
                        } else {
                            applyBackupImport(
                                    outcome.document, ImportMode.REPLACE, outcome.existingSnapshot);
                        }
                    }

                    @Override
                    public void onError(Exception error) {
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
                });
    }

    private void promptImportMode(
            BackupDocument document,
            List<StoredAlarm> expectedExisting,
            boolean concurrentChangeDetected) {
        if (!isUiActive()) {
            return;
        }
        int messageRes = concurrentChangeDetected
                ? R.string.backup_import_conflict_message
                : R.string.backup_import_mode_message;
        new AlertDialog.Builder(this)
                .setTitle(R.string.backup_import_mode_title)
                .setMessage(getString(messageRes, document.alarms.size()))
                .setPositiveButton(R.string.backup_import_merge,
                        (dialog, which) -> applyBackupImport(document, ImportMode.MERGE, expectedExisting))
                .setNegativeButton(R.string.backup_import_replace,
                        (dialog, which) -> applyBackupImport(document, ImportMode.REPLACE, expectedExisting))
                .setNeutralButton(R.string.cancel, null)
                .show();
    }

    private void applyBackupImport(
            BackupDocument document, ImportMode mode, List<StoredAlarm> expectedExisting) {
        Context appContext = getApplicationContext();
        mBackupCoordinator.startImportApply(
                () -> {
                    AlarmBackupStorage.ImportResult importResult = AlarmBackupStorage.applyImport(
                            appContext,
                            mAlarmStore,
                            mApplication.registrationGateway(),
                            document,
                            mode,
                            expectedExisting);
                    ReconcileReport reconcileReport = null;
                    if (!importResult.conflictDetected) {
                        reconcileReport = mApplication.reconciler()
                                .reconcile(ReconcileReason.BACKUP_RESTORED);
                        mApplication.ringtoneUriPermissionManager()
                                .pruneUnreferencedPermissions(mAlarmStore.loadAll());
                    }
                    return new BackupImportApplyOutcome(importResult, reconcileReport);
                },
                this::isUiActive,
                new BackupTransferCoordinator.ImportApplyCallback<BackupImportApplyOutcome>() {
                    @Override
                    public void onSuccess(BackupImportApplyOutcome outcome) {
                        AlarmBackupStorage.ImportResult result = outcome.result;
                        if (result.conflictDetected) {
                            loadAlarms();
                            promptImportMode(document, result.latestExistingAlarms, true);
                            return;
                        }
                        if (result.holidayUrlChanged) {
                            HolidaySyncManager.checkAndSyncAuto(
                                    MainActivity.this, mHolidayRulesListener);
                        }
                        String message = getString(
                                R.string.backup_import_success, result.importedAlarmCount);
                        if (result.ringtoneFallbackCount > 0) {
                            message = message + "\n" + getString(
                                    R.string.backup_import_ringtone_fallback,
                                    result.ringtoneFallbackCount);
                        }
                        AccessibilityFeedback.showBannerStatus(mStatusBanner, message);
                        if (result.languageChanged) {
                            recreate();
                            return;
                        }
                        loadNapPresets();
                        updateNapButtons();
                        List<StoredAlarm> alarms = loadAlarms();
                        mProtectionPresenter.present(outcome.report, alarms);
                    }

                    @Override
                    public void onError(RuntimeException error) {
                        showImportError(R.string.backup_import_read_failed);
                    }
                });
    }

    private void showImportError(int messageRes) {
        if (!isUiActive()) {
            return;
        }
        new AlarmConfirmDialog.Builder(this)
                .setTitle(R.string.backup_import_failed_title)
                .setMessage(messageRes)
                .setPositiveButton(R.string.confirm, null)
                .show();
    }

    @Override
    protected void onDestroy() {
        HolidaySyncManager.removeRulesUpdatedListener(mHolidayRulesListener);
        if (mActiveDialog != null) {
            Dialog dialog = mActiveDialog;
            clearActiveDialog();
            dialog.dismiss();
        }
        mProtectionPresenter.dispose();
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        mApplication.audioGate().observe(mRingChanged);
        DirectBootStorage.alarmPreferences(this)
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
        DirectBootStorage.alarmPreferences(this)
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
        for (int i = 0; i < SettingsDialog.NAP_SLOT_COUNT; i++) {
            final int index = i;
            final int slotNumber = i + 1;
            mNapButtons[i].setOnClickListener(
                    v -> triggerQuickNapBySlot(slotNumber, mNapSlotVals[index], mNapSlotUnits[index]));
            mNapButtons[i].setOnLongClickListener(v -> {
                openNapEdit(slotNumber, mNapSlotVals[index], mNapSlotUnits[index]);
                return true;
            });
            attachNapLongClickAccessibilityAction(mNapButtons[i]);
        }
    }

    private void attachNapLongClickAccessibilityAction(Button button) {
        button.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                        AccessibilityNodeInfo.ACTION_LONG_CLICK,
                        getString(R.string.nap_edit_action_label)));
            }
        });
    }

    private void openNapSlotChooser(Bundle draft) {
        CharSequence[] options = new CharSequence[SettingsDialog.NAP_SLOT_COUNT];
        for (int i = 0; i < SettingsDialog.NAP_SLOT_COUNT; i++) {
            options[i] = getString(
                    R.string.nap_slot_option,
                    getString(NAP_SLOT_LABEL_RES[i]),
                    formatNapDurationSpoken(mNapSlotVals[i], mNapSlotUnits[i]));
        }
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.nap_edit_title)
                .setItems(options, (d, which) -> {
                    if (which >= 0 && which < SettingsDialog.NAP_SLOT_COUNT) {
                        openNapEdit(which + 1, mNapSlotVals[which], mNapSlotUnits[which]);
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .create();
        showTrackedDialog(DIALOG_NAP_CHOOSER, dialog, null, -1, draft);
    }

    private void openNapEdit(int slotIndex, int currentVal, String currentUnit) {
        openNapEdit(slotIndex, currentVal, currentUnit, null);
    }

    private void openNapEdit(int slotIndex, int currentVal, String currentUnit, Bundle draft) {
        NapEditDialog dialog = new NapEditDialog(this, slotIndex, currentVal, currentUnit, (idx, newVal, newUnit) -> {
            int slot = idx - 1;
            if (slot < 0 || slot >= SettingsDialog.NAP_SLOT_COUNT) {
                return;
            }
            SharedPreferences prefs = DirectBootStorage.alarmPreferences(this);
            prefs.edit()
                    .putInt(SettingsDialog.NAP_SLOT_VAL_KEYS[slot], newVal)
                    .putString(SettingsDialog.NAP_SLOT_UNIT_KEYS[slot], newUnit)
                    .apply();
            loadNapPresets();
            updateNapButtons();
            AccessibilityFeedback.showBannerStatus(mStatusBanner, R.string.toast_save_success);
        });
        showTrackedDialog(DIALOG_NAP_EDIT, dialog, null, slotIndex, draft);
    }

    private void loadNapPresets() {
        SharedPreferences prefs = DirectBootStorage.alarmPreferences(this);
        for (int i = 0; i < SettingsDialog.NAP_SLOT_COUNT; i++) {
            mNapSlotVals[i] = prefs.getInt(
                    SettingsDialog.NAP_SLOT_VAL_KEYS[i], SettingsDialog.NAP_SLOT_DEFAULTS[i]);
            mNapSlotUnits[i] = prefs.getString(
                    SettingsDialog.NAP_SLOT_UNIT_KEYS[i], SettingsDialog.UNIT_MINUTES);
        }
    }

    private void updateNapButtons() {
        for (int i = 0; i < SettingsDialog.NAP_SLOT_COUNT; i++) {
            mNapButtons[i].setText(formatNapButtonText(mNapSlotVals[i], mNapSlotUnits[i]));
            mNapButtons[i].setContentDescription(
                    formatNapButtonContentDescription(mNapSlotVals[i], mNapSlotUnits[i]));
        }
    }

    private String formatNapButtonText(int val, String unit) {
        String unitSuffix = SettingsDialog.UNIT_HOURS.equals(unit) ? getString(R.string.unit_hr_short) : getString(R.string.unit_min_short);
        return val + unitSuffix;
    }

    private String formatNapDurationSpoken(int val, String unit) {
        int resId;
        if (SettingsDialog.UNIT_HOURS.equals(unit)) {
            resId = val == 1 ? R.string.nap_duration_hours_one : R.string.nap_duration_hours_other;
        } else {
            resId = val == 1 ? R.string.nap_duration_minutes_one : R.string.nap_duration_minutes_other;
        }
        return getString(resId, val);
    }

    private String formatNapButtonContentDescription(int val, String unit) {
        return getString(R.string.nap_button_desc, formatNapDurationSpoken(val, unit));
    }

    private void triggerQuickNapBySlot(int slotIndex, int val, String unit) {
        boolean hours = SettingsDialog.UNIT_HOURS.equals(unit);
        if ((!hours && !SettingsDialog.UNIT_MINUTES.equals(unit)) || !NapDuration.valid(val, hours)) {
            AccessibilityFeedback.showBannerError(mStatusBanner, R.string.nap_preset_invalid);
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
                getString(R.string.quick_nap_label, unitLabel),
                true, // isQuickNap
                null,
                null,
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
        AccessibilityFeedback.showBannerStatus(
                mStatusBanner, getString(R.string.toast_nap_scheduled, when));
    }

    private enum SaveAlarmOutcome {
        SAVED,
        SAVED_UNREGISTERED,
        STALE,
        PERMISSION_DENIED,
        SAVE_FAILED
    }

    private final AlarmEditDialog.OnAlarmSavedListener mSavedListener = new AlarmEditDialog.OnAlarmSavedListener() {
        @Override
        public boolean onAlarmSaved(
                AlarmListAdapter.AlarmItemModel item, boolean requiresPersistableGrant) {
            SaveAlarmOutcome outcome = saveAlarmWithRingtone(item, requiresPersistableGrant);
            if (outcome == SaveAlarmOutcome.PERMISSION_DENIED) {
                showEditorOrBannerError(R.string.ringtone_permission_error);
                return false;
            }
            if (outcome == SaveAlarmOutcome.SAVE_FAILED) {
                showEditorOrBannerError(R.string.ring_command_retry);
                return false;
            }
            if (outcome != SaveAlarmOutcome.SAVED) {
                return true;
            }

            // Report the schedule that was actually persisted (holidays, repeat mode,
            // and skip dates included) instead of a hand-rolled next-day estimate.
            StoredAlarm persisted = findLoadedAlarm(item.id);
            long triggerAtMs = persisted != null ? persisted.nextTriggerAtMs : 0L;
            long nowMs = System.currentTimeMillis();
            if (persisted != null && persisted.enabled && triggerAtMs > nowMs) {
                AccessibilityFeedback.showBannerStatus(
                        mStatusBanner,
                        getString(R.string.toast_alarm_ring_in,
                                RingCountdownFormatter.format(MainActivity.this, triggerAtMs - nowMs)));
            } else {
                AccessibilityFeedback.showBannerStatus(mStatusBanner, R.string.toast_save_success);
            }
            return true;
        }

        @Override
        public void onAlarmDeleted(AlarmListAdapter.AlarmItemModel item) {
            deleteAlarm(item);
        }
    };

    private void showEditorOrBannerError(int messageRes) {
        if (mActiveDialog instanceof AlarmEditDialog && mActiveDialog.isShowing()) {
            ((AlarmEditDialog) mActiveDialog).showError(messageRes);
        } else {
            AccessibilityFeedback.showBannerError(mStatusBanner, messageRes);
        }
    }

    private void deleteAlarm(AlarmListAdapter.AlarmItemModel item) {
        if (!isCurrent(item)) {
            return;
        }
        removeAlarm(item.id);
        AccessibilityFeedback.showBannerStatus(mStatusBanner, R.string.toast_delete_success);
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
            AccessibilityFeedback.showBannerStatus(mStatusBanner, R.string.toast_alarm_deleted_no_dates);
            return;
        }
        if (!hasFutureRing) {
            target.isEnabled = false;
        }
        if (!saveAlarm(target)) {
            return;
        }
        AccessibilityFeedback.showBannerStatus(
                mStatusBanner,
                hasFutureRing ? R.string.toast_skips_saved : R.string.toast_alarm_disabled_no_dates);
    }

    private List<StoredAlarm> loadAlarms() {
        mCountdownHandler.removeCallbacks(mListRefresh);
        mAlarms.clear();
        List<StoredAlarm> loaded = mAlarmStore.loadAll();
        for (StoredAlarm alarm : loaded) {
            mAlarms.add(toViewModel(alarm));
        }
        sortAlarms();
        updateView();
        return loaded;
    }

    private StoredAlarm findLoadedAlarm(long alarmId) {
        for (AlarmListAdapter.AlarmItemModel candidate : mAlarms) {
            if (candidate.id == alarmId) {
                return candidate.original;
            }
        }
        return null;
    }

    private void removeAlarm(long id) {
        mAlarmStore.delete(id);
        reconcileAlarmAndPresent(id);
        mApplication.ringtoneUriPermissionManager()
                .pruneUnreferencedPermissions(mAlarmStore.loadAll());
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
            AccessibilityFeedback.showBannerError(mStatusBanner, R.string.alarm_changed_retry);
            return false;
        }
        return true;
    }

    private boolean saveAlarm(AlarmListAdapter.AlarmItemModel item) {
        return saveAlarmWithRingtone(item, false) == SaveAlarmOutcome.SAVED;
    }

    private SaveAlarmOutcome saveAlarmWithRingtone(
            AlarmListAdapter.AlarmItemModel item, boolean requiresPersistableGrant) {
        if (!isCurrent(item)) {
            return SaveAlarmOutcome.STALE;
        }
        StoredAlarm updated = item.toStoredAlarm();
        RingtoneUriPermissionManager.SaveStatus status =
                mApplication.ringtoneUriPermissionManager().commitAlarmRingtoneSave(
                        updated.ringtoneUri,
                        requiresPersistableGrant,
                        () -> {
                            mAlarmStore.save(updated);
                            return true;
                        },
                        mAlarmStore::loadAll);
        if (status == RingtoneUriPermissionManager.SaveStatus.PERMISSION_DENIED) {
            return SaveAlarmOutcome.PERMISSION_DENIED;
        }
        if (status == RingtoneUriPermissionManager.SaveStatus.SAVE_FAILED) {
            return SaveAlarmOutcome.SAVE_FAILED;
        }
        if (updated.enabled && updated.occurrenceId.isEmpty()) {
            cancelAlarmInSystem(updated.id);
        }
        boolean registered = confirmRegistration(updated, reconcileAlarmAndPresent(updated.id));
        return registered ? SaveAlarmOutcome.SAVED : SaveAlarmOutcome.SAVED_UNREGISTERED;
    }

    private boolean confirmRegistration(StoredAlarm alarm, ReconcileReport report) {
        if (alarm.enabled && (!report.completed || report.failedAlarmIds.contains(alarm.id))) {
            mAlarmListView.setSelection(0);
            AccessibilityFeedback.showBannerError(mStatusBanner, R.string.registration_not_saved);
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
        refreshNextAlarm(System.currentTimeMillis());
    }

    private void refreshNextAlarm(long now) {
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
            List<StoredAlarm> alarms = loadAlarms();
            mProtectionPresenter.present(report, alarms);
        }
    }

    private ReconcileReport reconcileAndPresent() {
        ReconcileReport report = reconcileForLifecycle(ReconcileReason.APP_RESUME);
        List<StoredAlarm> alarms = loadAlarms();
        mApplication.ringtoneUriPermissionManager()
                .pruneUnreferencedPermissions(alarms);
        mProtectionPresenter.present(report, alarms);
        return report;
    }

    private ReconcileReport reconcileForLifecycle(ReconcileReason defaultReason) {
        return AutoBackupRestorePolicy.reconcileForLifecycle(
                defaultReason,
                () -> SharedPreferencesAlarmScheduleStore.hasPendingRestoreReconcile(this),
                reason -> mApplication.reconciler().reconcile(reason),
                () -> SharedPreferencesAlarmScheduleStore.clearPendingRestoreReconcile(this),
                message -> Log.e(TAG, message));
    }

    private ReconcileReport reconcileAlarmAndPresent(long alarmId) {
        ReconcileReport report = mApplication.reconciler().reconcileAlarm(alarmId);
        List<StoredAlarm> alarms = loadAlarms();
        mProtectionPresenter.present(report, alarms);
        return report;
    }

    private AlarmListAdapter.AlarmItemModel toViewModel(StoredAlarm alarm) {
        AlarmListAdapter.AlarmItemModel item = new AlarmListAdapter.AlarmItemModel(
                alarm.id, alarm.hour, alarm.minute, alarm.enabled, alarm.repeatMode,
                alarm.daysBitmask, alarm.label, alarm.quickNap, alarm.ringtoneUri,
                alarm.ringtoneTitle, alarm.vibrateEnabled, alarm.crescendoSeconds,
                alarm.targetVolumePercent, alarm.vibrationPattern, alarm.vibrationIntensity,
                new ArrayList<>(alarm.skippedDates), alarm.targetDate, alarm.intervalDays,
                alarm.anchorDate, alarm.snoozeIntervalMinutes, alarm.snoozeMaxCount);
        item.original = alarm;
        item.nextTriggerAtMs = alarm.nextTriggerAtMs;
        return item;
    }
}
