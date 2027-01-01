package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ClaimResult;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedAlarmOutcome;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

public final class AlarmScheduleStoreContractTest {
    private static final String LEGACY_FIXTURE =
            "{\"id\":7,\"hour\":6,\"minute\":30,\"isEnabled\":true,"
                    + "\"repeatMode\":1,\"daysBitmask\":62,\"label\":\"Work\","
                    + "\"isQuickNap\":false,\"ringtoneUri\":\"content://tone\","
                    + "\"ringtoneTitle\":\"Tone\",\"vibrateEnabled\":true,"
                    + "\"skippedDates\":[\"2026-09-15\"],\"futureKey\":\"keep\"}";

    private AlarmScheduleStoreContractTest() {}

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "AlarmScheduleStoreContractTest", AlarmScheduleStoreContractTest::run));
    }

    private static void run() throws Exception {
        MemoryPersistence persistence = new MemoryPersistence();
        SynchronizedAlarmScheduleStore store = new SynchronizedAlarmScheduleStore(persistence);
        StoredAlarm alarm = alarm(LEGACY_FIXTURE).withOccurrence(2_000L, 1L);
        store.save(alarm);
        AlarmDeliveryTestSupport.assertEquals(LEGACY_FIXTURE, store.findById(7L).sourceJson,
                "the exact production fixture and unknown key survive round-trip");

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger claimed = new AtomicInteger();
        Runnable claimant = () -> {
            ready.countDown();
            try {
                start.await();
                if (store.claimOccurrence(7L, "7:1:2000", 2_000L, "2026-09-14")
                        == ClaimResult.CLAIMED) {
                    claimed.incrementAndGet();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        Thread first = new Thread(claimant);
        Thread second = new Thread(claimant);
        first.start();
        second.start();
        ready.await();
        start.countDown();
        first.join();
        second.join();
        AlarmDeliveryTestSupport.assertEquals(1L, claimed.get(),
                "exactly one concurrent occurrence claimant wins");

        MissedAlarmOutcome outcome = MissedAlarmOutcome.create(
                store.findById(7L), MissedState.MISSED_QUICK_NAP, 3_000L);
        store.applyMissedTransition(outcome, null, true);
        AlarmDeliveryTestSupport.assertEquals(1L, store.loadPendingMissedOutcomes().size(),
                "outcome persists before alarm deletion");
        AlarmDeliveryTestSupport.assertEquals(null, store.findById(7L),
                "quick nap can be deleted after outcome persistence");
        store.acknowledgeMissedOutcome(outcome.outcomeId);
        store.acknowledgeMissedOutcome(outcome.outcomeId);
        AlarmDeliveryTestSupport.assertTrue(store.loadPendingMissedOutcomes().isEmpty(),
                "acknowledgement is idempotent");

        batchedMissedTransitionsPreserveDeduplicationUnknownKeysAndOrdering();
        batchedAcknowledgeMissedOutcomesPerformsSingleWriteAndHandlesEdgeCases();
        silentAndCustomRingtoneUrisSurviveRoundTrip();
        crescendoOverridesSurviveRoundTrip();
        perAlarmSnoozeOverridesRoundTripResetAndDisable();
        combinedModelTransitionsAndSnapshotCachePreserveAllFields();
        conditionalBatchCommitValidatesSnapshotAtomically();
    }

    private static void perAlarmSnoozeOverridesRoundTripResetAndDisable() {
        MemoryPersistence persistence = new MemoryPersistence();
        SynchronizedAlarmScheduleStore store = new SynchronizedAlarmScheduleStore(persistence);

        StoredAlarm withOverrides = alarmWithId(30L, LEGACY_FIXTURE)
                .withOccurrence(5_000L, 1L)
                .withSnoozeOverrides(15, 2);
        store.save(withOverrides);

        StoredAlarm loaded = store.findById(30L);
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(15), loaded.snoozeIntervalMinutes,
                "per-alarm snooze interval persists across store round-trip");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(2), loaded.snoozeMaxCount,
                "per-alarm snooze max count persists across store round-trip");

        // State transitions must preserve per-alarm snooze overrides.
        StoredAlarm transitioned = loaded
                .withEnabled(false)
                .withOccurrence(9_000L, 2L)
                .withClaimedOccurrence("30:2:9000")
                .withMissedState(MissedState.MISSED_RECURRING)
                .withSnoozeCount(1);
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(15), transitioned.snoozeIntervalMinutes,
                "state transitions preserve snooze interval override");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(2), transitioned.snoozeMaxCount,
                "state transitions preserve snooze max count override");

        // Disabled per-alarm snooze (limit == 0) persists distinct from Follow default (null).
        store.save(loaded.withSnoozeOverrides(5, 0));
        StoredAlarm disabledSnooze = store.findById(30L);
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(5), disabledSnooze.snoozeIntervalMinutes,
                "snooze interval override persists alongside disabled snooze");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(0), disabledSnooze.snoozeMaxCount,
                "disabled snooze limit (0) persists without collapsing to null");
        AlarmDeliveryTestSupport.assertFalse(
                new SnoozePolicy(disabledSnooze.snoozeIntervalMinutes, disabledSnooze.snoozeMaxCount, 0)
                        .available(),
                "disabled per-alarm snooze policy rejects snoozing");

        // Legacy non-preset values survive round-trip safely.
        store.save(disabledSnooze.withSnoozeOverrides(7, 4));
        StoredAlarm legacyValues = store.findById(30L);
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(7), legacyValues.snoozeIntervalMinutes,
                "non-preset snooze interval survives round-trip");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(4), legacyValues.snoozeMaxCount,
                "non-preset snooze max count survives round-trip");

        // Resetting back to Follow default clears both overrides to null.
        store.save(legacyValues.withSnoozeOverrides(null, null));
        StoredAlarm followDefault = store.findById(30L);
        AlarmDeliveryTestSupport.assertEquals(null, followDefault.snoozeIntervalMinutes,
                "resetting snooze interval to Follow default persists null");
        AlarmDeliveryTestSupport.assertEquals(null, followDefault.snoozeMaxCount,
                "resetting snooze limit to Follow default persists null");
    }

    private static void silentAndCustomRingtoneUrisSurviveRoundTrip() {
        MemoryPersistence persistence = new MemoryPersistence();
        SynchronizedAlarmScheduleStore store = new SynchronizedAlarmScheduleStore(persistence);

        StoredAlarm silentAlarm = new StoredAlarm(
                20L, 7, 0, true, 0, 0, "Silent Wake", false,
                AlarmRingtoneMode.SILENT_RINGTONE_URI, "Silent", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "");
        String customUri = "content://com.android.externalstorage.documents/document/primary%3AMusic%2Fwake.mp3";
        StoredAlarm customAlarm = new StoredAlarm(
                21L, 7, 15, true, 0, 0, "Custom Wake", false,
                customUri, "wake.mp3", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "");
        StoredAlarm defaultAlarm = new StoredAlarm(
                22L, 7, 30, true, 0, 0, "Default Wake", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "");

        store.save(silentAlarm);
        store.save(customAlarm);
        store.save(defaultAlarm);

        StoredAlarm loadedSilent = store.findById(20L);
        AlarmDeliveryTestSupport.assertEquals(
                AlarmRingtoneMode.SILENT_RINGTONE_URI, loadedSilent.ringtoneUri,
                "silent ringtone sentinel survives persistence round-trip");
        AlarmDeliveryTestSupport.assertEquals(
                "Silent", loadedSilent.ringtoneTitle,
                "silent ringtone title survives persistence round-trip");
        AlarmDeliveryTestSupport.assertTrue(
                loadedSilent.vibrateEnabled,
                "vibrate-only flag survives persistence round-trip for silent alarm");

        StoredAlarm loadedCustom = store.findById(21L);
        AlarmDeliveryTestSupport.assertEquals(
                customUri, loadedCustom.ringtoneUri,
                "custom content:// ringtone URI survives persistence round-trip");
        AlarmDeliveryTestSupport.assertEquals(
                "wake.mp3", loadedCustom.ringtoneTitle,
                "custom ringtone display name survives persistence round-trip");

        StoredAlarm loadedDefault = store.findById(22L);
        AlarmDeliveryTestSupport.assertEquals(
                null, loadedDefault.ringtoneUri,
                "null ringtone URI remains null for backward-compatible system default");
    }

    private static void crescendoOverridesSurviveRoundTrip() {
        MemoryPersistence persistence = new MemoryPersistence();
        SynchronizedAlarmScheduleStore store = new SynchronizedAlarmScheduleStore(persistence);

        StoredAlarm inherit = alarmWithId(40L, "");
        StoredAlarm off = alarmWithId(41L, "")
                .withAudioHaptics(CrescendoPolicy.OFF_SECONDS, 100, "CONTINUOUS", 100);
        StoredAlarm custom = alarmWithId(42L, "")
                .withAudioHaptics(30, 80, "HEARTBEAT", 60);

        store.save(inherit);
        store.save(off);
        store.save(custom);

        SynchronizedAlarmScheduleStore reloadedStore =
                new SynchronizedAlarmScheduleStore(persistence);

        StoredAlarm loadedInherit = reloadedStore.findById(40L);
        StoredAlarm loadedOff = reloadedStore.findById(41L);
        StoredAlarm loadedCustom = reloadedStore.findById(42L);

        AlarmDeliveryTestSupport.assertEquals(CrescendoPolicy.USE_GLOBAL_DEFAULT,
                loadedInherit.crescendoSeconds,
                "default -1 crescendo override survives store round-trip");
        AlarmDeliveryTestSupport.assertEquals(CrescendoPolicy.OFF_SECONDS,
                loadedOff.crescendoSeconds,
                "explicit 0s (Off) crescendo override survives store round-trip");
        AlarmDeliveryTestSupport.assertEquals(30,
                loadedCustom.crescendoSeconds,
                "explicit 30s crescendo override survives store round-trip");

        AlarmDeliveryTestSupport.assertEquals(CrescendoPolicy.DEFAULT_SECONDS,
                CrescendoPolicy.resolveDurationSeconds(
                        loadedInherit.crescendoSeconds, CrescendoPolicy.DEFAULT_SECONDS),
                "reloaded -1 crescendo override resolves to global default");
        AlarmDeliveryTestSupport.assertEquals(CrescendoPolicy.OFF_SECONDS,
                CrescendoPolicy.resolveDurationSeconds(
                        loadedOff.crescendoSeconds, CrescendoPolicy.DEFAULT_SECONDS),
                "reloaded 0s crescendo override stays Off regardless of global default");
        AlarmDeliveryTestSupport.assertEquals(30,
                CrescendoPolicy.resolveDurationSeconds(
                        loadedCustom.crescendoSeconds, CrescendoPolicy.DEFAULT_SECONDS),
                "reloaded 30s crescendo override resolves to 30s");
    }

    private static void batchedMissedTransitionsPreserveDeduplicationUnknownKeysAndOrdering() {
        MemoryPersistence persistence = new MemoryPersistence();
        SynchronizedAlarmScheduleStore store = new SynchronizedAlarmScheduleStore(persistence);
        StoredAlarm kept = alarmWithId(10L, LEGACY_FIXTURE).withOccurrence(2_000L, 1L);
        StoredAlarm updated = alarmWithId(11L, LEGACY_FIXTURE).withOccurrence(3_000L, 1L);
        StoredAlarm deleted = alarmWithId(12L, LEGACY_FIXTURE).withOccurrence(4_000L, 1L);
        store.save(kept);
        store.save(updated);
        store.save(deleted);

        MissedAlarmOutcome existingOutcome = MissedAlarmOutcome.create(
                updated, MissedState.MISSED_RECURRING, 5_000L);
        store.applyBatch(Collections.singletonList(existingOutcome),
                Collections.emptyList(), Collections.emptyList());

        persistence.operations.clear();
        persistence.writeOutcomeCount = 0;
        persistence.writeAlarmCount = 0;

        MissedAlarmOutcome newOutcome = MissedAlarmOutcome.create(
                deleted, MissedState.MISSED_QUICK_NAP, 5_000L);
        StoredAlarm advanced = updated.withOccurrence(9_000L, 2L);
        // Include already-persisted outcome and duplicate new outcome in the same batch.
        store.applyBatch(
                Arrays.asList(existingOutcome, newOutcome, newOutcome),
                Collections.singletonList(advanced),
                Collections.singletonList(12L));

        AlarmDeliveryTestSupport.assertEquals(1L, persistence.writeOutcomeCount,
                "batch writes outcomes at most once");
        AlarmDeliveryTestSupport.assertEquals(1L, persistence.writeAlarmCount,
                "batch writes alarms at most once");
        AlarmDeliveryTestSupport.assertEquals(
                Arrays.asList("writeOutcomes", "writeAlarms"),
                persistence.operations,
                "batched missed transitions persist outcomes before alarms");
        AlarmDeliveryTestSupport.assertEquals(2L, store.loadPendingMissedOutcomes().size(),
                "duplicate outcomes are deduplicated across existing state and within the batch");
        AlarmDeliveryTestSupport.assertEquals(LEGACY_FIXTURE, store.findById(11L).sourceJson,
                "unknown JSON keys survive batched alarm updates");
        AlarmDeliveryTestSupport.assertEquals(9_000L, store.findById(11L).nextTriggerAtMs,
                "batched alarm update is persisted");
        AlarmDeliveryTestSupport.assertEquals(null, store.findById(12L),
                "batched alarm delete removes target alarm");
        AlarmDeliveryTestSupport.assertEquals(2_000L, store.findById(10L).nextTriggerAtMs,
                "unchanged alarm in store is preserved when merging partial batch");

        // Verify outcome-before-alarm durability: if writeOutcomes fails, alarms must not change.
        persistence.operations.clear();
        persistence.failWriteOutcomes = true;
        MissedAlarmOutcome failingOutcome = MissedAlarmOutcome.create(
                kept, MissedState.MISSED_ONCE, 6_000L);
        boolean threw = false;
        try {
            store.applyBatch(
                    Collections.singletonList(failingOutcome),
                    Collections.singletonList(kept.withEnabled(false)),
                    Collections.emptyList());
        } catch (IllegalStateException expected) {
            threw = true;
        }
        AlarmDeliveryTestSupport.assertTrue(threw,
                "outcome persistence failure propagates from applyBatch");
        AlarmDeliveryTestSupport.assertEquals(
                Collections.singletonList("writeOutcomes"),
                persistence.operations,
                "alarm write is skipped when outcome persistence fails");
        AlarmDeliveryTestSupport.assertTrue(store.findById(10L).enabled,
                "alarm remains enabled when outcome persistence fails");
    }

    private static void batchedAcknowledgeMissedOutcomesPerformsSingleWriteAndHandlesEdgeCases() {
        MemoryPersistence persistence = new MemoryPersistence();
        SynchronizedAlarmScheduleStore store = new SynchronizedAlarmScheduleStore(persistence);
        MissedAlarmOutcome first = MissedAlarmOutcome.create(
                alarmWithId(31L, LEGACY_FIXTURE).withOccurrence(1_000L, 1L),
                MissedState.MISSED_ONCE, 2_000L);
        MissedAlarmOutcome second = MissedAlarmOutcome.create(
                alarmWithId(32L, LEGACY_FIXTURE).withOccurrence(1_100L, 1L),
                MissedState.MISSED_QUICK_NAP, 2_100L);
        MissedAlarmOutcome third = MissedAlarmOutcome.create(
                alarmWithId(33L, LEGACY_FIXTURE).withOccurrence(1_200L, 1L),
                MissedState.MISSED_RECURRING, 2_200L);
        MissedAlarmOutcome fourth = MissedAlarmOutcome.create(
                alarmWithId(34L, LEGACY_FIXTURE).withOccurrence(1_300L, 1L),
                MissedState.MISSED_ONCE, 2_300L);

        store.applyBatch(
                Arrays.asList(first, second, third, fourth),
                Collections.emptyList(),
                Collections.emptyList());

        persistence.operations.clear();
        persistence.readOutcomeCount = 0;
        persistence.writeOutcomeCount = 0;

        // Batch with duplicates, an unknown ID, and null removes target items in one write while
        // preserving unacknowledged (e.g., concurrently added) outcomes in order.
        store.acknowledgeMissedOutcomes(
                Arrays.asList(first.outcomeId, second.outcomeId, second.outcomeId, "unknown", null));

        AlarmDeliveryTestSupport.assertEquals(1L, persistence.readOutcomeCount,
                "batch acknowledgement reads outcomes once");
        AlarmDeliveryTestSupport.assertEquals(1L, persistence.writeOutcomeCount,
                "batch acknowledgement writes outcomes once");
        List<MissedAlarmOutcome> remaining = store.loadPendingMissedOutcomes();
        AlarmDeliveryTestSupport.assertEquals(2L, remaining.size(),
                "partial batch preserves unacknowledged outcomes");
        AlarmDeliveryTestSupport.assertEquals(third.outcomeId, remaining.get(0).outcomeId,
                "first remaining outcome stays in order");
        AlarmDeliveryTestSupport.assertEquals(fourth.outcomeId, remaining.get(1).outcomeId,
                "second remaining outcome stays in order");

        // Re-acknowledging already-removed IDs is idempotent and performs no write.
        persistence.readOutcomeCount = 0;
        persistence.writeOutcomeCount = 0;
        store.acknowledgeMissedOutcomes(Arrays.asList(first.outcomeId, second.outcomeId));
        AlarmDeliveryTestSupport.assertEquals(0L, persistence.writeOutcomeCount,
                "idempotent re-acknowledgement does not rewrite outcomes");

        // Null, empty, and all-null collections return early without reading or writing.
        persistence.readOutcomeCount = 0;
        persistence.writeOutcomeCount = 0;
        store.acknowledgeMissedOutcomes(null);
        store.acknowledgeMissedOutcomes(Collections.emptyList());
        store.acknowledgeMissedOutcomes(Collections.singletonList(null));
        store.acknowledgeMissedOutcome(null);
        AlarmDeliveryTestSupport.assertEquals(0L, persistence.readOutcomeCount,
                "null/empty/all-null acknowledgements return early without reading");
        AlarmDeliveryTestSupport.assertEquals(0L, persistence.writeOutcomeCount,
                "null/empty/all-null acknowledgements perform zero writes");

        // Unknown-only IDs do not rewrite outcomes.
        store.acknowledgeMissedOutcomes(Collections.singletonList("does-not-exist"));
        AlarmDeliveryTestSupport.assertEquals(0L, persistence.writeOutcomeCount,
                "unknown outcome IDs perform zero writes");

        // Acknowledging the remaining outcomes clears all pending items in one write.
        persistence.readOutcomeCount = 0;
        persistence.writeOutcomeCount = 0;
        store.acknowledgeMissedOutcomes(Arrays.asList(third.outcomeId, fourth.outcomeId));
        AlarmDeliveryTestSupport.assertEquals(1L, persistence.readOutcomeCount,
                "final batch acknowledgement reads outcomes once");
        AlarmDeliveryTestSupport.assertEquals(1L, persistence.writeOutcomeCount,
                "final batch acknowledgement writes outcomes once");
        AlarmDeliveryTestSupport.assertTrue(store.loadPendingMissedOutcomes().isEmpty(),
                "all pending outcomes are cleared after final batch acknowledgement");
    }

    private static void combinedModelTransitionsAndSnapshotCachePreserveAllFields() {
        StoredAlarm combined = new StoredAlarm(
                99L, 7, 15, true, AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL, 0, "Combo", false,
                "content://tone", "Tone", true, Collections.singleton("2026-09-15"),
                0L, 0L, "", "", MissedState.NONE, LEGACY_FIXTURE,
                "", 4, "2026-09-01")
                .withSnoozeOverrides(Integer.valueOf(12), Integer.valueOf(3))
                .withAudioHaptics(30, 80, "HEARTBEAT", 65);

        // Chaining every StoredAlarm state transition must preserve snooze, audio/haptics, and date/interval.
        StoredAlarm transitioned = combined
                .withSnoozeCount(2)
                .withEnabled(false)
                .withOccurrence(5_000L, 2L)
                .withClaimedOccurrence("99:2:5000")
                .withMissedState(MissedState.MISSED_RECURRING)
                .withSkippedDates(Collections.singleton("2026-09-20"))
                .withIntervalSchedule(5, "2026-09-05")
                .withTargetDate("2026-09-30")
                .withAudioHaptics(15, 70, "WAVE", 55)
                .withSnoozeOverrides(Integer.valueOf(8), Integer.valueOf(0));

        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(8), transitioned.snoozeIntervalMinutes,
                "transitioned snoozeIntervalMinutes preserved");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(0), transitioned.snoozeMaxCount,
                "transitioned snoozeMaxCount preserved");
        AlarmDeliveryTestSupport.assertEquals(15, transitioned.crescendoSeconds,
                "transitioned crescendoSeconds preserved");
        AlarmDeliveryTestSupport.assertEquals(70, transitioned.targetVolumePercent,
                "transitioned targetVolumePercent preserved");
        AlarmDeliveryTestSupport.assertEquals("WAVE", transitioned.vibrationPattern,
                "transitioned vibrationPattern preserved");
        AlarmDeliveryTestSupport.assertEquals(55, transitioned.vibrationIntensity,
                "transitioned vibrationIntensity preserved");
        AlarmDeliveryTestSupport.assertEquals(5, transitioned.intervalDays,
                "transitioned intervalDays preserved");
        AlarmDeliveryTestSupport.assertEquals("2026-09-05", transitioned.anchorDate,
                "transitioned anchorDate preserved");
        AlarmDeliveryTestSupport.assertEquals("2026-09-30", transitioned.targetDate,
                "transitioned targetDate preserved");
        AlarmDeliveryTestSupport.assertEquals(2, transitioned.snoozeCount,
                "transitioned snoozeCount preserved");

        // AlarmSnapshotCache returns consistent combined fields on cache hit and invalidates on raw change.
        AlarmSnapshotCache<String> cache = new AlarmSnapshotCache<>();
        String rawV1 = "[{\"id\":99,\"v\":1}]";
        cache.update(rawV1, rawV1, Collections.singletonList(transitioned));

        AlarmSnapshotCache.Snapshot<String> hit = cache.getIfFresh(rawV1);
        AlarmDeliveryTestSupport.assertTrue(hit != null, "cache hit for matching raw JSON");
        StoredAlarm cached = hit.findById(99L);
        AlarmDeliveryTestSupport.assertTrue(cached != null, "cached alarm lookup by ID");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(8), cached.snoozeIntervalMinutes,
                "cached snoozeIntervalMinutes matches");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(0), cached.snoozeMaxCount,
                "cached snoozeMaxCount matches");
        AlarmDeliveryTestSupport.assertEquals(15, cached.crescendoSeconds,
                "cached crescendoSeconds matches");
        AlarmDeliveryTestSupport.assertEquals(70, cached.targetVolumePercent,
                "cached targetVolumePercent matches");
        AlarmDeliveryTestSupport.assertEquals("WAVE", cached.vibrationPattern,
                "cached vibrationPattern matches");
        AlarmDeliveryTestSupport.assertEquals(55, cached.vibrationIntensity,
                "cached vibrationIntensity matches");
        AlarmDeliveryTestSupport.assertEquals(5, cached.intervalDays,
                "cached intervalDays matches");
        AlarmDeliveryTestSupport.assertEquals("2026-09-05", cached.anchorDate,
                "cached anchorDate matches");
        AlarmDeliveryTestSupport.assertEquals("2026-09-30", cached.targetDate,
                "cached targetDate matches");
        AlarmDeliveryTestSupport.assertEquals(null, cache.getIfFresh("[{\"id\":99,\"v\":2}]"),
                "mutated raw JSON invalidates cached snapshot");
    }

    private static void conditionalBatchCommitValidatesSnapshotAtomically() {
        MemoryPersistence persistence = new MemoryPersistence();
        SynchronizedAlarmScheduleStore store = new SynchronizedAlarmScheduleStore(persistence);
        StoredAlarm alarm1 = alarmWithId(1L, LEGACY_FIXTURE).withOccurrence(2_000L, 1L);
        StoredAlarm alarm2 = alarmWithId(2L, LEGACY_FIXTURE).withOccurrence(3_000L, 1L);
        store.save(alarm1);
        store.save(alarm2);

        List<StoredAlarm> snapshot = store.loadAll();
        persistence.writeOutcomeCount = 0;
        persistence.writeAlarmCount = 0;

        // Matching snapshot commits outcomes, upserts, and deletes atomically.
        MissedAlarmOutcome outcome1 = MissedAlarmOutcome.create(
                alarm1, MissedState.MISSED_RECURRING, 4_000L);
        StoredAlarm advanced1 = alarm1.withOccurrence(9_000L, 2L);
        boolean committed = store.applyBatchIfUnchanged(
                snapshot,
                Collections.singletonList(outcome1),
                Collections.singletonList(advanced1),
                Collections.singletonList(2L));
        AlarmDeliveryTestSupport.assertTrue(committed,
                "applyBatchIfUnchanged commits when snapshot matches");
        AlarmDeliveryTestSupport.assertEquals(1L, persistence.writeOutcomeCount,
                "matching conditional batch writes outcomes once");
        AlarmDeliveryTestSupport.assertEquals(1L, persistence.writeAlarmCount,
                "matching conditional batch writes alarms once");
        AlarmDeliveryTestSupport.assertEquals(9_000L, store.findById(1L).nextTriggerAtMs,
                "matching conditional batch persists upsert");
        AlarmDeliveryTestSupport.assertEquals(null, store.findById(2L),
                "matching conditional batch persists delete");

        // Conflict 1: same-ID replacement rejects stale batch with zero writes.
        List<StoredAlarm> beforeEdit = store.loadAll();
        StoredAlarm edited1 = new StoredAlarm(
                1L, 9, 45, true, 1, 62, "Edited", false,
                "content://tone", "Tone", true, Collections.emptySet(),
                15_000L, 5L, "1:5:15000", "", MissedState.NONE, LEGACY_FIXTURE);
        store.save(edited1);

        persistence.writeOutcomeCount = 0;
        persistence.writeAlarmCount = 0;
        MissedAlarmOutcome staleOutcome = MissedAlarmOutcome.create(
                advanced1, MissedState.MISSED_RECURRING, 10_000L);
        boolean afterEdit = store.applyBatchIfUnchanged(
                beforeEdit,
                Collections.singletonList(staleOutcome),
                Collections.singletonList(advanced1.withOccurrence(11_000L, 3L)),
                Collections.emptyList());
        AlarmDeliveryTestSupport.assertFalse(afterEdit,
                "applyBatchIfUnchanged rejects batch after same-ID replacement");
        AlarmDeliveryTestSupport.assertEquals(0L, persistence.writeOutcomeCount,
                "conflicting batch does not write missed outcomes");
        AlarmDeliveryTestSupport.assertEquals(0L, persistence.writeAlarmCount,
                "conflicting batch does not overwrite replaced alarm");
        AlarmDeliveryTestSupport.assertEquals("Edited", store.findById(1L).label,
                "replaced alarm label is preserved");
        AlarmDeliveryTestSupport.assertEquals("1:5:15000", store.findById(1L).occurrenceId,
                "replaced alarm occurrence is preserved");

        // Conflict 2: concurrent delete rejects stale upsert without resurrection.
        List<StoredAlarm> beforeDelete = store.loadAll();
        store.delete(1L);
        persistence.writeOutcomeCount = 0;
        persistence.writeAlarmCount = 0;
        boolean afterDelete = store.applyBatchIfUnchanged(
                beforeDelete,
                Collections.singletonList(staleOutcome),
                Collections.singletonList(edited1.withOccurrence(20_000L, 6L)),
                Collections.emptyList());
        AlarmDeliveryTestSupport.assertFalse(afterDelete,
                "applyBatchIfUnchanged rejects stale upsert after concurrent delete");
        AlarmDeliveryTestSupport.assertEquals(0L, persistence.writeOutcomeCount,
                "conflicting batch after delete writes zero outcomes");
        AlarmDeliveryTestSupport.assertEquals(0L, persistence.writeAlarmCount,
                "conflicting batch after delete writes zero alarms");
        AlarmDeliveryTestSupport.assertEquals(null, store.findById(1L),
                "deleted alarm is not resurrected");

        // Conflict 3: concurrent trigger claim rejects stale batch.
        StoredAlarm claimable = alarmWithId(3L, LEGACY_FIXTURE).withOccurrence(5_000L, 1L);
        store.save(claimable);
        List<StoredAlarm> beforeClaim = store.loadAll();
        AlarmDeliveryTestSupport.assertEquals(
                ClaimResult.CLAIMED,
                store.claimOccurrence(3L, "3:1:5000", 5_000L, "2026-09-14"),
                "concurrent claim succeeds");
        persistence.writeOutcomeCount = 0;
        persistence.writeAlarmCount = 0;
        boolean afterClaim = store.applyBatchIfUnchanged(
                beforeClaim,
                Collections.emptyList(),
                Collections.singletonList(claimable.withOccurrence(8_000L, 2L)),
                Collections.emptyList());
        AlarmDeliveryTestSupport.assertFalse(afterClaim,
                "applyBatchIfUnchanged rejects batch after concurrent occurrence claim");
        AlarmDeliveryTestSupport.assertEquals(0L, persistence.writeAlarmCount,
                "conflicting batch after claim writes zero alarms");
        AlarmDeliveryTestSupport.assertEquals("3:1:5000", store.findById(3L).lastClaimedOccurrenceId,
                "claimed occurrence is preserved");

        // Single-alarm conditional compare-and-set: update, replacement rejection, delete, non-resurrection.
        StoredAlarm current3 = store.findById(3L);
        StoredAlarm updated3 = current3.withOccurrence(12_000L, 2L);
        AlarmDeliveryTestSupport.assertTrue(
                store.applyAlarmIfUnchanged(current3, updated3, false),
                "applyAlarmIfUnchanged commits when target alarm matches");
        AlarmDeliveryTestSupport.assertEquals(12_000L, store.findById(3L).nextTriggerAtMs,
                "applyAlarmIfUnchanged persists updated alarm");
        AlarmDeliveryTestSupport.assertFalse(
                store.applyAlarmIfUnchanged(current3, current3.withOccurrence(99_000L, 3L), false),
                "applyAlarmIfUnchanged rejects stale update after replacement");
        AlarmDeliveryTestSupport.assertEquals(12_000L, store.findById(3L).nextTriggerAtMs,
                "stale applyAlarmIfUnchanged does not overwrite newer state");
        AlarmDeliveryTestSupport.assertTrue(
                store.applyAlarmIfUnchanged(updated3, null, true),
                "applyAlarmIfUnchanged deletes when target alarm matches");
        AlarmDeliveryTestSupport.assertEquals(null, store.findById(3L),
                "applyAlarmIfUnchanged removes deleted alarm");
        AlarmDeliveryTestSupport.assertFalse(
                store.applyAlarmIfUnchanged(updated3, updated3.withOccurrence(50_000L, 4L), false),
                "applyAlarmIfUnchanged rejects stale update after delete without resurrection");
        AlarmDeliveryTestSupport.assertEquals(null, store.findById(3L),
                "deleted alarm is not resurrected by applyAlarmIfUnchanged");
    }

    private static StoredAlarm alarm(String sourceJson) {
        return alarmWithId(7L, sourceJson);
    }

    private static StoredAlarm alarmWithId(long id, String sourceJson) {
        return new StoredAlarm(id, 6, 30, true, 1, 62, "Work", false,
                "content://tone", "Tone", true,
                Collections.singleton("2026-09-15"), 0L, 0L, "", "",
                MissedState.NONE, sourceJson);
    }

    private static final class MemoryPersistence
            implements SynchronizedAlarmScheduleStore.Persistence {
        private List<StoredAlarm> alarms = new ArrayList<>();
        private List<MissedAlarmOutcome> outcomes = new ArrayList<>();
        private final List<String> operations = new ArrayList<>();
        private int writeAlarmCount;
        private int readOutcomeCount;
        private int writeOutcomeCount;
        private boolean failWriteOutcomes;

        @Override
        public List<StoredAlarm> readAlarms() {
            return new ArrayList<>(alarms);
        }

        @Override
        public void writeAlarms(List<StoredAlarm> value) {
            operations.add("writeAlarms");
            writeAlarmCount++;
            alarms = new ArrayList<>(value);
        }

        @Override
        public List<MissedAlarmOutcome> readOutcomes() {
            readOutcomeCount++;
            return new ArrayList<>(outcomes);
        }

        @Override
        public void writeOutcomes(List<MissedAlarmOutcome> value) {
            operations.add("writeOutcomes");
            if (failWriteOutcomes) {
                throw new IllegalStateException("simulated outcome write failure");
            }
            writeOutcomeCount++;
            outcomes = new ArrayList<>(value);
        }
    }
}
