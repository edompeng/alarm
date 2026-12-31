package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReport;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Framework-free policy for sanitizing Android Auto Backup restored state and coordinating
 * post-restore reconciliation with first-launch fallback recovery.
 */
public final class AutoBackupRestorePolicy {
    /** Preference key storing pending missed-alarm outcomes that must be cleared on restore. */
    public static final String KEY_MISSED_OUTCOMES = "missed_alarm_outcomes";

    /** Device-specific runtime notification prompt marker that must not transfer across devices. */
    public static final String KEY_NOTIFICATIONS_REQUESTED = "notification_permission_requested";

    /**
     * Durable flag recorded during {@code onRestoreFinished} and cleared only after restored
     * alarms have been reconciled cleanly with {@code AlarmManager}.
     */
    public static final String KEY_PENDING_RESTORE_RECONCILE = "pending_restore_reconcile";

    private AutoBackupRestorePolicy() {}

    /** Platform boundary for atomic Auto Backup restore sanitization and pending flag tracking. */
    public interface RestoreGateway {
        /**
         * Persists sanitized alarms (dropping quick-naps and clearing runtime fields), removes
         * {@code missed_alarm_outcomes} and {@code notification_permission_requested}, and
         * records {@code pending_restore_reconcile = true}.
         */
        void sanitizeRestoredState();

        /** Clears {@code pending_restore_reconcile} after reconciliation succeeds. */
        void clearPendingRestoreReconcile();
    }

    /**
     * Filters and sanitizes restored alarms by dropping ephemeral quick-nap alarms and clearing
     * per-alarm runtime occurrence fields while preserving all durable schedule fields.
     */
    public static List<StoredAlarm> sanitizeRestoredAlarms(List<StoredAlarm> alarms) {
        Objects.requireNonNull(alarms, "alarms");
        List<StoredAlarm> sanitized = new ArrayList<>(alarms.size());
        for (StoredAlarm alarm : alarms) {
            Objects.requireNonNull(alarm, "alarm");
            if (alarm.quickNap) {
                continue;
            }
            sanitized.add(AlarmBackupCodec.sanitizeAlarm(alarm));
        }
        return Collections.unmodifiableList(sanitized);
    }

    /**
     * Runs post-restore sanitization, attempts immediate reconciliation, and clears the
     * pending-reconcile flag only when reconciliation completes with zero failed alarms.
     *
     * @return the reconciliation report, or {@code null} if background reconciliation failed.
     */
    public static ReconcileReport finishRestore(
            RestoreGateway gateway, Supplier<ReconcileReport> reconcileAction) {
        Objects.requireNonNull(gateway, "gateway");
        Objects.requireNonNull(reconcileAction, "reconcileAction");
        gateway.sanitizeRestoredState();
        ReconcileReport report = reconcileAction.get();
        if (shouldClearPendingRestoreReconcile(report)) {
            gateway.clearPendingRestoreReconcile();
        }
        return report;
    }

    /**
     * Selects the reconciliation reason for an app lifecycle pass, upgrading to
     * {@link ReconcileReason#BACKUP_RESTORED} whenever a restore reconciliation is still pending.
     */
    public static ReconcileReason reconcileReasonForLifecycle(
            boolean pendingRestoreReconcile, ReconcileReason defaultReason) {
        Objects.requireNonNull(defaultReason, "defaultReason");
        return pendingRestoreReconcile ? ReconcileReason.BACKUP_RESTORED : defaultReason;
    }

    /** Returns true only when reconciliation completed with no failed alarm registrations. */
    public static boolean shouldClearPendingRestoreReconcile(ReconcileReport report) {
        return report != null && report.completed && report.failedAlarmIds.isEmpty();
    }
}
