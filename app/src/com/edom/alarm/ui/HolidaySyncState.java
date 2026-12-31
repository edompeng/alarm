package com.edom.alarm.ui;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Process-wide main-thread state for manual statutory holiday synchronization.
 * Modeled on {@link AppUpdates} so settings dialogs can observe in-flight progress
 * and consume one-shot completion outcomes across activity recreation.
 */
public final class HolidaySyncState {

    public interface ResultCallback {
        void onSuccess(int year, int holidayCount, int workdayCount);
        void onError(String errorMessage);
    }

    public interface SyncRunner {
        void run(String url, ResultCallback callback);
    }

    public static final class Outcome {
        public final boolean success;
        public final int year;
        public final int holidayCount;
        public final int workdayCount;
        public final String errorMessage;

        private Outcome(boolean success, int year, int holidayCount, int workdayCount, String errorMessage) {
            this.success = success;
            this.year = year;
            this.holidayCount = holidayCount;
            this.workdayCount = workdayCount;
            this.errorMessage = errorMessage;
        }

        public static Outcome success(int year, int holidayCount, int workdayCount) {
            return new Outcome(true, year, holidayCount, workdayCount, null);
        }

        public static Outcome error(String errorMessage) {
            return new Outcome(false, 0, 0, 0, errorMessage != null ? errorMessage : "");
        }
    }

    private final SyncRunner runner;
    private final Set<Runnable> observers = new LinkedHashSet<>();
    private boolean syncing;
    private Outcome pendingOutcome;
    private int generation;

    public HolidaySyncState(SyncRunner runner) {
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
        notifyObservers();
        runner.run(url, new ResultCallback() {
            @Override
            public void onSuccess(int year, int holidayCount, int workdayCount) {
                if (generation != id) {
                    return;
                }
                syncing = false;
                pendingOutcome = Outcome.success(year, holidayCount, workdayCount);
                notifyObservers();
            }

            @Override
            public void onError(String errorMessage) {
                if (generation != id) {
                    return;
                }
                syncing = false;
                pendingOutcome = Outcome.error(errorMessage);
                notifyObservers();
            }
        });
        return true;
    }

    private void notifyObservers() {
        for (Runnable observer : new ArrayList<>(observers)) {
            observer.run();
        }
    }
}
