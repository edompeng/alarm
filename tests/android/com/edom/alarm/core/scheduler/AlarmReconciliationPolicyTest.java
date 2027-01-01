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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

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
        sameIdReplacementDuringReconcileAndSingleReconcileDiscardsStalePlan();
        concurrentDeleteDuringReconcileDoesNotResurrectAlarm();
        stalePlanNeverCancelsOrOverwritesNewerGatewayRegistrations();
        exhaustedConflictRetriesReturnIncompleteWithoutStaleGatewayCalls();
        perAlarmGatewayLocksPreserveOrderWithoutBlockingOtherAlarms();
        timeChangedCalculationConcurrentUpdateTo40000NeverRevertsTo30000();
        appResumeRetriesAfterScheduleFollowingOccurrenceFailure();
        appResumeInLockSkipCheckDetectsConcurrentFollowingOccurrenceFailure();
        directGatewayCallersSerializeWithReconcilerPerAlarmLock();
        scheduleFollowingOccurrenceRejectsConcurrentReplacementAndDeletion();
        skipTodayClaimTransitionAndSnoozeRollbackRejectConcurrentWrites();
        claimHandoffProtectedAcrossBatchSingleAndConflictRetry();
        abandonedClaimCrashResidueRecoversAfterGraceAndReceiverValidatesReread();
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

        // A fresh reconciler has no verified registration records yet, so its first APP_RESUME
        // registers all 50 enabled alarms; subsequent APP_RESUME skips all 50 unchanged alarms.
        FakeGateway directGateway = new FakeGateway();
        AlarmScheduleReconciler freshReconciler = new AlarmScheduleReconciler(
                store, (alarm, now, zone) -> alarm.nextTriggerAtMs, directGateway,
                () -> 1_000L, () -> ZoneId.of("UTC"));
        ReconcileReport firstDirectResume = freshReconciler.reconcile(ReconcileReason.APP_RESUME);
        AlarmDeliveryTestSupport.assertEquals(50L, directGateway.scheduledIds.size(),
                "first APP_RESUME without verified registrations registers all 50 enabled alarms");
        AlarmDeliveryTestSupport.assertEquals(50L, directGateway.scheduledAdvanceIds.size(),
                "first APP_RESUME without verified registrations schedules advance notifications");
        AlarmDeliveryTestSupport.assertEquals(
                ProtectionLevel.FULL,
                AlarmDeliveryPolicy.deriveProtection(fullCapabilities, firstDirectResume, enabledIds),
                "first direct APP_RESUME establishes ProtectionLevel.FULL");

        directGateway.resetCounts();
        ReconcileReport secondDirectResume = freshReconciler.reconcile(ReconcileReason.APP_RESUME);
        AlarmDeliveryTestSupport.assertEquals(0L, directGateway.scheduledIds.size(),
                "subsequent APP_RESUME skips all 50 confirmed unchanged enabled alarms");
        AlarmDeliveryTestSupport.assertEquals(0L, directGateway.scheduledAdvanceIds.size(),
                "subsequent APP_RESUME skips advance notifications for confirmed unchanged alarms");
        AlarmDeliveryTestSupport.assertEquals(
                ProtectionLevel.FULL,
                AlarmDeliveryPolicy.deriveProtection(fullCapabilities, secondDirectResume, enabledIds),
                "subsequent direct APP_RESUME preserves ProtectionLevel.FULL");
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

    private static void sameIdReplacementDuringReconcileAndSingleReconcileDiscardsStalePlan() {
        // 1. Batch reconcile: concurrent edit/import replaces alarm 1 with the same ID between
        // loadAll() and applyBatchIfUnchanged().
        SynchronizedAlarmScheduleStore backing = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        backing.save(alarm(1L, 1, 5_000L, "1:1:5000"));
        StoredAlarm replacement = new StoredAlarm(
                1L, 9, 30, true, 1, 127, "Imported Replacement", false, null, "Default", true,
                Collections.emptySet(), 0L, 10L, "", "", MissedState.NONE, "");
        AtomicBoolean injected = new AtomicBoolean(false);
        HookedStore store = new HookedStore(backing);
        store.beforeConditionalBatch = () -> {
            if (injected.compareAndSet(false, true)) {
                backing.save(replacement);
            }
        };
        FakeGateway gateway = new FakeGateway();
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store,
                (a, now, zone) -> a.hour == 9 ? 19_000L : 8_000L,
                gateway,
                () -> 1_000L,
                () -> ZoneId.of("UTC"));

        ReconcileReport report = reconciler.reconcile(ReconcileReason.TIMEZONE_CHANGED);
        AlarmDeliveryTestSupport.assertTrue(report.completed,
                "reconcile recovers after same-ID replacement conflict");
        AlarmDeliveryTestSupport.assertEquals(2L, store.conditionalBatchAttempts,
                "stale batch was rejected and recomputed once");
        StoredAlarm finalAlarm = backing.findById(1L);
        AlarmDeliveryTestSupport.assertEquals("Imported Replacement", finalAlarm.label,
                "same-ID replacement label is preserved");
        AlarmDeliveryTestSupport.assertEquals(9L, finalAlarm.hour,
                "same-ID replacement hour is preserved");
        AlarmDeliveryTestSupport.assertEquals(19_000L, finalAlarm.nextTriggerAtMs,
                "reconcile commits trigger time computed for replacement");
        AlarmDeliveryTestSupport.assertEquals(1L, gateway.scheduledIds.size(),
                "gateway schedules only once using the replacement plan");
        AlarmDeliveryTestSupport.assertEquals(finalAlarm.occurrenceId, gateway.identities.get(0),
                "gateway registers replacement occurrence, never stale occurrence");

        // 2. Single-item reconcileAlarm: same-ID replacement before applyBatchIfUnchanged().
        SynchronizedAlarmScheduleStore singleBacking = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        singleBacking.save(alarm(7L, 1, 0L, ""));
        StoredAlarm edited = new StoredAlarm(
                7L, 10, 15, true, 1, 127, "Concurrent Edit", false, null, "Default", true,
                Collections.emptySet(), 0L, 4L, "", "", MissedState.NONE, "");
        AtomicBoolean singleInjected = new AtomicBoolean(false);
        HookedStore singleStore = new HookedStore(singleBacking);
        singleStore.beforeConditionalBatch = () -> {
            if (singleInjected.compareAndSet(false, true)) {
                singleBacking.save(edited);
            }
        };
        FakeGateway singleGateway = new FakeGateway();
        AlarmScheduleReconciler singleReconciler = new AlarmScheduleReconciler(
                singleStore,
                (a, now, zone) -> a.hour == 10 ? 25_000L : 12_000L,
                singleGateway,
                () -> 1_000L,
                () -> ZoneId.of("UTC"));

        ReconcileReport singleReport = singleReconciler.reconcileAlarm(7L);
        AlarmDeliveryTestSupport.assertTrue(singleReport.completed,
                "reconcileAlarm recovers after same-ID replacement conflict");
        AlarmDeliveryTestSupport.assertEquals(2L, singleStore.conditionalBatchAttempts,
                "single-item stale batch was rejected and recomputed once");
        StoredAlarm persistedSingle = singleBacking.findById(7L);
        AlarmDeliveryTestSupport.assertEquals("Concurrent Edit", persistedSingle.label,
                "reconcileAlarm preserves concurrent same-ID edit");
        AlarmDeliveryTestSupport.assertEquals(25_000L, persistedSingle.nextTriggerAtMs,
                "reconcileAlarm schedules edited alarm trigger time");
        AlarmDeliveryTestSupport.assertEquals(1L, singleGateway.scheduledIds.size(),
                "reconcileAlarm schedules only the latest replacement");
        AlarmDeliveryTestSupport.assertEquals(
                persistedSingle.occurrenceId, singleGateway.identities.get(0),
                "reconcileAlarm never schedules stale occurrence");
    }

    private static void concurrentDeleteDuringReconcileDoesNotResurrectAlarm() {
        // 1. Batch reconcile: alarm 1 is expired (would be disabled + missed outcome), alarm 2
        // shifts. Alarm 1 is deleted concurrently before Phase 2 commit.
        SynchronizedAlarmScheduleStore backing = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        backing.save(alarm(1L, 0, 500L, "1:1:500"));
        backing.save(alarm(2L, 1, 5_000L, "2:1:5000"));
        AtomicBoolean deleted = new AtomicBoolean(false);
        HookedStore store = new HookedStore(backing);
        store.beforeConditionalBatch = () -> {
            if (deleted.compareAndSet(false, true)) {
                backing.delete(1L);
            }
        };
        FakeGateway gateway = new FakeGateway();
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store,
                (a, now, zone) -> 15_000L + a.id,
                gateway,
                () -> 1_000L,
                () -> ZoneId.of("UTC"));

        ReconcileReport report = reconciler.reconcile(ReconcileReason.TIMEZONE_CHANGED);
        AlarmDeliveryTestSupport.assertTrue(report.completed,
                "reconcile completes after concurrent delete conflict");
        AlarmDeliveryTestSupport.assertEquals(null, backing.findById(1L),
                "concurrently deleted alarm is never resurrected by stale applyBatch");
        AlarmDeliveryTestSupport.assertTrue(backing.loadPendingMissedOutcomes().isEmpty(),
                "no stale missed outcome is recorded for concurrently deleted alarm");
        AlarmDeliveryTestSupport.assertEquals(15_002L, backing.findById(2L).nextTriggerAtMs,
                "surviving alarm is still updated on retry");
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(2L), gateway.scheduledIds,
                "only surviving alarm is scheduled on gateway");

        // 2. Single-item reconcileAlarm: alarm 9 is deleted before Phase 2 commit.
        SynchronizedAlarmScheduleStore singleBacking = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        singleBacking.save(alarm(9L, 1, 0L, ""));
        AtomicBoolean singleDeleted = new AtomicBoolean(false);
        HookedStore singleStore = new HookedStore(singleBacking);
        singleStore.beforeConditionalBatch = () -> {
            if (singleDeleted.compareAndSet(false, true)) {
                singleBacking.delete(9L);
            }
        };
        FakeGateway singleGateway = new FakeGateway();
        AlarmScheduleReconciler singleReconciler = new AlarmScheduleReconciler(
                singleStore,
                (a, now, zone) -> 20_000L,
                singleGateway,
                () -> 1_000L,
                () -> ZoneId.of("UTC"));

        ReconcileReport singleReport = singleReconciler.reconcileAlarm(9L);
        AlarmDeliveryTestSupport.assertTrue(singleReport.completed,
                "reconcileAlarm completes after concurrent delete");
        AlarmDeliveryTestSupport.assertEquals(null, singleBacking.findById(9L),
                "reconcileAlarm does not resurrect concurrently deleted alarm");
        AlarmDeliveryTestSupport.assertTrue(singleGateway.scheduledIds.isEmpty(),
                "reconcileAlarm does not schedule deleted alarm");
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(9L), singleGateway.cancelledIds,
                "reconcileAlarm retry cancels deleted alarm cleanly");
    }

    private static void stalePlanNeverCancelsOrOverwritesNewerGatewayRegistrations() {
        // Case A: Stale SCHEDULE plan must not overwrite a newer registration committed between
        // Phase 2 and Phase 3.
        SynchronizedAlarmScheduleStore backingA = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        backingA.save(alarm(1L, 1, 5_000L, "1:1:5000"));
        FakeGateway gatewayA = new FakeGateway();
        AtomicBoolean racedA = new AtomicBoolean(false);
        HookedStore storeA = new HookedStore(backingA);
        storeA.afterConditionalBatchSuccess = () -> {
            if (racedA.compareAndSet(false, true)) {
                StoredAlarm newer = alarm(1L, 1, 12_000L, "1:5:12000");
                backingA.save(newer);
                gatewayA.schedule(newer, true);
            }
        };
        AlarmScheduleReconciler reconcilerA = new AlarmScheduleReconciler(
                storeA,
                (a, now, zone) -> a.occurrenceId.equals("1:5:12000") ? 12_000L : 8_000L,
                gatewayA,
                () -> 1_000L,
                () -> ZoneId.of("UTC"));

        ReconcileReport reportA = reconcilerA.reconcile(ReconcileReason.TIMEZONE_CHANGED);
        AlarmDeliveryTestSupport.assertTrue(reportA.completed,
                "reconcile retries and completes after Phase 3 schedule conflict");
        for (String identity : gatewayA.identities) {
            AlarmDeliveryTestSupport.assertFalse(identity.endsWith(":8000"),
                    "stale 8000ms occurrence must never overwrite newer gateway registration");
        }
        AlarmDeliveryTestSupport.assertEquals(
                "1:5:12000", gatewayA.identities.get(gatewayA.identities.size() - 1),
                "newer registration remains active on gateway");

        // Case B: Stale CANCEL_ONLY plan in batch reconcile (expired alarm disabled in Phase 2)
        // must not cancel a newer same-ID enabled alarm registered before Phase 3.
        SynchronizedAlarmScheduleStore backingB = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        backingB.save(alarm(2L, 0, 500L, "2:1:500"));
        FakeGateway gatewayB = new FakeGateway();
        AtomicBoolean racedB = new AtomicBoolean(false);
        HookedStore storeB = new HookedStore(backingB);
        storeB.afterConditionalBatchSuccess = () -> {
            if (racedB.compareAndSet(false, true)) {
                StoredAlarm recreated = alarm(2L, 1, 20_000L, "2:9:20000");
                backingB.save(recreated);
                gatewayB.schedule(recreated, true);
            }
        };
        AlarmScheduleReconciler reconcilerB = new AlarmScheduleReconciler(
                storeB,
                (a, now, zone) -> 20_000L,
                gatewayB,
                () -> 1_000L,
                () -> ZoneId.of("UTC"));

        ReconcileReport reportB = reconcilerB.reconcile(ReconcileReason.APP_LAUNCH);
        AlarmDeliveryTestSupport.assertTrue(reportB.completed,
                "reconcile retries and completes after Phase 3 cancel conflict");
        AlarmDeliveryTestSupport.assertTrue(gatewayB.cancelledIds.isEmpty(),
                "stale CANCEL_ONLY plan must never cancel newer same-ID registration");
        AlarmDeliveryTestSupport.assertEquals(
                "2:9:20000", gatewayB.identities.get(gatewayB.identities.size() - 1),
                "newer same-ID registration is preserved");

        // Case C: Stale cancel in single-item reconcileAlarm (target initially disabled/missing)
        // must not cancel a concurrently re-enabled alarm registered before gateway.cancel().
        SynchronizedAlarmScheduleStore backingC = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        backingC.save(alarm(3L, 1, 5_000L, "3:1:5000").withEnabled(false));
        FakeGateway gatewayC = new FakeGateway();
        AtomicBoolean racedC = new AtomicBoolean(false);
        HookedStore storeC = new HookedStore(backingC);
        storeC.afterLoadAll = () -> {
            if (racedC.compareAndSet(false, true)) {
                StoredAlarm reenabled = alarm(3L, 1, 30_000L, "3:2:30000");
                backingC.save(reenabled);
                gatewayC.schedule(reenabled, true);
            }
        };
        AlarmScheduleReconciler reconcilerC = new AlarmScheduleReconciler(
                storeC,
                (a, now, zone) -> 30_000L,
                gatewayC,
                () -> 1_000L,
                () -> ZoneId.of("UTC"));

        ReconcileReport reportC = reconcilerC.reconcileAlarm(3L);
        AlarmDeliveryTestSupport.assertTrue(reportC.completed,
                "reconcileAlarm retries and completes after cancel conflict");
        AlarmDeliveryTestSupport.assertTrue(gatewayC.cancelledIds.isEmpty(),
                "reconcileAlarm must not cancel concurrently re-enabled alarm");
        AlarmDeliveryTestSupport.assertEquals(
                "3:2:30000", gatewayC.identities.get(gatewayC.identities.size() - 1),
                "re-enabled alarm registration is preserved");
    }

    private static void exhaustedConflictRetriesReturnIncompleteWithoutStaleGatewayCalls() {
        // Persistent concurrent writer mutates the store before every conditional batch commit.
        SynchronizedAlarmScheduleStore backing = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        backing.save(alarm(1L, 1, 5_000L, "1:1:5000"));
        AtomicInteger version = new AtomicInteger(2);
        HookedStore store = new HookedStore(backing);
        store.beforeConditionalBatch = () -> {
            int nextGen = version.getAndIncrement();
            backing.save(alarm(1L, 1, 5_000L + nextGen, "1:" + nextGen + ":" + (5_000L + nextGen)));
        };
        FakeGateway gateway = new FakeGateway();
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store,
                (a, now, zone) -> 99_000L,
                gateway,
                () -> 1_000L,
                () -> ZoneId.of("UTC"));

        ReconcileReport batchReport = reconciler.reconcile(ReconcileReason.TIMEZONE_CHANGED);
        AlarmDeliveryTestSupport.assertFalse(batchReport.completed,
                "batch reconcile returns completed=false when bounded conflict retries are exhausted");
        AlarmDeliveryTestSupport.assertEquals(
                AlarmScheduleReconciler.MAX_CONFLICT_RETRIES + 1L,
                store.conditionalBatchAttempts,
                "batch reconcile stops after bounded retry limit");
        AlarmDeliveryTestSupport.assertTrue(gateway.scheduledIds.isEmpty(),
                "no stale gateway schedules execute when conflict retries are exhausted");
        AlarmDeliveryTestSupport.assertTrue(gateway.cancelledIds.isEmpty(),
                "no stale gateway cancels execute when conflict retries are exhausted");

        backing.save(alarm(1L, 1, 0L, ""));
        store.beforeConditionalBatch = () -> {
            int nextGen = version.getAndIncrement();
            backing.save(new StoredAlarm(
                    1L, 8, nextGen % 60, true, 1, 127, "Edited " + nextGen, false,
                    null, "Default", true, Collections.emptySet(),
                    0L, nextGen, "", "", MissedState.NONE, ""));
        };
        store.conditionalBatchAttempts = 0;
        ReconcileReport singleReport = reconciler.reconcileAlarm(1L);
        AlarmDeliveryTestSupport.assertFalse(singleReport.completed,
                "reconcileAlarm returns completed=false when bounded conflict retries are exhausted");
        AlarmDeliveryTestSupport.assertEquals(
                AlarmScheduleReconciler.MAX_CONFLICT_RETRIES + 1L,
                store.conditionalBatchAttempts,
                "reconcileAlarm stops after bounded retry limit");
        AlarmDeliveryTestSupport.assertTrue(gateway.scheduledIds.isEmpty(),
                "reconcileAlarm executes no stale gateway calls on exhausted retries");
    }

    private static void perAlarmGatewayLocksPreserveOrderWithoutBlockingOtherAlarms() {
        SynchronizedAlarmScheduleStore store = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        store.save(alarm(1L, 1, 10_000L, "1:1:10000"));
        store.save(alarm(2L, 1, 20_000L, "2:1:20000"));

        CountDownLatch alarm1InGateway = new CountDownLatch(1);
        CountDownLatch releaseAlarm1 = new CountDownLatch(1);
        List<String> alarm1ScheduleOrder = Collections.synchronizedList(new ArrayList<>());
        AlarmRegistrationGateway blockingGateway = new AlarmRegistrationGateway() {
            @Override
            public Registration schedule(StoredAlarm alarm) {
                return schedule(alarm, true);
            }

            @Override
            public Registration schedule(StoredAlarm alarm, boolean exactAvailable) {
                if (alarm.id == 1L && "1:1:10000".equals(alarm.occurrenceId)) {
                    alarm1InGateway.countDown();
                    try {
                        releaseAlarm1.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                if (alarm.id == 1L) {
                    alarm1ScheduleOrder.add(alarm.occurrenceId);
                }
                return new Registration(alarm.id, alarm.occurrenceId, alarm.nextTriggerAtMs,
                        RegistrationMode.EXACT_ALARM_CLOCK, (int) alarm.id,
                        AlarmDeliveryPolicy.ACTION_ALARM_TRIGGER,
                        "alarm://trigger/" + alarm.id, "");
            }

            @Override
            public void cancel(long alarmId) {}

            @Override
            public void scheduleAdvanceNotification(StoredAlarm alarm, long triggerAtMs) {}

            @Override
            public void cancelAdvanceNotification(long alarmId) {}
        };

        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store,
                (a, now, zone) -> a.nextTriggerAtMs,
                blockingGateway,
                () -> 1_000L,
                () -> ZoneId.of("UTC"));

        AtomicReference<Throwable> threadError = new AtomicReference<>();
        Thread t1 = new Thread(() -> {
            try {
                reconciler.reconcileAlarm(1L);
            } catch (Throwable t) {
                threadError.set(t);
            }
        });
        t1.start();

        try {
            AlarmDeliveryTestSupport.assertTrue(
                    alarm1InGateway.await(5, TimeUnit.SECONDS),
                    "thread 1 entered gateway.schedule for alarm 1");

            // Different alarm ID (2L) must complete immediately without blocking on alarm 1's lock.
            ReconcileReport otherAlarmReport = reconciler.reconcileAlarm(2L);
            AlarmDeliveryTestSupport.assertTrue(otherAlarmReport.completed,
                    "reconcileAlarm for alarm 2 completes while alarm 1 is inside gateway");

            // Concurrent update + reconcileAlarm for the same alarm 1 serializes behind thread 1
            // so the newer registration always lands last.
            store.save(alarm(1L, 1, 99_000L, "1:9:99000"));
            Thread t3 = new Thread(() -> {
                try {
                    reconciler.reconcileAlarm(1L);
                } catch (Throwable t) {
                    threadError.set(t);
                }
            });
            t3.start();
            releaseAlarm1.countDown();
            t1.join(5_000L);
            t3.join(5_000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted during concurrency test", e);
        }

        AlarmDeliveryTestSupport.assertEquals(null, threadError.get(),
                "concurrent reconciler threads completed without errors");
        AlarmDeliveryTestSupport.assertEquals(2L, alarm1ScheduleOrder.size(),
                "both alarm 1 gateway registrations executed in serialized order");
        AlarmDeliveryTestSupport.assertEquals("1:9:99000", alarm1ScheduleOrder.get(1),
                "newer alarm 1 registration is guaranteed to be applied last");
    }

    private static void timeChangedCalculationConcurrentUpdateTo40000NeverRevertsTo30000() {
        SynchronizedAlarmScheduleStore store = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        store.save(alarm(1L, 1, 20_000L, "1:1:20000"));
        FakeGateway gateway = new FakeGateway();
        AtomicBoolean updatedDuringCalculation = new AtomicBoolean(false);
        NextOccurrenceCalculator calculator = (alarm, now, zone) -> {
            if (alarm.id == 1L && updatedDuringCalculation.compareAndSet(false, true)) {
                // Concurrent writer updates alarm 1 to 40000 and registers it on the gateway
                // while TIME_CHANGED calculation is computing stale 30000.
                StoredAlarm updated = alarm(1L, 1, 40_000L, "1:2:40000");
                store.save(updated);
                gateway.schedule(updated, true);
                return 30_000L;
            }
            return alarm.nextTriggerAtMs;
        };
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store, calculator, gateway, () -> 1_000L, () -> ZoneId.of("UTC"));

        ReconcileReport report = reconciler.reconcile(ReconcileReason.TIME_CHANGED);
        AlarmDeliveryTestSupport.assertTrue(report.completed,
                "TIME_CHANGED reconcile retries and completes after concurrent update to 40000");
        StoredAlarm persisted = store.findById(1L);
        AlarmDeliveryTestSupport.assertEquals(40_000L, persisted.nextTriggerAtMs,
                "stale TIME_CHANGED batch must not overwrite store back to 30000");
        AlarmDeliveryTestSupport.assertEquals("1:2:40000", persisted.occurrenceId,
                "store retains the 40000 occurrence identity");
        for (Long triggerAt : gateway.scheduledTriggerTimes) {
            AlarmDeliveryTestSupport.assertFalse(triggerAt == 30_000L,
                    "stale 30000 trigger time must never be registered on the gateway");
        }
        AlarmDeliveryTestSupport.assertEquals(
                40_000L,
                gateway.scheduledTriggerTimes.get(gateway.scheduledTriggerTimes.size() - 1)
                        .longValue(),
                "system registration remains at 40000");
    }

    private static void appResumeRetriesAfterScheduleFollowingOccurrenceFailure() {
        // Case 1: scheduleFollowingOccurrence saves occurrence B and schedule(B) fails with
        // reconciler notification. APP_RESUME retries B while skipping 49 confirmed alarms.
        FakeStore store = new FakeStore();
        List<Long> enabledIds = new ArrayList<>();
        store.save(alarm(1L, 1, 10_000L, "1:1:10000"));
        enabledIds.add(1L);
        for (long id = 2L; id <= 50L; id++) {
            store.save(alarm(id, 1, 50_000L + id * 1_000L, id + ":1:" + (50_000L + id * 1_000L)));
            enabledIds.add(id);
        }
        FakeGateway gateway = new FakeGateway();
        NextOccurrenceCalculator calculator = (alarm, now, zone) ->
                alarm.id == 1L ? 20_000L : alarm.nextTriggerAtMs;
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store, calculator, gateway, () -> 1_000L, () -> ZoneId.of("UTC"));
        CapabilitySnapshot fullCapabilities = new CapabilitySnapshot(true, true, true, 1_000L);

        ReconcileReport launch = reconciler.reconcile(ReconcileReason.APP_LAUNCH);
        AlarmDeliveryTestSupport.assertTrue(launch.completed && launch.failedAlarmIds.isEmpty(),
                "initial APP_LAUNCH confirms all 50 alarms");

        // Trigger alarm 1 -> scheduleFollowingOccurrence saves occurrence B (20000), schedule(B) fails.
        gateway.resetCounts();
        gateway.failAlarmId = 1L;
        StoredAlarm claimedA = store.findById(1L).withClaimedOccurrence("1:1:10000");
        store.save(claimedA);
        Registration followingFail = AlarmDeliveryPolicy.scheduleFollowingOccurrence(
                store, calculator, gateway, reconciler, claimedA, 10_000L, ZoneId.of("UTC"));
        AlarmDeliveryTestSupport.assertFalse(followingFail.isRegistered(),
                "initial schedule(B) fails as injected");
        StoredAlarm savedB = store.findById(1L);
        AlarmDeliveryTestSupport.assertEquals(20_000L, savedB.nextTriggerAtMs,
                "occurrence B is saved in the store");

        // APP_RESUME while gateway still fails: must retry B and report failure (never fake success).
        gateway.resetCounts();
        ReconcileReport stillFailingResume = reconciler.reconcile(ReconcileReason.APP_RESUME);
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(1L), gateway.scheduledIds,
                "APP_RESUME retries failed occurrence B while skipping 49 confirmed alarms");
        AlarmDeliveryTestSupport.assertEquals(
                Collections.singletonList(1L), stillFailingResume.failedAlarmIds,
                "APP_RESUME reports alarm 1 failure when retry still fails");
        Registration failedEntryB = findRegistration(stillFailingResume.entries, 1L);
        AlarmDeliveryTestSupport.assertTrue(failedEntryB != null && !failedEntryB.isRegistered(),
                "APP_RESUME entries must not report success for failed occurrence B");

        // Gateway recovers: APP_RESUME retries B and succeeds, still skipping 49 confirmed alarms.
        gateway.failAlarmId = -1L;
        gateway.resetCounts();
        ReconcileReport recoveredResume = reconciler.reconcile(ReconcileReason.APP_RESUME);
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(1L), gateway.scheduledIds,
                "APP_RESUME retries B and skips 49 unchanged confirmed alarms");
        AlarmDeliveryTestSupport.assertEquals(
                Collections.singletonList(1L), gateway.scheduledAdvanceIds,
                "APP_RESUME schedules advance notification for recovered occurrence B");
        AlarmDeliveryTestSupport.assertTrue(recoveredResume.failedAlarmIds.isEmpty(),
                "recovered APP_RESUME has no failed alarms");
        Registration successEntryB = findRegistration(recoveredResume.entries, 1L);
        AlarmDeliveryTestSupport.assertTrue(
                successEntryB != null && successEntryB.isRegistered()
                        && savedB.occurrenceId.equals(successEntryB.occurrenceId)
                        && successEntryB.triggerAtMs == 20_000L,
                "APP_RESUME entry confirms occurrence B registration");
        AlarmDeliveryTestSupport.assertEquals(
                ProtectionLevel.FULL,
                AlarmDeliveryPolicy.deriveProtection(fullCapabilities, recoveredResume, enabledIds),
                "protection returns to FULL once B is registered");

        // Subsequent APP_RESUME skips all 50 confirmed alarms including B.
        gateway.resetCounts();
        ReconcileReport stableResume = reconciler.reconcile(ReconcileReason.APP_RESUME);
        AlarmDeliveryTestSupport.assertEquals(0L, gateway.scheduledIds.size(),
                "subsequent APP_RESUME skips all 50 confirmed alarms including B");
        AlarmDeliveryTestSupport.assertEquals(50L, stableResume.entries.size(),
                "subsequent APP_RESUME reports all 50 confirmed entries");

        // Case 2: Even if reconciler was NOT notified during scheduleFollowingOccurrence (null),
        // APP_RESUME still retries because verified record only matches occurrence A, not B.
        FakeStore unnotifiedStore = new FakeStore();
        unnotifiedStore.save(alarm(1L, 1, 10_000L, "1:1:10000"));
        FakeGateway unnotifiedGateway = new FakeGateway();
        AlarmScheduleReconciler unnotifiedReconciler = new AlarmScheduleReconciler(
                unnotifiedStore, (a, now, zone) -> 20_000L, unnotifiedGateway,
                () -> 1_000L, () -> ZoneId.of("UTC"));
        unnotifiedReconciler.reconcile(ReconcileReason.APP_LAUNCH);

        unnotifiedGateway.failAlarmId = 1L;
        StoredAlarm unnotifiedClaimedA = unnotifiedStore.findById(1L)
                .withClaimedOccurrence("1:1:10000");
        unnotifiedStore.save(unnotifiedClaimedA);
        Registration unnotifiedFail = AlarmDeliveryPolicy.scheduleFollowingOccurrence(
                unnotifiedStore,
                (a, now, zone) -> 20_000L,
                unnotifiedGateway,
                null,
                unnotifiedClaimedA,
                10_000L,
                ZoneId.of("UTC"));
        AlarmDeliveryTestSupport.assertFalse(unnotifiedFail.isRegistered(),
                "unnotified schedule(B) fails");

        unnotifiedGateway.failAlarmId = -1L;
        unnotifiedGateway.resetCounts();
        ReconcileReport unnotifiedResume = unnotifiedReconciler.reconcile(ReconcileReason.APP_RESUME);
        AlarmDeliveryTestSupport.assertEquals(
                Collections.singletonList(1L), unnotifiedGateway.scheduledIds,
                "APP_RESUME retries unverified occurrence B even without prior failure callback");
        AlarmDeliveryTestSupport.assertTrue(
                unnotifiedResume.failedAlarmIds.isEmpty()
                        && unnotifiedResume.entries.get(0).isRegistered()
                        && unnotifiedResume.entries.get(0).triggerAtMs == 20_000L,
                "unnotified APP_RESUME retry succeeds for occurrence B");

        // Case 3: Capability/mode mismatch forces retry even for same occurrence and trigger time.
        FakeStore modeStore = new FakeStore();
        modeStore.save(alarm(1L, 1, 10_000L, "1:1:10000"));
        FakeGateway modeGateway = new FakeGateway();
        modeGateway.exactAlarmAvailable = false;
        AlarmScheduleReconciler modeReconciler = new AlarmScheduleReconciler(
                modeStore, (a, now, zone) -> 20_000L, modeGateway,
                () -> 1_000L, () -> ZoneId.of("UTC"));
        StoredAlarm modeClaimedA = modeStore.findById(1L).withClaimedOccurrence("1:1:10000");
        modeStore.save(modeClaimedA);
        Registration bestEffortB = AlarmDeliveryPolicy.scheduleFollowingOccurrence(
                modeStore,
                (a, now, zone) -> 20_000L,
                modeGateway,
                modeReconciler,
                modeClaimedA,
                10_000L,
                ZoneId.of("UTC"));
        AlarmDeliveryTestSupport.assertEquals(
                RegistrationMode.BEST_EFFORT_IDLE_ALLOWED, bestEffortB.mode,
                "occurrence B initially registered as best-effort");

        modeGateway.exactAlarmAvailable = true;
        modeGateway.resetCounts();
        ReconcileReport upgraded = modeReconciler.reconcile(ReconcileReason.APP_RESUME);
        AlarmDeliveryTestSupport.assertEquals(Collections.singletonList(1L), modeGateway.scheduledIds,
                "APP_RESUME retries when verified registration mode does not match exact capability");
        AlarmDeliveryTestSupport.assertEquals(
                RegistrationMode.EXACT_ALARM_CLOCK, upgraded.entries.get(0).mode,
                "APP_RESUME upgrades registration to EXACT_ALARM_CLOCK");
    }

    private static void appResumeInLockSkipCheckDetectsConcurrentFollowingOccurrenceFailure() {
        SynchronizedAlarmScheduleStore backing = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        backing.save(alarm(1L, 1, 10_000L, "1:1:10000"));
        FakeGateway gateway = new FakeGateway();
        HookedStore store = new HookedStore(backing);
        NextOccurrenceCalculator calculator = (alarm, now, zone) ->
                alarm.id == 1L ? 20_000L : alarm.nextTriggerAtMs;
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store, calculator, gateway, () -> 1_000L, () -> ZoneId.of("UTC"));

        ReconcileReport launch = reconciler.reconcile(ReconcileReason.APP_LAUNCH);
        AlarmDeliveryTestSupport.assertTrue(launch.completed && launch.failedAlarmIds.isEmpty(),
                "initial APP_LAUNCH confirms occurrence A");

        // During APP_RESUME, after Phase 1 loads occurrence A (which matches the prior verified
        // record), scheduleFollowingOccurrence saves occurrence B and fails schedule(B), then
        // gateway recovers. The in-lock skip check must detect the mismatch and retry B.
        AtomicBoolean raced = new AtomicBoolean(false);
        store.afterLoadAll = () -> {
            if (raced.compareAndSet(false, true)) {
                gateway.failAlarmId = 1L;
                StoredAlarm claimedA = backing.findById(1L).withClaimedOccurrence("1:1:10000");
                backing.save(claimedA);
                Registration failB = AlarmDeliveryPolicy.scheduleFollowingOccurrence(
                        backing,
                        calculator,
                        gateway,
                        reconciler,
                        claimedA,
                        10_000L,
                        ZoneId.of("UTC"));
                AlarmDeliveryTestSupport.assertFalse(failB.isRegistered(),
                        "injected schedule(B) failure during APP_RESUME");
                gateway.failAlarmId = -1L;
            }
        };

        gateway.resetCounts();
        ReconcileReport resume = reconciler.reconcile(ReconcileReason.APP_RESUME);
        AlarmDeliveryTestSupport.assertTrue(resume.completed && resume.failedAlarmIds.isEmpty(),
                "APP_RESUME detects stale skip under lock, retries, and succeeds for B");
        AlarmDeliveryTestSupport.assertEquals(
                20_000L,
                gateway.scheduledTriggerTimes.get(gateway.scheduledTriggerTimes.size() - 1)
                        .longValue(),
                "APP_RESUME schedules occurrence B instead of skipping with stale A");
        Registration entry = findRegistration(resume.entries, 1L);
        AlarmDeliveryTestSupport.assertTrue(
                entry != null && entry.isRegistered() && entry.triggerAtMs == 20_000L,
                "APP_RESUME reports confirmed registration for occurrence B");
    }

    private static void directGatewayCallersSerializeWithReconcilerPerAlarmLock() {
        // Subcase A: reconciler (old A) holds gatewayLockFor(1L) inside gateway.schedule(A) while
        // scheduleFollowingOccurrence saves B and schedules B. Shared lock guarantees B lands last.
        SynchronizedAlarmScheduleStore storeA = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        storeA.save(alarm(1L, 1, 10_000L, "1:1:10000"));
        CountDownLatch inGatewayA = new CountDownLatch(1);
        CountDownLatch releaseA = new CountDownLatch(1);
        List<String> eventsA = Collections.synchronizedList(new ArrayList<>());
        AlarmRegistrationGateway gatewayA = new AlarmRegistrationGateway() {
            @Override
            public Registration schedule(StoredAlarm alarm) {
                return schedule(alarm, true);
            }

            @Override
            public Registration schedule(StoredAlarm alarm, boolean exactAvailable) {
                if ("1:1:10000".equals(alarm.occurrenceId)) {
                    inGatewayA.countDown();
                    try {
                        releaseA.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                eventsA.add("schedule:" + alarm.occurrenceId + "@" + alarm.nextTriggerAtMs);
                return new Registration(alarm.id, alarm.occurrenceId, alarm.nextTriggerAtMs,
                        RegistrationMode.EXACT_ALARM_CLOCK, (int) alarm.id,
                        AlarmDeliveryPolicy.ACTION_ALARM_TRIGGER,
                        "alarm://trigger/" + alarm.id, "");
            }

            @Override
            public void cancel(long alarmId) {
                eventsA.add("cancel:" + alarmId);
            }

            @Override
            public void scheduleAdvanceNotification(StoredAlarm alarm, long triggerAtMs) {}

            @Override
            public void cancelAdvanceNotification(long alarmId) {}
        };
        CountDownLatch calcADone = new CountDownLatch(1);
        NextOccurrenceCalculator calcA = (alarm, now, zone) -> {
            if (alarm.id == 1L) {
                calcADone.countDown();
                return 20_000L;
            }
            return alarm.nextTriggerAtMs;
        };
        AlarmScheduleReconciler reconcilerA = new AlarmScheduleReconciler(
                storeA, calcA, gatewayA, () -> 1_000L, () -> ZoneId.of("UTC"));
        AtomicReference<Throwable> errorRef = new AtomicReference<>();

        Thread tReconcileA = new Thread(() -> {
            try {
                reconcilerA.reconcile(ReconcileReason.APP_LAUNCH);
            } catch (Throwable t) {
                errorRef.set(t);
            }
        });
        tReconcileA.start();
        try {
            AlarmDeliveryTestSupport.assertTrue(
                    inGatewayA.await(5, TimeUnit.SECONDS),
                    "reconciler entered gateway.schedule(A)");
            StoredAlarm originalA = storeA.findById(1L);
            Thread tFollowing = new Thread(() -> {
                try {
                    AlarmDeliveryPolicy.scheduleFollowingOccurrence(
                            storeA, calcA, gatewayA, reconcilerA, originalA, 10_000L, ZoneId.of("UTC"));
                } catch (Throwable t) {
                    errorRef.set(t);
                }
            });
            tFollowing.start();
            AlarmDeliveryTestSupport.assertTrue(
                    calcADone.await(5, TimeUnit.SECONDS),
                    "scheduleFollowingOccurrence computed next trigger time");
            // Give tFollowing a moment to block on gatewayLockFor(1L).
            Thread.sleep(50);
            AlarmDeliveryTestSupport.assertTrue(eventsA.isEmpty(),
                    "scheduleFollowingOccurrence did not call gateway.schedule(B) while reconciler held lock");
            releaseA.countDown();
            tReconcileA.join(5_000L);
            tFollowing.join(5_000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted during subcase A", e);
        }
        AlarmDeliveryTestSupport.assertEquals(null, errorRef.get(), "subcase A had no thread errors");
        AlarmDeliveryTestSupport.assertEquals(20_000L, storeA.findById(1L).nextTriggerAtMs,
                "store holds occurrence B after serialized scheduleFollowingOccurrence");
        AlarmDeliveryTestSupport.assertEquals(2L, eventsA.size(),
                "both schedules serialized cleanly");
        AlarmDeliveryTestSupport.assertTrue(
                eventsA.get(0).endsWith("@10000") && eventsA.get(1).endsWith("@20000"),
                "occurrence B is guaranteed to land after stale occurrence A");

        // Subcase B: reconciler (old A) vs registerSnooze (snoozed B) share gatewayLockFor(2L).
        SynchronizedAlarmScheduleStore storeB = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        StoredAlarm origB = alarm(2L, 1, 10_000L, "2:1:10000").withClaimedOccurrence("2:1:10000");
        storeB.save(origB);
        CountDownLatch inGatewayB = new CountDownLatch(1);
        CountDownLatch releaseB = new CountDownLatch(1);
        List<String> eventsB = Collections.synchronizedList(new ArrayList<>());
        AlarmRegistrationGateway gatewayB = new AlarmRegistrationGateway() {
            @Override
            public Registration schedule(StoredAlarm alarm) {
                return schedule(alarm, true);
            }

            @Override
            public Registration schedule(StoredAlarm alarm, boolean exactAvailable) {
                if ("2:1:10000".equals(alarm.occurrenceId)) {
                    inGatewayB.countDown();
                    try {
                        releaseB.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                eventsB.add("schedule:" + alarm.occurrenceId + "@" + alarm.nextTriggerAtMs);
                return new Registration(alarm.id, alarm.occurrenceId, alarm.nextTriggerAtMs,
                        RegistrationMode.EXACT_ALARM_CLOCK, (int) alarm.id,
                        AlarmDeliveryPolicy.ACTION_ALARM_TRIGGER,
                        "alarm://trigger/" + alarm.id, "");
            }

            @Override
            public void cancel(long alarmId) {
                eventsB.add("cancel:" + alarmId);
            }

            @Override
            public void scheduleAdvanceNotification(StoredAlarm alarm, long triggerAtMs) {}

            @Override
            public void cancelAdvanceNotification(long alarmId) {}
        };
        AlarmScheduleReconciler reconcilerB = new AlarmScheduleReconciler(
                storeB, (a, now, zone) -> a.nextTriggerAtMs, gatewayB,
                () -> 1_000L, () -> ZoneId.of("UTC"));
        Thread tReconcileB = new Thread(() -> {
            try {
                reconcilerB.reconcile(ReconcileReason.APP_LAUNCH);
            } catch (Throwable t) {
                errorRef.set(t);
            }
        });
        tReconcileB.start();
        try {
            AlarmDeliveryTestSupport.assertTrue(
                    inGatewayB.await(5, TimeUnit.SECONDS),
                    "reconciler entered gateway.schedule for alarm 2");
            StoredAlarm snoozedB = origB.withOccurrence(15_000L, 2L).withSnoozeCount(1);
            storeB.save(snoozedB);
            Thread tSnooze = new Thread(() -> {
                try {
                    AlarmDeliveryPolicy.registerSnooze(
                            storeB, gatewayB, reconcilerB, origB, snoozedB, 1_000L);
                } catch (Throwable t) {
                    errorRef.set(t);
                }
            });
            tSnooze.start();
            releaseB.countDown();
            tReconcileB.join(5_000L);
            tSnooze.join(5_000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted during subcase B", e);
        }
        AlarmDeliveryTestSupport.assertEquals(null, errorRef.get(), "subcase B had no thread errors");
        AlarmDeliveryTestSupport.assertEquals(2L, eventsB.size(),
                "reconciler and registerSnooze serialized on shared lock");
        AlarmDeliveryTestSupport.assertTrue(
                eventsB.get(1).endsWith("@15000"),
                "snoozed occurrence lands last and is not overwritten by old A");

        // Subcase C: reconciler vs skipTodayOneTime share gatewayLockFor(3L), and stale
        // skipTodayOneTime never cancels a newer occurrence.
        SynchronizedAlarmScheduleStore storeC = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        storeC.save(alarm(3L, 0, 10_000L, "3:1:10000"));
        CountDownLatch inGatewayC = new CountDownLatch(1);
        CountDownLatch releaseC = new CountDownLatch(1);
        List<String> eventsC = Collections.synchronizedList(new ArrayList<>());
        AlarmRegistrationGateway gatewayC = new AlarmRegistrationGateway() {
            @Override
            public Registration schedule(StoredAlarm alarm) {
                return schedule(alarm, true);
            }

            @Override
            public Registration schedule(StoredAlarm alarm, boolean exactAvailable) {
                if ("3:1:10000".equals(alarm.occurrenceId)) {
                    inGatewayC.countDown();
                    try {
                        releaseC.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                eventsC.add("schedule:" + alarm.occurrenceId);
                return new Registration(alarm.id, alarm.occurrenceId, alarm.nextTriggerAtMs,
                        RegistrationMode.EXACT_ALARM_CLOCK, (int) alarm.id,
                        AlarmDeliveryPolicy.ACTION_ALARM_TRIGGER,
                        "alarm://trigger/" + alarm.id, "");
            }

            @Override
            public void cancel(long alarmId) {
                eventsC.add("cancel:" + alarmId);
            }

            @Override
            public void scheduleAdvanceNotification(StoredAlarm alarm, long triggerAtMs) {}

            @Override
            public void cancelAdvanceNotification(long alarmId) {}
        };
        AlarmScheduleReconciler reconcilerC = new AlarmScheduleReconciler(
                storeC, (a, now, zone) -> a.nextTriggerAtMs, gatewayC,
                () -> 1_000L, () -> ZoneId.of("UTC"));
        Thread tReconcileC = new Thread(() -> {
            try {
                reconcilerC.reconcile(ReconcileReason.APP_LAUNCH);
            } catch (Throwable t) {
                errorRef.set(t);
            }
        });
        tReconcileC.start();
        try {
            AlarmDeliveryTestSupport.assertTrue(
                    inGatewayC.await(5, TimeUnit.SECONDS),
                    "reconciler entered gateway.schedule for alarm 3");
            Thread tSkip = new Thread(() -> {
                try {
                    AlarmDeliveryPolicy.skipTodayOneTime(
                            storeC, gatewayC, reconcilerC, 3L, "3:1:10000", 10_000L, false);
                } catch (Throwable t) {
                    errorRef.set(t);
                }
            });
            tSkip.start();
            releaseC.countDown();
            tReconcileC.join(5_000L);
            tSkip.join(5_000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted during subcase C", e);
        }
        AlarmDeliveryTestSupport.assertEquals(null, errorRef.get(), "subcase C had no thread errors");
        AlarmDeliveryTestSupport.assertFalse(storeC.findById(3L).enabled,
                "skipTodayOneTime disables one-time alarm");
        AlarmDeliveryTestSupport.assertEquals("cancel:3", eventsC.get(eventsC.size() - 1),
                "skipTodayOneTime cancel runs after reconciler schedule");

        // Stale skipTodayOneTime for an older occurrence must not cancel a newer re-enabled alarm.
        storeC.save(alarm(3L, 0, 30_000L, "3:2:30000"));
        int eventsBeforeStaleSkip = eventsC.size();
        AlarmDeliveryPolicy.skipTodayOneTime(
                storeC, gatewayC, reconcilerC, 3L, "3:1:10000", 10_000L, false);
        AlarmDeliveryTestSupport.assertTrue(storeC.findById(3L).enabled,
                "stale skipTodayOneTime does not disable newer occurrence");
        AlarmDeliveryTestSupport.assertEquals(eventsBeforeStaleSkip, eventsC.size(),
                "stale skipTodayOneTime issues no gateway cancel");
    }

    private static void scheduleFollowingOccurrenceRejectsConcurrentReplacementAndDeletion() {
        // Case 1: Concurrent same-ID replacement to 40000 during calculator returning 30000.
        SynchronizedAlarmScheduleStore storeReplace = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        StoredAlarm original = alarm(1L, 1, 20_000L, "1:1:20000");
        storeReplace.save(original);
        FakeGateway gatewayReplace = new FakeGateway();
        AlarmScheduleReconciler reconcilerReplace = new AlarmScheduleReconciler(
                storeReplace, (a, now, zone) -> a.nextTriggerAtMs, gatewayReplace,
                () -> 1_000L, () -> ZoneId.of("UTC"));
        NextOccurrenceCalculator racingReplaceCalc = (a, now, zone) -> {
            StoredAlarm replacement = alarm(1L, 1, 40_000L, "1:2:40000");
            storeReplace.save(replacement);
            return 30_000L;
        };
        Registration replaceResult = AlarmDeliveryPolicy.scheduleFollowingOccurrence(
                storeReplace, racingReplaceCalc, gatewayReplace, reconcilerReplace,
                original, 1_000L, ZoneId.of("UTC"));
        AlarmDeliveryTestSupport.assertFalse(replaceResult.isRegistered(),
                "scheduleFollowingOccurrence aborts when alarm was replaced during calculation");
        AlarmDeliveryTestSupport.assertEquals(40_000L, storeReplace.findById(1L).nextTriggerAtMs,
                "store retains concurrent replacement 40000 instead of stale 30000");
        AlarmDeliveryTestSupport.assertEquals("1:2:40000", storeReplace.findById(1L).occurrenceId,
                "store retains replacement occurrenceId");
        AlarmDeliveryTestSupport.assertTrue(gatewayReplace.scheduledIds.isEmpty(),
                "stale 30000 is never registered on the gateway");

        // Case 2: Concurrent delete(id) during calculator returning 30000 must not resurrect.
        SynchronizedAlarmScheduleStore storeDelete = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        storeDelete.save(original);
        FakeGateway gatewayDelete = new FakeGateway();
        AlarmScheduleReconciler reconcilerDelete = new AlarmScheduleReconciler(
                storeDelete, (a, now, zone) -> a.nextTriggerAtMs, gatewayDelete,
                () -> 1_000L, () -> ZoneId.of("UTC"));
        NextOccurrenceCalculator racingDeleteCalc = (a, now, zone) -> {
            storeDelete.delete(1L);
            return 30_000L;
        };
        Registration deleteResult = AlarmDeliveryPolicy.scheduleFollowingOccurrence(
                storeDelete, racingDeleteCalc, gatewayDelete, reconcilerDelete,
                original, 1_000L, ZoneId.of("UTC"));
        AlarmDeliveryTestSupport.assertFalse(deleteResult.isRegistered(),
                "scheduleFollowingOccurrence aborts when alarm was deleted during calculation");
        AlarmDeliveryTestSupport.assertEquals(0L, storeDelete.loadAll().size(),
                "deleted alarm is never resurrected (0 alarms remain)");
        AlarmDeliveryTestSupport.assertTrue(gatewayDelete.scheduledIds.isEmpty(),
                "deleted alarm is never registered on the gateway");
    }

    private static void skipTodayClaimTransitionAndSnoozeRollbackRejectConcurrentWrites() {
        // 1. skipTodayRecurring: single atomic conditional write on happy path, rejects concurrent
        //    replacement and concurrent deletion without overwriting or resurrecting.
        InMemoryStorePersistence skipPersistence = new InMemoryStorePersistence();
        SynchronizedAlarmScheduleStore skipStore = new SynchronizedAlarmScheduleStore(skipPersistence);
        StoredAlarm recurring = alarm(10L, 1, 20_000L, "10:1:20000");
        skipStore.save(recurring);
        FakeGateway skipGateway = new FakeGateway();
        AlarmScheduleReconciler skipReconciler = new AlarmScheduleReconciler(
                skipStore, (a, now, zone) -> a.nextTriggerAtMs, skipGateway,
                () -> 1_000L, () -> ZoneId.of("UTC"));
        skipPersistence.writeCount = 0;
        Registration skippedReg = AlarmDeliveryPolicy.skipTodayRecurring(
                skipStore, (a, now, zone) -> 90_000L, skipGateway, skipReconciler,
                10L, "10:1:20000", 20_000L, 1_000L, ZoneId.of("UTC"));
        AlarmDeliveryTestSupport.assertTrue(skippedReg != null && skippedReg.isRegistered(),
                "skipTodayRecurring registers next occurrence on happy path");
        AlarmDeliveryTestSupport.assertEquals(1L, skipPersistence.writeCount,
                "skipTodayRecurring persists skipped date and next occurrence in one atomic write");
        AlarmDeliveryTestSupport.assertEquals(90_000L, skipStore.findById(10L).nextTriggerAtMs,
                "skipTodayRecurring advances trigger time");
        AlarmDeliveryTestSupport.assertFalse(skipStore.findById(10L).skippedDates.isEmpty(),
                "skipTodayRecurring records skipped date");

        // 1b. skipTodayRecurring concurrent replacement during calculator.
        StoredAlarm beforeReplaceSkip = skipStore.findById(10L);
        skipGateway.resetCounts();
        Registration skipReplaceConflict = AlarmDeliveryPolicy.skipTodayRecurring(
                skipStore,
                (a, now, zone) -> {
                    skipStore.save(alarm(10L, 1, 150_000L, "10:9:150000"));
                    return 120_000L;
                },
                skipGateway,
                skipReconciler,
                10L,
                beforeReplaceSkip.occurrenceId,
                beforeReplaceSkip.nextTriggerAtMs,
                1_000L,
                ZoneId.of("UTC"));
        AlarmDeliveryTestSupport.assertFalse(skipReplaceConflict.isRegistered(),
                "skipTodayRecurring aborts on concurrent replacement");
        AlarmDeliveryTestSupport.assertEquals(150_000L, skipStore.findById(10L).nextTriggerAtMs,
                "skipTodayRecurring preserves concurrent replacement");
        AlarmDeliveryTestSupport.assertTrue(skipGateway.scheduledIds.isEmpty(),
                "skipTodayRecurring does not register stale occurrence after replacement");

        // 1c. skipTodayRecurring concurrent deletion during calculator.
        StoredAlarm beforeDeleteSkip = skipStore.findById(10L);
        skipGateway.resetCounts();
        Registration skipDeleteConflict = AlarmDeliveryPolicy.skipTodayRecurring(
                skipStore,
                (a, now, zone) -> {
                    skipStore.delete(10L);
                    return 200_000L;
                },
                skipGateway,
                skipReconciler,
                10L,
                beforeDeleteSkip.occurrenceId,
                beforeDeleteSkip.nextTriggerAtMs,
                1_000L,
                ZoneId.of("UTC"));
        AlarmDeliveryTestSupport.assertFalse(skipDeleteConflict.isRegistered(),
                "skipTodayRecurring aborts on concurrent deletion");
        AlarmDeliveryTestSupport.assertEquals(0L, skipStore.loadAll().size(),
                "skipTodayRecurring never resurrects deleted alarm");
        AlarmDeliveryTestSupport.assertTrue(skipGateway.scheduledIds.isEmpty(),
                "skipTodayRecurring does not register deleted alarm");

        // 2. skipTodayOneTime: concurrent replacement/deletion before conditional write aborts.
        SynchronizedAlarmScheduleStore oneTimeBacking = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        oneTimeBacking.save(alarm(11L, 0, 20_000L, "11:1:20000"));
        HookedStore oneTimeStore = new HookedStore(oneTimeBacking);
        FakeGateway oneTimeGateway = new FakeGateway();
        oneTimeStore.beforeConditionalAlarm = () ->
                oneTimeBacking.save(alarm(11L, 0, 40_000L, "11:2:40000"));
        boolean deletedOnReplace = AlarmDeliveryPolicy.skipTodayOneTime(
                oneTimeStore, oneTimeGateway, null, 11L, "11:1:20000", 20_000L, true);
        AlarmDeliveryTestSupport.assertFalse(deletedOnReplace,
                "skipTodayOneTime does not delete concurrently replaced alarm");
        AlarmDeliveryTestSupport.assertEquals(40_000L, oneTimeBacking.findById(11L).nextTriggerAtMs,
                "skipTodayOneTime preserves concurrent replacement");
        AlarmDeliveryTestSupport.assertTrue(oneTimeGateway.cancelledIds.isEmpty(),
                "skipTodayOneTime does not cancel replacement on gateway");

        oneTimeStore.beforeConditionalAlarm = () -> oneTimeBacking.delete(11L);
        boolean disabledOnDelete = AlarmDeliveryPolicy.skipTodayOneTime(
                oneTimeStore, oneTimeGateway, null, 11L, "11:2:40000", 40_000L, false);
        AlarmDeliveryTestSupport.assertFalse(disabledOnDelete,
                "skipTodayOneTime does not resurrect concurrently deleted alarm");
        AlarmDeliveryTestSupport.assertEquals(0L, oneTimeBacking.loadAll().size(),
                "deleted one-time alarm stays deleted");
        AlarmDeliveryTestSupport.assertTrue(oneTimeGateway.cancelledIds.isEmpty(),
                "skipTodayOneTime issues no cancel after concurrent deletion conflict");

        // 3. disableClaimedOneTimeOccurrence (transitionClaimedOccurrence): rejects replacement/delete.
        SynchronizedAlarmScheduleStore claimStore = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        StoredAlarm claimedOnce = alarm(12L, 0, 20_000L, "12:1:20000")
                .withClaimedOccurrence("12:1:20000");
        claimStore.save(alarm(12L, 0, 40_000L, "12:2:40000"));
        AlarmDeliveryTestSupport.assertFalse(
                AlarmDeliveryPolicy.disableClaimedOneTimeOccurrence(claimStore, null, claimedOnce),
                "disableClaimedOneTimeOccurrence rejects stale disable after replacement");
        AlarmDeliveryTestSupport.assertTrue(claimStore.findById(12L).enabled,
                "concurrent replacement remains enabled");
        claimStore.delete(12L);
        AlarmDeliveryTestSupport.assertFalse(
                AlarmDeliveryPolicy.disableClaimedOneTimeOccurrence(claimStore, null, claimedOnce),
                "disableClaimedOneTimeOccurrence never resurrects deleted alarm");
        AlarmDeliveryTestSupport.assertEquals(0L, claimStore.loadAll().size(),
                "deleted one-time alarm is not resurrected by transitionClaimedOccurrence");

        // 4. registerSnooze failure rollback: must not overwrite concurrent replacement or resurrect.
        SynchronizedAlarmScheduleStore snoozeStore = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        StoredAlarm claimed = alarm(13L, 1, 90_000L, "13:1:90000")
                .withClaimedOccurrence("13:0:1000").withSnoozeCount(1);
        StoredAlarm snoozed = claimed.withOccurrence(5_000L, 2L).withSnoozeCount(2);
        snoozeStore.save(snoozed);
        List<String> snoozeGatewayEvents = new ArrayList<>();
        AlarmRegistrationGateway racingReplaceSnoozeGateway = new AlarmRegistrationGateway() {
            @Override
            public Registration schedule(StoredAlarm alarm) {
                snoozeGatewayEvents.add("schedule:" + alarm.occurrenceId);
                if (alarm.occurrenceId.equals(snoozed.occurrenceId)) {
                    // Concurrent replacement while snooze registration is failing.
                    snoozeStore.save(alarm(13L, 1, 180_000L, "13:9:180000"));
                }
                return new Registration(alarm.id, alarm.occurrenceId, alarm.nextTriggerAtMs,
                        RegistrationMode.NOT_REGISTERED, (int) alarm.id,
                        AlarmDeliveryPolicy.ACTION_ALARM_TRIGGER,
                        "alarm://trigger/" + alarm.id, "injected failure");
            }

            @Override
            public void cancel(long alarmId) {}

            @Override
            public void scheduleAdvanceNotification(StoredAlarm alarm, long triggerAtMs) {}

            @Override
            public void cancelAdvanceNotification(long alarmId) {}
        };
        Registration snoozeReplaceFail = AlarmDeliveryPolicy.registerSnooze(
                snoozeStore, racingReplaceSnoozeGateway, null, claimed, snoozed, 1_000L);
        AlarmDeliveryTestSupport.assertFalse(snoozeReplaceFail.isRegistered(),
                "snooze registration failure is returned");
        AlarmDeliveryTestSupport.assertEquals(180_000L, snoozeStore.findById(13L).nextTriggerAtMs,
                "failed snooze rollback must not overwrite concurrent replacement");
        AlarmDeliveryTestSupport.assertEquals(1L, snoozeGatewayEvents.size(),
                "failed snooze rollback must not re-schedule stale claimed occurrence after replacement");

        // 4b. registerSnooze failure rollback after concurrent delete must not resurrect.
        snoozeStore.save(snoozed);
        snoozeGatewayEvents.clear();
        AlarmRegistrationGateway racingDeleteSnoozeGateway = new AlarmRegistrationGateway() {
            @Override
            public Registration schedule(StoredAlarm alarm) {
                snoozeGatewayEvents.add("schedule:" + alarm.occurrenceId);
                if (alarm.occurrenceId.equals(snoozed.occurrenceId)) {
                    snoozeStore.delete(13L);
                }
                return new Registration(alarm.id, alarm.occurrenceId, alarm.nextTriggerAtMs,
                        RegistrationMode.NOT_REGISTERED, (int) alarm.id,
                        AlarmDeliveryPolicy.ACTION_ALARM_TRIGGER,
                        "alarm://trigger/" + alarm.id, "injected failure");
            }

            @Override
            public void cancel(long alarmId) {}

            @Override
            public void scheduleAdvanceNotification(StoredAlarm alarm, long triggerAtMs) {}

            @Override
            public void cancelAdvanceNotification(long alarmId) {}
        };
        Registration snoozeDeleteFail = AlarmDeliveryPolicy.registerSnooze(
                snoozeStore, racingDeleteSnoozeGateway, null, claimed, snoozed, 1_000L);
        AlarmDeliveryTestSupport.assertFalse(snoozeDeleteFail.isRegistered(),
                "snooze registration failure is returned after concurrent delete");
        AlarmDeliveryTestSupport.assertEquals(0L, snoozeStore.loadAll().size(),
                "failed snooze rollback never resurrects deleted alarm");
        AlarmDeliveryTestSupport.assertEquals(1L, snoozeGatewayEvents.size(),
                "failed snooze rollback does not re-schedule deleted alarm");
    }

    private static void claimHandoffProtectedAcrossBatchSingleAndConflictRetry() {
        ZoneId utc = ZoneId.of("UTC");

        // Subcase A: Direct BACKUP_RESTORED batch reconcile and single reconcileAlarm during the
        // transient window between claimOccurrence and transitionClaimedOccurrence (recurring,
        // one-time with deleteExpired=true, and quick nap).
        SynchronizedAlarmScheduleStore store = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        StoredAlarm recurring = alarm(1L, 1, 20_000L, "1:1:20000");
        StoredAlarm oneTime = alarm(2L, 0, 20_000L, "2:1:20000");
        StoredAlarm quickNap = new StoredAlarm(3L, 8, 0, true, 0, 0, "Nap", true, null, "",
                true, Collections.emptySet(), 20_000L, 1L, "3:1:20000", "", MissedState.NONE, "");
        store.save(recurring);
        store.save(oneTime);
        store.save(quickNap);

        AlarmDeliveryTestSupport.assertEquals(ClaimResult.CLAIMED,
                store.claimOccurrence(1L, "1:1:20000", 20_000L, "1970-01-01"),
                "recurring alarm claims occurrence");
        AlarmDeliveryTestSupport.assertEquals(ClaimResult.CLAIMED,
                store.claimOccurrence(2L, "2:1:20000", 20_000L, "1970-01-01"),
                "one-time alarm claims occurrence");
        AlarmDeliveryTestSupport.assertEquals(ClaimResult.CLAIMED,
                store.claimOccurrence(3L, "3:1:20000", 20_000L, "1970-01-01"),
                "quick nap claims occurrence");

        FakeGateway gateway = new FakeGateway();
        NextOccurrenceCalculator calc40k = (alarm, now, zone) -> 40_000L;
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store, calc40k, gateway, () -> 20_001L, () -> utc, alarm -> true);

        ReconcileReport batchReport = reconciler.reconcile(ReconcileReason.BACKUP_RESTORED);
        AlarmDeliveryTestSupport.assertTrue(batchReport.completed,
                "BACKUP_RESTORED reconcile completes while deferring claimed handoffs");
        AlarmDeliveryTestSupport.assertTrue(store.loadPendingMissedOutcomes().isEmpty(),
                "claimed handoffs must not record missed outcomes during batch reconcile");
        AlarmDeliveryTestSupport.assertTrue(
                AlarmDeliveryPolicy.ownsClaim(store.findById(1L), "1:1:20000"),
                "recurring alarm keeps claim during batch reconcile handoff");
        AlarmDeliveryTestSupport.assertTrue(
                AlarmDeliveryPolicy.ownsClaim(store.findById(2L), "2:1:20000"),
                "one-time alarm keeps claim and is not deleted during batch reconcile handoff");
        AlarmDeliveryTestSupport.assertTrue(
                store.findById(3L) != null
                        && AlarmDeliveryPolicy.ownsClaim(store.findById(3L), "3:1:20000"),
                "quick nap is not deleted and keeps claim during batch reconcile handoff");
        AlarmDeliveryTestSupport.assertTrue(gateway.scheduledIds.isEmpty() && gateway.cancelledIds.isEmpty(),
                "deferred claim handoffs issue no gateway schedule or cancel calls");

        // Single-alarm reconcileAlarm must also protect each alarm type.
        AlarmDeliveryTestSupport.assertTrue(reconciler.reconcileAlarm(1L).completed,
                "single reconcileAlarm completes for claimed recurring alarm");
        AlarmDeliveryTestSupport.assertTrue(reconciler.reconcileAlarm(2L).completed,
                "single reconcileAlarm completes for claimed one-time alarm");
        AlarmDeliveryTestSupport.assertTrue(reconciler.reconcileAlarm(3L).completed,
                "single reconcileAlarm completes for claimed quick nap");
        AlarmDeliveryTestSupport.assertTrue(store.loadPendingMissedOutcomes().isEmpty(),
                "single reconcileAlarm records no missed outcomes during claim handoff");
        AlarmDeliveryTestSupport.assertTrue(
                AlarmDeliveryPolicy.ownsClaim(store.findById(1L), "1:1:20000")
                        && AlarmDeliveryPolicy.ownsClaim(store.findById(2L), "2:1:20000")
                        && AlarmDeliveryPolicy.ownsClaim(store.findById(3L), "3:1:20000"),
                "all three alarm types retain claim after single reconcileAlarm");

        // Receiver now completes transitionClaimedOccurrence for all three.
        Registration recReg = AlarmDeliveryPolicy.transitionClaimedOccurrence(
                store, calc40k, gateway, reconciler, store.findById(1L), "1:1:20000", 20_000L, 20_001L, utc);
        AlarmDeliveryPolicy.transitionClaimedOccurrence(
                store, calc40k, gateway, reconciler, store.findById(2L), "2:1:20000", 20_000L, 20_001L, utc);
        AlarmDeliveryPolicy.transitionClaimedOccurrence(
                store, calc40k, gateway, reconciler, store.findById(3L), "3:1:20000", 20_000L, 20_001L, utc);
        AlarmDeliveryTestSupport.assertTrue(recReg != null && recReg.isRegistered(),
                "recurring alarm registers following occurrence after deferred reconcile");
        AlarmDeliveryTestSupport.assertEquals(40_000L, store.findById(1L).nextTriggerAtMs,
                "recurring alarm advances to 40000");
        AlarmDeliveryTestSupport.assertTrue(
                AlarmDeliveryPolicy.ownsClaim(store.findById(1L), "1:1:20000"),
                "recurring alarm retains claim after transition");
        AlarmDeliveryTestSupport.assertFalse(store.findById(2L).enabled,
                "one-time alarm is disabled after transition");
        AlarmDeliveryTestSupport.assertTrue(
                AlarmDeliveryPolicy.ownsClaim(store.findById(2L), "2:1:20000"),
                "one-time alarm retains claim after transition");
        AlarmDeliveryTestSupport.assertTrue(
                store.findById(3L) != null && !store.findById(3L).enabled
                        && AlarmDeliveryPolicy.ownsClaim(store.findById(3L), "3:1:20000"),
                "quick nap is disabled (not deleted) and retains claim after transition");
        AlarmDeliveryTestSupport.assertTrue(store.loadPendingMissedOutcomes().isEmpty(),
                "no missed outcomes recorded across full handoff");

        // Subcase B: Real two-thread interleaving where reconcile(BACKUP_RESTORED) plans on an old
        // unclaimed snapshot, conflicts because Receiver claims concurrently, and retries while
        // Receiver is paused before transitionClaimedOccurrence.
        SynchronizedAlarmScheduleStore backing = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        backing.save(alarm(10L, 1, 20_000L, "10:1:20000"));
        backing.save(alarm(11L, 0, 20_000L, "11:1:20000"));
        backing.save(new StoredAlarm(12L, 8, 0, true, 0, 0, "Nap12", true, null, "",
                true, Collections.emptySet(), 20_000L, 1L, "12:1:20000", "", MissedState.NONE, ""));

        HookedStore hooked = new HookedStore(backing);
        FakeGateway interleavedGateway = new FakeGateway();
        AlarmScheduleReconciler interleavedReconciler = new AlarmScheduleReconciler(
                hooked, calc40k, interleavedGateway, () -> 20_001L, () -> utc, alarm -> true);

        CountDownLatch receiverClaimed = new CountDownLatch(1);
        CountDownLatch allowReceiverTransition = new CountDownLatch(1);
        AtomicReference<Throwable> receiverError = new AtomicReference<>();
        AtomicBoolean triggerStarted = new AtomicBoolean(false);
        Thread receiverThread = new Thread(() -> {
            AlarmScheduleReconciler.beginClaimHandoff(10L, "10:1:20000");
            AlarmScheduleReconciler.beginClaimHandoff(11L, "11:1:20000");
            AlarmScheduleReconciler.beginClaimHandoff(12L, "12:1:20000");
            try {
                backing.claimOccurrence(10L, "10:1:20000", 20_000L, "1970-01-01");
                backing.claimOccurrence(11L, "11:1:20000", 20_000L, "1970-01-01");
                backing.claimOccurrence(12L, "12:1:20000", 20_000L, "1970-01-01");
                receiverClaimed.countDown();
                if (!allowReceiverTransition.await(5L, TimeUnit.SECONDS)) {
                    throw new AssertionError("timed out waiting to finish receiver transition");
                }
                AlarmDeliveryPolicy.transitionClaimedOccurrence(
                        backing, calc40k, interleavedGateway, interleavedReconciler,
                        backing.findById(10L), "10:1:20000", 20_000L, 20_001L, utc);
                AlarmDeliveryPolicy.transitionClaimedOccurrence(
                        backing, calc40k, interleavedGateway, interleavedReconciler,
                        backing.findById(11L), "11:1:20000", 20_000L, 20_001L, utc);
                AlarmDeliveryPolicy.transitionClaimedOccurrence(
                        backing, calc40k, interleavedGateway, interleavedReconciler,
                        backing.findById(12L), "12:1:20000", 20_000L, 20_001L, utc);
            } catch (Throwable failure) {
                receiverError.set(failure);
            } finally {
                AlarmScheduleReconciler.endClaimHandoff(10L, "10:1:20000");
                AlarmScheduleReconciler.endClaimHandoff(11L, "11:1:20000");
                AlarmScheduleReconciler.endClaimHandoff(12L, "12:1:20000");
            }
        });

        hooked.beforeConditionalBatch = () -> {
            if (triggerStarted.compareAndSet(false, true)) {
                receiverThread.start();
                try {
                    AlarmDeliveryTestSupport.assertTrue(
                            receiverClaimed.await(5L, TimeUnit.SECONDS),
                            "receiver thread claimed all three alarms before batch commit");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(interrupted);
                }
            }
        };

        ReconcileReport retryReport = interleavedReconciler.reconcile(ReconcileReason.BACKUP_RESTORED);
        allowReceiverTransition.countDown();
        try {
            receiverThread.join(5_000L);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(interrupted);
        }
        AlarmDeliveryTestSupport.assertTrue(receiverError.get() == null,
                "interleaved receiver thread completed without error");
        AlarmDeliveryTestSupport.assertTrue(retryReport.completed,
                "reconcile completed after conflict retry");
        AlarmDeliveryTestSupport.assertEquals(1L, hooked.conditionalBatchAttempts,
                "first batch attempt conflicted and retry deferred claimed handoffs with no second write");
        AlarmDeliveryTestSupport.assertTrue(backing.loadPendingMissedOutcomes().isEmpty(),
                "conflict retry during claim handoff records zero missed outcomes");
        AlarmDeliveryTestSupport.assertEquals(40_000L, backing.findById(10L).nextTriggerAtMs,
                "recurring alarm advanced to 40000 by receiver");
        AlarmDeliveryTestSupport.assertTrue(
                AlarmDeliveryPolicy.ownsClaim(backing.findById(10L), "10:1:20000")
                        && AlarmDeliveryPolicy.ownsClaim(backing.findById(11L), "11:1:20000")
                        && backing.findById(12L) != null
                        && AlarmDeliveryPolicy.ownsClaim(backing.findById(12L), "12:1:20000"),
                "recurring, one-time, and quick nap all keep claim after conflict-retry interleaving");
        AlarmDeliveryTestSupport.assertFalse(
                AlarmScheduleReconciler.isActiveClaimHandoff(10L, "10:1:20000")
                        || AlarmScheduleReconciler.isActiveClaimHandoff(11L, "11:1:20000")
                        || AlarmScheduleReconciler.isActiveClaimHandoff(12L, "12:1:20000"),
                "in-process handoff markers are cleared in finally");

        // Subcase C: Active in-process handoff protects Doze-delayed trigger even beyond grace window.
        SynchronizedAlarmScheduleStore delayedStore = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        delayedStore.save(alarm(20L, 1, 20_000L, "20:1:20000"));
        long lateNowMs = 20_000L + AlarmScheduleReconciler.CLAIM_HANDOFF_GRACE_MS + 60_000L;
        AlarmScheduleReconciler delayedReconciler = new AlarmScheduleReconciler(
                delayedStore, calc40k, new FakeGateway(), () -> lateNowMs, () -> utc);
        AlarmScheduleReconciler.beginClaimHandoff(20L, "20:1:20000");
        try {
            delayedStore.claimOccurrence(20L, "20:1:20000", 20_000L, "1970-01-01");
            delayedReconciler.reconcile(ReconcileReason.BACKUP_RESTORED);
            delayedReconciler.reconcileAlarm(20L);
            AlarmDeliveryTestSupport.assertTrue(delayedStore.loadPendingMissedOutcomes().isEmpty(),
                    "in-process handoff protects delayed trigger beyond grace window");
            AlarmDeliveryTestSupport.assertTrue(
                    AlarmDeliveryPolicy.ownsClaim(delayedStore.findById(20L), "20:1:20000"),
                    "delayed trigger retains claim during active in-process handoff");
        } finally {
            AlarmScheduleReconciler.endClaimHandoff(20L, "20:1:20000");
        }
    }

    private static void abandonedClaimCrashResidueRecoversAfterGraceAndReceiverValidatesReread() {
        ZoneId utc = ZoneId.of("UTC");
        long afterGraceNowMs = 20_000L + AlarmScheduleReconciler.CLAIM_HANDOFF_GRACE_MS + 1L;
        NextOccurrenceCalculator calc90k = (alarm, now, zone) -> 90_000L;

        // Subcase A1: Batch reconcile recovers crash-residue claimed records past grace window.
        SynchronizedAlarmScheduleStore batchStore = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        batchStore.save(alarm(30L, 1, 20_000L, "30:1:20000").withClaimedOccurrence("30:1:20000"));
        batchStore.save(alarm(31L, 0, 20_000L, "31:1:20000").withClaimedOccurrence("31:1:20000"));
        batchStore.save(new StoredAlarm(32L, 8, 0, true, 0, 0, "OrphanNap", true, null, "",
                true, Collections.emptySet(), 20_000L, 1L, "32:1:20000", "32:1:20000",
                MissedState.NONE, ""));

        FakeGateway batchGateway = new FakeGateway();
        AlarmScheduleReconciler batchReconciler = new AlarmScheduleReconciler(
                batchStore, calc90k, batchGateway, () -> afterGraceNowMs, () -> utc);
        ReconcileReport recoveredBatch = batchReconciler.reconcile(ReconcileReason.APP_LAUNCH);
        AlarmDeliveryTestSupport.assertTrue(recoveredBatch.completed,
                "batch reconcile recovers orphaned crash-residue records");
        AlarmDeliveryTestSupport.assertEquals(3L, batchStore.loadPendingMissedOutcomes().size(),
                "all three orphaned crash-residue alarms record missed outcomes");
        AlarmDeliveryTestSupport.assertEquals(90_000L, batchStore.findById(30L).nextTriggerAtMs,
                "orphaned recurring alarm advances to next occurrence");
        AlarmDeliveryTestSupport.assertFalse(
                AlarmDeliveryPolicy.ownsClaim(batchStore.findById(30L), "30:1:20000"),
                "orphaned recurring alarm clears stale claim");
        AlarmDeliveryTestSupport.assertFalse(batchStore.findById(31L).enabled,
                "orphaned one-time alarm is disabled");
        AlarmDeliveryTestSupport.assertFalse(
                AlarmDeliveryPolicy.ownsClaim(batchStore.findById(31L), "31:1:20000"),
                "orphaned one-time alarm clears stale claim");
        AlarmDeliveryTestSupport.assertTrue(batchStore.findById(32L) == null,
                "orphaned quick nap is deleted after grace window");

        // Subcase A2: Single reconcileAlarm also recovers crash-residue records past grace window.
        SynchronizedAlarmScheduleStore singleStore = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        singleStore.save(alarm(40L, 1, 20_000L, "40:1:20000").withClaimedOccurrence("40:1:20000"));
        singleStore.save(alarm(41L, 0, 20_000L, "41:1:20000").withClaimedOccurrence("41:1:20000"));
        singleStore.save(new StoredAlarm(42L, 8, 0, true, 0, 0, "OrphanNap42", true, null, "",
                true, Collections.emptySet(), 20_000L, 1L, "42:1:20000", "42:1:20000",
                MissedState.NONE, ""));

        AlarmScheduleReconciler singleReconciler = new AlarmScheduleReconciler(
                singleStore, calc90k, new FakeGateway(), () -> afterGraceNowMs, () -> utc);
        AlarmDeliveryTestSupport.assertTrue(singleReconciler.reconcileAlarm(40L).completed,
                "single reconcileAlarm recovers orphaned recurring alarm");
        AlarmDeliveryTestSupport.assertTrue(singleReconciler.reconcileAlarm(41L).completed,
                "single reconcileAlarm recovers orphaned one-time alarm");
        AlarmDeliveryTestSupport.assertTrue(singleReconciler.reconcileAlarm(42L).completed,
                "single reconcileAlarm recovers orphaned quick nap");
        AlarmDeliveryTestSupport.assertEquals(3L, singleStore.loadPendingMissedOutcomes().size(),
                "single reconcileAlarm records missed outcomes for all three orphaned alarms");
        AlarmDeliveryTestSupport.assertEquals(90_000L, singleStore.findById(40L).nextTriggerAtMs,
                "single reconcileAlarm advances orphaned recurring alarm");
        AlarmDeliveryTestSupport.assertFalse(singleStore.findById(41L).enabled,
                "single reconcileAlarm disables orphaned one-time alarm");
        AlarmDeliveryTestSupport.assertTrue(singleStore.findById(42L) == null,
                "single reconcileAlarm deletes orphaned quick nap");

        // Subcase B: Receiver re-read rejects same-ID replacement before transitioning.
        SynchronizedAlarmScheduleStore replaceStore = new SynchronizedAlarmScheduleStore(
                new InMemoryStorePersistence());
        replaceStore.save(alarm(50L, 1, 20_000L, "50:1:20000"));
        AlarmDeliveryTestSupport.assertEquals(ClaimResult.CLAIMED,
                replaceStore.claimOccurrence(50L, "50:1:20000", 20_000L, "1970-01-01"),
                "original recurring alarm claimed");
        // Same-ID replacement happens between claimOccurrence and Receiver's findById re-read.
        StoredAlarm replacementRecurring = alarm(50L, 1, 60_000L, "50:9:60000");
        replaceStore.save(replacementRecurring);
        StoredAlarm rereadRecurring = replaceStore.findById(50L);
        AlarmDeliveryTestSupport.assertFalse(
                AlarmDeliveryPolicy.matchesClaimedTrigger(rereadRecurring, "50:1:20000", 20_000L),
                "re-read rejects same-ID replacement without matching claim/occurrence/trigger");
        // Even if replacement somehow carried the same lastClaimedOccurrenceId, mismatched
        // occurrenceId/triggerAtMs must still be rejected.
        AlarmDeliveryTestSupport.assertFalse(
                AlarmDeliveryPolicy.matchesClaimedTrigger(
                        replacementRecurring.withClaimedOccurrence("50:1:20000"),
                        "50:1:20000",
                        20_000L),
                "re-read rejects mismatched occurrenceId/triggerAtMs even with same claim");

        FakeGateway replaceGateway = new FakeGateway();
        Registration rejected = AlarmDeliveryPolicy.transitionClaimedOccurrence(
                replaceStore, calc90k, replaceGateway, null,
                rereadRecurring, "50:1:20000", 20_000L, 20_001L, utc);
        AlarmDeliveryTestSupport.assertFalse(rejected != null && rejected.isRegistered(),
                "transitionClaimedOccurrence aborts on superseded replacement");
        AlarmDeliveryTestSupport.assertEquals(60_000L, replaceStore.findById(50L).nextTriggerAtMs,
                "same-ID recurring replacement is untouched");
        AlarmDeliveryTestSupport.assertTrue(replaceGateway.scheduledIds.isEmpty(),
                "no gateway schedule issued for superseded recurring replacement");

        replaceStore.save(alarm(51L, 0, 20_000L, "51:1:20000"));
        replaceStore.claimOccurrence(51L, "51:1:20000", 20_000L, "1970-01-01");
        StoredAlarm replacementOneTime = alarm(51L, 0, 70_000L, "51:9:70000");
        replaceStore.save(replacementOneTime);
        StoredAlarm rereadOneTime = replaceStore.findById(51L);
        AlarmDeliveryTestSupport.assertFalse(
                AlarmDeliveryPolicy.matchesClaimedTrigger(rereadOneTime, "51:1:20000", 20_000L),
                "re-read rejects same-ID one-time replacement");
        AlarmDeliveryPolicy.transitionClaimedOccurrence(
                replaceStore, calc90k, replaceGateway, null,
                rereadOneTime, "51:1:20000", 20_000L, 20_001L, utc);
        AlarmDeliveryTestSupport.assertTrue(replaceStore.findById(51L).enabled,
                "same-ID one-time replacement remains enabled and untouched");
        AlarmDeliveryTestSupport.assertEquals(70_000L, replaceStore.findById(51L).nextTriggerAtMs,
                "same-ID one-time replacement retains its trigger time");
    }

    private static Registration findRegistration(List<Registration> entries, long alarmId) {
        for (Registration entry : entries) {
            if (entry.alarmId == alarmId) {
                return entry;
            }
        }
        return null;
    }

    private static final class InMemoryStorePersistence
            implements SynchronizedAlarmScheduleStore.Persistence {
        private List<StoredAlarm> alarms = new ArrayList<>();
        private List<MissedAlarmOutcome> outcomes = new ArrayList<>();
        private int writeCount;

        @Override
        public List<StoredAlarm> readAlarms() {
            return new ArrayList<>(alarms);
        }

        @Override
        public void writeAlarms(List<StoredAlarm> value) {
            writeCount++;
            alarms = new ArrayList<>(value);
        }

        @Override
        public List<MissedAlarmOutcome> readOutcomes() {
            return new ArrayList<>(outcomes);
        }

        @Override
        public void writeOutcomes(List<MissedAlarmOutcome> value) {
            outcomes = new ArrayList<>(value);
        }
    }

    private static final class HookedStore implements AlarmScheduleStore {
        private final AlarmScheduleStore delegate;
        private Runnable afterLoadAll;
        private Runnable beforeConditionalBatch;
        private Runnable afterConditionalBatchSuccess;
        private Runnable beforeConditionalAlarm;
        private int conditionalBatchAttempts;

        HookedStore(AlarmScheduleStore delegate) {
            this.delegate = delegate;
        }

        @Override
        public List<StoredAlarm> loadAll() {
            List<StoredAlarm> loaded = delegate.loadAll();
            if (afterLoadAll != null) {
                afterLoadAll.run();
            }
            return loaded;
        }

        @Override
        public StoredAlarm findById(long alarmId) {
            return delegate.findById(alarmId);
        }

        @Override
        public void save(StoredAlarm alarm) {
            delegate.save(alarm);
        }

        @Override
        public void delete(long alarmId) {
            delegate.delete(alarmId);
        }

        @Override
        public ClaimResult claimOccurrence(
                long alarmId, String occurrenceId, long triggerAtMs, String localDate) {
            return delegate.claimOccurrence(alarmId, occurrenceId, triggerAtMs, localDate);
        }

        @Override
        public void applyMissedTransition(
                MissedAlarmOutcome outcome, StoredAlarm updatedAlarm, boolean deleteAlarm) {
            delegate.applyMissedTransition(outcome, updatedAlarm, deleteAlarm);
        }

        @Override
        public void applyBatch(
                List<MissedAlarmOutcome> outcomes,
                List<StoredAlarm> updatedAlarms,
                List<Long> deletedAlarmIds) {
            delegate.applyBatch(outcomes, updatedAlarms, deletedAlarmIds);
        }

        @Override
        public boolean applyBatchIfUnchanged(
                List<StoredAlarm> expectedAlarms,
                List<MissedAlarmOutcome> outcomes,
                List<StoredAlarm> updatedAlarms,
                List<Long> deletedAlarmIds) {
            conditionalBatchAttempts++;
            if (beforeConditionalBatch != null) {
                beforeConditionalBatch.run();
            }
            boolean committed = delegate.applyBatchIfUnchanged(
                    expectedAlarms, outcomes, updatedAlarms, deletedAlarmIds);
            if (committed && afterConditionalBatchSuccess != null) {
                afterConditionalBatchSuccess.run();
            }
            return committed;
        }

        @Override
        public boolean applyAlarmIfUnchanged(
                StoredAlarm expectedAlarm, StoredAlarm updatedAlarm, boolean deleteAlarm) {
            if (beforeConditionalAlarm != null) {
                beforeConditionalAlarm.run();
            }
            return delegate.applyAlarmIfUnchanged(expectedAlarm, updatedAlarm, deleteAlarm);
        }

        @Override
        public List<MissedAlarmOutcome> loadPendingMissedOutcomes() {
            return delegate.loadPendingMissedOutcomes();
        }

        @Override
        public void acknowledgeMissedOutcome(String outcomeId) {
            delegate.acknowledgeMissedOutcome(outcomeId);
        }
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
        private final List<Long> scheduledTriggerTimes = new ArrayList<>();
        private final List<Long> scheduledAdvanceIds = new ArrayList<>();
        private final List<Long> cancelledIds = new ArrayList<>();
        private final List<Long> cancelledReminders = new ArrayList<>();
        private final List<String> identities = new ArrayList<>();

        private void resetCounts() {
            exactCapabilityChecks = 0;
            scheduledIds.clear();
            scheduledTriggerTimes.clear();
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
            scheduledTriggerTimes.add(alarm.nextTriggerAtMs);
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
