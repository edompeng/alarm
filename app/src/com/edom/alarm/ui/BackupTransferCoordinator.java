package com.edom.alarm.ui;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Process-wide coordinator for manual JSON backup export, import read, and import apply transfers.
 *
 * <p>Serializes all SAF I/O, ringtone checks, preference commits, and post-import reconciliation
 * on a dedicated single-thread background executor, posts UI updates back to the main thread,
 * guards against overlapping concurrent transfers, and allows durable background work to finish
 * cleanly even if the originating activity finishes or is destroyed.
 */
public final class BackupTransferCoordinator {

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
    private final Set<Runnable> observers = new CopyOnWriteArraySet<>();

    public BackupTransferCoordinator(
            Executor backgroundExecutor, Consumer<Runnable> mainThreadPoster) {
        this.backgroundExecutor = Objects.requireNonNull(backgroundExecutor, "backgroundExecutor");
        this.mainThreadPoster = Objects.requireNonNull(mainThreadPoster, "mainThreadPoster");
    }

    public boolean isInFlight() {
        return inFlight.get();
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
        if (!beginTransfer()) {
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
                        finishTransfer();
                        if (uiActive.getAsBoolean()) {
                            callback.onComplete(exported);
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
            finishTransfer();
            throw rejected;
        }
    }

    public <T> boolean startImportRead(
            ImportReadTask<T> task, BooleanSupplier uiActive, ImportReadCallback<T> callback) {
        Objects.requireNonNull(task, "task");
        Objects.requireNonNull(uiActive, "uiActive");
        Objects.requireNonNull(callback, "callback");
        if (!beginTransfer()) {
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
                        finishTransfer();
                        if (!uiActive.getAsBoolean()) {
                            return;
                        }
                        if (readError != null) {
                            callback.onError(readError);
                        } else {
                            callback.onSuccess(parsed);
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
            finishTransfer();
            throw rejected;
        }
    }

    public <T> boolean startImportApply(
            ImportApplyTask<T> task, BooleanSupplier uiActive, ImportApplyCallback<T> callback) {
        Objects.requireNonNull(task, "task");
        Objects.requireNonNull(uiActive, "uiActive");
        Objects.requireNonNull(callback, "callback");
        if (!beginTransfer()) {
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
                        finishTransfer();
                        if (!uiActive.getAsBoolean()) {
                            return;
                        }
                        if (applyError != null) {
                            callback.onError(applyError);
                        } else {
                            callback.onSuccess(applied);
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
            finishTransfer();
            throw rejected;
        }
    }

    private boolean beginTransfer() {
        if (!inFlight.compareAndSet(false, true)) {
            return false;
        }
        notifyObservers();
        return true;
    }

    private void finishTransfer() {
        if (inFlight.compareAndSet(true, false)) {
            notifyObservers();
        }
    }

    private void postFinishOnly() {
        try {
            mainThreadPoster.accept(this::finishTransfer);
        } catch (RuntimeException ignored) {
            inFlight.set(false);
        }
    }

    private void notifyObservers() {
        for (Runnable observer : observers) {
            observer.run();
        }
    }
}
