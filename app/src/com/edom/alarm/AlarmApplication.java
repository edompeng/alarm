package com.edom.alarm;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import com.edom.alarm.core.scheduler.AlarmAudioGate;
import com.edom.alarm.core.scheduler.AlarmCapabilityEvaluator;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import com.edom.alarm.core.scheduler.AlarmRegistrationGateway;
import com.edom.alarm.core.scheduler.AlarmRingingService;
import com.edom.alarm.core.scheduler.AlarmScheduleReconciler;
import com.edom.alarm.core.scheduler.AlarmScheduleStore;
import com.edom.alarm.core.scheduler.AlarmSystemScheduler;
import com.edom.alarm.core.scheduler.AlarmTriggerReceiver;
import com.edom.alarm.core.scheduler.AndroidRingtoneUriPermissionGateway;
import com.edom.alarm.core.scheduler.CrescendoPolicy;
import com.edom.alarm.core.scheduler.DefaultNextOccurrenceCalculator;
import com.edom.alarm.core.scheduler.DirectBootStorage;
import com.edom.alarm.core.scheduler.DirectBootStoragePolicy;
import com.edom.alarm.core.scheduler.ExpiredAlarmPolicy;
import com.edom.alarm.core.scheduler.NextOccurrenceCalculator;
import com.edom.alarm.core.scheduler.RingtoneUriPermissionManager;
import com.edom.alarm.core.scheduler.SharedPreferencesAlarmScheduleStore;
import com.edom.alarm.ui.AppUpdates;
import com.edom.alarm.ui.BackupTransferCoordinator;
import com.edom.alarm.ui.HolidaySyncManager;
import com.edom.alarm.ui.HolidaySyncState;
import com.edom.alarm.ui.LocalizationManager;
import java.time.ZoneId;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Process-wide composition root for Direct Boot-aware alarm delivery dependencies. */
public final class AlarmApplication extends Application {
    private static final ExecutorService BACKUP_IO_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private final AlarmAudioGate audioGate = new AlarmAudioGate();
    private AppUpdates appUpdates;
    private HolidaySyncState holidaySync;
    private BackupTransferCoordinator backupCoordinator;
    private AlarmScheduleStore alarmStore;
    private NextOccurrenceCalculator nextOccurrenceCalculator;
    private AlarmCapabilityEvaluator capabilityEvaluator;
    private AlarmSystemScheduler registrationGateway;
    private AlarmScheduleReconciler reconciler;
    private AlarmTriggerReceiver.ServiceHandoff serviceHandoff;
    private RingtoneUriPermissionManager ringtoneUriPermissionManager;

    @Override
    public void onCreate() {
        super.onCreate();
        ringtoneUriPermissionManager = new RingtoneUriPermissionManager(
                new AndroidRingtoneUriPermissionGateway(this));
        DirectBootStorage.initializeApplication(this, () -> {
            Context storageContext = DirectBootStorage.deviceProtectedContext(this);
            AlarmRingingService.ensureChannel(storageContext);
            alarmStore = new SharedPreferencesAlarmScheduleStore(storageContext);
            nextOccurrenceCalculator = new DefaultNextOccurrenceCalculator(
                    date -> HolidaySyncManager.isStatutoryWorkday(storageContext, date));
            capabilityEvaluator = new AlarmCapabilityEvaluator(this);
            registrationGateway = new AlarmSystemScheduler(this, capabilityEvaluator);
            reconciler = new AlarmScheduleReconciler(
                    alarmStore,
                    nextOccurrenceCalculator,
                    registrationGateway,
                    System::currentTimeMillis,
                    ZoneId::systemDefault,
                    alarm -> ExpiredAlarmPolicy.shouldDeleteExpired(storageContext));
            serviceHandoff = alarm -> startForegroundService(createRingingIntent(alarm));
            HolidaySyncManager.preloadAsync(
                    storageContext,
                    () -> {
                        if (reconciler != null) {
                            reconciler.reconcile(ReconcileReason.HOLIDAY_RULES_CHANGED);
                        }
                    });
        });
    }

    /**
     * Completes deferred CE-to-DE migration once the user unlocks, refreshing store and
     * reconciler references if the process was created before first unlock.
     */
    public synchronized boolean ensureStorageMigrated() {
        DirectBootStoragePolicy.MigrationOutcome outcome = DirectBootStorage.migrateIfNeeded(this);
        if (outcome == DirectBootStoragePolicy.MigrationOutcome.MIGRATED) {
            HolidaySyncManager.invalidateCache();
            Context storageContext = DirectBootStorage.deviceProtectedContext(this);
            alarmStore = new SharedPreferencesAlarmScheduleStore(storageContext);
            reconciler = new AlarmScheduleReconciler(
                    alarmStore,
                    nextOccurrenceCalculator,
                    registrationGateway,
                    System::currentTimeMillis,
                    ZoneId::systemDefault,
                    alarm -> ExpiredAlarmPolicy.shouldDeleteExpired(storageContext));
            HolidaySyncManager.preloadAsync(
                    storageContext,
                    () -> {
                        if (reconciler != null) {
                            reconciler.reconcile(ReconcileReason.HOLIDAY_RULES_CHANGED);
                        }
                    });
            return true;
        }
        return false;
    }

    public static AlarmApplication from(Context context) {
        Context application = context.getApplicationContext();
        if (!(application instanceof AlarmApplication)) {
            throw new IllegalStateException("AlarmApplication is not installed");
        }
        return (AlarmApplication) application;
    }

    public AppUpdates appUpdates() {
        if (appUpdates == null) appUpdates = new AppUpdates(this);
        return appUpdates;
    }

    public HolidaySyncState holidaySync() {
        if (holidaySync == null) {
            holidaySync = new HolidaySyncState((HolidaySyncState.CancellableSyncRunner) (url, callback) ->
                    HolidaySyncManager.syncManual(
                            LocalizationManager.wrapContext(this),
                            url,
                            new HolidaySyncManager.OnSyncCallback() {
                                @Override
                                public void onSuccess(int year, int holidayCount, int workdayCount) {
                                    callback.onSuccess(year, holidayCount, workdayCount);
                                }

                                @Override
                                public void onError(String errorMessage) {
                                    callback.onError(errorMessage);
                                }

                                @Override
                                public void onError(
                                        com.edom.alarm.ui.HolidaySyncCoordinator.FailurePhase phase,
                                        String errorMessage) {
                                    callback.onError(phase, errorMessage);
                                }
                            },
                            () -> reconciler.reconcile(ReconcileReason.HOLIDAY_RULES_CHANGED)));
        }
        return holidaySync;
    }

    public BackupTransferCoordinator backupCoordinator() {
        if (backupCoordinator == null) {
            backupCoordinator = new BackupTransferCoordinator(
                    BACKUP_IO_EXECUTOR, MAIN_HANDLER::post);
        }
        return backupCoordinator;
    }

    public AlarmAudioGate audioGate() {
        return audioGate;
    }

    public AlarmScheduleStore alarmStore() {
        return alarmStore;
    }

    public NextOccurrenceCalculator nextOccurrenceCalculator() {
        return nextOccurrenceCalculator;
    }

    public AlarmCapabilityEvaluator capabilityEvaluator() {
        return capabilityEvaluator;
    }

    public AlarmRegistrationGateway registrationGateway() {
        return registrationGateway;
    }

    public AlarmScheduleReconciler reconciler() {
        return reconciler;
    }

    public AlarmTriggerReceiver.ServiceHandoff serviceHandoff() {
        return serviceHandoff;
    }

    public RingtoneUriPermissionManager ringtoneUriPermissionManager() {
        return ringtoneUriPermissionManager;
    }

    private Intent createRingingIntent(StoredAlarm alarm) {
        CrescendoPolicy crescendo = SharedPreferencesAlarmScheduleStore.crescendoPolicy(this, alarm);
        return new Intent(this, AlarmRingingService.class)
                .setAction(AlarmRingingService.ACTION_START)
                .putExtra(AlarmRingingService.EXTRA_ALARM_ID, alarm.id)
                .putExtra(AlarmRingingService.EXTRA_OCCURRENCE_ID, alarm.occurrenceId)
                .putExtra(AlarmTriggerReceiver.EXTRA_TRIGGER_AT_MS, alarm.nextTriggerAtMs)
                .putExtra(AlarmRingingService.EXTRA_RINGTONE_URI, alarm.ringtoneUri)
                .putExtra(AlarmRingingService.EXTRA_VIBRATE_ENABLED, alarm.vibrateEnabled)
                .putExtra(AlarmRingingService.EXTRA_CRESCENDO_SECONDS, crescendo.effectiveSeconds)
                .putExtra(AlarmRingingService.EXTRA_TARGET_VOLUME_PERCENT, alarm.targetVolumePercent)
                .putExtra(AlarmRingingService.EXTRA_VIBRATION_PATTERN, alarm.vibrationPattern)
                .putExtra(AlarmRingingService.EXTRA_VIBRATION_INTENSITY, alarm.vibrationIntensity);
    }
}
