package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReport;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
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

        /**
         * Attempts to clear {@code pending_restore_reconcile} after reconciliation succeeds.
         *
         * @return {@code true} if the flag was durably cleared, or {@code false} if persistence
         *     failed and clearing should be retried on a future lifecycle pass.
         */
        boolean clearPendingRestoreReconcile();
    }

    /**
     * Filters and sanitizes restored alarms by dropping ephemeral quick-nap alarms and delegating
     * per-alarm sanitization to {@link AlarmBackupCodec#sanitizeAlarm(StoredAlarm)} so all
     * durable schedule fields (including recurrence dates and intervals) are preserved while
     * per-alarm runtime occurrence fields are cleared.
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
        return finishRestore(gateway, reconcileAction, null);
    }

    /**
     * Runs post-restore sanitization, attempts immediate reconciliation, and clears the
     * pending-reconcile flag only when reconciliation completes with zero failed alarms.
     * If clearing the flag fails (returns {@code false} or throws), the error is recorded via
     * {@code errorLogger} without crashing so a subsequent lifecycle pass can retry.
     *
     * @return the reconciliation report, or {@code null} if background reconciliation failed.
     */
    public static ReconcileReport finishRestore(
            RestoreGateway gateway,
            Supplier<ReconcileReport> reconcileAction,
            Consumer<String> errorLogger) {
        Objects.requireNonNull(gateway, "gateway");
        Objects.requireNonNull(reconcileAction, "reconcileAction");
        gateway.sanitizeRestoredState();
        ReconcileReport report = reconcileAction.get();
        if (shouldClearPendingRestoreReconcile(report)) {
            tryClearPendingRestoreReconcile(gateway::clearPendingRestoreReconcile, errorLogger);
        }
        return report;
    }

    /**
     * Runs a lifecycle reconciliation pass, upgrading to {@link ReconcileReason#BACKUP_RESTORED}
     * while a restore reconciliation is pending and clearing the flag best-effort on clean
     * completion. If clearing fails (returns {@code false} or throws), the failure is recorded via
     * {@code errorLogger} without crashing startup or resume so the next lifecycle pass can retry.
     */
    public static ReconcileReport reconcileForLifecycle(
            ReconcileReason defaultReason,
            BooleanSupplier hasPendingRestore,
            Function<ReconcileReason, ReconcileReport> reconcileAction,
            BooleanSupplier clearPendingRestore,
            Consumer<String> errorLogger) {
        Objects.requireNonNull(defaultReason, "defaultReason");
        Objects.requireNonNull(hasPendingRestore, "hasPendingRestore");
        Objects.requireNonNull(reconcileAction, "reconcileAction");
        Objects.requireNonNull(clearPendingRestore, "clearPendingRestore");
        boolean pendingRestore = hasPendingRestore.getAsBoolean();
        ReconcileReason reason = reconcileReasonForLifecycle(pendingRestore, defaultReason);
        ReconcileReport report = reconcileAction.apply(reason);
        if (pendingRestore && shouldClearPendingRestoreReconcile(report)) {
            tryClearPendingRestoreReconcile(clearPendingRestore, errorLogger);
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

    private static boolean tryClearPendingRestoreReconcile(
            BooleanSupplier clearPendingRestore, Consumer<String> errorLogger) {
        try {
            if (clearPendingRestore.getAsBoolean()) {
                return true;
            }
            logError(
                    errorLogger,
                    "Failed to commit removal of "
                            + KEY_PENDING_RESTORE_RECONCILE
                            + "; will retry on next lifecycle pass");
        } catch (RuntimeException failure) {
            String detail = failure.getMessage();
            logError(
                    errorLogger,
                    "Failed to clear "
                            + KEY_PENDING_RESTORE_RECONCILE
                            + "; will retry on next lifecycle pass"
                            + (detail == null || detail.isEmpty() ? "" : ": " + detail));
        }
        return false;
    }

    private static void logError(Consumer<String> errorLogger, String message) {
        if (errorLogger != null) {
            errorLogger.accept(message);
        }
    }
}
