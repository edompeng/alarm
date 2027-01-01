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
        StoredAlarm off = alarmWithId(41L, "").withAudioHaptics(0, 100, "CONTINUOUS", 100);
        StoredAlarm custom = alarmWithId(42L, "").withAudioHaptics(30, 80, "HEARTBEAT", 60);

        store.save(inherit);
        store.save(off);
        store.save(custom);

        AlarmDeliveryTestSupport.assertEquals(CrescendoPolicy.USE_GLOBAL_DEFAULT,
                store.findById(40L).crescendoSeconds,
                "default -1 crescendo override survives store round-trip");
        AlarmDeliveryTestSupport.assertEquals(0L,
                store.findById(41L).crescendoSeconds,
                "explicit 0s (Off) crescendo override survives store round-trip");
        AlarmDeliveryTestSupport.assertEquals(30L,
                store.findById(42L).crescendoSeconds,
                "explicit 30s crescendo override survives store round-trip");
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
