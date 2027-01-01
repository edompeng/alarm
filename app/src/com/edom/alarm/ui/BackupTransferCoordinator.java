package com.edom.alarm.ui;

import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupDocument;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReport;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Process-wide coordinator for manual JSON backup export, import read, and import apply transfers.
 *
 * <p>Serializes all SAF I/O, ringtone checks, preference commits, and post-import reconciliation
 * on a dedicated single-thread background executor, posts UI updates back to the main thread,
 * guards against overlapping concurrent transfers, buffers undelivered completion outcomes across
 * activity rotation/recreation, retains in-memory confirmation/retry prompts without writing large
 * backup documents into Activity instance-state Bundles, and allows durable background work to
 * finish cleanly even if the originating activity finishes or is destroyed.
 */
public final class BackupTransferCoordinator {

    public enum TransferKind {
        EXPORT,
        IMPORT_READ,
        IMPORT_APPLY,
        SCHEDULE_RETRY
    }

    public static final class PendingImportConfirmation {
        public final BackupDocument document;
        public final List<StoredAlarm> expectedExisting;
        public final boolean concurrentChangeDetected;

        public PendingImportConfirmation(
                BackupDocument document,
                List<StoredAlarm> expectedExisting,
                boolean concurrentChangeDetected) {
            this.document = Objects.requireNonNull(document, "document");
            this.expectedExisting = expectedExisting == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(expectedExisting));
            this.concurrentChangeDetected = concurrentChangeDetected;
        }
    }

    public static final class PendingScheduleRetry {
        public final int importedAlarmCount;
        public final int ringtoneFallbackCount;
        public final int failedAlarmCount;

        public PendingScheduleRetry(
                int importedAlarmCount, int ringtoneFallbackCount, int failedAlarmCount) {
            this.importedAlarmCount = importedAlarmCount;
            this.ringtoneFallbackCount = ringtoneFallbackCount;
            this.failedAlarmCount = failedAlarmCount;
        }
    }

    public static final class ReconcileOutcome {
        public final boolean complete;
        public final int failedAlarmCount;
        public final boolean reconcileThrew;
        public final boolean cleanupThrew;

        public ReconcileOutcome(
                boolean complete,
                int failedAlarmCount,
                boolean reconcileThrew,
                boolean cleanupThrew) {
            this.complete = complete;
            this.failedAlarmCount = failedAlarmCount;
            this.reconcileThrew = reconcileThrew;
            this.cleanupThrew = cleanupThrew;
        }
    }

    public static ReconcileOutcome runPostCommitReconcile(
            Supplier<ReconcileReport> reconcileAction, Runnable postCleanupAction) {
        Objects.requireNonNull(reconcileAction, "reconcileAction");
        boolean complete = false;
        int failedAlarmCount = 0;
        boolean reconcileThrew = false;
        boolean cleanupThrew = false;
        try {
            ReconcileReport report = reconcileAction.get();
            if (report != null) {
                failedAlarmCount = report.failedAlarmIds.size();
                complete = report.completed && report.failedAlarmIds.isEmpty();
            }
        } catch (RuntimeException ignored) {
            reconcileThrew = true;
            complete = false;
        }
        if (postCleanupAction != null) {
            try {
                postCleanupAction.run();
            } catch (RuntimeException ignored) {
                cleanupThrew = true;
            }
        }
        return new ReconcileOutcome(complete, failedAlarmCount, reconcileThrew, cleanupThrew);
    }

    public static final class PendingOutcome {
        public final long transferId;
        public final TransferKind kind;
        public final boolean exportSuccess;
        public final Object result;
        public final Exception error;

        private PendingOutcome(
                long transferId,
                TransferKind kind,
                boolean exportSuccess,
                Object result,
                Exception error) {
            this.transferId = transferId;
            this.kind = kind;
            this.exportSuccess = exportSuccess;
            this.result = result;
            this.error = error;
        }
    }

    public interface ExportTask {
        void run() throws Exception;
    }

    public interface ExportCallback {
        void onComplete(boolean success);
    }

    public interface ImportReadTask<T> {
        T run() throws Exception;
    }

    public interface ImportReadCallback<T> {
        void onSuccess(T result);
        void onError(Exception error);
    }

    public interface ImportApplyTask<T> {
        T run();
    }

    public interface ImportApplyCallback<T> {
        void onSuccess(T result);
        void onError(RuntimeException error);
    }

    private final Executor backgroundExecutor;
    private final Consumer<Runnable> mainThreadPoster;
    private final AtomicBoolean inFlight = new AtomicBoolean(false);
    private final AtomicLong nextTransferId = new AtomicLong(0L);
    private final AtomicReference<PendingOutcome> pendingOutcome = new AtomicReference<>();
    private final AtomicReference<PendingImportConfirmation> pendingConfirmation =
            new AtomicReference<>();
    private final AtomicReference<PendingScheduleRetry> pendingScheduleRetry =
            new AtomicReference<>();
    private final Set<Runnable> observers = new CopyOnWriteArraySet<>();
    private volatile long activeTransferId = 0L;

    public BackupTransferCoordinator(
            Executor backgroundExecutor, Consumer<Runnable> mainThreadPoster) {
        this.backgroundExecutor = Objects.requireNonNull(backgroundExecutor, "backgroundExecutor");
        this.mainThreadPoster = Objects.requireNonNull(mainThreadPoster, "mainThreadPoster");
    }

    public boolean isInFlight() {
        return inFlight.get();
    }

    public long activeTransferId() {
        return activeTransferId;
    }

    public PendingImportConfirmation pendingConfirmation() {
        return pendingConfirmation.get();
    }

    public void setPendingConfirmation(PendingImportConfirmation confirmation) {
        pendingConfirmation.set(confirmation);
    }

    public void clearPendingConfirmation() {
        pendingConfirmation.set(null);
    }

    public PendingScheduleRetry pendingScheduleRetry() {
        return pendingScheduleRetry.get();
    }

    public void setPendingScheduleRetry(PendingScheduleRetry retry) {
        pendingScheduleRetry.set(retry);
    }

    public void clearPendingScheduleRetry() {
        pendingScheduleRetry.set(null);
    }

    public PendingOutcome consumePendingOutcome(long expectedTransferId) {
        while (true) {
            PendingOutcome current = pendingOutcome.get();
            if (current == null) {
                return null;
            }
            if (expectedTransferId > 0L && current.transferId != expectedTransferId) {
                return null;
            }
            if (pendingOutcome.compareAndSet(current, null)) {
                return current;
            }
        }
    }

    public void clearPendingOutcome() {
        pendingOutcome.set(null);
    }

    public void observe(Runnable observer) {
        Objects.requireNonNull(observer, "observer");
        observers.add(observer);
        observer.run();
    }

    public void remove(Runnable observer) {
        if (observer != null) {
            observers.remove(observer);
        }
    }

    public boolean startExport(
            ExportTask task, BooleanSupplier uiActive, ExportCallback callback) {
        Objects.requireNonNull(task, "task");
        Objects.requireNonNull(uiActive, "uiActive");
        Objects.requireNonNull(callback, "callback");
        long transferId = beginTransfer();
        if (transferId == 0L) {
            return false;
        }
        try {
            backgroundExecutor.execute(() -> {
                boolean posted = false;
                try {
                    boolean success;
                    try {
                        task.run();
                        success = true;
                    } catch (Exception failed) {
                        success = false;
                    }
                    final boolean exported = success;
                    mainThreadPoster.accept(() -> {
                        if (uiActive.getAsBoolean()) {
                            finishTransfer(null);
                            callback.onComplete(exported);
                        } else {
                            finishTransfer(new PendingOutcome(
                                    transferId, TransferKind.EXPORT, exported, null, null));
                        }
                    });
                    posted = true;
                } finally {
                    if (!posted) {
                        postFinishOnly();
                    }
                }
            });
            return true;
        } catch (RuntimeException rejected) {
            finishTransfer(null);
            throw rejected;
        }
    }

    public <T> boolean startImportRead(
            ImportReadTask<T> task, BooleanSupplier uiActive, ImportReadCallback<T> callback) {
        Objects.requireNonNull(task, "task");
        Objects.requireNonNull(uiActive, "uiActive");
        Objects.requireNonNull(callback, "callback");
        long transferId = beginTransfer();
        if (transferId == 0L) {
            return false;
        }
        try {
            backgroundExecutor.execute(() -> {
                boolean posted = false;
                try {
                    T result = null;
                    Exception failure = null;
                    try {
                        result = task.run();
                    } catch (Exception error) {
                        failure = error;
                    }
                    final T parsed = result;
                    final Exception readError = failure;
                    mainThreadPoster.accept(() -> {
                        if (uiActive.getAsBoolean()) {
                            finishTransfer(null);
                            if (readError != null) {
                                callback.onError(readError);
                            } else {
                                callback.onSuccess(parsed);
                            }
                        } else {
                            finishTransfer(new PendingOutcome(
                                    transferId, TransferKind.IMPORT_READ, false, parsed, readError));
                        }
                    });
                    posted = true;
                } finally {
                    if (!posted) {
                        postFinishOnly();
                    }
                }
            });
            return true;
        } catch (RuntimeException rejected) {
            finishTransfer(null);
            throw rejected;
        }
    }

    public <T> boolean startImportApply(
            ImportApplyTask<T> task, BooleanSupplier uiActive, ImportApplyCallback<T> callback) {
        return startRuntimeTask(TransferKind.IMPORT_APPLY, task, uiActive, callback);
    }

    public <T> boolean startScheduleRetry(
            ImportApplyTask<T> task, BooleanSupplier uiActive, ImportApplyCallback<T> callback) {
        return startRuntimeTask(TransferKind.SCHEDULE_RETRY, task, uiActive, callback);
    }

    private <T> boolean startRuntimeTask(
            TransferKind kind,
            ImportApplyTask<T> task,
            BooleanSupplier uiActive,
            ImportApplyCallback<T> callback) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(task, "task");
        Objects.requireNonNull(uiActive, "uiActive");
        Objects.requireNonNull(callback, "callback");
        long transferId = beginTransfer();
        if (transferId == 0L) {
            return false;
        }
        try {
            backgroundExecutor.execute(() -> {
                boolean posted = false;
                try {
                    T result = null;
                    RuntimeException failure = null;
                    try {
                        result = task.run();
                    } catch (RuntimeException error) {
                        failure = error;
                    }
                    final T applied = result;
                    final RuntimeException applyError = failure;
                    mainThreadPoster.accept(() -> {
                        if (uiActive.getAsBoolean()) {
                            finishTransfer(null);
                            if (applyError != null) {
                                callback.onError(applyError);
                            } else {
                                callback.onSuccess(applied);
                            }
                        } else {
                            finishTransfer(new PendingOutcome(
                                    transferId, kind, false, applied, applyError));
                        }
                    });
                    posted = true;
                } finally {
                    if (!posted) {
                        postFinishOnly();
                    }
                }
            });
            return true;
        } catch (RuntimeException rejected) {
            finishTransfer(null);
            throw rejected;
        }
    }

    private long beginTransfer() {
        if (!inFlight.compareAndSet(false, true)) {
            return 0L;
        }
        long transferId = nextTransferId.incrementAndGet();
        activeTransferId = transferId;
        pendingOutcome.set(null);
        pendingConfirmation.set(null);
        pendingScheduleRetry.set(null);
        notifyObservers();
        return transferId;
    }

    private void finishTransfer(PendingOutcome undeliveredOutcome) {
        if (undeliveredOutcome != null) {
            pendingOutcome.set(undeliveredOutcome);
        }
        activeTransferId = 0L;
        if (inFlight.compareAndSet(true, false)) {
            notifyObservers();
        }
    }

    private void postFinishOnly() {
        try {
            mainThreadPoster.accept(() -> finishTransfer(null));
        } catch (RuntimeException ignored) {
            activeTransferId = 0L;
            inFlight.set(false);
        }
    }

    private void notifyObservers() {
        for (Runnable observer : observers) {
            observer.run();
        }
    }
}
