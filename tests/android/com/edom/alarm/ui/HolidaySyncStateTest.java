package com.edom.alarm.ui;

import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertEquals;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertFalse;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertTrue;

import com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport;
import com.edom.alarm.ui.HolidaySyncCoordinator.FailurePhase;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class HolidaySyncStateTest {
    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite("HolidaySyncStateTest", HolidaySyncStateTest::run));
    }

    private static void run() {
        AtomicReference<HolidaySyncState.ResultCallback> inFlight = new AtomicReference<>();
        List<String> requestedUrls = new ArrayList<>();
        HolidaySyncState state = new HolidaySyncState((url, callback) -> {
            requestedUrls.add(url);
            inFlight.set(callback);
        });

        // Initial observer sees idle state immediately.
        AtomicInteger notifications = new AtomicInteger();
        Runnable firstObserver = notifications::incrementAndGet;
        state.observe(firstObserver);
        assertEquals(1, notifications.get(), "observe notifies immediately");
        assertFalse(state.isSyncing(), "initially idle");
        assertEquals(null, state.peekOutcome(), "no initial outcome");

        // Starting manual sync transitions to syncing and blocks duplicate requests.
        assertTrue(state.startSync("https://example.org/holidays.json"), "first sync starts");
        assertTrue(state.isSyncing(), "state reports syncing");
        assertEquals(2, notifications.get(), "observer notified when sync starts");
        assertFalse(state.startSync("https://example.org/other.json"), "duplicate sync rejected while busy");
        assertEquals(1, requestedUrls.size(), "runner invoked once");

        // Simulate activity destruction removing the old SettingsDialog observer before completion.
        state.remove(firstObserver);
        inFlight.get().onSuccess(2027, 12, 4);
        assertFalse(state.isSyncing(), "syncing cleared after success");
        assertEquals(2, notifications.get(), "removed observer is not notified");
        assertTrue(state.peekOutcome() != null && state.peekOutcome().success,
                "success outcome buffered across recreation");

        // Simulate recreated SettingsDialog observing and consuming the buffered outcome once.
        AtomicReference<HolidaySyncState.Outcome> consumed = new AtomicReference<>();
        Runnable recreatedObserver = () -> {
            if (!state.isSyncing()) {
                HolidaySyncState.Outcome outcome = state.consumeOutcome();
                if (outcome != null) {
                    consumed.set(outcome);
                }
            }
        };
        state.observe(recreatedObserver);
        assertTrue(consumed.get() != null && consumed.get().success, "recreated observer receives success");
        assertEquals(2027, consumed.get().year, "year preserved");
        assertEquals(12, consumed.get().holidayCount, "holiday count preserved");
        assertEquals(4, consumed.get().workdayCount, "workday count preserved");
        assertEquals(null, state.consumeOutcome(), "outcome consumed only once");

        // Error outcome while an observer is active is delivered and cleared upon consumption.
        consumed.set(null);
        assertTrue(state.startSync("https://example.org/bad.json"), "second sync starts");
        assertTrue(state.isSyncing(), "second sync in flight");
        inFlight.get().onError("HTTP 503");
        assertFalse(state.isSyncing(), "syncing cleared after error");
        assertTrue(consumed.get() != null && !consumed.get().success, "active observer receives error");
        assertEquals("HTTP 503", consumed.get().errorMessage, "error message preserved");
        assertEquals(null, state.peekOutcome(), "consumed error cleared");
        state.remove(recreatedObserver);

        // Typed FailurePhase error and cooperative cancellation with late-callback suppression.
        AtomicReference<HolidaySyncState.ResultCallback> cancellableInFlight = new AtomicReference<>();
        AtomicBoolean cancelHandleInvoked = new AtomicBoolean(false);
        HolidaySyncState cancellableState = new HolidaySyncState((HolidaySyncState.CancellableSyncRunner) (url, callback) -> {
            cancellableInFlight.set(callback);
            return () -> cancelHandleInvoked.set(true);
        });
        AtomicInteger cancelNotifications = new AtomicInteger();
        Runnable cancelObserver = cancelNotifications::incrementAndGet;
        cancellableState.observe(cancelObserver);

        assertFalse(cancellableState.cancelSync(), "cancelSync returns false when idle");
        assertTrue(cancellableState.startSync("https://example.org/slow.json"), "cancellable sync starts");
        assertTrue(cancellableState.isSyncing(), "cancellable sync is active");
        assertTrue(cancellableState.cancelSync(), "cancelSync returns true when active");
        assertTrue(cancelHandleInvoked.get(), "cancelSync invokes underlying cancel handle");
        assertFalse(cancellableState.isSyncing(), "cancelSync transitions immediately to idle");
        assertEquals(null, cancellableState.peekOutcome(), "cancelSync does not emit error outcome");

        // Late callbacks from the cancelled request must be ignored.
        int notificationsAfterCancel = cancelNotifications.get();
        cancellableInFlight.get().onError(FailurePhase.NETWORK, "Socket closed");
        cancellableInFlight.get().onSuccess(2027, 10, 2);
        assertEquals(notificationsAfterCancel, cancelNotifications.get(),
                "late callbacks after cancellation do not notify observers");
        assertEquals(null, cancellableState.peekOutcome(),
                "late callbacks after cancellation do not buffer outcome");

        // Subsequent sync delivers typed FailurePhase in Outcome.
        assertTrue(cancellableState.startSync("https://example.org/bad-json.json"), "sync after cancel starts");
        cancellableInFlight.get().onError(FailurePhase.INVALID_JSON, "Malformed JSON");
        HolidaySyncState.Outcome typedError = cancellableState.consumeOutcome();
        assertTrue(typedError != null && !typedError.success, "typed error outcome delivered");
        assertEquals(FailurePhase.INVALID_JSON, typedError.failurePhase, "FailurePhase preserved on Outcome");
        assertEquals("Malformed JSON", typedError.errorMessage, "error message preserved on typed Outcome");
        cancellableState.remove(cancelObserver);
    }
}
