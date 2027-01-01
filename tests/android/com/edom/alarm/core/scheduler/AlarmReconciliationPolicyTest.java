package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.CapabilitySnapshot;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ClaimResult;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedAlarmOutcome;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ProtectionLevel;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReport;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.Registration;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.RegistrationMode;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
        skipsUnchangedAlarmsOnAppResumeAndPreservesFullProtection();
        retriesOnlyFailedAlarmsOnAppResume();
        reregistersAllEnabledAlarmsWhenExactCapabilityChangesOnAppResume();
        preservesFullReconciliationAndHoistedCheckForSystemReasons();
        targetedSingleAlarmReconciliationTouchesOnlyAffectedAlarm();
        rescheduleAdvanceNotificationsDoesNotRescheduleMainTriggers();
        batchesFiftyShiftedAlarmsAndMultipleExpiredAlarmsIntoSingleStoreWrite();
        skipsStoreWritesForUnchangedAppResume();
        isolatesPerAlarmFailureAndAbortsScheduleIfBatchCommitFails();
        refreshesStatutoryRestDaysOnCalendarAndLaunchReasons();
        validatesExpandedRepeatModesAndIntervalBounds();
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

    private static void skipsUnchangedAlarmsOnAppResumeAndPreservesFullProtection() {
        FakeStore store = new FakeStore();
        List<Long> enabledIds = new ArrayList<>();
        for (long id = 1L; id <= 50L; id++) {
            store.save(alarm(id, 1, 10_000L + id * 1_000L, id + ":1:" + (10_000L + id * 1_000L)));
            enabledIds.add(id);
        }
        FakeGateway gateway = new FakeGateway();
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store, (alarm, now, zone) -> alarm.nextTriggerAtMs, gateway,
                () -> 1_000L, () -> ZoneId.of("UTC"));

        ReconcileReport launchReport = reconciler.reconcile(ReconcileReason.APP_LAUNCH);
        AlarmDeliveryTestSupport.assertEquals(50L, gateway.scheduledIds.size(),
                "APP_LAUNCH registers all 50 enabled alarms");
        AlarmDeliveryTestSupport.assertEquals(50L, gateway.scheduledAdvanceIds.size(),
                "APP_LAUNCH schedules advance notifications for all 50 enabled alarms");
        AlarmDeliveryTestSupport.assertEquals(1L, gateway.exactCapabilityChecks,
                "APP_LAUNCH hoists exact-alarm capability check once per pass");
        AlarmDeliveryTestSupport.assertTrue(launchReport.completed && launchReport.entries.size() == 50,
                "APP_LAUNCH report includes all 50 entries");

        gateway.resetCounts();
        ReconcileReport resumeReport = reconciler.reconcile(ReconcileReason.APP_RESUME);
        AlarmDeliveryTestSupport.assertEquals(0L, gateway.scheduledIds.size(),
                "APP_RESUME must not reschedule unchanged enabled alarms");
        AlarmDeliveryTestSupport.assertEquals(0L, gateway.scheduledAdvanceIds.size(),
                "APP_RESUME must not reschedule advance notifications for unchanged enabled alarms");
        AlarmDeliveryTestSupport.assertEquals(1L, gateway.exactCapabilityChecks,
                "APP_RESUME checks exact-alarm capability at most once");
        AlarmDeliveryTestSupport.assertEquals(50L, resumeReport.entries.size(),
                "APP_RESUME emits valid registered entries for skipped unchanged alarms");
        CapabilitySnapshot fullCapabilities = new CapabilitySnapshot(true, true, true, 1_000L);
        AlarmDeliveryTestSupport.assertEquals(
                ProtectionLevel.FULL,
                AlarmDeliveryPolicy.deriveProtection(fullCapabilities, resumeReport, enabledIds),
                "skipped unchanged alarms preserve ProtectionLevel.FULL");

        // Also verify a fresh reconciler invoking APP_RESUME directly skips unchanged enabled alarms.
        FakeGateway directGateway = new FakeGateway();
        AlarmScheduleReconciler freshReconciler = new AlarmScheduleReconciler(
                store, (alarm, now, zone) -> alarm.nextTriggerAtMs, directGateway,
                () -> 1_000L, () -> ZoneId.of("UTC"));
        ReconcileReport directResume = freshReconciler.reconcile(ReconcileReason.APP_RESUME);
        AlarmDeliveryTestSupport.assertEquals(0L, directGateway.scheduledIds.size(),
                "direct APP_RESUME skips unchanged enabled alarms");
        AlarmDeliveryTestSupport.assertEquals(0L, directGateway.scheduledAdvanceIds.size(),
                "direct APP_RESUME skips advance notifications for unchanged enabled alarms");
        AlarmDeliveryTestSupport.assertEquals(
                ProtectionLevel.FULL,
                AlarmDeliveryPolicy.deriveProtection(fullCapabilities, directResume, enabledIds),
                "direct APP_RESUME preserves ProtectionLevel.FULL");
    }

    private static void retriesOnlyFailedAlarmsOnAppResume() {
        FakeStore store = new FakeStore();
        List<Long> enabledIds = new ArrayList<>();
        for (long id = 1L; id <= 5L; id++) {
            store.save(alarm(id, 1, 10_000L + id * 1_000L, id + ":1:" + (10_000L + id * 1_000L)));
            enabledIds.add(id);
        }
        FakeGateway gateway = new FakeGateway();
        gateway.failAlarmId = 3L;
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store, (alarm, now, zone) -> alarm.nextTriggerAtMs, gateway,
                () -> 1_000L, () -> ZoneId.of("UTC"));

        ReconcileReport launch = reconciler.reconcile(ReconcileReason.APP_LAUNCH);
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(3L), launch.failedAlarmIds,
                "APP_LAUNCH records alarm 3 failure");

        gateway.failAlarmId = -1L;
        gateway.resetCounts();
        ReconcileReport resume = reconciler.reconcile(ReconcileReason.APP_RESUME);
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(3L), gateway.scheduledIds,
                "APP_RESUME retries only the previously failed alarm");
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(3L), gateway.scheduledAdvanceIds,
                "APP_RESUME schedules advance notification only for the retried alarm");
        AlarmDeliveryTestSupport.assertTrue(resume.failedAlarmIds.isEmpty(),
                "retried alarm succeeds on APP_RESUME");
        CapabilitySnapshot fullCapabilities = new CapabilitySnapshot(true, true, true, 1_000L);
        AlarmDeliveryTestSupport.assertEquals(
                ProtectionLevel.FULL,
                AlarmDeliveryPolicy.deriveProtection(fullCapabilities, resume, enabledIds),
                "protection returns to FULL after retry succeeds");

        gateway.resetCounts();
        reconciler.reconcile(ReconcileReason.APP_RESUME);
        AlarmDeliveryTestSupport.assertEquals(0L, gateway.scheduledIds.size(),
                "subsequent APP_RESUME skips all alarms once retry succeeded");
    }

    private static void reregistersAllEnabledAlarmsWhenExactCapabilityChangesOnAppResume() {
        FakeStore store = new FakeStore();
        for (long id = 1L; id <= 5L; id++) {
            store.save(alarm(id, 1, 10_000L + id * 1_000L, id + ":1:" + (10_000L + id * 1_000L)));
        }
        FakeGateway gateway = new FakeGateway();
        gateway.exactAlarmAvailable = false;
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store, (alarm, now, zone) -> alarm.nextTriggerAtMs, gateway,
                () -> 1_000L, () -> ZoneId.of("UTC"));

        ReconcileReport launch = reconciler.reconcile(ReconcileReason.APP_LAUNCH);
        AlarmDeliveryTestSupport.assertEquals(RegistrationMode.BEST_EFFORT_IDLE_ALLOWED,
                launch.entries.get(0).mode, "initial launch registers best-effort when exact is unavailable");

        gateway.exactAlarmAvailable = true;
        gateway.resetCounts();
        ReconcileReport resume = reconciler.reconcile(ReconcileReason.APP_RESUME);
        AlarmDeliveryTestSupport.assertEquals(5L, gateway.scheduledIds.size(),
                "capability change forces APP_RESUME to re-register all enabled alarms");
        AlarmDeliveryTestSupport.assertEquals(5L, gateway.scheduledAdvanceIds.size(),
                "capability change re-schedules advance notifications");
        AlarmDeliveryTestSupport.assertEquals(1L, gateway.exactCapabilityChecks,
                "capability change pass still checks exact-alarm capability only once");
        for (Registration entry : resume.entries) {
            AlarmDeliveryTestSupport.assertEquals(RegistrationMode.EXACT_ALARM_CLOCK, entry.mode,
                    "re-registered entries use the new exact RegistrationMode");
        }

        gateway.resetCounts();
        reconciler.reconcile(ReconcileReason.APP_RESUME);
        AlarmDeliveryTestSupport.assertEquals(0L, gateway.scheduledIds.size(),
                "subsequent APP_RESUME skips unchanged alarms once capability is stable");
    }

    private static void preservesFullReconciliationAndHoistedCheckForSystemReasons() {
        FakeStore store = new FakeStore();
        for (long id = 1L; id <= 5L; id++) {
            store.save(alarm(id, 1, 10_000L + id * 1_000L, id + ":1:" + (10_000L + id * 1_000L)));
        }
        FakeGateway gateway = new FakeGateway();
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store, (alarm, now, zone) -> alarm.nextTriggerAtMs, gateway,
                () -> 1_000L, () -> ZoneId.of("UTC"));

        ReconcileReason[] fullReasons = new ReconcileReason[] {
                ReconcileReason.APP_LAUNCH,
                ReconcileReason.BOOT_COMPLETED,
                ReconcileReason.PACKAGE_REPLACED,
                ReconcileReason.EXACT_CAPABILITY_GRANTED,
                ReconcileReason.TIME_CHANGED,
                ReconcileReason.TIMEZONE_CHANGED,
                ReconcileReason.HOLIDAY_RULES_CHANGED
        };
        for (ReconcileReason reason : fullReasons) {
            gateway.resetCounts();
            ReconcileReport report = reconciler.reconcile(reason);
            AlarmDeliveryTestSupport.assertEquals(5L, gateway.scheduledIds.size(),
                    reason + " registers all 5 enabled alarms");
            AlarmDeliveryTestSupport.assertEquals(5L, gateway.scheduledAdvanceIds.size(),
                    reason + " schedules advance notifications for all 5 enabled alarms");
            AlarmDeliveryTestSupport.assertEquals(1L, gateway.exactCapabilityChecks,
                    reason + " evaluates exact-alarm capability once per pass");
            AlarmDeliveryTestSupport.assertEquals(5L, report.entries.size(),
                    reason + " returns entries for all 5 alarms");
        }
    }

    private static void targetedSingleAlarmReconciliationTouchesOnlyAffectedAlarm() {
        FakeStore store = new FakeStore();
        List<Long> enabledIds = new ArrayList<>();
        for (long id = 1L; id <= 50L; id++) {
            store.save(alarm(id, 1, 10_000L + id * 1_000L, id + ":1:" + (10_000L + id * 1_000L)));
            enabledIds.add(id);
        }
        FakeGateway gateway = new FakeGateway();
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store, (alarm, now, zone) -> 99_000L, gateway,
                () -> 1_000L, () -> ZoneId.of("UTC"));
        CapabilitySnapshot fullCapabilities = new CapabilitySnapshot(true, true, true, 1_000L);

        reconciler.reconcile(ReconcileReason.APP_LAUNCH);

        // 1. Save / edit 1 alarm
        gateway.resetCounts();
        store.save(alarm(10L, 1, 0L, ""));
        ReconcileReport saveReport = reconciler.reconcileAlarm(10L);
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(10L), gateway.scheduledIds,
                "saving 1 alarm schedules only that alarm ID");
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(10L), gateway.scheduledAdvanceIds,
                "saving 1 alarm schedules advance notification only for that alarm ID");
        AlarmDeliveryTestSupport.assertTrue(gateway.cancelledIds.isEmpty(),
                "saving 1 enabled alarm cancels no trigger");
        AlarmDeliveryTestSupport.assertEquals(1L, gateway.exactCapabilityChecks,
                "single-alarm reconcile checks exact capability once");
        AlarmDeliveryTestSupport.assertEquals(
                ProtectionLevel.FULL,
                AlarmDeliveryPolicy.deriveProtection(fullCapabilities, saveReport, enabledIds),
                "single-alarm save preserves ProtectionLevel.FULL");

        // 2. Toggle off 1 alarm
        gateway.resetCounts();
        store.save(store.findById(20L).withEnabled(false));
        enabledIds.remove(Long.valueOf(20L));
        ReconcileReport toggleOffReport = reconciler.reconcileAlarm(20L);
        AlarmDeliveryTestSupport.assertTrue(gateway.scheduledIds.isEmpty(),
                "toggling off 1 alarm does not schedule any alarm");
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(20L), gateway.cancelledIds,
                "toggling off 1 alarm cancels only that alarm ID");
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(20L), gateway.cancelledReminders,
                "toggling off 1 alarm cancels advance notification only for that alarm ID");
        AlarmDeliveryTestSupport.assertEquals(
                ProtectionLevel.FULL,
                AlarmDeliveryPolicy.deriveProtection(fullCapabilities, toggleOffReport, enabledIds),
                "toggling off 1 alarm preserves ProtectionLevel.FULL for remaining alarms");

        // 3. Create quick nap
        gateway.resetCounts();
        StoredAlarm nap = new StoredAlarm(51L, 8, 15, true, 0, 0, "Quick Nap", true, null, "Default",
                true, Collections.emptySet(), 20_000L, 1L, "51:1:20000", "", MissedState.NONE, "");
        store.save(nap);
        enabledIds.add(51L);
        ReconcileReport napReport = reconciler.reconcileAlarm(51L);
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(51L), gateway.scheduledIds,
                "creating quick nap schedules only the nap ID");
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(51L), gateway.scheduledAdvanceIds,
                "creating quick nap schedules advance notification only for the nap ID");
        AlarmDeliveryTestSupport.assertEquals(
                ProtectionLevel.FULL,
                AlarmDeliveryPolicy.deriveProtection(fullCapabilities, napReport, enabledIds),
                "creating quick nap preserves ProtectionLevel.FULL");

        // 4. Delete 1 alarm
        gateway.resetCounts();
        store.delete(51L);
        enabledIds.remove(Long.valueOf(51L));
        ReconcileReport deleteReport = reconciler.reconcileAlarm(51L);
        AlarmDeliveryTestSupport.assertTrue(gateway.scheduledIds.isEmpty(),
                "deleting 1 alarm does not schedule any alarm");
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(51L), gateway.cancelledIds,
                "deleting 1 alarm cancels only that alarm ID");
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(51L), gateway.cancelledReminders,
                "deleting 1 alarm cancels advance notification only for that alarm ID");
        AlarmDeliveryTestSupport.assertEquals(
                ProtectionLevel.FULL,
                AlarmDeliveryPolicy.deriveProtection(fullCapabilities, deleteReport, enabledIds),
                "deleting 1 alarm preserves ProtectionLevel.FULL");

        // 5. Failed single-alarm registration is tracked and retried on APP_RESUME
        gateway.resetCounts();
        gateway.failAlarmId = 10L;
        ReconcileReport failedSingle = reconciler.reconcileAlarm(10L);
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(10L), failedSingle.failedAlarmIds,
                "failed single-alarm reconciliation reports failure for that alarm ID");
        gateway.failAlarmId = -1L;
        gateway.resetCounts();
        ReconcileReport retryResume = reconciler.reconcile(ReconcileReason.APP_RESUME);
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(10L), gateway.scheduledIds,
                "APP_RESUME retries alarm that failed during single-alarm reconciliation");
        AlarmDeliveryTestSupport.assertTrue(retryResume.failedAlarmIds.isEmpty(),
                "retry clears failed alarm ID");
    }

    private static void rescheduleAdvanceNotificationsDoesNotRescheduleMainTriggers() {
        FakeStore store = new FakeStore();
        store.save(alarm(1L, 1, 10_000L, "1:1:10000"));
        store.save(alarm(2L, 1, 20_000L, "2:1:20000"));
        store.save(alarm(3L, 1, 30_000L, "3:1:30000").withEnabled(false));
        FakeGateway gateway = new FakeGateway();
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store, (alarm, now, zone) -> alarm.nextTriggerAtMs, gateway,
                () -> 1_000L, () -> ZoneId.of("UTC"));

        reconciler.rescheduleAdvanceNotifications();
        AlarmDeliveryTestSupport.assertEquals(0L, gateway.scheduledIds.size(),
                "rescheduleAdvanceNotifications must not reschedule main alarm triggers");
        AlarmDeliveryTestSupport.assertEquals(0L, gateway.exactCapabilityChecks,
                "rescheduleAdvanceNotifications does not query exact-alarm capability");
        AlarmDeliveryTestSupport.assertEquals(2L, gateway.scheduledAdvanceIds.size(),
                "rescheduleAdvanceNotifications updates advance notifications for enabled future alarms");
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(3L), gateway.cancelledReminders,
                "rescheduleAdvanceNotifications cancels advance notifications for disabled alarms");
    }

    private static void batchesFiftyShiftedAlarmsAndMultipleExpiredAlarmsIntoSingleStoreWrite() {
        CountingBatchStore store = new CountingBatchStore();
        for (long id = 1L; id <= 50L; id++) {
            store.seed(alarm(id, 1, 5_000L + id, id + ":1:" + (5_000L + id)));
        }
        FakeGateway gateway = new FakeGateway();
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store,
                (alarm, now, zone) -> 10_000L + alarm.id,
                gateway,
                () -> 1_000L,
                () -> ZoneId.of("UTC"));

        ReconcileReport shiftReport = reconciler.reconcile(ReconcileReason.TIMEZONE_CHANGED);
        AlarmDeliveryTestSupport.assertTrue(shiftReport.completed,
                "shifted reconciliation completes");
        AlarmDeliveryTestSupport.assertEquals(50L, shiftReport.entries.size(),
                "all 50 shifted alarms are registered");
        AlarmDeliveryTestSupport.assertEquals(1L, store.batchWrites,
                "50 shifted alarms commit in exactly one batch store write");
        AlarmDeliveryTestSupport.assertEquals(0L, store.singleWrites,
                "reconcile must not fall back to per-alarm store writes");
        for (long id = 1L; id <= 50L; id++) {
            AlarmDeliveryTestSupport.assertEquals(10_000L + id, store.findById(id).nextTriggerAtMs,
                    "shifted trigger time is persisted for alarm " + id);
        }

        // Now verify multiple expired alarms (one-time disable, nap delete, recurring advance)
        // commit in one batch write with zero per-alarm writes.
        CountingBatchStore expiredStore = new CountingBatchStore();
        expiredStore.seed(alarm(101L, 0, 500L, "101:1:500"));
        expiredStore.seed(new StoredAlarm(102L, 8, 0, true, 0, 0, "Nap", true, null, "",
                true, Collections.emptySet(), 600L, 1L, "102:1:600", "", MissedState.NONE, ""));
        expiredStore.seed(alarm(103L, 1, 700L, "103:1:700"));
        expiredStore.seed(alarm(104L, 1, 800L, "104:1:800"));
        FakeGateway expiredGateway = new FakeGateway();
        AlarmScheduleReconciler expiredReconciler = new AlarmScheduleReconciler(
                expiredStore,
                (alarm, now, zone) -> 20_000L + alarm.id,
                expiredGateway,
                () -> 1_000L,
                () -> ZoneId.of("UTC"));

        ReconcileReport expiredReport = expiredReconciler.reconcile(ReconcileReason.BOOT_COMPLETED);
        AlarmDeliveryTestSupport.assertTrue(expiredReport.completed,
                "expired batch reconciliation completes");
        AlarmDeliveryTestSupport.assertEquals(1L, expiredStore.batchWrites,
                "multiple expired alarms commit in one batch store write");
        AlarmDeliveryTestSupport.assertEquals(0L, expiredStore.singleWrites,
                "expired reconciliation must not perform per-alarm store writes");
        AlarmDeliveryTestSupport.assertEquals(4L, expiredStore.outcomes.size(),
                "all four expired alarms record missed outcomes");
        AlarmDeliveryTestSupport.assertFalse(expiredStore.findById(101L).enabled,
                "expired one-time alarm is disabled");
        AlarmDeliveryTestSupport.assertTrue(expiredStore.findById(102L) == null,
                "expired quick nap is deleted");
        AlarmDeliveryTestSupport.assertEquals(20_103L, expiredStore.findById(103L).nextTriggerAtMs,
                "first expired recurring alarm is advanced");
        AlarmDeliveryTestSupport.assertEquals(20_104L, expiredStore.findById(104L).nextTriggerAtMs,
                "second expired recurring alarm is advanced");
    }

    private static void skipsStoreWritesForUnchangedAppResume() {
        CountingBatchStore store = new CountingBatchStore();
        for (long id = 1L; id <= 5L; id++) {
            store.seed(alarm(id, 1, 5_000L + id, id + ":1:" + (5_000L + id)));
        }
        FakeGateway gateway = new FakeGateway();
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store,
                (alarm, now, zone) -> 9_000L,
                gateway,
                () -> 1_000L,
                () -> ZoneId.of("UTC"));

        ReconcileReport report = reconciler.reconcile(ReconcileReason.APP_RESUME);
        AlarmDeliveryTestSupport.assertTrue(report.completed,
                "unchanged APP_RESUME completes");
        AlarmDeliveryTestSupport.assertEquals(5L, report.entries.size(),
                "all enabled alarms are registered");
        AlarmDeliveryTestSupport.assertEquals(0L, store.batchWrites,
                "unchanged APP_RESUME performs zero batch store writes");
        AlarmDeliveryTestSupport.assertEquals(0L, store.singleWrites,
                "unchanged APP_RESUME performs zero single store writes");
    }

    private static void isolatesPerAlarmFailureAndAbortsScheduleIfBatchCommitFails() {
        CountingBatchStore store = new CountingBatchStore();
        store.seed(alarm(1L, 1, 5_000L, "1:1:5000"));
        store.seed(alarm(2L, 1, 5_000L, "2:1:5000"));
        store.seed(alarm(3L, 1, 5_000L, "3:1:5000"));
        FakeGateway gateway = new FakeGateway();
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store,
                (alarm, now, zone) -> {
                    if (alarm.id == 2L) {
                        throw new IllegalStateException("corrupt schedule");
                    }
                    return 8_000L + alarm.id;
                },
                gateway,
                () -> 1_000L,
                () -> ZoneId.of("UTC"));

        ReconcileReport report = reconciler.reconcile(ReconcileReason.TIMEZONE_CHANGED);
        AlarmDeliveryTestSupport.assertTrue(report.completed,
                "per-alarm calculation failure does not abort reconciliation");
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(2L), report.failedAlarmIds,
                "failing alarm is recorded in failedAlarmIds");
        AlarmDeliveryTestSupport.assertEquals(1L, store.batchWrites,
                "surviving alarms still commit in one batch");
        AlarmDeliveryTestSupport.assertEquals(8_001L, store.findById(1L).nextTriggerAtMs,
                "alarm 1 is updated");
        AlarmDeliveryTestSupport.assertEquals(5_000L, store.findById(2L).nextTriggerAtMs,
                "failing alarm 2 is excluded from the batch");
        AlarmDeliveryTestSupport.assertEquals(8_003L, store.findById(3L).nextTriggerAtMs,
                "alarm 3 is updated");

        // If applyBatch fails, no new occurrence may be scheduled on the gateway.
        CountingBatchStore failingStore = new CountingBatchStore();
        failingStore.seed(alarm(10L, 1, 5_000L, "10:1:5000"));
        failingStore.failBatchCommit = true;
        FakeGateway guardedGateway = new FakeGateway();
        AlarmScheduleReconciler failingReconciler = new AlarmScheduleReconciler(
                failingStore,
                (alarm, now, zone) -> 9_000L,
                guardedGateway,
                () -> 1_000L,
                () -> ZoneId.of("UTC"));

        ReconcileReport failedReport = failingReconciler.reconcile(ReconcileReason.TIMEZONE_CHANGED);
        AlarmDeliveryTestSupport.assertFalse(failedReport.completed,
                "failed batch commit reports incomplete reconciliation");
        AlarmDeliveryTestSupport.assertTrue(guardedGateway.identities.isEmpty(),
                "gateway never schedules an occurrence when batch commit fails");
    }

    private static void refreshesStatutoryRestDaysOnCalendarAndLaunchReasons() {
        FakeStore store = new FakeStore();
        store.save(alarm(1L, 3, 2_000L, "rest-day"));
        store.save(alarm(2L, 4, 2_000L, "interval").withIntervalSchedule(3, "2026-06-01"));
        FakeGateway gateway = new FakeGateway();
        long[] nextTrigger = new long[] {4_000L};
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store, (alarm, now, zone) -> nextTrigger[0], gateway,
                () -> 1_000L, () -> ZoneId.of("UTC"));

        reconciler.reconcile(ReconcileReason.HOLIDAY_RULES_CHANGED);
        AlarmDeliveryTestSupport.assertEquals(4_000L, store.findById(1L).nextTriggerAtMs,
                "HOLIDAY_RULES_CHANGED refreshes statutory rest-day alarm");
        AlarmDeliveryTestSupport.assertEquals("interval", store.findById(2L).occurrenceId,
                "HOLIDAY_RULES_CHANGED leaves custom interval alarm untouched");
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(1L), gateway.cancelledReminders,
                "HOLIDAY_RULES_CHANGED cancels advance reminder for shifted rest-day alarm");

        nextTrigger[0] = 6_000L;
        gateway.resetCounts();
        reconciler.reconcile(ReconcileReason.PACKAGE_REPLACED);
        AlarmDeliveryTestSupport.assertEquals(6_000L, store.findById(1L).nextTriggerAtMs,
                "PACKAGE_REPLACED refreshes statutory rest-day alarm");
        AlarmDeliveryTestSupport.assertEquals("interval", store.findById(2L).occurrenceId,
                "PACKAGE_REPLACED preserves unchanged custom interval alarm");

        nextTrigger[0] = 8_000L;
        gateway.resetCounts();
        reconciler.reconcile(ReconcileReason.APP_LAUNCH);
        AlarmDeliveryTestSupport.assertEquals(8_000L, store.findById(1L).nextTriggerAtMs,
                "APP_LAUNCH refreshes statutory rest-day alarm");
        AlarmDeliveryTestSupport.assertEquals("interval", store.findById(2L).occurrenceId,
                "APP_LAUNCH preserves unchanged custom interval alarm");
    }

    private static void validatesExpandedRepeatModesAndIntervalBounds() {
        for (int mode = 0; mode <= 4; mode++) {
            StoredAlarm valid = alarm(10L + mode, mode, 2_000L, "mode-" + mode);
            AlarmDeliveryTestSupport.assertEquals(mode, valid.repeatMode,
                    "StoredAlarm accepts repeatMode " + mode);
        }
        assertIllegalArgument(() -> alarm(20L, -1, 2_000L, "neg"), "rejects repeatMode -1");
        assertIllegalArgument(() -> alarm(21L, 5, 2_000L, "over"), "rejects repeatMode 5");

        StoredAlarm minInterval = alarm(22L, 4, 2_000L, "min").withIntervalSchedule(2, "2026-06-01");
        StoredAlarm maxInterval = alarm(23L, 4, 2_000L, "max").withIntervalSchedule(365, "2026-06-01");
        AlarmDeliveryTestSupport.assertEquals(2L, minInterval.intervalDays, "accepts intervalDays 2");
        AlarmDeliveryTestSupport.assertEquals(365L, maxInterval.intervalDays, "accepts intervalDays 365");

        assertIllegalArgument(() -> alarm(24L, 4, 2_000L, "bad").withIntervalSchedule(1, "2026-06-01"),
                "rejects intervalDays 1");
        assertIllegalArgument(() -> alarm(25L, 4, 2_000L, "bad").withIntervalSchedule(-2, "2026-06-01"),
                "rejects negative intervalDays");
        assertIllegalArgument(() -> alarm(26L, 4, 2_000L, "bad").withIntervalSchedule(366, "2026-06-01"),
                "rejects intervalDays 366");
    }

    private static void assertIllegalArgument(Runnable action, String message) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Expected IllegalArgumentException: " + message);
    }

    private static StoredAlarm alarm(long id, int repeatMode, long triggerAt, String occurrenceId) {
        return new StoredAlarm(id, 8, 0, true, repeatMode, repeatMode == 1 ? 127 : 0,
                "Alarm " + id, false, null, "Default", true, Collections.emptySet(),
                triggerAt, 1L, occurrenceId, "", MissedState.NONE, "");
    }

    private static final class FakeGateway implements AlarmRegistrationGateway {
        private long failAlarmId = -1L;
        private boolean exactAlarmAvailable = true;
        private int exactCapabilityChecks = 0;
        private final List<Long> scheduledIds = new ArrayList<>();
        private final List<Long> scheduledAdvanceIds = new ArrayList<>();
        private final List<Long> cancelledIds = new ArrayList<>();
        private final List<Long> cancelledReminders = new ArrayList<>();
        private final List<String> identities = new ArrayList<>();

        private void resetCounts() {
            exactCapabilityChecks = 0;
            scheduledIds.clear();
            scheduledAdvanceIds.clear();
            cancelledIds.clear();
            cancelledReminders.clear();
        }

        @Override
        public boolean canScheduleExactAlarms() {
            exactCapabilityChecks++;
            return exactAlarmAvailable;
        }

        @Override
        public Registration schedule(StoredAlarm alarm) {
            return schedule(alarm, canScheduleExactAlarms());
        }

        @Override
        public Registration schedule(StoredAlarm alarm, boolean exactAvailable) {
            scheduledIds.add(alarm.id);
            identities.add(alarm.occurrenceId);
            RegistrationMode mode = alarm.id == failAlarmId
                    ? RegistrationMode.NOT_REGISTERED
                    : (exactAvailable
                            ? RegistrationMode.EXACT_ALARM_CLOCK
                            : RegistrationMode.BEST_EFFORT_IDLE_ALLOWED);
            return new Registration(alarm.id, alarm.occurrenceId, alarm.nextTriggerAtMs, mode,
                    (int) alarm.id, AlarmDeliveryPolicy.ACTION_ALARM_TRIGGER,
                    "alarm://trigger/" + alarm.id, mode == RegistrationMode.NOT_REGISTERED
                            ? "injected registration failure" : "");
        }

        @Override
        public void cancel(long alarmId) {
            cancelledIds.add(alarmId);
        }

        @Override
        public void scheduleAdvanceNotification(StoredAlarm alarm, long triggerAtMs) {
            scheduledAdvanceIds.add(alarm.id);
        }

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
            if (outcomeId == null) {
                return;
            }
            acknowledgeMissedOutcomes(Collections.singletonList(outcomeId));
        }

        @Override
        public synchronized void acknowledgeMissedOutcomes(Collection<String> outcomeIds) {
            if (outcomeIds == null || outcomeIds.isEmpty()) {
                return;
            }
            Set<String> targetIds = new HashSet<>();
            for (String outcomeId : outcomeIds) {
                if (outcomeId != null) {
                    targetIds.add(outcomeId);
                }
            }
            if (targetIds.isEmpty()) {
                return;
            }
            outcomes.removeIf(outcome -> targetIds.contains(outcome.outcomeId));
        }
    }

    private static final class CountingBatchStore implements AlarmScheduleStore {
        private final Map<Long, StoredAlarm> alarms = new LinkedHashMap<>();
        private final List<MissedAlarmOutcome> outcomes = new ArrayList<>();
        private int batchWrites;
        private int singleWrites;
        private boolean failBatchCommit;

        void seed(StoredAlarm alarm) {
            alarms.put(alarm.id, alarm);
        }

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
            singleWrites++;
            alarms.put(alarm.id, alarm);
        }

        @Override
        public synchronized void delete(long alarmId) {
            singleWrites++;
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
            singleWrites++;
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
        public synchronized void applyBatch(
                List<MissedAlarmOutcome> batchOutcomes,
                List<StoredAlarm> updatedAlarms,
                List<Long> deletedAlarmIds) {
            batchWrites++;
            if (failBatchCommit) {
                throw new IllegalStateException("simulated batch commit failure");
            }
            if (batchOutcomes != null) {
                for (MissedAlarmOutcome outcome : batchOutcomes) {
                    boolean exists = outcomes.stream()
                            .anyMatch(o -> o.outcomeId.equals(outcome.outcomeId));
                    if (!exists) {
                        outcomes.add(outcome);
                    }
                }
            }
            if (updatedAlarms != null) {
                for (StoredAlarm alarm : updatedAlarms) {
                    alarms.put(alarm.id, alarm);
                }
            }
            if (deletedAlarmIds != null) {
                for (Long alarmId : deletedAlarmIds) {
                    alarms.remove(alarmId);
                }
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
