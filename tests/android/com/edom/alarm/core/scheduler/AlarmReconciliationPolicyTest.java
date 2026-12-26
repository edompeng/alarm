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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class AlarmReconciliationPolicyTest {
    private AlarmReconciliationPolicyTest() {}

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "AlarmReconciliationPolicyTest", AlarmReconciliationPolicyTest::run));
    }

    private static void run() {
        FakeStore store = new FakeStore();
        store.save(alarm(1L, 0, 900L, "1:1:900"));
        store.save(alarm(2L, 1, 2_000L, "2:1:2000"));
        FakeGateway gateway = new FakeGateway();
        gateway.failAlarmId = 2L;
        NextOccurrenceCalculator calculator =
                (alarm, now, zone) -> alarm.id == 1L ? 0L : 5_000L;
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store, calculator, gateway, () -> 1_000L, () -> ZoneId.of("Asia/Shanghai"));

        ReconcileReport report = reconciler.reconcile(ReconcileReason.APP_LAUNCH);
        AlarmDeliveryTestSupport.assertTrue(report.completed,
                "one registration failure does not interrupt reconciliation");
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(2L), report.failedAlarmIds,
                "failed alarm IDs are retained");
        AlarmDeliveryTestSupport.assertEquals(1L, store.outcomes.size(),
                "expired one-time occurrence is queued as missed");
        AlarmDeliveryTestSupport.assertFalse(store.findById(1L).enabled,
                "expired one-time alarm is disabled instead of shifted to tomorrow");

        ReconcileReport second = reconciler.reconcile(ReconcileReason.APP_RESUME);
        AlarmDeliveryTestSupport.assertEquals(1L, store.outcomes.size(),
                "reconciliation does not duplicate the same missed outcome");
        AlarmDeliveryTestSupport.assertEquals(
                gateway.identities.get(gateway.identities.size() - 2),
                gateway.identities.get(gateway.identities.size() - 1),
                "repeated reconciliation replaces the same canonical registration");
        AlarmDeliveryTestSupport.assertEquals(1L, second.entries.size(),
                "report has one entry for every remaining enabled alarm");
        deletesExpiredAlarmsWhenConfigured();
        refreshesClockSchedulesWithoutMovingTimers();
        handlesSkippedOneShotWithoutAMissedOutcome();
        restoresClaimIfSnoozeRegistrationFails();
        recordsFailedRingsWithoutDamagingTheFollowingOccurrence();
        expiresOnlyTheUnansweredFallback();
    }

    private static void expiresOnlyTheUnansweredFallback() {
        FakeStore store = new FakeStore();
        StoredAlarm nap = new StoredAlarm(12L, 8, 0, false, 0, 0, "Nap", true, null, "",
                true, Collections.emptySet(), 900L, 1L, "nap", "nap", MissedState.NONE, "");
        store.save(nap);
        AlarmDeliveryTestSupport.assertTrue(AlarmDeliveryPolicy.recordUndeliverable(
                store, 12L, "nap", 600_900L, false), "unanswered fallback may cancel its notification");
        AlarmDeliveryTestSupport.assertTrue(store.findById(12L) == null,
                "an expired nap is removed even when one-time alarms are retained");
        AlarmDeliveryTestSupport.assertEquals(MissedState.MISSED_QUICK_NAP,
                store.outcomes.get(0).missedState, "the interrupted nap is reported");

        StoredAlarm snoozed = nap.withEnabled(true).withOccurrence(601_000L, 2L).withSnoozeCount(1);
        store.save(snoozed);
        AlarmDeliveryTestSupport.assertFalse(AlarmDeliveryPolicy.recordUndeliverable(
                store, 12L, "nap", 600_901L, true), "a late timeout cannot cancel a snooze");
        StoredAlarm replacement = snoozed.withEnabled(false).withClaimedOccurrence(snoozed.occurrenceId);
        store.save(replacement);
        AlarmDeliveryTestSupport.assertFalse(AlarmDeliveryPolicy.recordUndeliverable(
                store, 12L, "nap", 602_000L, true), "a stale timeout cannot cancel the new notification");
        AlarmDeliveryTestSupport.assertTrue(AlarmDeliveryPolicy.ownsClaim(
                store.findById(12L), snoozed.occurrenceId), "new ring still owns its claim");
        AlarmDeliveryTestSupport.assertEquals(1L, store.outcomes.size(), "only the original nap expired");
    }

    private static void recordsFailedRingsWithoutDamagingTheFollowingOccurrence() {
        FakeStore store = new FakeStore();
        store.save(alarm(7L, 1, 90_000L, "tomorrow")
                .withClaimedOccurrence("today").withSnoozeCount(2));
        AlarmDeliveryPolicy.recordUndeliverable(store, 7L, "stale", 1_000L, true);
        AlarmDeliveryTestSupport.assertTrue(store.outcomes.isEmpty(), "ignore stale service failures");
        AlarmDeliveryPolicy.recordUndeliverable(store, 7L, "today", 1_000L, true);
        AlarmDeliveryPolicy.recordUndeliverable(store, 7L, "today", 2_000L, true);
        AlarmDeliveryTestSupport.assertEquals(1L, store.outcomes.size(), "one failure per claim");
        AlarmDeliveryTestSupport.assertEquals("today", store.outcomes.get(0).occurrenceId,
                "failure refers to the rejected ring");
        StoredAlarm next = store.findById(7L);
        AlarmDeliveryTestSupport.assertEquals("tomorrow", next.occurrenceId, "next ring retained");
        AlarmDeliveryTestSupport.assertTrue(next.enabled && !next.isSnoozed()
                && next.lastClaimedOccurrenceId.isEmpty(), "future ring starts a fresh cycle");

        store.save(alarm(8L, 0, 900L, "once").withEnabled(false).withClaimedOccurrence("once"));
        AlarmDeliveryPolicy.recordUndeliverable(store, 8L, "once", 1_000L, false);
        AlarmDeliveryTestSupport.assertFalse(store.findById(8L).enabled, "keep disabled on request");
        store.save(alarm(9L, 0, 900L, "remove").withEnabled(false).withClaimedOccurrence("remove"));
        AlarmDeliveryPolicy.recordUndeliverable(store, 9L, "remove", 1_000L, true);
        AlarmDeliveryTestSupport.assertTrue(store.findById(9L) == null,
                "one-time cleanup honors the existing setting");
        AlarmDeliveryTestSupport.assertEquals(3L, store.outcomes.size(),
                "both retained and removed alarms are reported");
    }

    private static void restoresClaimIfSnoozeRegistrationFails() {
        FakeStore store = new FakeStore();
        FakeGateway gateway = new FakeGateway();
        gateway.failAlarmId = 7L;
        StoredAlarm claimed = alarm(7L, 1, 90_000L, "tomorrow")
                .withClaimedOccurrence("today").withSnoozeCount(1);
        StoredAlarm snoozed = claimed.withOccurrence(5_000L, 2L).withSnoozeCount(2);
        store.save(snoozed);
        Registration result = AlarmDeliveryPolicy.registerSnooze(
                store, gateway, claimed, snoozed, 1_000L);
        StoredAlarm restored = store.findById(7L);
        AlarmDeliveryTestSupport.assertFalse(result.isRegistered(), "snooze failure is reported");
        AlarmDeliveryTestSupport.assertEquals("tomorrow", restored.occurrenceId,
                "failed snooze restores the next regular occurrence");
        AlarmDeliveryTestSupport.assertEquals(1L, restored.snoozeCount, "failed snooze costs no try");
        AlarmDeliveryTestSupport.assertTrue(AlarmDeliveryPolicy.ownsClaim(restored, "today"),
                "dismiss remains usable after a failed snooze");
        AlarmDeliveryTestSupport.assertEquals("tomorrow", gateway.identities.get(1),
                "gateway retries the original date after a rejected replacement");
    }

    private static void refreshesClockSchedulesWithoutMovingTimers() {
        FakeStore store = new FakeStore();
        store.save(alarm(1L, 0, 2_000L, "once"));
        store.save(alarm(2L, 1, 2_000L, "daily"));
        store.save(alarm(3L, 2, 2_000L, "workday"));
        store.save(alarm(4L, 2, 2_000L, "snooze").withSnoozeCount(1));
        store.save(new StoredAlarm(5L, 8, 0, true, 0, 0, "Nap", true, null, "",
                true, Collections.emptySet(), 2_000L, 1L, "nap", "", MissedState.NONE, ""));
        FakeGateway gateway = new FakeGateway();
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store, (alarm, now, zone) -> 4_000L, gateway, () -> 1_000L, () -> ZoneId.of("UTC"));
        reconciler.reconcile(ReconcileReason.HOLIDAY_RULES_CHANGED);
        AlarmDeliveryTestSupport.assertEquals(4_000L, store.findById(3L).nextTriggerAtMs,
                "calendar sync replaces an already scheduled statutory alarm");
        AlarmDeliveryTestSupport.assertEquals("daily", store.findById(2L).occurrenceId,
                "non-statutory alarm is unaffected by calendar sync");
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(3L), gateway.cancelledReminders,
                "only the changed workday loses its visible and pending advance reminder");
        String workdayId = store.findById(3L).occurrenceId;
        reconciler.reconcile(ReconcileReason.TIMEZONE_CHANGED);
        AlarmDeliveryTestSupport.assertEquals(4_000L, store.findById(1L).nextTriggerAtMs,
                "one-shot is recalculated in the new zone");
        AlarmDeliveryTestSupport.assertEquals(4_000L, store.findById(2L).nextTriggerAtMs,
                "recurring alarm is recalculated in the new zone");
        AlarmDeliveryTestSupport.assertEquals(workdayId, store.findById(3L).occurrenceId,
                "unchanged dates retain the same identity");
        AlarmDeliveryTestSupport.assertEquals("snooze", store.findById(4L).occurrenceId,
                "calendar changes do not replace an active snooze");
        AlarmDeliveryTestSupport.assertEquals("nap", store.findById(5L).occurrenceId,
                "a nap is a duration, independent of the clock zone");
    }

    private static void handlesSkippedOneShotWithoutAMissedOutcome() {
        FakeStore store = new FakeStore();
        store.save(alarm(6L, 0, 0L, ""));
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store, (alarm, now, zone) -> 0L, new FakeGateway(), () -> 1_000L,
                () -> ZoneId.of("UTC"), alarm -> true);
        ReconcileReport report = reconciler.reconcile(ReconcileReason.APP_RESUME);
        AlarmDeliveryTestSupport.assertFalse(store.findById(6L).enabled,
                "a skipped one-shot is kept disabled");
        AlarmDeliveryTestSupport.assertTrue(store.outcomes.isEmpty() && report.entries.isEmpty(),
                "skips are neither registration failures nor missed alarms");
    }

    /** With "delete expired alarms" enabled the record is removed after being recorded. */
    private static void deletesExpiredAlarmsWhenConfigured() {
        FakeStore store = new FakeStore();
        store.save(alarm(3L, 0, 900L, "3:1:900"));
        FakeGateway gateway = new FakeGateway();
        NextOccurrenceCalculator calculator = (alarm, now, zone) -> 0L;
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store, calculator, gateway, () -> 1_000L, () -> ZoneId.of("Asia/Shanghai"),
                expired -> true);

        ReconcileReport report = reconciler.reconcile(ReconcileReason.APP_LAUNCH);

        AlarmDeliveryTestSupport.assertTrue(report.completed,
                "reconciliation still completes when expired alarms are deleted");
        AlarmDeliveryTestSupport.assertTrue(store.findById(3L) == null,
                "expired one-time alarm is deleted when the setting is enabled");
        AlarmDeliveryTestSupport.assertEquals(1L, store.outcomes.size(),
                "missed outcome is recorded before the alarm is deleted");
    }

    private static StoredAlarm alarm(long id, int repeatMode, long triggerAt, String occurrenceId) {
        return new StoredAlarm(id, 8, 0, true, repeatMode, repeatMode == 1 ? 127 : 0,
                "Alarm " + id, false, null, "Default", true, Collections.emptySet(),
                triggerAt, 1L, occurrenceId, "", MissedState.NONE, "");
    }

    private static final class FakeGateway implements AlarmRegistrationGateway {
        private long failAlarmId = -1L;
        private final List<Long> cancelledReminders = new ArrayList<>();
        private final List<String> identities = new ArrayList<>();

        @Override
        public Registration schedule(StoredAlarm alarm) {
            identities.add(alarm.occurrenceId);
            RegistrationMode mode = alarm.id == failAlarmId
                    ? RegistrationMode.NOT_REGISTERED : RegistrationMode.EXACT_ALARM_CLOCK;
            return new Registration(alarm.id, alarm.occurrenceId, alarm.nextTriggerAtMs, mode,
                    (int) alarm.id, AlarmDeliveryPolicy.ACTION_ALARM_TRIGGER,
                    "alarm://trigger/" + alarm.id, mode == RegistrationMode.NOT_REGISTERED
                            ? "injected registration failure" : "");
        }

        @Override
        public void cancel(long alarmId) {}

        @Override
        public void scheduleAdvanceNotification(StoredAlarm alarm, long triggerAtMs) {}

        @Override
        public void cancelAdvanceNotification(long alarmId) {
            cancelledReminders.add(alarmId);
        }
    }

    private static final class FakeStore implements AlarmScheduleStore {
        private final Map<Long, StoredAlarm> alarms = new LinkedHashMap<>();
        private final List<MissedAlarmOutcome> outcomes = new ArrayList<>();

        @Override
        public synchronized List<StoredAlarm> loadAll() {
            return new ArrayList<>(alarms.values());
        }

        @Override
        public synchronized StoredAlarm findById(long alarmId) {
            return alarms.get(alarmId);
        }

        @Override
        public synchronized void save(StoredAlarm alarm) {
            alarms.put(alarm.id, alarm);
        }

        @Override
        public synchronized void delete(long alarmId) {
            alarms.remove(alarmId);
        }

        @Override
        public synchronized ClaimResult claimOccurrence(
                long alarmId, String occurrenceId, long triggerAtMs, String localDate) {
            return ClaimResult.INVALID;
        }

        @Override
        public synchronized void applyMissedTransition(
                MissedAlarmOutcome outcome, StoredAlarm updatedAlarm, boolean deleteAlarm) {
            boolean exists = outcomes.stream().anyMatch(o -> o.outcomeId.equals(outcome.outcomeId));
            if (!exists) {
                outcomes.add(outcome);
            }
            if (deleteAlarm) {
                alarms.remove(outcome.alarmId);
            } else if (updatedAlarm != null) {
                alarms.put(updatedAlarm.id, updatedAlarm);
            }
        }

        @Override
        public synchronized List<MissedAlarmOutcome> loadPendingMissedOutcomes() {
            return new ArrayList<>(outcomes);
        }

        @Override
        public synchronized void acknowledgeMissedOutcome(String outcomeId) {
            outcomes.removeIf(outcome -> outcome.outcomeId.equals(outcomeId));
        }
    }
}
