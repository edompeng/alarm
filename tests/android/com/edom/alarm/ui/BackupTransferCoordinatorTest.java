package com.edom.alarm.ui;

import com.edom.alarm.core.scheduler.AlarmBackupCodec;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupDocument;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupFormatException;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupSettings;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.ImportCommitResult;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.ImportMode;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.NapPreset;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedAlarmOutcome;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReport;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.Registration;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.RegistrationMode;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport;
import com.edom.alarm.core.scheduler.AlarmRegistrationGateway;
import com.edom.alarm.core.scheduler.AlarmScheduleReconciler;
import com.edom.alarm.core.scheduler.DefaultNextOccurrenceCalculator;
import com.edom.alarm.core.scheduler.SynchronizedAlarmScheduleStore;
import java.io.IOException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class BackupTransferCoordinatorTest {
    private static final String BACKGROUND_THREAD_NAME = "backup-io-test-worker";

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "BackupTransferCoordinatorTest", BackupTransferCoordinatorTest::run));
    }

    private static void run() throws Exception {
        exportImportReadAndApplyExecuteOffMainThreadAndStayUnder16msBudget();
        concurrentTransferRequestsAreIgnoredWhileInFlightAndObserversNotified();
        activityFinishingOrDestroyedAllowsDurableCompletionWithoutUiCallback();
        rotationMidTransferUnlocksButtonsAndDeliversImportRefreshOutcome();
        errorsResetInFlightStateAndDeliverMainThreadCallbacks();
        pendingConfirmationSurvivesRotationAndPreservesExpectedExistingUntilChoiceOrCancel();
        postCommitIncompleteReconcileAndExceptionsPreserveCommitAndAllowScheduleOnlyRetry();
    }

    private static void exportImportReadAndApplyExecuteOffMainThreadAndStayUnder16msBudget()
            throws Exception {
        ExecutorService executor = newNamedSingleThreadExecutor();
        BlockingQueue<Runnable> mainQueue = new LinkedBlockingQueue<>();
        Thread mainThread = Thread.currentThread();
        try {
            // Warm up the single-thread worker and coordinator dispatch lambdas so one-time
            // JVM classloading/thread creation does not skew main-thread dispatch timing.
            executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            BackupTransferCoordinator coordinator =
                    new BackupTransferCoordinator(executor, mainQueue::add);
            coordinator.startExport(() -> {}, () -> false, ignored -> {});
            drainOneMainTask(mainQueue);

            List<StoredAlarm> fiftyAlarms = buildFiftyAlarmsSharingThreeCustomUris();
            BackupDocument sourceDoc = new BackupDocument(
                    AlarmBackupCodec.SCHEMA_VERSION,
                    1_750_000_000_000L,
                    sampleSettings(),
                    fiftyAlarms);

            // 1. Export runs on background thread and keeps main-thread dispatch < 16 ms.
            AtomicReference<String> writtenJson = new AtomicReference<>();
            AtomicReference<Thread> exportThread = new AtomicReference<>();
            AtomicBoolean exportCallbackSuccess = new AtomicBoolean(false);
            AtomicReference<Thread> exportCallbackThread = new AtomicReference<>();

            long exportStartNs = System.nanoTime();
            boolean exportStarted = coordinator.startExport(
                    () -> {
                        exportThread.set(Thread.currentThread());
                        Thread.sleep(40);
                        writtenJson.set(AlarmBackupCodec.encode(sourceDoc));
                    },
                    () -> true,
                    success -> {
                        exportCallbackThread.set(Thread.currentThread());
                        exportCallbackSuccess.set(success);
                    });
            long exportDispatchMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - exportStartNs);
            AlarmDeliveryTestSupport.assertTrue(exportStarted, "export transfer accepted");
            AlarmDeliveryTestSupport.assertTrue(
                    exportDispatchMs < 16,
                    "main-thread export dispatch must stay under 16ms (was " + exportDispatchMs + "ms)");

            drainOneMainTask(mainQueue);
            AlarmDeliveryTestSupport.assertTrue(exportCallbackSuccess.get(), "export callback succeeded");
            AlarmDeliveryTestSupport.assertEquals(
                    BACKGROUND_THREAD_NAME,
                    exportThread.get().getName(),
                    "export I/O ran on dedicated background thread");
            AlarmDeliveryTestSupport.assertTrue(
                    exportThread.get() != mainThread, "export I/O never ran on main thread");
            AlarmDeliveryTestSupport.assertTrue(
                    exportCallbackThread.get() == mainThread, "export callback ran on main thread");
            AlarmDeliveryTestSupport.assertFalse(coordinator.isInFlight(), "inFlight reset after export");

            // 2. Import read runs on background thread and keeps main-thread dispatch < 16 ms.
            AtomicReference<Thread> readThread = new AtomicReference<>();
            AtomicReference<BackupDocument> parsedDoc = new AtomicReference<>();
            AtomicReference<Thread> readCallbackThread = new AtomicReference<>();

            long readStartNs = System.nanoTime();
            boolean readStarted = coordinator.startImportRead(
                    () -> {
                        readThread.set(Thread.currentThread());
                        Thread.sleep(40);
                        return AlarmBackupCodec.decode(writtenJson.get());
                    },
                    () -> true,
                    new BackupTransferCoordinator.ImportReadCallback<BackupDocument>() {
                        @Override
                        public void onSuccess(BackupDocument result) {
                            readCallbackThread.set(Thread.currentThread());
                            parsedDoc.set(result);
                        }

                        @Override
                        public void onError(Exception error) {
                            throw new AssertionError("unexpected import read failure", error);
                        }
                    });
            long readDispatchMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - readStartNs);
            AlarmDeliveryTestSupport.assertTrue(readStarted, "import read transfer accepted");
            AlarmDeliveryTestSupport.assertTrue(
                    readDispatchMs < 16,
                    "main-thread import read dispatch must stay under 16ms (was " + readDispatchMs + "ms)");

            drainOneMainTask(mainQueue);
            AlarmDeliveryTestSupport.assertEquals(
                    BACKGROUND_THREAD_NAME,
                    readThread.get().getName(),
                    "import read ran on dedicated background thread");
            AlarmDeliveryTestSupport.assertTrue(
                    readThread.get() != mainThread, "import read never ran on main thread");
            AlarmDeliveryTestSupport.assertTrue(
                    readCallbackThread.get() == mainThread, "import read callback ran on main thread");
            AlarmDeliveryTestSupport.assertEquals(
                    50, parsedDoc.get().alarms.size(), "decoded all 50 alarms");

            // 3. Import apply + reconcile runs on background thread with URI memoization (<= 3 checks).
            InMemoryPersistence persistence = new InMemoryPersistence();
            SynchronizedAlarmScheduleStore store = new SynchronizedAlarmScheduleStore(persistence);
            AtomicInteger ringtoneQueryCount = new AtomicInteger();
            AtomicInteger scheduleCalls = new AtomicInteger();
            AtomicReference<Thread> applyThread = new AtomicReference<>();
            AtomicReference<Thread> reconcileThread = new AtomicReference<>();
            AtomicReference<ReconcileReport> reportRef = new AtomicReference<>();
            AtomicReference<Thread> applyCallbackThread = new AtomicReference<>();

            AlarmRegistrationGateway gateway = new AlarmRegistrationGateway() {
                @Override
                public Registration schedule(StoredAlarm alarm) {
                    reconcileThread.set(Thread.currentThread());
                    scheduleCalls.incrementAndGet();
                    return new Registration(alarm.id, alarm.occurrenceId, alarm.nextTriggerAtMs,
                            RegistrationMode.EXACT_ALARM_CLOCK, 1, "act", "uri", "");
                }
                @Override public void cancel(long alarmId) {}
                @Override public void scheduleAdvanceNotification(StoredAlarm alarm, long triggerAtMs) {}
                @Override public void cancelAdvanceNotification(long alarmId) {}
            };
            AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                    store,
                    new DefaultNextOccurrenceCalculator(date -> true),
                    gateway,
                    () -> 1_750_000_000_000L,
                    () -> ZoneId.of("UTC"),
                    alarm -> false);

            long applyStartNs = System.nanoTime();
            boolean applyStarted = coordinator.startImportApply(
                    () -> {
                        applyThread.set(Thread.currentThread());
                        Map<String, Boolean> availability =
                                AlarmBackupCodec.resolveRingtoneAvailability(
                                        parsedDoc.get().alarms,
                                        uri -> {
                                            if (Thread.currentThread() == mainThread) {
                                                throw new AssertionError("ringtone IPC ran on main thread");
                                            }
                                            ringtoneQueryCount.incrementAndGet();
                                            return !"content://media/custom/3".equals(uri);
                                        });
                        ImportCommitResult commit = store.applyBackupImportAtomically(
                                parsedDoc.get().alarms,
                                ImportMode.REPLACE,
                                Collections.emptyList(),
                                uri -> Boolean.TRUE.equals(availability.get(uri)),
                                "Default Alarm Sound");
                        if (!commit.committed) {
                            throw new IllegalStateException("expected clean replace commit");
                        }
                        return reconciler.reconcile(ReconcileReason.BACKUP_RESTORED);
                    },
                    () -> true,
                    new BackupTransferCoordinator.ImportApplyCallback<ReconcileReport>() {
                        @Override
                        public void onSuccess(ReconcileReport result) {
                            applyCallbackThread.set(Thread.currentThread());
                            reportRef.set(result);
                        }

                        @Override
                        public void onError(RuntimeException error) {
                            throw new AssertionError("unexpected import apply failure", error);
                        }
                    });
            long applyDispatchMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - applyStartNs);
            AlarmDeliveryTestSupport.assertTrue(applyStarted, "import apply transfer accepted");
            AlarmDeliveryTestSupport.assertTrue(
                    applyDispatchMs < 16,
                    "main-thread import apply dispatch must stay under 16ms (was " + applyDispatchMs + "ms)");

            drainOneMainTask(mainQueue);
            AlarmDeliveryTestSupport.assertEquals(
                    BACKGROUND_THREAD_NAME,
                    applyThread.get().getName(),
                    "import apply ran on dedicated background thread");
            AlarmDeliveryTestSupport.assertEquals(
                    BACKGROUND_THREAD_NAME,
                    reconcileThread.get().getName(),
                    "reconcile ran on dedicated background thread");
            AlarmDeliveryTestSupport.assertTrue(
                    applyCallbackThread.get() == mainThread, "import apply callback ran on main thread");
            AlarmDeliveryTestSupport.assertEquals(
                    3,
                    ringtoneQueryCount.get(),
                    "50 alarms sharing 3 custom URIs must query ContentResolver at most 3 times");
            AlarmDeliveryTestSupport.assertEquals(50, store.loadAll().size(), "all 50 alarms stored");
            AlarmDeliveryTestSupport.assertEquals(50, scheduleCalls.get(), "all 50 enabled alarms reconciled");
            AlarmDeliveryTestSupport.assertTrue(
                    reportRef.get() != null && reportRef.get().completed,
                    "reconcile report delivered on main thread");
            AlarmDeliveryTestSupport.assertFalse(coordinator.isInFlight(), "inFlight reset after apply");
        } finally {
            executor.shutdownNow();
        }
    }

    private static void concurrentTransferRequestsAreIgnoredWhileInFlightAndObserversNotified()
            throws Exception {
        ExecutorService executor = newNamedSingleThreadExecutor();
        BlockingQueue<Runnable> mainQueue = new LinkedBlockingQueue<>();
        try {
            BackupTransferCoordinator coordinator =
                    new BackupTransferCoordinator(executor, mainQueue::add);
            List<Boolean> observedStates = new ArrayList<>();
            Runnable observer = () -> observedStates.add(coordinator.isInFlight());
            coordinator.observe(observer);
            AlarmDeliveryTestSupport.assertEquals(
                    Collections.singletonList(false),
                    observedStates,
                    "initial observer sees idle state");

            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicInteger secondTaskRuns = new AtomicInteger();

            boolean firstStarted = coordinator.startExport(
                    () -> {
                        entered.countDown();
                        if (!release.await(5, TimeUnit.SECONDS)) {
                            throw new AssertionError("timed out waiting to release export");
                        }
                    },
                    () -> true,
                    success -> {});
            AlarmDeliveryTestSupport.assertTrue(firstStarted, "first transfer starts");
            AlarmDeliveryTestSupport.assertTrue(coordinator.isInFlight(), "coordinator is in flight");
            AlarmDeliveryTestSupport.assertTrue(
                    entered.await(5, TimeUnit.SECONDS), "first transfer entered background worker");

            // All overlapping requests must be rejected without running.
            AlarmDeliveryTestSupport.assertFalse(
                    coordinator.startExport(secondTaskRuns::incrementAndGet, () -> true, s -> {}),
                    "overlapping export rejected");
            AlarmDeliveryTestSupport.assertFalse(
                    coordinator.startImportRead(
                            () -> {
                                secondTaskRuns.incrementAndGet();
                                return "ignored";
                            },
                            () -> true,
                            new BackupTransferCoordinator.ImportReadCallback<String>() {
                                @Override public void onSuccess(String result) {}
                                @Override public void onError(Exception error) {}
                            }),
                    "overlapping import read rejected");
            AlarmDeliveryTestSupport.assertFalse(
                    coordinator.startImportApply(
                            () -> {
                                secondTaskRuns.incrementAndGet();
                                return "ignored";
                            },
                            () -> true,
                            new BackupTransferCoordinator.ImportApplyCallback<String>() {
                                @Override public void onSuccess(String result) {}
                                @Override public void onError(RuntimeException error) {}
                            }),
                    "overlapping import apply rejected");

            release.countDown();
            drainOneMainTask(mainQueue);
            AlarmDeliveryTestSupport.assertEquals(
                    0, secondTaskRuns.get(), "rejected transfers must never execute");
            AlarmDeliveryTestSupport.assertFalse(
                    coordinator.isInFlight(), "coordinator returns to idle after completion");
            AlarmDeliveryTestSupport.assertEquals(
                    Arrays.asList(false, true, false),
                    observedStates,
                    "observer notified on false -> true -> false transitions");

            coordinator.remove(observer);

            // Subsequent transfer after completion must be accepted.
            AtomicBoolean followUpRan = new AtomicBoolean(false);
            AlarmDeliveryTestSupport.assertTrue(
                    coordinator.startExport(() -> followUpRan.set(true), () -> true, s -> {}),
                    "follow-up transfer accepted once idle");
            drainOneMainTask(mainQueue);
            AlarmDeliveryTestSupport.assertTrue(followUpRan.get(), "follow-up transfer executed");
            AlarmDeliveryTestSupport.assertEquals(
                    3, observedStates.size(), "removed observer receives no further notifications");
        } finally {
            executor.shutdownNow();
        }
    }

    private static void activityFinishingOrDestroyedAllowsDurableCompletionWithoutUiCallback()
            throws Exception {
        ExecutorService executor = newNamedSingleThreadExecutor();
        BlockingQueue<Runnable> mainQueue = new LinkedBlockingQueue<>();
        try {
            BackupTransferCoordinator coordinator =
                    new BackupTransferCoordinator(executor, mainQueue::add);
            AtomicBoolean uiActive = new AtomicBoolean(true);
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicBoolean durableWriteCompleted = new AtomicBoolean(false);
            AtomicInteger uiCallbackCalls = new AtomicInteger();

            boolean started = coordinator.startImportApply(
                    () -> {
                        entered.countDown();
                        try {
                            if (!release.await(5, TimeUnit.SECONDS)) {
                                throw new AssertionError("timed out");
                            }
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new RuntimeException(interrupted);
                        }
                        durableWriteCompleted.set(true);
                        return "committed";
                    },
                    uiActive::get,
                    new BackupTransferCoordinator.ImportApplyCallback<String>() {
                        @Override
                        public void onSuccess(String result) {
                            uiCallbackCalls.incrementAndGet();
                        }

                        @Override
                        public void onError(RuntimeException error) {
                            uiCallbackCalls.incrementAndGet();
                        }
                    });
            AlarmDeliveryTestSupport.assertTrue(started, "transfer started");
            AlarmDeliveryTestSupport.assertTrue(entered.await(5, TimeUnit.SECONDS), "entered worker");

            // Activity finishes/destroys while background commit is still running.
            uiActive.set(false);
            release.countDown();
            drainOneMainTask(mainQueue);

            AlarmDeliveryTestSupport.assertTrue(
                    durableWriteCompleted.get(),
                    "background durable write completes even after activity finishes");
            AlarmDeliveryTestSupport.assertEquals(
                    0,
                    uiCallbackCalls.get(),
                    "UI callback skipped when activity is finishing or destroyed");
            AlarmDeliveryTestSupport.assertFalse(
                    coordinator.isInFlight(),
                    "inFlight is cleanly cleared even when UI callback is skipped");
        } finally {
            executor.shutdownNow();
        }
    }

    private static void rotationMidTransferUnlocksButtonsAndDeliversImportRefreshOutcome()
            throws Exception {
        ExecutorService executor = newNamedSingleThreadExecutor();
        BlockingQueue<Runnable> mainQueue = new LinkedBlockingQueue<>();
        try {
            BackupTransferCoordinator coordinator =
                    new BackupTransferCoordinator(executor, mainQueue::add);

            // Case 1: Activity rotates while import apply is still in flight; recreated activity
            // subscribes before completion -> buttons stay disabled, then unlock and refresh once.
            AtomicBoolean instanceAActive = new AtomicBoolean(true);
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicInteger oldUiCallbacks = new AtomicInteger();

            boolean started = coordinator.startImportApply(
                    () -> {
                        entered.countDown();
                        try {
                            if (!release.await(5, TimeUnit.SECONDS)) {
                                throw new AssertionError("timed out waiting for rotation");
                            }
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new RuntimeException(interrupted);
                        }
                        return "imported-settings-v2";
                    },
                    instanceAActive::get,
                    new BackupTransferCoordinator.ImportApplyCallback<String>() {
                        @Override
                        public void onSuccess(String result) {
                            oldUiCallbacks.incrementAndGet();
                        }

                        @Override
                        public void onError(RuntimeException error) {
                            oldUiCallbacks.incrementAndGet();
                        }
                    });
            AlarmDeliveryTestSupport.assertTrue(started, "import apply started");
            long savedTransferId = coordinator.activeTransferId();
            AlarmDeliveryTestSupport.assertTrue(savedTransferId > 0L, "active transfer id assigned");
            AlarmDeliveryTestSupport.assertTrue(entered.await(5, TimeUnit.SECONDS), "worker running");

            // Simulate rotation: Instance A destroyed, Instance B created & subscribes.
            instanceAActive.set(false);
            AtomicBoolean buttonsEnabledB = new AtomicBoolean(true);
            AtomicReference<String> refreshedOutcomeB = new AtomicReference<>();
            AtomicInteger refreshCountB = new AtomicInteger();
            Runnable observerB = () -> {
                boolean busy = coordinator.isInFlight();
                buttonsEnabledB.set(!busy);
                if (!busy) {
                    BackupTransferCoordinator.PendingOutcome pending =
                            coordinator.consumePendingOutcome(savedTransferId);
                    if (pending != null
                            && pending.kind == BackupTransferCoordinator.TransferKind.IMPORT_APPLY) {
                        refreshedOutcomeB.set((String) pending.result);
                        refreshCountB.incrementAndGet();
                    }
                }
            };
            coordinator.observe(observerB);
            AlarmDeliveryTestSupport.assertFalse(
                    buttonsEnabledB.get(), "recreated activity keeps buttons disabled while in flight");

            // Complete transfer on background thread.
            release.countDown();
            drainOneMainTask(mainQueue);

            AlarmDeliveryTestSupport.assertEquals(
                    0, oldUiCallbacks.get(), "destroyed instance A callback not invoked");
            AlarmDeliveryTestSupport.assertTrue(
                    buttonsEnabledB.get(), "recreated activity unlocks buttons on completion");
            AlarmDeliveryTestSupport.assertEquals(
                    "imported-settings-v2",
                    refreshedOutcomeB.get(),
                    "recreated activity receives buffered import result to refresh UI");
            AlarmDeliveryTestSupport.assertEquals(
                    1, refreshCountB.get(), "pending outcome consumed exactly once");
            AlarmDeliveryTestSupport.assertTrue(
                    coordinator.consumePendingOutcome(savedTransferId) == null,
                    "subsequent consume returns null");
            coordinator.remove(observerB);

            // Case 2: Transfer finishes during the gap between Instance A destroy and Instance C onStart.
            AtomicBoolean instanceA2Active = new AtomicBoolean(true);
            CountDownLatch entered2 = new CountDownLatch(1);
            CountDownLatch release2 = new CountDownLatch(1);
            boolean started2 = coordinator.startImportApply(
                    () -> {
                        entered2.countDown();
                        try {
                            if (!release2.await(5, TimeUnit.SECONDS)) {
                                throw new AssertionError("timed out waiting for gap rotation");
                            }
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new RuntimeException(interrupted);
                        }
                        return "imported-during-gap";
                    },
                    instanceA2Active::get,
                    new BackupTransferCoordinator.ImportApplyCallback<String>() {
                        @Override public void onSuccess(String result) {}
                        @Override public void onError(RuntimeException error) {}
                    });
            AlarmDeliveryTestSupport.assertTrue(started2, "second import apply started");
            long savedTransferId2 = coordinator.activeTransferId();
            AlarmDeliveryTestSupport.assertTrue(entered2.await(5, TimeUnit.SECONDS), "worker 2 running");

            // Instance A2 destroyed and transfer finishes BEFORE Instance C observes.
            instanceA2Active.set(false);
            release2.countDown();
            drainOneMainTask(mainQueue);
            AlarmDeliveryTestSupport.assertFalse(coordinator.isInFlight(), "idle after gap completion");

            AtomicBoolean buttonsEnabledC = new AtomicBoolean(false);
            AtomicReference<String> refreshedOutcomeC = new AtomicReference<>();
            Runnable observerC = () -> {
                boolean busy = coordinator.isInFlight();
                buttonsEnabledC.set(!busy);
                if (!busy) {
                    BackupTransferCoordinator.PendingOutcome pending =
                            coordinator.consumePendingOutcome(savedTransferId2);
                    if (pending != null
                            && pending.kind == BackupTransferCoordinator.TransferKind.IMPORT_APPLY) {
                        refreshedOutcomeC.set((String) pending.result);
                    }
                }
            };
            coordinator.observe(observerC);
            AlarmDeliveryTestSupport.assertTrue(
                    buttonsEnabledC.get(), "recreated activity C sees unlocked buttons immediately");
            AlarmDeliveryTestSupport.assertEquals(
                    "imported-during-gap",
                    refreshedOutcomeC.get(),
                    "recreated activity C consumes buffered import outcome completed during rotation gap");
            coordinator.remove(observerC);
        } finally {
            executor.shutdownNow();
        }
    }

    private static void errorsResetInFlightStateAndDeliverMainThreadCallbacks() throws Exception {
        ExecutorService executor = newNamedSingleThreadExecutor();
        BlockingQueue<Runnable> mainQueue = new LinkedBlockingQueue<>();
        try {
            BackupTransferCoordinator coordinator =
                    new BackupTransferCoordinator(executor, mainQueue::add);

            // 1. Export IOException
            AtomicReference<Boolean> exportOutcome = new AtomicReference<>();
            coordinator.startExport(
                    () -> {
                        throw new IOException("storage provider disconnected");
                    },
                    () -> true,
                    exportOutcome::set);
            drainOneMainTask(mainQueue);
            AlarmDeliveryTestSupport.assertEquals(
                    Boolean.FALSE, exportOutcome.get(), "export error reports failure");
            AlarmDeliveryTestSupport.assertFalse(coordinator.isInFlight(), "idle after export error");

            // 2. Import read BackupFormatException
            AtomicReference<Exception> readError = new AtomicReference<>();
            coordinator.startImportRead(
                    () -> {
                        throw new BackupFormatException(
                                BackupFormatException.Reason.PAYLOAD_TOO_LARGE, "too large");
                    },
                    () -> true,
                    new BackupTransferCoordinator.ImportReadCallback<Object>() {
                        @Override
                        public void onSuccess(Object result) {
                            throw new AssertionError("expected read error");
                        }

                        @Override
                        public void onError(Exception error) {
                            readError.set(error);
                        }
                    });
            drainOneMainTask(mainQueue);
            AlarmDeliveryTestSupport.assertTrue(
                    readError.get() instanceof BackupFormatException
                            && ((BackupFormatException) readError.get()).reason
                                    == BackupFormatException.Reason.PAYLOAD_TOO_LARGE,
                    "BackupFormatException propagated to main thread");
            AlarmDeliveryTestSupport.assertFalse(coordinator.isInFlight(), "idle after read error");

            // 3. Import apply RuntimeException
            AtomicReference<RuntimeException> applyError = new AtomicReference<>();
            coordinator.startImportApply(
                    () -> {
                        throw new IllegalStateException("commit failed");
                    },
                    () -> true,
                    new BackupTransferCoordinator.ImportApplyCallback<Object>() {
                        @Override
                        public void onSuccess(Object result) {
                            throw new AssertionError("expected apply error");
                        }

                        @Override
                        public void onError(RuntimeException error) {
                            applyError.set(error);
                        }
                    });
            drainOneMainTask(mainQueue);
            AlarmDeliveryTestSupport.assertTrue(
                    applyError.get() instanceof IllegalStateException,
                    "RuntimeException propagated to main thread");
            AlarmDeliveryTestSupport.assertFalse(coordinator.isInFlight(), "idle after apply error");
        } finally {
            executor.shutdownNow();
        }
    }

    private static void
            pendingConfirmationSurvivesRotationAndPreservesExpectedExistingUntilChoiceOrCancel()
                    throws Exception {
        ExecutorService executor = newNamedSingleThreadExecutor();
        BlockingQueue<Runnable> mainQueue = new LinkedBlockingQueue<>();
        try {
            BackupTransferCoordinator coordinator =
                    new BackupTransferCoordinator(executor, mainQueue::add);
            InMemoryPersistence persistence = new InMemoryPersistence();
            SynchronizedAlarmScheduleStore store = new SynchronizedAlarmScheduleStore(persistence);
            List<StoredAlarm> initialAlarms = buildFiftyAlarmsSharingThreeCustomUris().subList(0, 2);
            persistence.writeAlarms(initialAlarms);
            List<StoredAlarm> expectedSnapshot = store.loadAll();

            BackupDocument importDoc = new BackupDocument(
                    AlarmBackupCodec.SCHEMA_VERSION,
                    1_750_000_000_000L,
                    sampleSettings(),
                    buildFiftyAlarmsSharingThreeCustomUris().subList(2, 5));

            // 1. Read succeeds and stores pending confirmation in app-scoped coordinator.
            coordinator.setPendingConfirmation(
                    new BackupTransferCoordinator.PendingImportConfirmation(
                            importDoc, expectedSnapshot, false));

            // 2. Simulate rotation: old Activity dismisses its dialog without clearing coordinator;
            // recreated Activity reads pendingConfirmation() and preserves expectedExisting.
            BackupTransferCoordinator.PendingImportConfirmation restored =
                    coordinator.pendingConfirmation();
            AlarmDeliveryTestSupport.assertTrue(
                    restored != null, "pending confirmation survives Activity rotation");
            AlarmDeliveryTestSupport.assertEquals(
                    3, restored.document.alarms.size(), "pending document alarms preserved");
            AlarmDeliveryTestSupport.assertEquals(
                    2, restored.expectedExisting.size(), "expectedExisting snapshot preserved");
            AlarmDeliveryTestSupport.assertFalse(
                    restored.concurrentChangeDetected, "initial confirmation is not a conflict");

            // 3. Concurrent change occurs while dialog is open; user confirms Replace after rotation.
            List<StoredAlarm> concurrentlyModified = new ArrayList<>(initialAlarms);
            concurrentlyModified.add(buildFiftyAlarmsSharingThreeCustomUris().get(10));
            persistence.writeAlarms(concurrentlyModified);

            ImportCommitResult conflictCommit = store.applyBackupImportAtomically(
                    restored.document.alarms,
                    ImportMode.REPLACE,
                    restored.expectedExisting,
                    uri -> true,
                    "Default Alarm Sound");
            AlarmDeliveryTestSupport.assertFalse(
                    conflictCommit.committed, "concurrent modification blocks stale snapshot commit");
            AlarmDeliveryTestSupport.assertTrue(
                    conflictCommit.conflictDetected, "conflict detected using preserved snapshot");

            // Store conflict confirmation and verify it also survives another rotation.
            coordinator.setPendingConfirmation(
                    new BackupTransferCoordinator.PendingImportConfirmation(
                            restored.document, conflictCommit.previousAlarms, true));
            BackupTransferCoordinator.PendingImportConfirmation restoredConflict =
                    coordinator.pendingConfirmation();
            AlarmDeliveryTestSupport.assertTrue(
                    restoredConflict != null && restoredConflict.concurrentChangeDetected,
                    "conflict confirmation survives rotation");
            AlarmDeliveryTestSupport.assertEquals(
                    3,
                    restoredConflict.expectedExisting.size(),
                    "updated snapshot preserved for conflict confirmation");

            // 4. Explicit cancel clears pending confirmation.
            coordinator.clearPendingConfirmation();
            AlarmDeliveryTestSupport.assertTrue(
                    coordinator.pendingConfirmation() == null,
                    "explicit cancel clears pending confirmation");

            // 5. Starting a new transfer also clears any stale pending confirmation.
            coordinator.setPendingConfirmation(
                    new BackupTransferCoordinator.PendingImportConfirmation(
                            importDoc, expectedSnapshot, false));
            coordinator.startExport(() -> {}, () -> true, ignored -> {});
            drainOneMainTask(mainQueue);
            AlarmDeliveryTestSupport.assertTrue(
                    coordinator.pendingConfirmation() == null,
                    "starting a new transfer clears stale pending confirmation");
        } finally {
            executor.shutdownNow();
        }
    }

    private static void
            postCommitIncompleteReconcileAndExceptionsPreserveCommitAndAllowScheduleOnlyRetry()
                    throws Exception {
        ExecutorService executor = newNamedSingleThreadExecutor();
        BlockingQueue<Runnable> mainQueue = new LinkedBlockingQueue<>();
        try {
            BackupTransferCoordinator coordinator =
                    new BackupTransferCoordinator(executor, mainQueue::add);
            InMemoryPersistence persistence = new InMemoryPersistence();
            SynchronizedAlarmScheduleStore store = new SynchronizedAlarmScheduleStore(persistence);
            List<StoredAlarm> importedAlarms =
                    buildFiftyAlarmsSharingThreeCustomUris().subList(0, 3);

            AtomicBoolean failScheduling = new AtomicBoolean(true);
            AtomicInteger importCommitCalls = new AtomicInteger();
            AtomicInteger scheduleAttempts = new AtomicInteger();

            AlarmRegistrationGateway flakyGateway = new AlarmRegistrationGateway() {
                @Override
                public Registration schedule(StoredAlarm alarm) {
                    scheduleAttempts.incrementAndGet();
                    if (failScheduling.get()) {
                        throw new SecurityException("exact alarm revoked temporarily");
                    }
                    return new Registration(alarm.id, alarm.occurrenceId, alarm.nextTriggerAtMs,
                            RegistrationMode.EXACT_ALARM_CLOCK, 1, "act", "uri", "");
                }

                @Override public void cancel(long alarmId) {}
                @Override public void scheduleAdvanceNotification(StoredAlarm alarm, long triggerAtMs) {}
                @Override public void cancelAdvanceNotification(long alarmId) {}
            };
            AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                    store,
                    new DefaultNextOccurrenceCalculator(date -> true),
                    flakyGateway,
                    () -> 1_750_000_000_000L,
                    () -> ZoneId.of("UTC"),
                    alarm -> false);

            // 1. Import commit succeeds, but post-commit reconcile has failed alarms -> incomplete,
            //    NOT onError (must never misreport as file read failed).
            AtomicReference<BackupTransferCoordinator.ReconcileOutcome> applyOutcomeRef =
                    new AtomicReference<>();
            boolean applyStarted = coordinator.startImportApply(
                    () -> {
                        importCommitCalls.incrementAndGet();
                        ImportCommitResult commit = store.applyBackupImportAtomically(
                                importedAlarms,
                                ImportMode.REPLACE,
                                Collections.emptyList(),
                                uri -> true,
                                "Default Alarm Sound");
                        AlarmDeliveryTestSupport.assertTrue(commit.committed, "import committed");
                        return BackupTransferCoordinator.runPostCommitReconcile(
                                () -> reconciler.reconcile(ReconcileReason.BACKUP_RESTORED),
                                () -> {});
                    },
                    () -> true,
                    new BackupTransferCoordinator.ImportApplyCallback<
                            BackupTransferCoordinator.ReconcileOutcome>() {
                        @Override
                        public void onSuccess(BackupTransferCoordinator.ReconcileOutcome result) {
                            applyOutcomeRef.set(result);
                        }

                        @Override
                        public void onError(RuntimeException error) {
                            throw new AssertionError("post-commit failure must not hit onError", error);
                        }
                    });
            AlarmDeliveryTestSupport.assertTrue(applyStarted, "import apply started");
            drainOneMainTask(mainQueue);

            BackupTransferCoordinator.ReconcileOutcome firstOutcome = applyOutcomeRef.get();
            AlarmDeliveryTestSupport.assertTrue(firstOutcome != null, "apply outcome delivered");
            AlarmDeliveryTestSupport.assertFalse(
                    firstOutcome.complete,
                    "incomplete reconcile report must not be reported as full success");
            AlarmDeliveryTestSupport.assertEquals(
                    3, firstOutcome.failedAlarmCount, "all 3 failed alarm IDs recorded");
            AlarmDeliveryTestSupport.assertEquals(
                    3, store.loadAll().size(), "imported alarms remain durably committed");

            // Pending schedule retry state survives Activity rotation.
            coordinator.setPendingScheduleRetry(
                    new BackupTransferCoordinator.PendingScheduleRetry(3, 0, 3));
            AlarmDeliveryTestSupport.assertTrue(
                    coordinator.pendingScheduleRetry() != null
                            && coordinator.pendingScheduleRetry().importedAlarmCount == 3,
                    "pending schedule retry preserved across rotation");

            // 2. Schedule-only retry succeeds once gateway recovers, WITHOUT re-running import commit.
            failScheduling.set(false);
            AtomicBoolean uiActive = new AtomicBoolean(false); // Also test rotation mid-retry!
            boolean retryStarted = coordinator.startScheduleRetry(
                    () -> BackupTransferCoordinator.runPostCommitReconcile(
                            () -> reconciler.reconcile(ReconcileReason.BACKUP_RESTORED),
                            () -> {}),
                    uiActive::get,
                    new BackupTransferCoordinator.ImportApplyCallback<
                            BackupTransferCoordinator.ReconcileOutcome>() {
                        @Override public void onSuccess(BackupTransferCoordinator.ReconcileOutcome r) {}
                        @Override public void onError(RuntimeException error) {}
                    });
            AlarmDeliveryTestSupport.assertTrue(retryStarted, "schedule retry started");
            long retryTransferId = coordinator.activeTransferId();
            drainOneMainTask(mainQueue);

            BackupTransferCoordinator.PendingOutcome bufferedRetry =
                    coordinator.consumePendingOutcome(retryTransferId);
            AlarmDeliveryTestSupport.assertTrue(
                    bufferedRetry != null
                            && bufferedRetry.kind == BackupTransferCoordinator.TransferKind.SCHEDULE_RETRY,
                    "schedule retry outcome buffered with SCHEDULE_RETRY kind");
            BackupTransferCoordinator.ReconcileOutcome retryOutcome =
                    (BackupTransferCoordinator.ReconcileOutcome) bufferedRetry.result;
            AlarmDeliveryTestSupport.assertTrue(
                    retryOutcome != null && retryOutcome.complete && retryOutcome.failedAlarmCount == 0,
                    "schedule-only retry completed all alarms");
            AlarmDeliveryTestSupport.assertEquals(
                    1, importCommitCalls.get(), "schedule retry must never re-run import commit");
            AlarmDeliveryTestSupport.assertEquals(
                    6, scheduleAttempts.get(), "reconciler retried scheduling all 3 alarms");

            // 3. Post-commit reconcile throwing RuntimeException is isolated as incomplete (not throw).
            BackupTransferCoordinator.ReconcileOutcome reconcileExceptionOutcome =
                    BackupTransferCoordinator.runPostCommitReconcile(
                            () -> {
                                throw new IllegalStateException("reconciler crashed");
                            },
                            () -> {});
            AlarmDeliveryTestSupport.assertFalse(
                    reconcileExceptionOutcome.complete, "reconcile exception marks incomplete");
            AlarmDeliveryTestSupport.assertTrue(
                    reconcileExceptionOutcome.reconcileThrew, "reconcile exception recorded");

            // 4. Post-commit cleanup (e.g. pruneUnreferencedPermissions) throwing RuntimeException
            //    is isolated and never reported as import read failure.
            BackupTransferCoordinator.ReconcileOutcome cleanupExceptionOutcome =
                    BackupTransferCoordinator.runPostCommitReconcile(
                            () -> new ReconcileReport(
                                    ReconcileReason.BACKUP_RESTORED,
                                    true,
                                    Collections.emptyList(),
                                    Collections.emptyList(),
                                    1_750_000_000_000L),
                            () -> {
                                throw new SecurityException("persistable URI grant already gone");
                            });
            AlarmDeliveryTestSupport.assertTrue(
                    cleanupExceptionOutcome.complete, "cleanup exception does not fail completed schedule");
            AlarmDeliveryTestSupport.assertTrue(
                    cleanupExceptionOutcome.cleanupThrew, "cleanup exception recorded safely");
        } finally {
            executor.shutdownNow();
        }
    }

    private static ExecutorService newNamedSingleThreadExecutor() {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, BACKGROUND_THREAD_NAME);
            thread.setDaemon(true);
            return thread;
        });
    }

    private static void drainOneMainTask(BlockingQueue<Runnable> mainQueue) throws Exception {
        Runnable task = mainQueue.poll(5, TimeUnit.SECONDS);
        AlarmDeliveryTestSupport.assertTrue(task != null, "expected completion posted to main thread");
        task.run();
    }

    private static BackupSettings sampleSettings() {
        List<NapPreset> presets = Arrays.asList(
                new NapPreset(15, AlarmBackupCodec.UNIT_MINUTES),
                new NapPreset(30, AlarmBackupCodec.UNIT_MINUTES),
                new NapPreset(45, AlarmBackupCodec.UNIT_MINUTES),
                new NapPreset(60, AlarmBackupCodec.UNIT_MINUTES));
        return new BackupSettings(
                AlarmBackupCodec.LANG_EN,
                true,
                30,
                10,
                3,
                true,
                true,
                "https://example.com/holidays.json",
                presets);
    }

    private static List<StoredAlarm> buildFiftyAlarmsSharingThreeCustomUris() {
        String[] customUris = {
                "content://media/custom/1",
                "content://media/custom/2",
                "content://media/custom/3"
        };
        List<StoredAlarm> alarms = new ArrayList<>(50);
        for (int i = 0; i < 50; i++) {
            String uri;
            String title;
            if (i == 0) {
                uri = null;
                title = "Default Alarm Sound";
            } else if (i == 1) {
                uri = AlarmBackupCodec.SILENT_RINGTONE_URI;
                title = "Silent";
            } else {
                int toneIdx = (i - 2) % customUris.length;
                uri = customUris[toneIdx];
                title = "Custom Tone " + (toneIdx + 1);
            }
            alarms.add(new StoredAlarm(
                    1000L + i,
                    (6 + (i / 4)) % 24,
                    (i * 7) % 60,
                    true,
                    1,
                    0x7F,
                    "Alarm " + i,
                    false,
                    uri,
                    title,
                    true,
                    Collections.emptySet(),
                    0L,
                    0L,
                    "",
                    "",
                    MissedState.NONE,
                    ""));
        }
        return alarms;
    }

    private static final class InMemoryPersistence
            implements SynchronizedAlarmScheduleStore.Persistence {
        private List<StoredAlarm> alarms = new ArrayList<>();
        private List<MissedAlarmOutcome> outcomes = new ArrayList<>();

        @Override public List<StoredAlarm> readAlarms() { return new ArrayList<>(alarms); }
        @Override public void writeAlarms(List<StoredAlarm> next) { alarms = new ArrayList<>(next); }
        @Override public List<MissedAlarmOutcome> readOutcomes() { return new ArrayList<>(outcomes); }
        @Override public void writeOutcomes(List<MissedAlarmOutcome> next) { outcomes = new ArrayList<>(next); }
    }
}
