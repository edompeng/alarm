package com.edom.alarm.ui;

import com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport;
import com.edom.alarm.ui.HolidaySyncCoordinator.AutoSyncPlan;
import com.edom.alarm.ui.HolidaySyncCoordinator.BaselineLoader;
import com.edom.alarm.ui.HolidaySyncCoordinator.FailurePhase;
import com.edom.alarm.ui.HolidaySyncCoordinator.ManualSyncContext;
import com.edom.alarm.ui.HolidaySyncCoordinator.ParsedRules;
import com.edom.alarm.ui.HolidaySyncCoordinator.Storage;
import com.edom.alarm.ui.HolidaySyncCoordinator.SyncSnapshot;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class HolidaySyncCoordinatorTest {
    private static final String DEFAULT_URL =
            "https://raw.githubusercontent.com/edompeng/alarm/master/app/res/raw/statutory_holidays_baseline.json";
    private static final String BASELINE_VERSION = "2027.1";
    private static final long SEVEN_DAYS_MS = 7L * 24 * 60 * 60 * 1000L;
    private static final Pattern BASELINE_RULE_PATTERN = Pattern.compile(
            "\\{\\s*\"date\"\\s*:\\s*\"(\\d{4}-\\d{2}-\\d{2})\"\\s*,\\s*\"type\"\\s*:\\s*([23])\\s*\\}");

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "HolidaySyncCoordinatorTest", HolidaySyncCoordinatorTest::run));
    }

    private static void run() throws Exception {
        testRulesAndSaveSubscriptionDoNotBlockDuringCommit();
        testColdStartSubscriptionSwitchDuringCommitRestoresDiskRules();
        testStaleResponseDiscardedBeforeCommitAndOnAbaSwitch();
        testColdStartAsyncPreloadAndWorkdayEquivalence();
        testCustomSubscriptionBaselineUpgradePreservesCoveredYears();
        testCommitFailureDoesNotPublishAndInvalidateResetsState();
        testSnapshotAndFailurePhasePersistence();
    }

    private static void testRulesAndSaveSubscriptionDoNotBlockDuringCommit() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            AtomicLong now = new AtomicLong(1_700_000_000_000L);
            InMemoryStorage storage = new InMemoryStorage(
                    "https://old.example.org/holidays.json",
                    new HolidayRules(Set.of("2026-01-01"), Set.of("2026-01-04")),
                    BASELINE_VERSION);
            CountDownLatch commitEntered = new CountDownLatch(1);
            CountDownLatch releaseCommit = new CountDownLatch(1);
            storage.onCommit = () -> {
                commitEntered.countDown();
                try {
                    if (!releaseCommit.await(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("commit latch timed out");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
            };

            AtomicInteger listenerCalls = new AtomicInteger();
            HolidaySyncCoordinator coordinator = new HolidaySyncCoordinator(
                    executor,
                    Runnable::run,
                    now::get,
                    failure -> {
                        throw new AssertionError("unexpected baseline failure", failure);
                    },
                    DEFAULT_URL,
                    BASELINE_VERSION,
                    SEVEN_DAYS_MS);
            coordinator.addListener(listenerCalls::incrementAndGet);

            // Prime snapshot so rules() is warm before background commit blocks.
            HolidayRules initialRules = coordinator.rules(storage, () -> {
                throw new AssertionError("baseline already up to date");
            });
            AlarmDeliveryTestSupport.assertFalse(
                    initialRules.isWorkday(LocalDate.of(2026, 1, 1)),
                    "initial cached holiday should be loaded");

            AutoSyncPlan oldPlan = coordinator.planAutoSync(storage);
            AlarmDeliveryTestSupport.assertTrue(oldPlan.due, "never-synced subscription is due");
            AlarmDeliveryTestSupport.assertEquals(
                    "https://old.example.org/holidays.json",
                    oldPlan.effectiveSyncUrl,
                    "initial auto-sync targets old URL");

            ParsedRules oldRemoteResult = new ParsedRules(
                    2026,
                    true,
                    Set.of("2026-05-01"),
                    Set.of("2026-05-09"),
                    Set.of("2026"));

            Future<Boolean> blockedPersist = executor.submit(() -> {
                boolean persisted = coordinator.persistSyncResult(
                        storage,
                        oldRemoteResult,
                        oldPlan.effectiveSyncUrl,
                        oldPlan.effectiveSyncUrl,
                        oldPlan.capturedGeneration);
                if (persisted) {
                    coordinator.notifyListeners(null);
                }
                return persisted;
            });

            AlarmDeliveryTestSupport.assertTrue(
                    commitEntered.await(5, TimeUnit.SECONDS),
                    "background persistSyncResult should enter disk commit");

            // While commitSyncResult is blocked on the background executor, both rules() and
            // saveSubscription() must complete immediately without blocking.
            long readStartNs = System.nanoTime();
            HolidayRules duringCommit = coordinator.rules(storage, () -> {
                throw new AssertionError("must not parse baseline on main thread");
            });
            long readElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - readStartNs);
            AlarmDeliveryTestSupport.assertTrue(
                    readElapsedMs < 200,
                    "rules() must not block on background disk commit (elapsed=" + readElapsedMs + "ms)");
            AlarmDeliveryTestSupport.assertFalse(
                    duringCommit.isWorkday(LocalDate.of(2026, 1, 1)),
                    "rules() during blocked commit keeps previous complete snapshot");

            String newUrl = "https://new.example.org/holidays.json";
            long saveStartNs = System.nanoTime();
            boolean changed = coordinator.saveSubscription(storage, newUrl);
            long saveElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - saveStartNs);
            AlarmDeliveryTestSupport.assertTrue(changed, "saveSubscription should report URL changed");
            AlarmDeliveryTestSupport.assertTrue(
                    saveElapsedMs < 200,
                    "saveSubscription() must not block on background disk commit (elapsed=" + saveElapsedMs + "ms)");
            AlarmDeliveryTestSupport.assertEquals(
                    newUrl,
                    coordinator.getSyncUrl(storage),
                    "getSyncUrl immediately reflects newly saved subscription");

            // Calling planAutoSync immediately after saveSubscription (like SettingsDialog)
            // must see the new URL and reset sync metadata even before disk write runs.
            AutoSyncPlan newPlan = coordinator.planAutoSync(storage);
            AlarmDeliveryTestSupport.assertTrue(newPlan.due, "new subscription must be immediately due");
            AlarmDeliveryTestSupport.assertEquals(
                    newUrl, newPlan.effectiveSyncUrl, "checkAndSyncAuto immediately uses newly saved URL");
            AlarmDeliveryTestSupport.assertTrue(
                    newPlan.capturedGeneration > oldPlan.capturedGeneration,
                    "subscription generation counter must advance monotonically");

            // Release the blocked commit and drain queued persistence tasks.
            releaseCommit.countDown();
            AlarmDeliveryTestSupport.assertFalse(
                    blockedPersist.get(5, TimeUnit.SECONDS),
                    "stale sync whose commit finished after saveSubscription must be discarded");
            drain(executor);

            AlarmDeliveryTestSupport.assertEquals(
                    0, listenerCalls.get(), "discarded stale sync must not notify listeners");
            AlarmDeliveryTestSupport.assertTrue(
                    coordinator.rules(storage, null).holidays.contains("2026-01-01")
                            && !coordinator.rules(storage, null).holidays.contains("2026-05-01"),
                    "in-memory rules must not publish discarded stale sync snapshot");
            AlarmDeliveryTestSupport.assertEquals(
                    newUrl,
                    storage.readSyncUrl(),
                    "disk storage preserves new URL after queued persistence tasks drain");
            AlarmDeliveryTestSupport.assertEquals(
                    0L,
                    storage.readLastSyncTime(),
                    "disk storage preserves reset lastSyncTime after queued persistence tasks drain");
            AlarmDeliveryTestSupport.assertFalse(
                    storage.readLastSyncStatus(),
                    "disk storage preserves reset lastSyncStatus after queued persistence tasks drain");
            HolidayRules diskRules = storage.readCachedRules();
            AlarmDeliveryTestSupport.assertEquals(
                    Set.of("2026-01-01"),
                    diskRules.holidays,
                    "disk storage restores pre-commit holidays and drops stale sync holidays");
            AlarmDeliveryTestSupport.assertEquals(
                    Set.of("2026-01-04"),
                    diskRules.workdays,
                    "disk storage restores pre-commit workdays and drops stale sync workdays");

            // Simulate a process restart with a brand-new coordinator instance reading from disk.
            HolidaySyncCoordinator restartedCoordinator = new HolidaySyncCoordinator(
                    executor,
                    Runnable::run,
                    now::get,
                    failure -> {
                        throw new AssertionError("unexpected baseline failure", failure);
                    },
                    DEFAULT_URL,
                    BASELINE_VERSION,
                    SEVEN_DAYS_MS);
            AlarmDeliveryTestSupport.assertEquals(
                    newUrl,
                    restartedCoordinator.getSyncUrl(storage),
                    "fresh coordinator instance loads newly saved subscription URL");
            HolidayRules reloadedRules = restartedCoordinator.rules(storage, () -> {
                throw new AssertionError("baseline already up to date");
            });
            AlarmDeliveryTestSupport.assertEquals(
                    Set.of("2026-01-01"),
                    reloadedRules.holidays,
                    "fresh coordinator instance loads restored holidays without stale response");
            AlarmDeliveryTestSupport.assertEquals(
                    Set.of("2026-01-04"),
                    reloadedRules.workdays,
                    "fresh coordinator instance loads restored workdays without stale response");
            AlarmDeliveryTestSupport.assertFalse(
                    reloadedRules.isWorkday(LocalDate.of(2026, 1, 1)),
                    "restarted instance preserves prior statutory holiday");
            AlarmDeliveryTestSupport.assertTrue(
                    reloadedRules.isWorkday(LocalDate.of(2026, 1, 4)),
                    "restarted instance preserves prior makeup workday");
            AlarmDeliveryTestSupport.assertTrue(
                    reloadedRules.isWorkday(LocalDate.of(2026, 5, 1)),
                    "restarted instance must not treat stale holiday as non-workday");
            AlarmDeliveryTestSupport.assertFalse(
                    reloadedRules.isWorkday(LocalDate.of(2026, 5, 9)),
                    "restarted instance must not treat stale makeup workday as workday");
            AutoSyncPlan restartedPlan = restartedCoordinator.planAutoSync(storage);
            AlarmDeliveryTestSupport.assertTrue(
                    restartedPlan.due,
                    "restarted instance sees reset sync status and schedules sync for new URL");
            AlarmDeliveryTestSupport.assertEquals(
                    newUrl,
                    restartedPlan.effectiveSyncUrl,
                    "restarted instance auto-sync targets new URL");
        } finally {
            executor.shutdownNow();
        }
    }

    private static void testColdStartSubscriptionSwitchDuringCommitRestoresDiskRules() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            AtomicLong now = new AtomicLong(1_700_000_000_000L);
            String oldUrl = "https://old.example.org/holidays.json";
            String newUrl = "https://new.example.org/holidays.json";
            InMemoryStorage storage = new InMemoryStorage(
                    oldUrl,
                    new HolidayRules(Set.of("2026-01-01"), Set.of("2026-01-04")),
                    BASELINE_VERSION);
            CountDownLatch commitEntered = new CountDownLatch(1);
            CountDownLatch releaseCommit = new CountDownLatch(1);
            storage.onCommit = () -> {
                commitEntered.countDown();
                try {
                    if (!releaseCommit.await(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("commit latch timed out");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
            };

            HolidaySyncCoordinator coordinator = new HolidaySyncCoordinator(
                    executor, Runnable::run, now::get, null,
                    DEFAULT_URL, BASELINE_VERSION, SEVEN_DAYS_MS);

            // Deliberately do NOT call coordinator.rules() first so stateRef.rules is null.
            AutoSyncPlan oldPlan = coordinator.planAutoSync(storage);
            ParsedRules staleRemoteResult = new ParsedRules(
                    2026,
                    true,
                    Set.of("2026-05-01"),
                    Set.of("2026-05-09"),
                    Set.of("2026"));

            Future<Boolean> blockedPersist = executor.submit(() -> coordinator.persistSyncResult(
                    storage,
                    staleRemoteResult,
                    oldPlan.effectiveSyncUrl,
                    oldPlan.effectiveSyncUrl,
                    oldPlan.capturedGeneration));

            AlarmDeliveryTestSupport.assertTrue(
                    commitEntered.await(5, TimeUnit.SECONDS),
                    "cold-start persistSyncResult should enter disk commit");

            AlarmDeliveryTestSupport.assertTrue(
                    coordinator.saveSubscription(storage, newUrl),
                    "cold-start saveSubscription during commit should succeed");

            releaseCommit.countDown();
            AlarmDeliveryTestSupport.assertFalse(
                    blockedPersist.get(5, TimeUnit.SECONDS),
                    "stale cold-start sync must be discarded after subscription switch");
            drain(executor);

            AlarmDeliveryTestSupport.assertEquals(
                    newUrl, storage.readSyncUrl(), "disk URL updated after cold-start reset");
            AlarmDeliveryTestSupport.assertEquals(
                    0L, storage.readLastSyncTime(), "disk lastSyncTime reset after cold-start switch");
            AlarmDeliveryTestSupport.assertFalse(
                    storage.readLastSyncStatus(), "disk lastSyncStatus reset after cold-start switch");
            AlarmDeliveryTestSupport.assertEquals(
                    Set.of("2026-01-01"),
                    storage.readCachedRules().holidays,
                    "cold-start reset restores pre-commit holidays on disk");
            AlarmDeliveryTestSupport.assertEquals(
                    Set.of("2026-01-04"),
                    storage.readCachedRules().workdays,
                    "cold-start reset restores pre-commit workdays on disk");

            HolidaySyncCoordinator freshCoordinator = new HolidaySyncCoordinator(
                    executor, Runnable::run, now::get, null,
                    DEFAULT_URL, BASELINE_VERSION, SEVEN_DAYS_MS);
            HolidayRules reloaded = freshCoordinator.rules(storage, null);
            AlarmDeliveryTestSupport.assertEquals(
                    Set.of("2026-01-01"),
                    reloaded.holidays,
                    "fresh instance after cold-start reset loads restored holidays");
            AlarmDeliveryTestSupport.assertEquals(
                    Set.of("2026-01-04"),
                    reloaded.workdays,
                    "fresh instance after cold-start reset loads restored workdays");
        } finally {
            executor.shutdownNow();
        }
    }

    private static void testStaleResponseDiscardedBeforeCommitAndOnAbaSwitch() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            AtomicLong now = new AtomicLong(1_700_000_000_000L);
            String urlA = "https://a.example.org/holidays.json";
            String urlB = "https://b.example.org/holidays.json";
            InMemoryStorage storage = new InMemoryStorage(
                    urlA, new HolidayRules(Collections.emptySet(), Collections.emptySet()), BASELINE_VERSION);
            HolidaySyncCoordinator coordinator = new HolidaySyncCoordinator(
                    executor, Runnable::run, now::get, null, DEFAULT_URL, BASELINE_VERSION, SEVEN_DAYS_MS);

            // Capture sync for A, then switch subscription to B before persistSyncResult runs.
            ManualSyncContext ctxA = coordinator.captureManualSync(storage);
            AlarmDeliveryTestSupport.assertTrue(
                    coordinator.saveSubscription(storage, urlB), "switching A -> B returns true");
            AlarmDeliveryTestSupport.assertFalse(
                    coordinator.saveSubscription(storage, urlB), "saving same URL returns false");

            ParsedRules resultA = new ParsedRules(
                    2026, true, Set.of("2026-01-01"), Set.of(), Set.of("2026"));
            boolean persistedStale = coordinator.persistSyncResult(
                    storage, resultA, ctxA.originalUrl, urlA, ctxA.capturedGeneration);
            AlarmDeliveryTestSupport.assertFalse(
                    persistedStale, "stale response must be rejected before disk commit");
            AlarmDeliveryTestSupport.assertEquals(
                    0, storage.commitCount.get(), "pre-commit stale rejection must skip disk commit");

            // Switch B -> A (ABA): original generation ctxA must still be rejected.
            AlarmDeliveryTestSupport.assertTrue(
                    coordinator.saveSubscription(storage, urlA), "switching B -> A returns true");
            boolean persistedAba = coordinator.persistSyncResult(
                    storage, resultA, ctxA.originalUrl, urlA, ctxA.capturedGeneration);
            AlarmDeliveryTestSupport.assertFalse(
                    persistedAba, "ABA URL switch must still reject response from older generation");
            AlarmDeliveryTestSupport.assertEquals(
                    0, storage.commitCount.get(), "ABA stale response must not touch disk");

            // Fresh sync for current generation must succeed and update in-memory + disk status.
            AutoSyncPlan freshPlan = coordinator.planAutoSync(storage);
            AlarmDeliveryTestSupport.assertTrue(freshPlan.due, "fresh plan after switch is due");
            boolean persistedFresh = coordinator.persistSyncResult(
                    storage, resultA, freshPlan.effectiveSyncUrl, freshPlan.effectiveSyncUrl,
                    freshPlan.capturedGeneration);
            AlarmDeliveryTestSupport.assertTrue(persistedFresh, "current-generation sync succeeds");
            AlarmDeliveryTestSupport.assertEquals(1, storage.commitCount.get(), "fresh sync commits once");
            AlarmDeliveryTestSupport.assertFalse(
                    coordinator.planAutoSync(storage).due,
                    "auto-sync is no longer due immediately after successful sync");

            // Stale failure from old generation must not clobber fresh sync status.
            coordinator.recordSyncFailure(storage, ctxA.capturedGeneration);
            AlarmDeliveryTestSupport.assertFalse(
                    coordinator.planAutoSync(storage).due,
                    "stale failure from old generation must not reset current sync status");

            drain(executor);
        } finally {
            executor.shutdownNow();
        }
    }

    private static void testColdStartAsyncPreloadAndWorkdayEquivalence() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "holiday-sync-bg");
            t.setDaemon(true);
            return t;
        });
        try {
            InMemoryStorage storage = new InMemoryStorage(
                    DEFAULT_URL,
                    new HolidayRules(Collections.emptySet(), Collections.emptySet()),
                    "");
            CountDownLatch allowBaselineParse = new CountDownLatch(1);
            CountDownLatch preloadFinished = new CountDownLatch(1);
            AtomicReference<String> parserThreadName = new AtomicReference<>();
            AtomicInteger parseInvocations = new AtomicInteger();

            ParsedRules expectedBaseline = parseBundledBaselineFile();
            BaselineLoader baselineLoader = () -> {
                parseInvocations.incrementAndGet();
                parserThreadName.set(Thread.currentThread().getName());
                if (!allowBaselineParse.await(5, TimeUnit.SECONDS)) {
                    throw new AssertionError("baseline parse gate timed out");
                }
                return expectedBaseline;
            };

            AtomicInteger activeListenerNotifications = new AtomicInteger();
            AtomicInteger explicitListenerNotifications = new AtomicInteger();
            Runnable activeListener = () -> {
                activeListenerNotifications.incrementAndGet();
                preloadFinished.countDown();
            };
            Runnable explicitListener = explicitListenerNotifications::incrementAndGet;

            HolidaySyncCoordinator coordinator = new HolidaySyncCoordinator(
                    executor,
                    Runnable::run,
                    System::currentTimeMillis,
                    failure -> {
                        throw new AssertionError("baseline preload failed", failure);
                    },
                    DEFAULT_URL,
                    BASELINE_VERSION,
                    SEVEN_DAYS_MS);
            coordinator.addListener(activeListener);

            // Start async preload (like AlarmApplication.onCreate).
            coordinator.preloadAsync(storage, baselineLoader, explicitListener);

            // Call rules() on the main/test thread BEFORE preload finishes: must return cached
            // prefs immediately without running baseline parsing on the calling thread.
            String callerThread = Thread.currentThread().getName();
            long coldReadStartNs = System.nanoTime();
            HolidayRules beforePreload = coordinator.rules(storage, baselineLoader);
            long coldReadElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - coldReadStartNs);
            AlarmDeliveryTestSupport.assertTrue(
                    coldReadElapsedMs < 200,
                    "cold-start rules() must return immediately without waiting for baseline parse");
            AlarmDeliveryTestSupport.assertTrue(
                    beforePreload.holidays.isEmpty() && beforePreload.workdays.isEmpty(),
                    "before preload completes, rules() returns existing cached prefs snapshot");

            // Release background baseline parse and wait for notification.
            allowBaselineParse.countDown();
            AlarmDeliveryTestSupport.assertTrue(
                    preloadFinished.await(5, TimeUnit.SECONDS),
                    "active listener should be notified when async preload updates rules");
            drain(executor);

            AlarmDeliveryTestSupport.assertEquals(
                    1, parseInvocations.get(), "baseline JSON should be parsed exactly once");
            AlarmDeliveryTestSupport.assertTrue(
                    "holiday-sync-bg".equals(parserThreadName.get())
                            && !callerThread.equals(parserThreadName.get()),
                    "baseline JSON must be parsed on background executor thread, not calling thread");
            AlarmDeliveryTestSupport.assertEquals(
                    1, activeListenerNotifications.get(), "active listener notified once");
            AlarmDeliveryTestSupport.assertEquals(
                    1, explicitListenerNotifications.get(), "explicit preload listener notified once");
            AlarmDeliveryTestSupport.assertEquals(
                    BASELINE_VERSION, storage.readBaselineVersion(), "baseline version persisted");

            // Verify statutory workday calculations match direct baseline parsing for every day in 2026-2027.
            HolidayRules loaded = coordinator.rules(storage, baselineLoader);
            HolidayRules directBaseline = expectedBaseline.snapshot();
            LocalDate start = LocalDate.of(2026, 1, 1);
            LocalDate end = LocalDate.of(2027, 12, 31);
            int checkedDays = 0;
            for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
                boolean expectedWorkday = directBaseline.isWorkday(d);
                boolean actualWorkday = loaded.isWorkday(d);
                AlarmDeliveryTestSupport.assertEquals(
                        expectedWorkday,
                        actualWorkday,
                        "workday mismatch on " + d);
                checkedDays++;
            }
            AlarmDeliveryTestSupport.assertEquals(730, checkedDays, "checked all 730 days of 2026-2027");
            // Spot-check known statutory holidays and makeup workdays from the bundled baseline.
            AlarmDeliveryTestSupport.assertFalse(
                    loaded.isWorkday(LocalDate.of(2026, 10, 6)), "2026-10-06 is a statutory holiday");
            AlarmDeliveryTestSupport.assertTrue(
                    loaded.isWorkday(LocalDate.of(2026, 10, 10)), "2026-10-10 is a makeup workday");
            AlarmDeliveryTestSupport.assertTrue(
                    loaded.isWorkday(LocalDate.of(2027, 1, 31)), "2027-01-31 is a makeup Sunday");
            AlarmDeliveryTestSupport.assertEquals(
                    DayOfWeek.SUNDAY, LocalDate.of(2027, 1, 31).getDayOfWeek(), "sanity check day of week");
        } finally {
            executor.shutdownNow();
        }
    }

    private static void testCustomSubscriptionBaselineUpgradePreservesCoveredYears() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            String customUrl = "https://custom.example.org/holidays.json";
            HolidayRules custom2026 = new HolidayRules(
                    Set.of("2026-03-15"), Set.of("2026-03-21"));
            InMemoryStorage storage = new InMemoryStorage(customUrl, custom2026, "2026.1");
            HolidaySyncCoordinator coordinator = new HolidaySyncCoordinator(
                    executor, Runnable::run, System::currentTimeMillis, null,
                    DEFAULT_URL, BASELINE_VERSION, SEVEN_DAYS_MS);

            ParsedRules baseline = new ParsedRules(
                    2027,
                    true,
                    Set.of("2026-01-01", "2027-01-01"),
                    Set.of("2027-01-31"),
                    Set.of("2026", "2027"));
            coordinator.preloadAsync(storage, () -> baseline, null);
            drain(executor);

            HolidayRules merged = coordinator.rules(storage, null);
            AlarmDeliveryTestSupport.assertFalse(
                    merged.isWorkday(LocalDate.of(2026, 3, 15)),
                    "custom 2026 holiday must be preserved");
            AlarmDeliveryTestSupport.assertTrue(
                    merged.isWorkday(LocalDate.of(2026, 1, 1)),
                    "baseline 2026 holiday must not overwrite covered custom year");
            AlarmDeliveryTestSupport.assertFalse(
                    merged.isWorkday(LocalDate.of(2027, 1, 1)),
                    "uncovered 2027 year should be filled from baseline");
            AlarmDeliveryTestSupport.assertTrue(
                    merged.isWorkday(LocalDate.of(2027, 1, 31)),
                    "uncovered 2027 makeup workday should be filled from baseline");
        } finally {
            executor.shutdownNow();
        }
    }

    private static void testCommitFailureDoesNotPublishAndInvalidateResetsState() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            InMemoryStorage storage = new InMemoryStorage(
                    DEFAULT_URL,
                    new HolidayRules(Set.of("2026-01-01"), Set.of()),
                    BASELINE_VERSION);
            storage.commitShouldSucceed.set(false);
            HolidaySyncCoordinator coordinator = new HolidaySyncCoordinator(
                    executor, Runnable::run, System::currentTimeMillis, null,
                    DEFAULT_URL, BASELINE_VERSION, SEVEN_DAYS_MS);

            AutoSyncPlan plan = coordinator.planAutoSync(storage);
            ParsedRules remote = new ParsedRules(
                    2026, true, Set.of("2026-05-01"), Set.of(), Set.of("2026"));
            boolean threw = false;
            try {
                coordinator.persistSyncResult(
                        storage, remote, plan.effectiveSyncUrl, plan.effectiveSyncUrl,
                        plan.capturedGeneration);
            } catch (IllegalStateException expected) {
                threw = true;
            }
            AlarmDeliveryTestSupport.assertTrue(threw, "failed commit must throw IllegalStateException");
            AlarmDeliveryTestSupport.assertTrue(
                    coordinator.rules(storage, null).holidays.contains("2026-01-01")
                            && !coordinator.rules(storage, null).holidays.contains("2026-05-01"),
                    "failed commit must not publish uncommitted rules");

            long genBeforeInvalidate = coordinator.currentGeneration();
            coordinator.invalidateCache();
            AlarmDeliveryTestSupport.assertTrue(
                    coordinator.currentGeneration() > genBeforeInvalidate,
                    "invalidateCache must advance generation");
            AlarmDeliveryTestSupport.assertFalse(
                    coordinator.isBaselineLoaded(),
                    "invalidateCache must clear baselineLoaded flag");
        } finally {
            executor.shutdownNow();
        }
    }

    private static void testSnapshotAndFailurePhasePersistence() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            AtomicLong now = new AtomicLong(1_700_000_000_000L);
            InMemoryStorage storage = new InMemoryStorage(
                    DEFAULT_URL,
                    new HolidayRules(Set.of("2026-01-01", "2027-01-01"), Set.of("2026-01-04")),
                    BASELINE_VERSION);
            HolidaySyncCoordinator coordinator = new HolidaySyncCoordinator(
                    executor, Runnable::run, now::get, null,
                    DEFAULT_URL, BASELINE_VERSION, SEVEN_DAYS_MS);

            // Initial snapshot reflects baseline/cached rules with no failure phase.
            SyncSnapshot initial = coordinator.snapshot(storage, null);
            AlarmDeliveryTestSupport.assertEquals(0L, initial.lastSyncTimeMs, "initial lastSyncTimeMs is 0");
            AlarmDeliveryTestSupport.assertFalse(initial.lastSyncSucceeded, "initial lastSyncSucceeded is false");
            AlarmDeliveryTestSupport.assertFalse(initial.hasSynced(), "initial hasSynced is false");
            AlarmDeliveryTestSupport.assertFalse(initial.hasFailure(), "initial hasFailure is false");
            AlarmDeliveryTestSupport.assertEquals(FailurePhase.NONE, initial.lastFailurePhase,
                    "initial failure phase is NONE");
            AlarmDeliveryTestSupport.assertEquals(2, initial.holidayCount, "snapshot exposes holiday count");
            AlarmDeliveryTestSupport.assertEquals(1, initial.workdayCount, "snapshot exposes workday count");
            AlarmDeliveryTestSupport.assertEquals("2026–2027", initial.yearRangeText(),
                    "snapshot exposes formatted year range");

            // Recording a typed failure persists the phase and surfaces it in snapshot.
            long gen = coordinator.currentGeneration();
            coordinator.recordSyncFailure(storage, gen, FailurePhase.NETWORK);
            drain(executor);
            SyncSnapshot failed = coordinator.snapshot(storage, null);
            AlarmDeliveryTestSupport.assertFalse(failed.lastSyncSucceeded, "failed sync keeps success false");
            AlarmDeliveryTestSupport.assertTrue(failed.hasFailure(), "failed sync reports hasFailure");
            AlarmDeliveryTestSupport.assertEquals(FailurePhase.NETWORK, failed.lastFailurePhase,
                    "failed sync records NETWORK phase");
            AlarmDeliveryTestSupport.assertEquals("NETWORK", storage.readLastSyncFailurePhase(),
                    "disk storage persists failure phase name");

            // Fresh coordinator instance restores failure phase from disk.
            HolidaySyncCoordinator restarted = new HolidaySyncCoordinator(
                    executor, Runnable::run, now::get, null,
                    DEFAULT_URL, BASELINE_VERSION, SEVEN_DAYS_MS);
            SyncSnapshot restored = restarted.snapshot(storage, null);
            AlarmDeliveryTestSupport.assertEquals(FailurePhase.NETWORK, restored.lastFailurePhase,
                    "restarted coordinator restores persisted failure phase");

            // Stale generation failure does not overwrite current failure phase.
            coordinator.recordSyncFailure(storage, gen - 1, FailurePhase.HTTP_ERROR);
            drain(executor);
            AlarmDeliveryTestSupport.assertEquals(FailurePhase.NETWORK,
                    coordinator.snapshot(storage, null).lastFailurePhase,
                    "stale failure does not clobber current failure phase");

            // Successful sync clears failure phase in memory and on disk.
            AutoSyncPlan plan = coordinator.planAutoSync(storage);
            ParsedRules remote = new ParsedRules(
                    2027, true, Set.of("2027-01-01"), Set.of("2027-01-31"), Set.of("2027"));
            AlarmDeliveryTestSupport.assertTrue(
                    coordinator.persistSyncResult(storage, remote, plan.effectiveSyncUrl,
                            plan.effectiveSyncUrl, plan.capturedGeneration),
                    "sync commit succeeds");
            SyncSnapshot synced = coordinator.snapshot(storage, null);
            AlarmDeliveryTestSupport.assertTrue(synced.lastSyncSucceeded, "synced snapshot reports success");
            AlarmDeliveryTestSupport.assertTrue(synced.hasSynced(), "synced snapshot reports hasSynced");
            AlarmDeliveryTestSupport.assertFalse(synced.hasFailure(), "synced snapshot clears hasFailure");
            AlarmDeliveryTestSupport.assertEquals(now.get(), synced.lastSyncTimeMs, "synced snapshot records timestamp");
            AlarmDeliveryTestSupport.assertEquals(FailurePhase.NONE, synced.lastFailurePhase,
                    "successful sync clears failure phase");
            AlarmDeliveryTestSupport.assertEquals("", storage.readLastSyncFailurePhase(),
                    "disk failure phase cleared on success");

            // Switching subscription clears failure phase.
            coordinator.recordSyncFailure(storage, coordinator.currentGeneration(), FailurePhase.INVALID_JSON);
            drain(executor);
            AlarmDeliveryTestSupport.assertEquals(FailurePhase.INVALID_JSON,
                    coordinator.snapshot(storage, null).lastFailurePhase,
                    "failure phase recorded before subscription reset");
            AlarmDeliveryTestSupport.assertTrue(
                    coordinator.saveSubscription(storage, "https://custom.example.org/holidays.json"),
                    "subscription switch succeeds");
            drain(executor);
            SyncSnapshot reset = coordinator.snapshot(storage, null);
            AlarmDeliveryTestSupport.assertEquals(FailurePhase.NONE, reset.lastFailurePhase,
                    "subscription switch clears failure phase");
            AlarmDeliveryTestSupport.assertFalse(reset.hasFailure(), "subscription switch clears hasFailure");
            AlarmDeliveryTestSupport.assertEquals(FailurePhase.NONE, FailurePhase.fromName("UNKNOWN_VALUE"),
                    "unknown failure phase name falls back to NONE");
            AlarmDeliveryTestSupport.assertEquals(FailurePhase.PAYLOAD_TOO_LARGE,
                    FailurePhase.fromName("PAYLOAD_TOO_LARGE"),
                    "known failure phase name parses back");
        } finally {
            executor.shutdownNow();
        }
    }

    private static ParsedRules parseBundledBaselineFile() throws IOException {
        Path path = Paths.get("app", "res", "raw", "statutory_holidays_baseline.json");
        String json = Files.readString(path, StandardCharsets.UTF_8);
        Set<String> holidays = new HashSet<>();
        Set<String> workdays = new HashSet<>();
        Set<String> years = new HashSet<>();
        int maxYear = 0;
        Matcher matcher = BASELINE_RULE_PATTERN.matcher(json);
        while (matcher.find()) {
            String date = matcher.group(1);
            int type = Integer.parseInt(matcher.group(2));
            String yearStr = date.substring(0, 4);
            years.add(yearStr);
            maxYear = Math.max(maxYear, Integer.parseInt(yearStr));
            if (type == 2) {
                holidays.add(date);
            } else {
                workdays.add(date);
            }
        }
        AlarmDeliveryTestSupport.assertTrue(
                !holidays.isEmpty() && !workdays.isEmpty(),
                "bundled statutory_holidays_baseline.json should contain holidays and workdays");
        return new ParsedRules(maxYear, true, holidays, workdays, years);
    }

    private static void drain(ExecutorService executor) throws Exception {
        executor.submit(() -> { }).get(5, TimeUnit.SECONDS);
    }

    private static final class InMemoryStorage implements Storage {
        private volatile String syncUrl;
        private volatile long lastSyncTime;
        private volatile boolean lastSyncStatus;
        private volatile String lastSyncFailurePhase = "";
        private volatile HolidayRules cachedRules;
        private volatile String baselineVersion;
        final AtomicInteger commitCount = new AtomicInteger();
        final AtomicBoolean commitShouldSucceed = new AtomicBoolean(true);
        volatile Runnable onCommit;

        InMemoryStorage(String syncUrl, HolidayRules cachedRules, String baselineVersion) {
            this.syncUrl = syncUrl;
            this.cachedRules = cachedRules;
            this.baselineVersion = baselineVersion;
        }

        @Override
        public String readSyncUrl() {
            return syncUrl;
        }

        @Override
        public long readLastSyncTime() {
            return lastSyncTime;
        }

        @Override
        public boolean readLastSyncStatus() {
            return lastSyncStatus;
        }

        @Override
        public String readLastSyncFailurePhase() {
            return lastSyncFailurePhase;
        }

        @Override
        public HolidayRules readCachedRules() {
            return cachedRules;
        }

        @Override
        public String readBaselineVersion() {
            return baselineVersion;
        }

        @Override
        public void writeSubscriptionReset(String url, HolidayRules effectiveRules) {
            this.syncUrl = url;
            if (effectiveRules != null) {
                this.cachedRules = effectiveRules;
            }
            this.lastSyncTime = 0L;
            this.lastSyncStatus = false;
            this.lastSyncFailurePhase = "";
        }

        @Override
        public void writeSyncFailure() {
            writeSyncFailure(null);
        }

        @Override
        public void writeSyncFailure(String failurePhase) {
            this.lastSyncStatus = false;
            this.lastSyncFailurePhase = failurePhase != null ? failurePhase : "";
        }

        @Override
        public boolean commitSyncResult(HolidayRules merged, long syncTimeMs) {
            commitCount.incrementAndGet();
            Runnable hook = onCommit;
            if (hook != null) {
                hook.run();
            }
            if (!commitShouldSucceed.get()) {
                return false;
            }
            this.cachedRules = merged;
            this.lastSyncTime = syncTimeMs;
            this.lastSyncStatus = true;
            this.lastSyncFailurePhase = "";
            return true;
        }

        @Override
        public void writeBaselineRules(HolidayRules merged, String version) {
            this.cachedRules = merged;
            this.baselineVersion = version;
        }
    }
}
