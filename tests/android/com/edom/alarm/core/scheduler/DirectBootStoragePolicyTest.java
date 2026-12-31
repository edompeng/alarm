package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ClaimResult;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedAlarmOutcome;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReport;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.Registration;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.RegistrationMode;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import com.edom.alarm.core.scheduler.DirectBootStoragePolicy.MigrationGateway;
import com.edom.alarm.core.scheduler.DirectBootStoragePolicy.MigrationOutcome;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Unit tests for Direct Boot action mapping, CE-to-DE migration, and locked startup. */
public final class DirectBootStoragePolicyTest {
    private DirectBootStoragePolicyTest() {}

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "DirectBootStoragePolicyTest", DirectBootStoragePolicyTest::run));
    }

    private static void run() {
        mapsBootAndDirectBootActions();
        migratesOnceWhenUserIsUnlocked();
        skipsDestructiveOverwriteWhenDeviceProtectedDataExists();
        retriesWhenMoveFails();
        defersMigrationDuringLockedApplicationInitializationThenMigratesAfterUnlock();
        reconcilesLockedBootAndSurvivesSubsequentUnlockedBootWithoutDuplicates();
    }

    private static void mapsBootAndDirectBootActions() {
        AlarmDeliveryTestSupport.assertEquals(
                ReconcileReason.LOCKED_BOOT_COMPLETED,
                DirectBootStoragePolicy.mapBootAction(
                        DirectBootStoragePolicy.ACTION_LOCKED_BOOT_COMPLETED),
                "ACTION_LOCKED_BOOT_COMPLETED maps to LOCKED_BOOT_COMPLETED");
        AlarmDeliveryTestSupport.assertEquals(
                ReconcileReason.BOOT_COMPLETED,
                DirectBootStoragePolicy.mapBootAction(
                        DirectBootStoragePolicy.ACTION_BOOT_COMPLETED),
                "ACTION_BOOT_COMPLETED maps to BOOT_COMPLETED");
        AlarmDeliveryTestSupport.assertEquals(
                ReconcileReason.TIME_CHANGED,
                DirectBootStoragePolicy.mapBootAction(
                        DirectBootStoragePolicy.ACTION_TIME_CHANGED),
                "ACTION_TIME_SET maps to TIME_CHANGED");
        AlarmDeliveryTestSupport.assertEquals(
                ReconcileReason.TIMEZONE_CHANGED,
                DirectBootStoragePolicy.mapBootAction(
                        DirectBootStoragePolicy.ACTION_TIMEZONE_CHANGED),
                "ACTION_TIMEZONE_CHANGED maps to TIMEZONE_CHANGED");
        AlarmDeliveryTestSupport.assertEquals(
                ReconcileReason.PACKAGE_REPLACED,
                DirectBootStoragePolicy.mapBootAction(
                        DirectBootStoragePolicy.ACTION_MY_PACKAGE_REPLACED),
                "ACTION_MY_PACKAGE_REPLACED maps to PACKAGE_REPLACED");
        AlarmDeliveryTestSupport.assertEquals(
                ReconcileReason.EXACT_CAPABILITY_GRANTED,
                DirectBootStoragePolicy.mapBootAction(
                        DirectBootStoragePolicy.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED),
                "exact alarm permission broadcast maps to EXACT_CAPABILITY_GRANTED");
        AlarmDeliveryTestSupport.assertEquals(
                null,
                DirectBootStoragePolicy.mapBootAction("android.intent.action.USER_PRESENT"),
                "unknown action maps to null");
        AlarmDeliveryTestSupport.assertEquals(
                null,
                DirectBootStoragePolicy.mapBootAction(null),
                "null action maps to null");
    }

    private static void migratesOnceWhenUserIsUnlocked() {
        FakeMigrationGateway gateway = new FakeMigrationGateway();
        gateway.unlocked = true;
        gateway.ceData.put("alarms_list", "[{\"id\":1}]");
        gateway.ceData.put("app_language", "zh");

        MigrationOutcome first = DirectBootStoragePolicy.migrateIfNeeded(gateway);
        AlarmDeliveryTestSupport.assertEquals(
                MigrationOutcome.MIGRATED, first, "first unlocked run migrates CE to DE");
        AlarmDeliveryTestSupport.assertEquals(
                1, gateway.moveCalls, "moveSharedPreferencesFrom is called once");
        AlarmDeliveryTestSupport.assertTrue(
                gateway.markerPresent, "migration marker is persisted in DE storage");
        AlarmDeliveryTestSupport.assertEquals(
                "[{\"id\":1}]", gateway.deData.get("alarms_list"), "alarms preserved in DE");
        AlarmDeliveryTestSupport.assertEquals(
                "zh", gateway.deData.get("app_language"), "language preserved in DE");

        // Second call is idempotent and must not touch CE storage again.
        gateway.unlocked = false;
        MigrationOutcome second = DirectBootStoragePolicy.migrateIfNeeded(gateway);
        AlarmDeliveryTestSupport.assertEquals(
                MigrationOutcome.ALREADY_MIGRATED, second, "second run sees marker and short-circuits");
        AlarmDeliveryTestSupport.assertEquals(
                1, gateway.moveCalls, "moveSharedPreferencesFrom is not called again");
        AlarmDeliveryTestSupport.assertEquals(
                0, gateway.unlockedChecksAfterMarker, "locked check skipped once marker exists");
    }

    private static void skipsDestructiveOverwriteWhenDeviceProtectedDataExists() {
        FakeMigrationGateway gateway = new FakeMigrationGateway();
        gateway.unlocked = true;
        gateway.ceData.put("alarms_list", "[{\"id\":1}]");
        gateway.deData.put("alarms_list", "[{\"id\":2}]");

        MigrationOutcome outcome = DirectBootStoragePolicy.migrateIfNeeded(gateway);
        AlarmDeliveryTestSupport.assertEquals(
                MigrationOutcome.SKIPPED_EXISTING_DE_DATA,
                outcome,
                "existing DE data prevents destructive overwrite from CE");
        AlarmDeliveryTestSupport.assertEquals(
                0, gateway.moveCalls, "moveSharedPreferencesFrom is skipped");
        AlarmDeliveryTestSupport.assertTrue(
                gateway.markerPresent, "migration marker is set to avoid future checks");
        AlarmDeliveryTestSupport.assertEquals(
                "[{\"id\":2}]", gateway.deData.get("alarms_list"), "existing DE alarms remain intact");
    }

    private static void retriesWhenMoveFails() {
        FakeMigrationGateway gateway = new FakeMigrationGateway();
        gateway.unlocked = true;
        gateway.moveResult = false;

        MigrationOutcome failed = DirectBootStoragePolicy.migrateIfNeeded(gateway);
        AlarmDeliveryTestSupport.assertEquals(
                MigrationOutcome.FAILED, failed, "failed move returns FAILED");
        AlarmDeliveryTestSupport.assertTrue(
                !gateway.markerPresent, "marker is not written when move fails");

        gateway.moveResult = true;
        gateway.ceData.put("alarms_list", "[{\"id\":7}]");
        MigrationOutcome retried = DirectBootStoragePolicy.migrateIfNeeded(gateway);
        AlarmDeliveryTestSupport.assertEquals(
                MigrationOutcome.MIGRATED, retried, "subsequent run retries and succeeds");
        AlarmDeliveryTestSupport.assertEquals(
                "[{\"id\":7}]", gateway.deData.get("alarms_list"), "retried move copies CE data");
    }

    private static void defersMigrationDuringLockedApplicationInitializationThenMigratesAfterUnlock() {
        FakeMigrationGateway gateway = new FakeMigrationGateway();
        gateway.unlocked = false;
        gateway.ceData.put("alarms_list", "[{\"id\":9}]");

        boolean[] dependenciesInitialized = {false};
        MigrationOutcome lockedOutcome = DirectBootStoragePolicy.initializeOnCreate(
                gateway, () -> dependenciesInitialized[0] = true);

        AlarmDeliveryTestSupport.assertEquals(
                MigrationOutcome.DEFERRED_USER_LOCKED,
                lockedOutcome,
                "locked startup defers CE-to-DE migration");
        AlarmDeliveryTestSupport.assertTrue(
                dependenciesInitialized[0],
                "AlarmApplication still initializes DE dependencies while locked");
        AlarmDeliveryTestSupport.assertEquals(
                0, gateway.moveCalls, "locked startup never calls moveSharedPreferencesFrom");
        AlarmDeliveryTestSupport.assertTrue(
                !gateway.markerPresent, "marker stays absent until unlock");

        // Later in the same process, user unlocks and BOOT_COMPLETED or MainActivity runs.
        gateway.unlocked = true;
        MigrationOutcome unlockedOutcome = DirectBootStoragePolicy.migrateIfNeeded(gateway);
        AlarmDeliveryTestSupport.assertEquals(
                MigrationOutcome.MIGRATED,
                unlockedOutcome,
                "migration completes once user unlocks in the same process");
        AlarmDeliveryTestSupport.assertEquals(
                "[{\"id\":9}]", gateway.deData.get("alarms_list"), "CE alarms migrated after unlock");
    }

    private static void reconcilesLockedBootAndSurvivesSubsequentUnlockedBootWithoutDuplicates() {
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        long lockedBootNowMs = Instant.parse("2026-04-06T22:00:00Z").toEpochMilli(); // 06:00 local
        AlarmDeliveryTestSupport.FakeClock clock =
                new AlarmDeliveryTestSupport.FakeClock(lockedBootNowMs);

        InMemoryAlarmStore store = new InMemoryAlarmStore();
        StoredAlarm weekdayAlarm = new StoredAlarm(
                10L, 7, 0, true, 0, 0, "Morning", false, null, "Default", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "");
        store.save(weekdayAlarm);

        RecordingGateway gateway = new RecordingGateway();
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store,
                new DefaultNextOccurrenceCalculator(date -> true),
                gateway,
                clock::nowMillis,
                () -> zone,
                alarm -> false);

        // 1. Pre-unlock LOCKED_BOOT_COMPLETED restores the 7:00 AM alarm.
        ReconcileReport lockedReport = reconciler.reconcile(ReconcileReason.LOCKED_BOOT_COMPLETED);
        AlarmDeliveryTestSupport.assertEquals(
                ReconcileReason.LOCKED_BOOT_COMPLETED,
                lockedReport.reason,
                "reconcile report records LOCKED_BOOT_COMPLETED");
        AlarmDeliveryTestSupport.assertTrue(
                lockedReport.completed && lockedReport.failedAlarmIds.isEmpty(),
                "locked boot reconciliation succeeds without failures");
        AlarmDeliveryTestSupport.assertEquals(
                1, gateway.scheduled.size(), "alarm is registered before unlock");

        StoredAlarm scheduled = store.findById(10L);
        long triggerAtMs = scheduled.nextTriggerAtMs;
        AlarmDeliveryTestSupport.assertTrue(triggerAtMs > lockedBootNowMs, "trigger is in future");

        // 2. At 7:00 AM before unlock, alarm triggers and is dismissed (disabled one-time alarm).
        clock.setNowMillis(triggerAtMs);
        ClaimResult claim = store.claimOccurrence(10L, scheduled.occurrenceId, triggerAtMs, "2026-04-07");
        AlarmDeliveryTestSupport.assertEquals(
                ClaimResult.CLAIMED, claim, "pre-unlock trigger claims occurrence");
        store.save(store.findById(10L).withEnabled(false).withClaimedOccurrence(""));

        // 3. User later unlocks and BOOT_COMPLETED reconciles without re-ringing the dismissed alarm.
        clock.advanceMillis(5L * 60L * 1000L);
        ReconcileReport unlockedReport = reconciler.reconcile(ReconcileReason.BOOT_COMPLETED);
        AlarmDeliveryTestSupport.assertTrue(
                unlockedReport.completed, "post-unlock BOOT_COMPLETED reconciliation succeeds");
        AlarmDeliveryTestSupport.assertEquals(
                1, gateway.scheduled.size(), "dismissed alarm is not re-scheduled after unlock");
    }

    private static final class FakeMigrationGateway implements MigrationGateway {
        boolean unlocked;
        boolean markerPresent;
        boolean moveResult = true;
        int moveCalls;
        int unlockedChecksAfterMarker;
        final Map<String, String> ceData = new LinkedHashMap<>();
        final Map<String, String> deData = new LinkedHashMap<>();

        @Override
        public boolean isUserUnlocked() {
            if (markerPresent) {
                unlockedChecksAfterMarker++;
            }
            return unlocked;
        }

        @Override
        public boolean isMigrationMarkerPresent() {
            return markerPresent;
        }

        @Override
        public boolean hasExistingDeviceProtectedData() {
            return !deData.isEmpty();
        }

        @Override
        public boolean moveSharedPreferencesFromCredentialEncrypted() {
            if (!unlocked) {
                throw new IllegalStateException("Credential-encrypted storage is locked");
            }
            moveCalls++;
            if (!moveResult) {
                return false;
            }
            deData.clear();
            deData.putAll(ceData);
            ceData.clear();
            return true;
        }

        @Override
        public boolean markMigrated() {
            markerPresent = true;
            return true;
        }
    }

    private static final class InMemoryAlarmStore implements AlarmScheduleStore {
        private final Map<Long, StoredAlarm> alarms = new LinkedHashMap<>();
        private final List<MissedAlarmOutcome> missed = new ArrayList<>();

        @Override
        public List<StoredAlarm> loadAll() {
            return new ArrayList<>(alarms.values());
        }

        @Override
        public StoredAlarm findById(long alarmId) {
            return alarms.get(alarmId);
        }

        @Override
        public void save(StoredAlarm alarm) {
            alarms.put(alarm.id, alarm);
        }

        @Override
        public void delete(long alarmId) {
            alarms.remove(alarmId);
        }

        @Override
        public ClaimResult claimOccurrence(
                long alarmId, String occurrenceId, long triggerAtMs, String localDate) {
            StoredAlarm alarm = alarms.get(alarmId);
            if (alarm == null) return ClaimResult.MISSING;
            if (alarm.nextTriggerAtMs != triggerAtMs) return ClaimResult.STALE;
            boolean skipped = localDate != null && alarm.skippedDates.contains(localDate);
            AlarmDeliveryPolicy.ClaimDecision decision =
                    AlarmDeliveryPolicy.claimOccurrence(alarm, occurrenceId, skipped);
            if (decision.result == ClaimResult.CLAIMED) {
                alarms.put(alarmId, decision.updatedAlarm);
            }
            return decision.result;
        }

        @Override
        public void applyMissedTransition(
                MissedAlarmOutcome outcome, StoredAlarm updatedAlarm, boolean deleteAlarm) {
            missed.add(outcome);
            if (deleteAlarm) {
                alarms.remove(outcome.alarmId);
            } else if (updatedAlarm != null) {
                alarms.put(updatedAlarm.id, updatedAlarm);
            }
        }

        @Override
        public List<MissedAlarmOutcome> loadPendingMissedOutcomes() {
            return new ArrayList<>(missed);
        }

        @Override
        public void acknowledgeMissedOutcome(String outcomeId) {
            missed.removeIf(item -> item.outcomeId.equals(outcomeId));
        }
    }

    private static final class RecordingGateway implements AlarmRegistrationGateway {
        final List<StoredAlarm> scheduled = new ArrayList<>();

        @Override
        public Registration schedule(StoredAlarm alarm) {
            scheduled.add(alarm);
            AlarmDeliveryPolicy.TriggerDescriptor descriptor =
                    AlarmDeliveryPolicy.createTriggerDescriptor(alarm.id);
            return new Registration(
                    alarm.id, alarm.occurrenceId, alarm.nextTriggerAtMs,
                    RegistrationMode.EXACT_ALARM_CLOCK, descriptor.requestCode,
                    descriptor.action, descriptor.dataUri, "");
        }

        @Override
        public void cancel(long alarmId) {}

        @Override
        public void scheduleAdvanceNotification(StoredAlarm alarm, long triggerAtMs) {}

        @Override
        public void cancelAdvanceNotification(long alarmId) {}
    }
}
