package com.edom.alarm.ui;

import com.edom.alarm.ui.HolidaySyncCoordinator.FailurePhase;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Process-wide main-thread state for manual statutory holiday synchronization.
 * Modeled on {@link AppUpdates} so settings dialogs can observe in-flight progress,
 * cancel active requests, and consume one-shot completion outcomes across activity recreation.
 */
public final class HolidaySyncState {

    public interface ResultCallback {
        void onSuccess(int year, int holidayCount, int workdayCount);
        void onError(String errorMessage);

        default void onError(FailurePhase failurePhase, String errorMessage) {
            onError(errorMessage);
        }
    }

    public interface SyncRunner {
        void run(String url, ResultCallback callback);
    }

    public interface CancellableSyncRunner {
        Runnable run(String url, ResultCallback callback);
    }

    public static final class Outcome {
        public final boolean success;
        public final int year;
        public final int holidayCount;
        public final int workdayCount;
        public final FailurePhase failurePhase;
        public final String errorMessage;

        private Outcome(
                boolean success,
                int year,
                int holidayCount,
                int workdayCount,
                FailurePhase failurePhase,
                String errorMessage) {
            this.success = success;
            this.year = year;
            this.holidayCount = holidayCount;
            this.workdayCount = workdayCount;
            this.failurePhase = failurePhase != null ? failurePhase : FailurePhase.NONE;
            this.errorMessage = errorMessage;
        }

        public static Outcome success(int year, int holidayCount, int workdayCount) {
            return new Outcome(true, year, holidayCount, workdayCount, FailurePhase.NONE, null);
        }

        public static Outcome error(String errorMessage) {
            return error(FailurePhase.NETWORK, errorMessage);
        }

        public static Outcome error(FailurePhase failurePhase, String errorMessage) {
            FailurePhase phase = failurePhase != null && failurePhase != FailurePhase.NONE
                    ? failurePhase : FailurePhase.NETWORK;
            return new Outcome(false, 0, 0, 0, phase, errorMessage != null ? errorMessage : "");
        }
    }

    private final CancellableSyncRunner runner;
    private final Set<Runnable> observers = new LinkedHashSet<>();
    private boolean syncing;
    private Outcome pendingOutcome;
    private int generation;
    private Runnable activeCancelHandle;

    public HolidaySyncState(SyncRunner runner) {
        this((url, callback) -> {
            runner.run(url, callback);
            return null;
        });
    }

    public HolidaySyncState(CancellableSyncRunner runner) {
        this.runner = runner;
    }

    public void observe(Runnable observer) {
        observers.add(observer);
        observer.run();
    }

    public void remove(Runnable observer) {
        observers.remove(observer);
    }

    public boolean isSyncing() {
        return syncing;
    }

    public Outcome peekOutcome() {
        return pendingOutcome;
    }

    public Outcome consumeOutcome() {
        Outcome outcome = pendingOutcome;
        pendingOutcome = null;
        return outcome;
    }

    public boolean startSync(String url) {
        if (syncing) {
            return false;
        }
        int id = ++generation;
        syncing = true;
        pendingOutcome = null;
        activeCancelHandle = null;
        notifyObservers();
        Runnable cancelHandle = runner.run(url, new ResultCallback() {
            @Override
            public void onSuccess(int year, int holidayCount, int workdayCount) {
                if (generation != id) {
                    return;
                }
                syncing = false;
                activeCancelHandle = null;
                pendingOutcome = Outcome.success(year, holidayCount, workdayCount);
                notifyObservers();
            }

            @Override
            public void onError(String errorMessage) {
                onError(FailurePhase.NETWORK, errorMessage);
            }

            @Override
            public void onError(FailurePhase failurePhase, String errorMessage) {
                if (generation != id) {
                    return;
                }
                syncing = false;
                activeCancelHandle = null;
                pendingOutcome = Outcome.error(failurePhase, errorMessage);
                notifyObservers();
            }
        });
        if (generation == id && syncing) {
            activeCancelHandle = cancelHandle;
        }
        return true;
    }

    public boolean cancelSync() {
        if (!syncing) {
            return false;
        }
        generation++;
        syncing = false;
        pendingOutcome = null;
        Runnable handle = activeCancelHandle;
        activeCancelHandle = null;
        if (handle != null) {
            handle.run();
        }
        notifyObservers();
        return true;
    }

    private void notifyObservers() {
        for (Runnable observer : new ArrayList<>(observers)) {
            observer.run();
        }
    }
}
