package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ClaimResult;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedAlarmOutcome;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReport;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.Registration;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.RegistrationMode;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Regression and benchmark tests for {@link AlarmSnapshotCache} and snapshot-sharing flows.
 *
 * <p>Exercises cache hits, defensive copies, external preference staleness invalidation, commit
 * failure safety, and full-store parse counts over 20, 50, and 100 alarms for launch, save, and
 * trigger flows.
 */
public final class AlarmSnapshotCacheTest {
    private static final String ALARMS_KEY = "alarms_list";
    private static final ZoneId TEST_ZONE = ZoneId.of("UTC");
    private static final long BASE_NOW_MS =
            ZonedDateTime.of(2026, 10, 1, 6, 0, 0, 0, TEST_ZONE).toInstant().toEpochMilli();

    private AlarmSnapshotCacheTest() {}

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "AlarmSnapshotCacheTest", AlarmSnapshotCacheTest::run));
    }

    private static void run() {
        cacheHitDecodesOnceAndReturnsDefensiveCopy();
        externalPreferenceMutationInvalidatesCacheAcrossReadsAndWrites();
        failedCommitInvalidatesCacheWithoutLeakingUnpersistedState();
        benchmarkLaunchSaveAndTriggerFlows();
    }

    private static void cacheHitDecodesOnceAndReturnsDefensiveCopy() {
        FakePreferences prefs = new FakePreferences();
        JsonStringAlarmStore store = new JsonStringAlarmStore(prefs, true);
        List<StoredAlarm> seed = createAlarms(5, BASE_NOW_MS);
        prefs.putDirect(ALARMS_KEY, serializeAlarms(seed));

        List<StoredAlarm> first = store.loadAll();
        AlarmDeliveryTestSupport.assertEquals(1L, store.fullParseCount,
                "cold loadAll parses alarms_list once");
        AlarmDeliveryTestSupport.assertEquals(5L, first.size(),
                "cold loadAll returns all stored alarms");

        // Mutating the returned list must not corrupt the cached snapshot.
        first.clear();
        List<StoredAlarm> second = store.loadAll();
        AlarmDeliveryTestSupport.assertEquals(1L, store.fullParseCount,
                "warm loadAll reuses cached snapshot without re-parsing");
        AlarmDeliveryTestSupport.assertEquals(5L, second.size(),
                "defensive copy isolates cache from caller mutations");

        StoredAlarm found = store.findById(3L);
        AlarmDeliveryTestSupport.assertEquals(1L, store.fullParseCount,
                "warm findById hits cached ID index without re-parsing");
        AlarmDeliveryTestSupport.assertTrue(found != null && found.id == 3L,
                "findById returns expected alarm");
        AlarmDeliveryTestSupport.assertEquals(null, store.findById(999L),
                "findById returns null for absent ID without re-parsing");
        AlarmDeliveryTestSupport.assertEquals(1L, store.fullParseCount,
                "absent findById hits cache without re-parsing");

        // Verify null/empty normalization does not cause spurious misses.
        FakePreferences emptyPrefs = new FakePreferences();
        JsonStringAlarmStore emptyStore = new JsonStringAlarmStore(emptyPrefs, true);
        AlarmDeliveryTestSupport.assertTrue(emptyStore.loadAll().isEmpty(),
                "missing alarms_list decodes as empty list");
        AlarmDeliveryTestSupport.assertEquals(1L, emptyStore.fullParseCount,
                "initial empty read parses once");
        emptyPrefs.putDirect(ALARMS_KEY, "");
        AlarmDeliveryTestSupport.assertTrue(emptyStore.loadAll().isEmpty(),
                "empty string normalizes to empty array");
        AlarmDeliveryTestSupport.assertEquals(1L, emptyStore.fullParseCount,
                "normalized empty string hits existing empty snapshot");
    }

    private static void externalPreferenceMutationInvalidatesCacheAcrossReadsAndWrites() {
        FakePreferences prefs = new FakePreferences();
        JsonStringAlarmStore store = new JsonStringAlarmStore(prefs, true);
        List<StoredAlarm> initial = createAlarms(3, BASE_NOW_MS);
        prefs.putDirect(ALARMS_KEY, serializeAlarms(initial));

        // Warm cache.
        AlarmDeliveryTestSupport.assertEquals(3L, store.loadAll().size(), "initial load");
        AlarmDeliveryTestSupport.assertEquals(1L, store.fullParseCount, "initial cold parse");

        // External write invalidates cache for loadAll().
        List<StoredAlarm> external1 = new ArrayList<>(initial);
        external1.add(createAlarm(10L, 9, 15, BASE_NOW_MS + 3_600_000L));
        prefs.putDirect(ALARMS_KEY, serializeAlarms(external1));

        List<StoredAlarm> reloaded = store.loadAll();
        AlarmDeliveryTestSupport.assertEquals(4L, reloaded.size(),
                "external edit is visible on next loadAll");
        AlarmDeliveryTestSupport.assertEquals(2L, store.fullParseCount,
                "external edit triggers exactly one refresh parse");

        // External write invalidates cache for findById().
        List<StoredAlarm> external2 = new ArrayList<>(external1);
        external2.add(createAlarm(11L, 10, 30, BASE_NOW_MS + 7_200_000L));
        prefs.putDirect(ALARMS_KEY, serializeAlarms(external2));

        StoredAlarm added = store.findById(11L);
        AlarmDeliveryTestSupport.assertTrue(added != null && added.hour == 10 && added.minute == 30,
                "external edit is visible on next findById");
        AlarmDeliveryTestSupport.assertEquals(3L, store.fullParseCount,
                "external edit refreshes cache before serving findById");

        // External write invalidates cache before a write (save).
        List<StoredAlarm> external3 = new ArrayList<>(external2);
        external3.add(createAlarm(12L, 11, 45, BASE_NOW_MS + 10_800_000L));
        prefs.putDirect(ALARMS_KEY, serializeAlarms(external3));

        store.save(createAlarm(13L, 12, 0, BASE_NOW_MS + 14_400_000L));
        AlarmDeliveryTestSupport.assertEquals(4L, store.fullParseCount,
                "external edit refreshes cache before save");
        AlarmDeliveryTestSupport.assertEquals(7L, store.loadAll().size(),
                "save preserves externally added alarm and updates cache in place");
        AlarmDeliveryTestSupport.assertEquals(4L, store.fullParseCount,
                "loadAll after save hits updated cache without re-parsing");
    }

    private static void failedCommitInvalidatesCacheWithoutLeakingUnpersistedState() {
        FakePreferences prefs = new FakePreferences();
        JsonStringAlarmStore store = new JsonStringAlarmStore(prefs, true);
        StoredAlarm original = createAlarm(1L, 7, 0, BASE_NOW_MS + 3_600_000L);
        store.save(original);
        AlarmDeliveryTestSupport.assertTrue(store.findById(1L).enabled, "initial alarm enabled");

        // Fail commit on save().
        prefs.failNextCommit = true;
        boolean threwOnSave = false;
        try {
            store.save(original.withEnabled(false));
        } catch (IllegalStateException expected) {
            threwOnSave = true;
        }
        AlarmDeliveryTestSupport.assertTrue(threwOnSave, "failed save commit throws");
        int parsesBeforeReload = store.fullParseCount;
        StoredAlarm afterFailedSave = store.findById(1L);
        AlarmDeliveryTestSupport.assertTrue(afterFailedSave != null && afterFailedSave.enabled,
                "failed save does not leave disabled state in cache");
        AlarmDeliveryTestSupport.assertEquals(parsesBeforeReload + 1L, store.fullParseCount,
                "failed commit invalidated cache so next read reloads durable state");

        // Fail commit on delete().
        prefs.failNextCommit = true;
        boolean threwOnDelete = false;
        try {
            store.delete(1L);
        } catch (IllegalStateException expected) {
            threwOnDelete = true;
        }
        AlarmDeliveryTestSupport.assertTrue(threwOnDelete, "failed delete commit throws");
        AlarmDeliveryTestSupport.assertTrue(store.findById(1L) != null,
                "failed delete does not remove alarm from cache");

        // Fail commit on claimOccurrence().
        prefs.failNextCommit = true;
        boolean threwOnClaim = false;
        try {
            store.claimOccurrence(1L, original.occurrenceId, original.nextTriggerAtMs, "2026-10-01");
        } catch (IllegalStateException expected) {
            threwOnClaim = true;
        }
        AlarmDeliveryTestSupport.assertTrue(threwOnClaim, "failed claim commit throws");
        AlarmDeliveryTestSupport.assertEquals("", store.findById(1L).lastClaimedOccurrenceId,
                "failed claim does not leak claimed occurrence into cache");

        // Fail commit on applyBatch().
        prefs.failNextCommit = true;
        boolean threwOnBatch = false;
        try {
            store.applyBatch(
                    Collections.emptyList(),
                    Collections.singletonList(original.withEnabled(false)),
                    Collections.emptyList());
        } catch (IllegalStateException expected) {
            threwOnBatch = true;
        }
        AlarmDeliveryTestSupport.assertTrue(threwOnBatch, "failed batch commit throws");
        AlarmDeliveryTestSupport.assertTrue(store.findById(1L).enabled,
                "failed batch does not leak unpersisted mutation into cache");
    }

    private static void benchmarkLaunchSaveAndTriggerFlows() {
        int[] alarmCounts = {20, 50, 100};
        for (int count : alarmCounts) {
            BenchmarkResult launchBefore = runLaunchFlow(count, false);
            BenchmarkResult launchAfter = runLaunchFlow(count, true);
            AlarmDeliveryTestSupport.assertTrue(launchBefore.warmParses >= 3,
                    "uncached launch/resume repeats at least 3 full parses for " + count + " alarms");
            AlarmDeliveryTestSupport.assertEquals(0L, launchAfter.warmParses,
                    "cached warm launch/resume performs 0 full parses for " + count + " alarms");
            AlarmDeliveryTestSupport.assertEquals(1L, launchAfter.coldParses,
                    "cached cold launch performs 1 full parse for " + count + " alarms");

            BenchmarkResult saveBefore = runSaveFlow(count, false);
            BenchmarkResult saveAfter = runSaveFlow(count, true);
            AlarmDeliveryTestSupport.assertTrue(saveBefore.warmParses >= 5,
                    "uncached save repeats at least 5 full parses for " + count + " alarms");
            AlarmDeliveryTestSupport.assertEquals(0L, saveAfter.warmParses,
                    "cached warm save performs 0 full parses for " + count + " alarms");

            BenchmarkResult triggerBefore = runTriggerFlow(count, false);
            BenchmarkResult triggerAfter = runTriggerFlow(count, true);
            AlarmDeliveryTestSupport.assertEquals(3L, triggerBefore.warmParses,
                    "uncached trigger performs 3 full parses for " + count + " alarms");
            AlarmDeliveryTestSupport.assertEquals(0L, triggerAfter.warmParses,
                    "cached warm trigger performs 0 full parses for " + count + " alarms");

            System.out.printf(
                    Locale.ROOT,
                    "BENCH alarms=%d | launch parses %d->%d (%.3fms->%.3fms)"
                            + " | save parses %d->%d (%.3fms->%.3fms)"
                            + " | trigger parses %d->%d (%.3fms->%.3fms)%n",
                    count,
                    launchBefore.warmParses, launchAfter.warmParses,
                    launchBefore.elapsedMs, launchAfter.elapsedMs,
                    saveBefore.warmParses, saveAfter.warmParses,
                    saveBefore.elapsedMs, saveAfter.elapsedMs,
                    triggerBefore.warmParses, triggerAfter.warmParses,
                    triggerBefore.elapsedMs, triggerAfter.elapsedMs);
        }
    }

    private static BenchmarkResult runLaunchFlow(int alarmCount, boolean cacheEnabled) {
        FakePreferences prefs = new FakePreferences();
        JsonStringAlarmStore store = new JsonStringAlarmStore(prefs, cacheEnabled);
        prefs.putDirect(
                ALARMS_KEY,
                serializeAlarms(createAlarms(alarmCount, BASE_NOW_MS)));
        AlarmScheduleReconciler reconciler = createReconciler(store);

        // Cold launch pass.
        store.fullParseCount = 0;
        ReconcileReport coldReport = reconciler.reconcile(ReconcileReason.APP_LAUNCH);
        List<StoredAlarm> coldAlarms = store.loadAll();
        if (cacheEnabled) {
            presentProtectionFromLoaded(coldReport, coldAlarms);
        } else {
            presentProtectionFromStore(coldReport, store);
        }
        int coldParses = store.fullParseCount;

        // Warm resume pass.
        store.fullParseCount = 0;
        long startNs = System.nanoTime();
        ReconcileReport warmReport = reconciler.reconcile(ReconcileReason.APP_RESUME);
        List<StoredAlarm> warmAlarms = store.loadAll();
        if (cacheEnabled) {
            presentProtectionFromLoaded(warmReport, warmAlarms);
        } else {
            presentProtectionFromStore(warmReport, store);
        }
        double elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0;
        return new BenchmarkResult(coldParses, store.fullParseCount, elapsedMs);
    }

    private static BenchmarkResult runSaveFlow(int alarmCount, boolean cacheEnabled) {
        FakePreferences prefs = new FakePreferences();
        JsonStringAlarmStore store = new JsonStringAlarmStore(prefs, cacheEnabled);
        prefs.putDirect(
                ALARMS_KEY,
                serializeAlarms(createAlarms(alarmCount, BASE_NOW_MS)));
        AlarmScheduleReconciler reconciler = createReconciler(store);

        // Warm store before measuring save flow.
        List<StoredAlarm> initial = store.loadAll();
        StoredAlarm target = initial.get(alarmCount / 2);
        StoredAlarm edited = new StoredAlarm(
                target.id, (target.hour + 1) % 24, target.minute, true,
                target.repeatMode, target.daysBitmask, target.label, target.quickNap,
                target.ringtoneUri, target.ringtoneTitle, target.vibrateEnabled,
                target.skippedDates, 0L, target.occurrenceGeneration, "",
                target.lastClaimedOccurrenceId, MissedState.NONE, target.sourceJson);

        store.fullParseCount = 0;
        long startNs = System.nanoTime();
        // 1. isCurrent() check
        StoredAlarm existing = store.findById(edited.id);
        AlarmDeliveryTestSupport.assertTrue(existing != null, "target exists before save");
        // 2. save()
        store.save(edited);
        // 3. reconcileAlarmAndPresent(): reconcileAlarm() + loadAlarms() + present()
        ReconcileReport report = reconciler.reconcileAlarm(edited.id);
        List<StoredAlarm> loaded = store.loadAll();
        if (cacheEnabled) {
            presentProtectionFromLoaded(report, loaded);
            // 4. onAlarmSaved() toast reads from freshly loaded list
            StoredAlarm persisted = findInList(loaded, edited.id);
            AlarmDeliveryTestSupport.assertTrue(persisted != null && persisted.nextTriggerAtMs > BASE_NOW_MS,
                    "saved alarm found in freshly loaded list");
        } else {
            presentProtectionFromStore(report, store);
            StoredAlarm persisted = store.findById(edited.id);
            AlarmDeliveryTestSupport.assertTrue(persisted != null && persisted.nextTriggerAtMs > BASE_NOW_MS,
                    "saved alarm found via store");
        }
        double elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0;
        return new BenchmarkResult(0, store.fullParseCount, elapsedMs);
    }

    private static BenchmarkResult runTriggerFlow(int alarmCount, boolean cacheEnabled) {
        FakePreferences prefs = new FakePreferences();
        JsonStringAlarmStore store = new JsonStringAlarmStore(prefs, cacheEnabled);
        prefs.putDirect(
                ALARMS_KEY,
                serializeAlarms(createAlarms(alarmCount, BASE_NOW_MS)));

        // Warm store before measuring trigger flow.
        List<StoredAlarm> initial = store.loadAll();
        StoredAlarm firing = initial.get(alarmCount / 2);

        store.fullParseCount = 0;
        long startNs = System.nanoTime();
        ClaimResult claim = store.claimOccurrence(
                firing.id, firing.occurrenceId, firing.nextTriggerAtMs, "2026-10-01");
        AlarmDeliveryTestSupport.assertEquals(ClaimResult.CLAIMED, claim, "alarm claim succeeds");
        StoredAlarm claimed = store.findById(firing.id);
        AlarmDeliveryTestSupport.assertTrue(claimed != null, "claimed alarm loaded");
        store.save(claimed.withEnabled(false));
        double elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0;
        return new BenchmarkResult(0, store.fullParseCount, elapsedMs);
    }

    private static void presentProtectionFromLoaded(
            ReconcileReport report, List<StoredAlarm> alarms) {
        List<Long> enabledIds = new ArrayList<>();
        for (StoredAlarm alarm : alarms) {
            if (alarm.enabled) {
                enabledIds.add(alarm.id);
            }
        }
        AlarmDeliveryPolicy.deriveProtection(
                new AlarmDeliveryModels.CapabilitySnapshot(true, true, true, BASE_NOW_MS),
                report,
                enabledIds);
    }

    private static void presentProtectionFromStore(
            ReconcileReport report, AlarmScheduleStore store) {
        presentProtectionFromLoaded(report, store.loadAll());
    }

    private static StoredAlarm findInList(List<StoredAlarm> alarms, long alarmId) {
        for (StoredAlarm alarm : alarms) {
            if (alarm.id == alarmId) {
                return alarm;
            }
        }
        return null;
    }

    private static AlarmScheduleReconciler createReconciler(AlarmScheduleStore store) {
        NextOccurrenceCalculator calculator =
                new DefaultNextOccurrenceCalculator(date -> true);
        AlarmRegistrationGateway gateway = new AlarmRegistrationGateway() {
            @Override
            public Registration schedule(StoredAlarm alarm) {
                return new Registration(
                        alarm.id,
                        alarm.occurrenceId,
                        alarm.nextTriggerAtMs,
                        RegistrationMode.EXACT_ALARM_CLOCK,
                        AlarmDeliveryPolicy.deterministicRequestCode(alarm.id),
                        AlarmDeliveryPolicy.ACTION_ALARM_TRIGGER,
                        "alarm://trigger/" + alarm.id + "/" + alarm.occurrenceId,
                        "");
            }

            @Override
            public void cancel(long alarmId) {}

            @Override
            public void scheduleAdvanceNotification(StoredAlarm alarm, long triggerAtMs) {}

            @Override
            public void cancelAdvanceNotification(long alarmId) {}

            @Override
            public boolean canScheduleExactAlarms() {
                return true;
            }
        };
        return new AlarmScheduleReconciler(
                store, calculator, gateway, () -> BASE_NOW_MS, () -> TEST_ZONE);
    }

    private static List<StoredAlarm> createAlarms(int count, long nowMs) {
        List<StoredAlarm> alarms = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            int hour = (7 + (i / 60)) % 24;
            int minute = i % 60;
            long triggerAtMs = nowMs + (i * 60_000L) + 3_600_000L;
            alarms.add(createAlarm(i, hour, minute, triggerAtMs));
        }
        return alarms;
    }

    private static StoredAlarm createAlarm(long id, int hour, int minute, long triggerAtMs) {
        return new StoredAlarm(
                id, hour, minute, true, 0, 0, "Alarm " + id, false,
                null, "Default Alarm Sound", true, Collections.emptySet(),
                0L, 0L, "", "", MissedState.NONE, "")
                .withOccurrence(triggerAtMs, 1L);
    }

    private static String serializeAlarms(List<StoredAlarm> alarms) {
        StringBuilder sb = new StringBuilder();
        sb.append('[');
        for (int i = 0; i < alarms.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(encodeRecord(alarms.get(i)));
        }
        sb.append(']');
        return sb.toString();
    }

    private static String encodeRecord(StoredAlarm alarm) {
        return "{\"id\":" + alarm.id
                + ",\"hour\":" + alarm.hour
                + ",\"minute\":" + alarm.minute
                + ",\"isEnabled\":" + alarm.enabled
                + ",\"repeatMode\":" + alarm.repeatMode
                + ",\"daysBitmask\":" + alarm.daysBitmask
                + ",\"label\":\"" + alarm.label + "\""
                + ",\"next_trigger_at_ms\":" + alarm.nextTriggerAtMs
                + ",\"occurrence_generation\":" + alarm.occurrenceGeneration
                + ",\"occurrence_id\":\"" + alarm.occurrenceId + "\""
                + ",\"last_claimed_occurrence_id\":\"" + alarm.lastClaimedOccurrenceId + "\""
                + ",\"missed_state\":\"" + alarm.missedState.name() + "\""
                + ",\"snooze_count\":" + alarm.snoozeCount
                + "}";
    }

    private static List<String> parseRecords(String rawJson) {
        String trimmed = rawJson.trim();
        if (trimmed.equals("[]") || trimmed.isEmpty()) {
            return new ArrayList<>();
        }
        if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) {
            throw new IllegalStateException("Invalid JSON array: " + rawJson);
        }
        List<String> records = new ArrayList<>();
        int depth = 0;
        int start = -1;
        for (int i = 1; i < trimmed.length() - 1; i++) {
            char c = trimmed.charAt(i);
            if (c == '{') {
                if (depth == 0) {
                    start = i;
                }
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0 && start >= 0) {
                    records.add(trimmed.substring(start, i + 1));
                    start = -1;
                }
            }
        }
        return records;
    }

    private static StoredAlarm decodeRecord(String recordJson) {
        long id = extractLong(recordJson, "id");
        int hour = (int) extractLong(recordJson, "hour");
        int minute = (int) extractLong(recordJson, "minute");
        boolean enabled = extractBoolean(recordJson, "isEnabled");
        int repeatMode = (int) extractLong(recordJson, "repeatMode");
        int daysBitmask = (int) extractLong(recordJson, "daysBitmask");
        String label = extractString(recordJson, "label");
        long nextTriggerAtMs = extractLong(recordJson, "next_trigger_at_ms");
        long generation = extractLong(recordJson, "occurrence_generation");
        String occurrenceId = extractString(recordJson, "occurrence_id");
        String claimedId = extractString(recordJson, "last_claimed_occurrence_id");
        MissedState missedState = MissedState.valueOf(extractString(recordJson, "missed_state"));
        int snoozeCount = (int) extractLong(recordJson, "snooze_count");
        return new StoredAlarm(
                id, hour, minute, enabled, repeatMode, daysBitmask, label, false,
                null, "Default Alarm Sound", true, Collections.emptySet(),
                nextTriggerAtMs, generation, occurrenceId, claimedId, missedState, recordJson)
                .withSnoozeCount(snoozeCount);
    }

    private static long extractLong(String json, String key) {
        String token = "\"" + key + "\":";
        int start = json.indexOf(token);
        if (start < 0) {
            return 0L;
        }
        int idx = start + token.length();
        int end = idx;
        while (end < json.length()) {
            char c = json.charAt(end);
            if ((c >= '0' && c <= '9') || c == '-') {
                end++;
            } else {
                break;
            }
        }
        return Long.parseLong(json.substring(idx, end));
    }

    private static boolean extractBoolean(String json, String key) {
        String token = "\"" + key + "\":";
        int start = json.indexOf(token);
        if (start < 0) {
            return false;
        }
        return json.startsWith("true", start + token.length());
    }

    private static String extractString(String json, String key) {
        String token = "\"" + key + "\":\"";
        int start = json.indexOf(token);
        if (start < 0) {
            return "";
        }
        int idx = start + token.length();
        int end = json.indexOf('"', idx);
        return end < 0 ? "" : json.substring(idx, end);
    }

    private static final class BenchmarkResult {
        final int coldParses;
        final int warmParses;
        final double elapsedMs;

        BenchmarkResult(int coldParses, int warmParses, double elapsedMs) {
            this.coldParses = coldParses;
            this.warmParses = warmParses;
            this.elapsedMs = elapsedMs;
        }
    }

    private static final class FakePreferences {
        private final Map<String, String> values = new LinkedHashMap<>();
        boolean failNextCommit;

        String getString(String key, String defaultValue) {
            return values.getOrDefault(key, defaultValue);
        }

        void putDirect(String key, String value) {
            values.put(key, value);
        }

        boolean commit(String key, String value) {
            if (failNextCommit) {
                failNextCommit = false;
                return false;
            }
            values.put(key, value);
            return true;
        }
    }

    /**
     * Framework-free mirror of {@code SharedPreferencesAlarmScheduleStore}'s caching protocol using
     * {@link AlarmSnapshotCache} directly to verify cache hits, staleness, failure safety, and
     * parse counts on the host JVM.
     */
    private static final class JsonStringAlarmStore implements AlarmScheduleStore {
        private final FakePreferences prefs;
        private final boolean cacheEnabled;
        private final AlarmSnapshotCache<List<String>> snapshotCache = new AlarmSnapshotCache<>();
        private final List<MissedAlarmOutcome> outcomes = new ArrayList<>();
        int fullParseCount;

        JsonStringAlarmStore(FakePreferences prefs, boolean cacheEnabled) {
            this.prefs = prefs;
            this.cacheEnabled = cacheEnabled;
        }

        private AlarmSnapshotCache.Snapshot<List<String>> ensureSnapshot() {
            String rawJson = AlarmSnapshotCache.normalizeRawJson(
                    prefs.getString(ALARMS_KEY, AlarmSnapshotCache.EMPTY_JSON_ARRAY));
            if (cacheEnabled) {
                AlarmSnapshotCache.Snapshot<List<String>> cached = snapshotCache.getIfFresh(rawJson);
                if (cached != null) {
                    return cached;
                }
            }
            fullParseCount++;
            List<String> records = parseRecords(rawJson);
            List<StoredAlarm> decoded = new ArrayList<>(records.size());
            for (String record : records) {
                decoded.add(decodeRecord(record));
            }
            if (cacheEnabled) {
                return snapshotCache.update(rawJson, records, decoded);
            }
            return new AlarmSnapshotCache.Snapshot<>(rawJson, records, decoded);
        }

        private void commitSnapshot(List<String> records, List<StoredAlarm> alarms) {
            String serialized = "[" + String.join(",", records) + "]";
            if (!prefs.commit(ALARMS_KEY, serialized)) {
                snapshotCache.invalidate();
                throw new IllegalStateException("Commit failed");
            }
            if (cacheEnabled) {
                snapshotCache.update(serialized, records, alarms);
            }
        }

        @Override
        public List<StoredAlarm> loadAll() {
            return ensureSnapshot().copyAlarms();
        }

        @Override
        public StoredAlarm findById(long alarmId) {
            return ensureSnapshot().findById(alarmId);
        }

        @Override
        public void save(StoredAlarm alarm) {
            Objects.requireNonNull(alarm, "alarm");
            AlarmSnapshotCache.Snapshot<List<String>> snapshot = ensureSnapshot();
            List<String> nextRecords = new ArrayList<>(snapshot.document.size() + 1);
            List<StoredAlarm> nextAlarms = new ArrayList<>(snapshot.alarms.size() + 1);
            boolean replaced = false;
            for (int i = 0; i < snapshot.alarms.size(); i++) {
                StoredAlarm existing = snapshot.alarms.get(i);
                if (existing.id == alarm.id) {
                    if (!replaced) {
                        String encoded = encodeRecord(alarm);
                        nextRecords.add(encoded);
                        nextAlarms.add(decodeRecord(encoded));
                        replaced = true;
                    }
                } else {
                    nextRecords.add(snapshot.document.get(i));
                    nextAlarms.add(existing);
                }
            }
            if (!replaced) {
                String encoded = encodeRecord(alarm);
                nextRecords.add(encoded);
                nextAlarms.add(decodeRecord(encoded));
            }
            commitSnapshot(nextRecords, nextAlarms);
        }

        @Override
        public void delete(long alarmId) {
            AlarmSnapshotCache.Snapshot<List<String>> snapshot = ensureSnapshot();
            List<String> nextRecords = new ArrayList<>(snapshot.document.size());
            List<StoredAlarm> nextAlarms = new ArrayList<>(snapshot.alarms.size());
            boolean removed = false;
            for (int i = 0; i < snapshot.alarms.size(); i++) {
                StoredAlarm existing = snapshot.alarms.get(i);
                if (existing.id == alarmId) {
                    removed = true;
                } else {
                    nextRecords.add(snapshot.document.get(i));
                    nextAlarms.add(existing);
                }
            }
            if (removed) {
                commitSnapshot(nextRecords, nextAlarms);
            }
        }

        @Override
        public ClaimResult claimOccurrence(
                long alarmId, String occurrenceId, long triggerAtMs, String localDate) {
            AlarmSnapshotCache.Snapshot<List<String>> snapshot = ensureSnapshot();
            int index = snapshot.indexOf(alarmId);
            if (index < 0) {
                return ClaimResult.MISSING;
            }
            StoredAlarm alarm = snapshot.alarms.get(index);
            if (alarm.nextTriggerAtMs != triggerAtMs) {
                return ClaimResult.STALE;
            }
            boolean skipped = localDate != null && alarm.skippedDates.contains(localDate);
            AlarmDeliveryPolicy.ClaimDecision decision =
                    AlarmDeliveryPolicy.claimOccurrence(alarm, occurrenceId, skipped);
            if (decision.result == ClaimResult.CLAIMED) {
                List<String> nextRecords = new ArrayList<>(snapshot.document);
                List<StoredAlarm> nextAlarms = new ArrayList<>(snapshot.alarms);
                String encoded = encodeRecord(decision.updatedAlarm);
                nextRecords.set(index, encoded);
                nextAlarms.set(index, decodeRecord(encoded));
                commitSnapshot(nextRecords, nextAlarms);
            }
            return decision.result;
        }

        @Override
        public void applyMissedTransition(
                MissedAlarmOutcome outcome, StoredAlarm updatedAlarm, boolean deleteAlarm) {
            boolean exists = false;
            for (MissedAlarmOutcome existing : outcomes) {
                if (existing.outcomeId.equals(outcome.outcomeId)) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                outcomes.add(outcome);
            }
            if (deleteAlarm) {
                delete(outcome.alarmId);
            } else if (updatedAlarm != null) {
                save(updatedAlarm);
            }
        }

        @Override
        public void applyBatch(
                List<MissedAlarmOutcome> newOutcomes,
                List<StoredAlarm> updatedAlarms,
                List<Long> deletedAlarmIds) {
            if (newOutcomes != null) {
                for (MissedAlarmOutcome outcome : newOutcomes) {
                    applyMissedTransition(outcome, null, false);
                }
            }
            Map<Long, StoredAlarm> upsertsById = new LinkedHashMap<>();
            if (updatedAlarms != null) {
                for (StoredAlarm alarm : updatedAlarms) {
                    upsertsById.put(alarm.id, alarm);
                }
            }
            Set<Long> deleteIds = deletedAlarmIds == null
                    ? Collections.emptySet() : new LinkedHashSet<>(deletedAlarmIds);
            if (upsertsById.isEmpty() && deleteIds.isEmpty()) {
                return;
            }
            AlarmSnapshotCache.Snapshot<List<String>> snapshot = ensureSnapshot();
            List<String> nextRecords = new ArrayList<>(snapshot.document.size() + upsertsById.size());
            List<StoredAlarm> nextAlarms = new ArrayList<>(snapshot.alarms.size() + upsertsById.size());
            Set<Long> handled = new LinkedHashSet<>();
            boolean changed = false;
            for (int i = 0; i < snapshot.alarms.size(); i++) {
                StoredAlarm existing = snapshot.alarms.get(i);
                if (deleteIds.contains(existing.id)) {
                    changed = true;
                    continue;
                }
                StoredAlarm replacement = upsertsById.get(existing.id);
                if (replacement != null) {
                    if (handled.add(existing.id)) {
                        String encoded = encodeRecord(replacement);
                        nextRecords.add(encoded);
                        nextAlarms.add(decodeRecord(encoded));
                    }
                    changed = true;
                } else {
                    nextRecords.add(snapshot.document.get(i));
                    nextAlarms.add(existing);
                }
            }
            for (StoredAlarm alarm : upsertsById.values()) {
                if (!handled.contains(alarm.id)) {
                    String encoded = encodeRecord(alarm);
                    nextRecords.add(encoded);
                    nextAlarms.add(decodeRecord(encoded));
                    changed = true;
                }
            }
            if (changed) {
                commitSnapshot(nextRecords, nextAlarms);
            }
        }

        @Override
        public List<MissedAlarmOutcome> loadPendingMissedOutcomes() {
            return new ArrayList<>(outcomes);
        }

        @Override
        public void acknowledgeMissedOutcome(String outcomeId) {
            outcomes.removeIf(outcome -> outcome.outcomeId.equals(outcomeId));
        }
    }
}
