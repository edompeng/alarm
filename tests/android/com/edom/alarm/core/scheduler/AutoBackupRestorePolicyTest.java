package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ClaimResult;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedAlarmOutcome;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReport;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.Registration;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.RegistrationMode;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class AutoBackupRestorePolicyTest {
    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "AutoBackupRestorePolicyTest", AutoBackupRestorePolicyTest::run));
    }

    private static void run() {
        sanitizesRestoredAlarmsDropsQuickNapsAndPreservesDurableFields();
        finishRestoreRemovesRuntimeKeysPreservesPrefsAndClearsPendingOnSuccess();
        finishRestoreKeepsPendingFlagWhenBackgroundReconcileFailsOrThrows();
        finishRestoreRecoversWhenClearCommitReturnsFalseAndRetriesOnLaunch();
        firstAppLaunchReconcilesPendingRestoreWithoutMissedOutcomes();
        lifecycleReconcileRecoversWhenClearCommitReturnsFalseAndRetriesOnNextPass();
        lifecycleReconcileRecoversWhenClearThrowsAndRetriesOnNextPass();
    }

    private static StoredAlarm dirtyAlarm(
            long id,
            int hour,
            int minute,
            boolean enabled,
            int repeatMode,
            int daysBitmask,
            String label,
            boolean quickNap,
            String ringtoneUri,
            String ringtoneTitle,
            boolean vibrate,
            Set<String> skippedDates) {
        return new StoredAlarm(
                id,
                hour,
                minute,
                enabled,
                repeatMode,
                daysBitmask,
                label,
                quickNap,
                ringtoneUri,
                ringtoneTitle,
                vibrate,
                skippedDates,
                1_700_000_000_000L,
                9L,
                id + ":9:1700000000000",
                id + ":8:1699990000000",
                MissedState.MISSED_RECURRING,
                "{\"snooze_count\":3,\"extra\":\"stale\"}").withSnoozeCount(3);
    }

    private static void sanitizesRestoredAlarmsDropsQuickNapsAndPreservesDurableFields() {
        Set<String> skipped = new LinkedHashSet<>(Arrays.asList("2026-05-01", "2026-10-01"));
        StoredAlarm recurring = dirtyAlarm(
                10L, 7, 30, true, 1, 0x1F, "Workdays", false,
                "content://media/internal/audio/media/42", "Argon", false, skipped);
        StoredAlarm workday = dirtyAlarm(
                11L, 8, 15, true, 2, 0, "Statutory", false,
                "", "Default Alarm Sound", true, Collections.emptySet());
        StoredAlarm oneTimeDisabled = dirtyAlarm(
                12L, 21, 0, false, 0, 0, "Medicine", false,
                null, "Default Alarm Sound", true, Collections.singleton("2026-06-02"));
        StoredAlarm quickNap = dirtyAlarm(
                13L, 14, 20, true, 0, 0, "Quick Nap", true,
                null, "Default Alarm Sound", true, Collections.emptySet());

        List<StoredAlarm> sanitized = AutoBackupRestorePolicy.sanitizeRestoredAlarms(
                Arrays.asList(recurring, workday, oneTimeDisabled, quickNap));

        AlarmDeliveryTestSupport.assertEquals(3, sanitized.size(), "quick nap dropped");

        StoredAlarm cleanRecurring = sanitized.get(0);
        AlarmDeliveryTestSupport.assertEquals(10L, cleanRecurring.id, "recurring id");
        AlarmDeliveryTestSupport.assertEquals(7, cleanRecurring.hour, "recurring hour");
        AlarmDeliveryTestSupport.assertEquals(30, cleanRecurring.minute, "recurring minute");
        AlarmDeliveryTestSupport.assertTrue(cleanRecurring.enabled, "recurring enabled");
        AlarmDeliveryTestSupport.assertEquals(1, cleanRecurring.repeatMode, "recurring repeatMode");
        AlarmDeliveryTestSupport.assertEquals(0x1F, cleanRecurring.daysBitmask, "recurring daysBitmask");
        AlarmDeliveryTestSupport.assertEquals("Workdays", cleanRecurring.label, "recurring label");
        AlarmDeliveryTestSupport.assertFalse(cleanRecurring.quickNap, "recurring not quickNap");
        AlarmDeliveryTestSupport.assertEquals(
                "content://media/internal/audio/media/42", cleanRecurring.ringtoneUri, "ringtoneUri");
        AlarmDeliveryTestSupport.assertEquals("Argon", cleanRecurring.ringtoneTitle, "ringtoneTitle");
        AlarmDeliveryTestSupport.assertFalse(cleanRecurring.vibrateEnabled, "vibrateEnabled");
        AlarmDeliveryTestSupport.assertEquals(skipped, cleanRecurring.skippedDates, "skippedDates");
        assertRuntimeFieldsReset(cleanRecurring, "recurring");

        StoredAlarm cleanWorkday = sanitized.get(1);
        AlarmDeliveryTestSupport.assertEquals(11L, cleanWorkday.id, "workday id");
        AlarmDeliveryTestSupport.assertEquals(2, cleanWorkday.repeatMode, "workday repeatMode");
        AlarmDeliveryTestSupport.assertEquals(null, cleanWorkday.ringtoneUri, "blank uri normalized");
        assertRuntimeFieldsReset(cleanWorkday, "workday");

        StoredAlarm cleanOneTime = sanitized.get(2);
        AlarmDeliveryTestSupport.assertEquals(12L, cleanOneTime.id, "one-time id");
        AlarmDeliveryTestSupport.assertFalse(cleanOneTime.enabled, "one-time disabled preserved");
        AlarmDeliveryTestSupport.assertTrue(
                cleanOneTime.skippedDates.contains("2026-06-02"), "one-time skipped date preserved");
        assertRuntimeFieldsReset(cleanOneTime, "one-time");
    }

    private static void assertRuntimeFieldsReset(StoredAlarm alarm, String name) {
        AlarmDeliveryTestSupport.assertEquals(0L, alarm.nextTriggerAtMs, name + " nextTriggerAtMs");
        AlarmDeliveryTestSupport.assertEquals(
                0L, alarm.occurrenceGeneration, name + " occurrenceGeneration");
        AlarmDeliveryTestSupport.assertEquals("", alarm.occurrenceId, name + " occurrenceId");
        AlarmDeliveryTestSupport.assertEquals(
                "", alarm.lastClaimedOccurrenceId, name + " lastClaimedOccurrenceId");
        AlarmDeliveryTestSupport.assertEquals(MissedState.NONE, alarm.missedState, name + " missedState");
        AlarmDeliveryTestSupport.assertEquals(0, alarm.snoozeCount, name + " snoozeCount");
        AlarmDeliveryTestSupport.assertEquals("", alarm.sourceJson, name + " sourceJson");
    }

    private static void finishRestoreRemovesRuntimeKeysPreservesPrefsAndClearsPendingOnSuccess() {
        FakeRestoredPrefs prefs = new FakeRestoredPrefs();
        prefs.entries.put("app_language", "zh");
        prefs.entries.put("nap_slot_1_val", 20);
        prefs.entries.put("nap_slot_1_unit", "MINUTES");
        prefs.entries.put("holiday_sync_url", "https://example.com/holidays.json");
        prefs.entries.put("advance_notif_enabled", true);
        prefs.entries.put("advance_notif_minutes", 45);
        prefs.entries.put("snooze_interval_minutes", 10);
        prefs.entries.put("snooze_max_count", 3);
        prefs.entries.put(AutoBackupRestorePolicy.KEY_MISSED_OUTCOMES, "[{\"outcome_id\":\"old\"}]");
        prefs.entries.put(AutoBackupRestorePolicy.KEY_NOTIFICATIONS_REQUESTED, true);
        prefs.alarms.add(dirtyAlarm(
                21L, 7, 0, true, 1, 0x1F, "Morning", false,
                null, "Default Alarm Sound", true, Collections.emptySet()));
        prefs.alarms.add(dirtyAlarm(
                22L, 13, 30, true, 0, 0, "Nap", true,
                null, "Default Alarm Sound", true, Collections.emptySet()));

        boolean[] sawPendingDuringReconcile = {false};
        ReconcileReport report = AutoBackupRestorePolicy.finishRestore(prefs, () -> {
            sawPendingDuringReconcile[0] = Boolean.TRUE.equals(
                    prefs.entries.get(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE));
            return new ReconcileReport(
                    ReconcileReason.BACKUP_RESTORED,
                    true,
                    Collections.emptyList(),
                    Collections.emptyList(),
                    1_750_000_000_000L);
        });

        AlarmDeliveryTestSupport.assertTrue(sawPendingDuringReconcile[0], "pending flag set before reconcile");
        AlarmDeliveryTestSupport.assertTrue(report.completed, "reconcile completed");
        AlarmDeliveryTestSupport.assertFalse(
                prefs.entries.containsKey(AutoBackupRestorePolicy.KEY_MISSED_OUTCOMES),
                "missed_alarm_outcomes removed");
        AlarmDeliveryTestSupport.assertFalse(
                prefs.entries.containsKey(AutoBackupRestorePolicy.KEY_NOTIFICATIONS_REQUESTED),
                "NOTIFICATIONS_REQUESTED removed");
        AlarmDeliveryTestSupport.assertFalse(
                prefs.entries.containsKey(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE),
                "pending_restore_reconcile cleared after clean reconcile");

        // Durable user preferences must remain untouched.
        AlarmDeliveryTestSupport.assertEquals("zh", prefs.entries.get("app_language"), "language preserved");
        AlarmDeliveryTestSupport.assertEquals(20, prefs.entries.get("nap_slot_1_val"), "nap preset preserved");
        AlarmDeliveryTestSupport.assertEquals(
                "https://example.com/holidays.json",
                prefs.entries.get("holiday_sync_url"),
                "holiday url preserved");
        AlarmDeliveryTestSupport.assertEquals(
                45, prefs.entries.get("advance_notif_minutes"), "advance minutes preserved");
        AlarmDeliveryTestSupport.assertEquals(1, prefs.alarms.size(), "quick nap removed from store");
        assertRuntimeFieldsReset(prefs.alarms.get(0), "stored alarm");
    }

    private static void finishRestoreKeepsPendingFlagWhenBackgroundReconcileFailsOrThrows() {
        FakeRestoredPrefs failedPrefs = new FakeRestoredPrefs();
        failedPrefs.entries.put(AutoBackupRestorePolicy.KEY_MISSED_OUTCOMES, "[{\"outcome_id\":\"old\"}]");
        failedPrefs.entries.put(AutoBackupRestorePolicy.KEY_NOTIFICATIONS_REQUESTED, true);

        ReconcileReport failedReport = AutoBackupRestorePolicy.finishRestore(
                failedPrefs,
                () -> new ReconcileReport(
                        ReconcileReason.BACKUP_RESTORED,
                        true,
                        Collections.emptyList(),
                        Collections.singletonList(101L),
                        1_750_000_000_000L));

        AlarmDeliveryTestSupport.assertFalse(
                AutoBackupRestorePolicy.shouldClearPendingRestoreReconcile(failedReport),
                "failed alarm registration keeps pending flag");
        AlarmDeliveryTestSupport.assertEquals(
                Boolean.TRUE,
                failedPrefs.entries.get(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE),
                "pending_restore_reconcile remains true on registration failure");

        FakeRestoredPrefs throwingPrefs = new FakeRestoredPrefs();
        boolean threw = false;
        try {
            AutoBackupRestorePolicy.finishRestore(throwingPrefs, () -> {
                throw new SecurityException("OS suppressed background scheduling during restore");
            });
        } catch (SecurityException expected) {
            threw = true;
        }
        AlarmDeliveryTestSupport.assertTrue(threw, "exception propagated to BackupAgent catch block");
        AlarmDeliveryTestSupport.assertEquals(
                Boolean.TRUE,
                throwingPrefs.entries.get(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE),
                "pending_restore_reconcile remains true when background scheduling throws");
    }

    private static void finishRestoreRecoversWhenClearCommitReturnsFalseAndRetriesOnLaunch() {
        FakeRestoredPrefs prefs = new FakeRestoredPrefs();
        prefs.failNextClearCommitCount = 1;
        prefs.alarms.add(dirtyAlarm(
                201L, 7, 45, true, 1, 0x1F, "Commute", false,
                null, "Default Alarm Sound", true, Collections.emptySet()));

        List<String> errors = new ArrayList<>();
        ReconcileReport restoreReport = AutoBackupRestorePolicy.finishRestore(
                prefs,
                () -> new ReconcileReport(
                        ReconcileReason.BACKUP_RESTORED,
                        true,
                        Collections.emptyList(),
                        Collections.emptyList(),
                        1_750_000_000_000L),
                errors::add);

        AlarmDeliveryTestSupport.assertTrue(restoreReport.completed, "restore reconcile completed");
        AlarmDeliveryTestSupport.assertEquals(1, errors.size(), "clear commit failure logged");
        AlarmDeliveryTestSupport.assertEquals(
                Boolean.TRUE,
                prefs.entries.get(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE),
                "pending flag remains set when restore clear commit returns false");

        List<ReconcileReason> seenReasons = new ArrayList<>();
        ReconcileReport launchReport = AutoBackupRestorePolicy.reconcileForLifecycle(
                ReconcileReason.APP_LAUNCH,
                () -> Boolean.TRUE.equals(
                        prefs.entries.get(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE)),
                reason -> {
                    seenReasons.add(reason);
                    return new ReconcileReport(
                            reason,
                            true,
                            Collections.emptyList(),
                            Collections.emptyList(),
                            1_750_000_005_000L);
                },
                prefs::clearPendingRestoreReconcile,
                errors::add);

        AlarmDeliveryTestSupport.assertTrue(launchReport.completed, "launch retry completed");
        AlarmDeliveryTestSupport.assertEquals(
                Collections.singletonList(ReconcileReason.BACKUP_RESTORED),
                seenReasons,
                "launch retries with BACKUP_RESTORED reason");
        AlarmDeliveryTestSupport.assertEquals(1, errors.size(), "no new error logged on retry success");
        AlarmDeliveryTestSupport.assertFalse(
                prefs.entries.containsKey(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE),
                "pending flag cleared on launch retry");
    }

    private static void lifecycleReconcileRecoversWhenClearCommitReturnsFalseAndRetriesOnNextPass() {
        FakeRestoredPrefs prefs = new FakeRestoredPrefs();
        prefs.entries.put(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE, Boolean.TRUE);
        prefs.failNextClearCommitCount = 1;

        List<ReconcileReason> seenReasons = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        ReconcileReport launchReport = AutoBackupRestorePolicy.reconcileForLifecycle(
                ReconcileReason.APP_LAUNCH,
                () -> Boolean.TRUE.equals(
                        prefs.entries.get(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE)),
                reason -> {
                    seenReasons.add(reason);
                    return new ReconcileReport(
                            reason,
                            true,
                            Collections.emptyList(),
                            Collections.emptyList(),
                            1_750_000_010_000L);
                },
                prefs::clearPendingRestoreReconcile,
                errors::add);

        AlarmDeliveryTestSupport.assertTrue(launchReport.completed, "launch returns reconcile report");
        AlarmDeliveryTestSupport.assertEquals(1, errors.size(), "commit=false logged on launch");
        AlarmDeliveryTestSupport.assertEquals(
                Boolean.TRUE,
                prefs.entries.get(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE),
                "pending flag stays set after commit=false so resume retries");

        ReconcileReport resumeReport = AutoBackupRestorePolicy.reconcileForLifecycle(
                ReconcileReason.APP_RESUME,
                () -> Boolean.TRUE.equals(
                        prefs.entries.get(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE)),
                reason -> {
                    seenReasons.add(reason);
                    return new ReconcileReport(
                            reason,
                            true,
                            Collections.emptyList(),
                            Collections.emptyList(),
                            1_750_000_020_000L);
                },
                prefs::clearPendingRestoreReconcile,
                errors::add);

        AlarmDeliveryTestSupport.assertTrue(resumeReport.completed, "resume retry completes");
        AlarmDeliveryTestSupport.assertFalse(
                prefs.entries.containsKey(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE),
                "pending flag cleared on resume retry");
        AlarmDeliveryTestSupport.assertEquals(1, errors.size(), "no error logged when retry succeeds");

        AutoBackupRestorePolicy.reconcileForLifecycle(
                ReconcileReason.APP_RESUME,
                () -> Boolean.TRUE.equals(
                        prefs.entries.get(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE)),
                reason -> {
                    seenReasons.add(reason);
                    return new ReconcileReport(
                            reason,
                            true,
                            Collections.emptyList(),
                            Collections.emptyList(),
                            1_750_000_030_000L);
                },
                prefs::clearPendingRestoreReconcile,
                errors::add);

        AlarmDeliveryTestSupport.assertEquals(
                Arrays.asList(
                        ReconcileReason.BACKUP_RESTORED,
                        ReconcileReason.BACKUP_RESTORED,
                        ReconcileReason.APP_RESUME),
                seenReasons,
                "retries BACKUP_RESTORED until clear succeeds then returns to APP_RESUME");
    }

    private static void lifecycleReconcileRecoversWhenClearThrowsAndRetriesOnNextPass() {
        FakeRestoredPrefs prefs = new FakeRestoredPrefs();
        prefs.entries.put(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE, Boolean.TRUE);
        boolean[] throwOnClear = {true};
        List<String> errors = new ArrayList<>();

        ReconcileReport firstReport = AutoBackupRestorePolicy.reconcileForLifecycle(
                ReconcileReason.APP_LAUNCH,
                () -> Boolean.TRUE.equals(
                        prefs.entries.get(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE)),
                reason -> new ReconcileReport(
                        reason,
                        true,
                        Collections.emptyList(),
                        Collections.emptyList(),
                        1_750_000_040_000L),
                () -> {
                    if (throwOnClear[0]) {
                        throwOnClear[0] = false;
                        throw new IllegalStateException("disk full");
                    }
                    return prefs.clearPendingRestoreReconcile();
                },
                errors::add);

        AlarmDeliveryTestSupport.assertTrue(firstReport.completed, "does not crash on throw");
        AlarmDeliveryTestSupport.assertEquals(1, errors.size(), "clear exception logged");
        AlarmDeliveryTestSupport.assertTrue(
                errors.get(0).contains("disk full"), "exception detail included in log");
        AlarmDeliveryTestSupport.assertEquals(
                Boolean.TRUE,
                prefs.entries.get(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE),
                "pending flag remains set after exception");

        ReconcileReport retryReport = AutoBackupRestorePolicy.reconcileForLifecycle(
                ReconcileReason.APP_RESUME,
                () -> Boolean.TRUE.equals(
                        prefs.entries.get(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE)),
                reason -> new ReconcileReport(
                        reason,
                        true,
                        Collections.emptyList(),
                        Collections.emptyList(),
                        1_750_000_050_000L),
                prefs::clearPendingRestoreReconcile,
                errors::add);

        AlarmDeliveryTestSupport.assertTrue(retryReport.completed, "retry completes after exception");
        AlarmDeliveryTestSupport.assertFalse(
                prefs.entries.containsKey(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE),
                "pending flag cleared on subsequent retry");
    }

    private static void firstAppLaunchReconcilesPendingRestoreWithoutMissedOutcomes() {
        FakeRestoredPrefs prefs = new FakeRestoredPrefs();
        prefs.entries.put(AutoBackupRestorePolicy.KEY_MISSED_OUTCOMES, "[{\"outcome_id\":\"stale\"}]");
        prefs.entries.put(AutoBackupRestorePolicy.KEY_NOTIFICATIONS_REQUESTED, true);
        prefs.alarms.add(dirtyAlarm(
                301L, 8, 0, true, 2, 0, "Workday Morning", false,
                "content://media/internal/audio/media/42", "Argon", true, Collections.emptySet()));
        prefs.alarms.add(dirtyAlarm(
                302L, 9, 30, true, 0, 0, "Doctor", false,
                null, "Default Alarm Sound", true, Collections.emptySet()));
        prefs.alarms.add(dirtyAlarm(
                303L, 14, 0, true, 0, 0, "Ephemeral Nap", true,
                null, "Default Alarm Sound", true, Collections.emptySet()));

        // Simulate restore sanitization succeeding while background AlarmManager scheduling is suppressed.
        try {
            AutoBackupRestorePolicy.finishRestore(prefs, () -> {
                throw new IllegalStateException("Background alarm scheduling suppressed");
            });
        } catch (IllegalStateException ignored) {
            // Expected in restricted restore process.
        }
        AlarmDeliveryTestSupport.assertEquals(
                Boolean.TRUE,
                prefs.entries.get(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE),
                "pending restore flag recorded for first launch");

        // Now simulate first APP_LAUNCH in MainActivity.
        List<MissedAlarmOutcome> missedOutcomes = new ArrayList<>();
        AlarmScheduleStore store = new AlarmScheduleStore() {
            @Override public List<StoredAlarm> loadAll() { return new ArrayList<>(prefs.alarms); }
            @Override public StoredAlarm findById(long id) {
                for (StoredAlarm alarm : prefs.alarms) {
                    if (alarm.id == id) return alarm;
                }
                return null;
            }
            @Override public void save(StoredAlarm alarm) {
                prefs.alarms.removeIf(a -> a.id == alarm.id);
                prefs.alarms.add(alarm);
            }
            @Override public void delete(long id) { prefs.alarms.removeIf(a -> a.id == id); }
            @Override public ClaimResult claimOccurrence(
                    long id, String occ, long trigger, String date) {
                return ClaimResult.INVALID;
            }
            @Override public void applyMissedTransition(
                    MissedAlarmOutcome outcome, StoredAlarm updated, boolean del) {
                missedOutcomes.add(outcome);
            }
            @Override public List<MissedAlarmOutcome> loadPendingMissedOutcomes() {
                return new ArrayList<>(missedOutcomes);
            }
            @Override public void acknowledgeMissedOutcome(String id) {}
        };

        List<Long> scheduledIds = new ArrayList<>();
        List<Long> advanceScheduledIds = new ArrayList<>();
        AlarmRegistrationGateway gateway = new AlarmRegistrationGateway() {
            @Override public Registration schedule(StoredAlarm alarm) {
                scheduledIds.add(alarm.id);
                return new Registration(alarm.id, alarm.occurrenceId, alarm.nextTriggerAtMs,
                        RegistrationMode.EXACT_ALARM_CLOCK, 1, "act", "uri", "");
            }
            @Override public void cancel(long alarmId) {}
            @Override public void scheduleAdvanceNotification(StoredAlarm alarm, long triggerAtMs) {
                advanceScheduledIds.add(alarm.id);
            }
            @Override public void cancelAdvanceNotification(long alarmId) {}
        };

        long nowMs = Instant.parse("2026-06-01T07:00:00Z").toEpochMilli();
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store,
                new DefaultNextOccurrenceCalculator(date -> true),
                gateway,
                () -> nowMs,
                () -> ZoneId.of("UTC"));

        boolean pending = Boolean.TRUE.equals(
                prefs.entries.get(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE));
        ReconcileReason reason = AutoBackupRestorePolicy.reconcileReasonForLifecycle(
                pending, ReconcileReason.APP_LAUNCH);
        AlarmDeliveryTestSupport.assertEquals(
                ReconcileReason.BACKUP_RESTORED, reason, "pending restore upgrades launch reason");

        ReconcileReport report = reconciler.reconcile(reason);
        if (pending && AutoBackupRestorePolicy.shouldClearPendingRestoreReconcile(report)) {
            prefs.clearPendingRestoreReconcile();
        }

        AlarmDeliveryTestSupport.assertTrue(report.completed, "first launch reconcile completed");
        AlarmDeliveryTestSupport.assertEquals(0, missedOutcomes.size(), "zero false missed outcomes");
        AlarmDeliveryTestSupport.assertEquals(2, scheduledIds.size(), "both non-nap alarms registered");
        AlarmDeliveryTestSupport.assertTrue(scheduledIds.contains(301L), "workday alarm registered");
        AlarmDeliveryTestSupport.assertTrue(scheduledIds.contains(302L), "one-time alarm registered");
        AlarmDeliveryTestSupport.assertFalse(scheduledIds.contains(303L), "quick nap not registered");
        AlarmDeliveryTestSupport.assertEquals(
                2, advanceScheduledIds.size(), "advance notifications scheduled");
        AlarmDeliveryTestSupport.assertTrue(
                store.findById(301L).nextTriggerAtMs > nowMs, "workday scheduled in future");
        AlarmDeliveryTestSupport.assertTrue(
                store.findById(302L).nextTriggerAtMs > nowMs, "one-time scheduled in future");
        AlarmDeliveryTestSupport.assertFalse(
                prefs.entries.containsKey(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE),
                "pending flag cleared after first launch recovery");
        AlarmDeliveryTestSupport.assertEquals(
                ReconcileReason.APP_LAUNCH,
                AutoBackupRestorePolicy.reconcileReasonForLifecycle(false, ReconcileReason.APP_LAUNCH),
                "normal launch reason used once flag is cleared");
    }

    private static final class FakeRestoredPrefs implements AutoBackupRestorePolicy.RestoreGateway {
        final Map<String, Object> entries = new LinkedHashMap<>();
        final List<StoredAlarm> alarms = new ArrayList<>();
        int failNextClearCommitCount = 0;

        @Override
        public void sanitizeRestoredState() {
            List<StoredAlarm> clean = AutoBackupRestorePolicy.sanitizeRestoredAlarms(alarms);
            alarms.clear();
            alarms.addAll(clean);
            entries.remove(AutoBackupRestorePolicy.KEY_MISSED_OUTCOMES);
            entries.remove(AutoBackupRestorePolicy.KEY_NOTIFICATIONS_REQUESTED);
            entries.put(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE, Boolean.TRUE);
        }

        @Override
        public boolean clearPendingRestoreReconcile() {
            if (failNextClearCommitCount > 0) {
                failNextClearCommitCount--;
                return false;
            }
            entries.remove(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE);
            return true;
        }
    }
}
