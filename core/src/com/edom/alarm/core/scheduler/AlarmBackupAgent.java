package com.edom.alarm.core.scheduler;

import android.app.backup.BackupAgent;
import android.app.backup.BackupDataInput;
import android.app.backup.BackupDataOutput;
import android.content.Context;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import com.edom.alarm.ui.HolidaySyncManager;
import java.io.IOException;
import java.time.ZoneId;

/**
 * Custom Auto Backup agent that strips transient runtime delivery state after a full restore
 * and reconciles all enabled alarms with AlarmManager.
 */
public final class AlarmBackupAgent extends BackupAgent {
    private static final String TAG = "SmartAlarm:BackupAgent";

    @Override
    public void onBackup(
            ParcelFileDescriptor oldState,
            BackupDataOutput data,
            ParcelFileDescriptor newState) throws IOException {
        // Auto Backup handles full file backup using backup_rules.xml / data_extraction_rules.xml.
    }

    @Override
    public void onRestore(
            BackupDataInput data,
            int appVersionCode,
            ParcelFileDescriptor newState) throws IOException {
        // Auto Backup handles full file restore; post-restore reconciliation runs in onRestoreFinished.
    }

    @Override
    public void onRestoreFinished() {
        super.onRestoreFinished();
        Context context = getApplicationContext() != null ? getApplicationContext() : this;
        try {
            if (context instanceof AlarmApplication) {
                ((AlarmApplication) context).ensureStorageMigrated();
            } else {
                DirectBootStorage.migrateIfNeeded(context);
            }
            SharedPreferencesAlarmScheduleStore store =
                    new SharedPreferencesAlarmScheduleStore(context);
            AutoBackupRestorePolicy.RestoreGateway restoreGateway =
                    new AutoBackupRestorePolicy.RestoreGateway() {
                        @Override
                        public void sanitizeRestoredState() {
                            store.sanitizeRestoredState();
                        }

                        @Override
                        public boolean clearPendingRestoreReconcile() {
                            return store.clearPendingRestoreReconcile();
                        }
                    };

            AlarmScheduleReconciler reconciler;
            if (context instanceof AlarmApplication) {
                reconciler = ((AlarmApplication) context).reconciler();
            } else {
                // During Auto Backup restore Android may instantiate a restricted Application.
                AlarmRingingService.ensureChannel(context);
                NextOccurrenceCalculator calculator = new DefaultNextOccurrenceCalculator(
                        date -> HolidaySyncManager.isStatutoryWorkday(context, date));
                AlarmCapabilityEvaluator capabilityEvaluator =
                        new AlarmCapabilityEvaluator(context);
                AlarmSystemScheduler scheduler =
                        new AlarmSystemScheduler(context, capabilityEvaluator);
                reconciler = new AlarmScheduleReconciler(
                        store,
                        calculator,
                        scheduler,
                        System::currentTimeMillis,
                        ZoneId::systemDefault,
                        alarm -> ExpiredAlarmPolicy.shouldDeleteExpired(context));
            }
            AutoBackupRestorePolicy.finishRestore(
                    restoreGateway,
                    () -> reconciler.reconcile(ReconcileReason.BACKUP_RESTORED),
                    message -> Log.e(TAG, message));
        } catch (RuntimeException failure) {
            Log.w(TAG, "Failed to reconcile alarms after Auto Backup restore", failure);
        }
    }
}
