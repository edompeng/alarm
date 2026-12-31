package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedAlarmOutcome;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReport;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.Registration;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.RegistrationMode;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Restores derived AlarmManager registrations from durable logical alarm state. */
public final class AlarmScheduleReconciler {
    private final AlarmScheduleStore store;
    private final NextOccurrenceCalculator calculator;
    private final AlarmRegistrationGateway registrationGateway;
    private final LongSupplier clock;
    private final Supplier<ZoneId> zoneSupplier;
    private final Predicate<StoredAlarm> deleteExpiredAlarms;

    public AlarmScheduleReconciler(
            AlarmScheduleStore store,
            NextOccurrenceCalculator calculator,
            AlarmRegistrationGateway registrationGateway,
            LongSupplier clock,
            Supplier<ZoneId> zoneSupplier) {
        this(store, calculator, registrationGateway, clock, zoneSupplier, alarm -> false);
    }

    /**
     * @param deleteExpiredAlarms decides whether an alarm that can never ring again is
     *                             removed instead of being kept in the disabled state.
     */
    public AlarmScheduleReconciler(
            AlarmScheduleStore store,
            NextOccurrenceCalculator calculator,
            AlarmRegistrationGateway registrationGateway,
            LongSupplier clock,
            Supplier<ZoneId> zoneSupplier,
            Predicate<StoredAlarm> deleteExpiredAlarms) {
        this.store = Objects.requireNonNull(store);
        this.calculator = Objects.requireNonNull(calculator);
        this.registrationGateway = Objects.requireNonNull(registrationGateway);
        this.clock = Objects.requireNonNull(clock);
        this.zoneSupplier = Objects.requireNonNull(zoneSupplier);
        this.deleteExpiredAlarms = Objects.requireNonNull(deleteExpiredAlarms);
    }

    public ReconcileReport reconcile(ReconcileReason reason) {
        long nowMs = clock.getAsLong();
        List<Registration> entries = new ArrayList<>();
        List<Long> failedAlarmIds = new ArrayList<>();
        List<StoredAlarm> alarms;
        try {
            alarms = store.loadAll();
        } catch (RuntimeException failure) {
            return new ReconcileReport(reason, false, entries, failedAlarmIds, nowMs);
        }

        List<MissedAlarmOutcome> stagedOutcomes = new ArrayList<>();
        List<StoredAlarm> stagedUpserts = new ArrayList<>();
        List<Long> stagedDeletes = new ArrayList<>();
        List<PlannedAction> plannedActions = new ArrayList<>();

        // Phase 1: compute per-alarm decisions, stage store mutations, and plan gateway actions.
        for (StoredAlarm original : alarms) {
            if (!original.enabled) {
                continue;
            }
            try {
                AlarmPlan plan = planAlarm(original, reason, nowMs);
                if (plan.stagedOutcome != null) {
                    stagedOutcomes.add(plan.stagedOutcome);
                }
                if (plan.stagedDeleteId != null) {
                    stagedDeletes.add(plan.stagedDeleteId);
                } else if (plan.stagedUpsert != null) {
                    stagedUpserts.add(plan.stagedUpsert);
                }
                plannedActions.add(plan.action);
            } catch (RuntimeException failure) {
                plannedActions.add(PlannedAction.failed(
                        original, failedRegistration(original, failure.getMessage())));
            }
        }

        // Phase 2: commit all staged mutations in a single durable store batch.
        if (!stagedOutcomes.isEmpty() || !stagedUpserts.isEmpty() || !stagedDeletes.isEmpty()) {
            try {
                store.applyBatch(stagedOutcomes, stagedUpserts, stagedDeletes);
            } catch (RuntimeException failure) {
                return new ReconcileReport(reason, false, entries, failedAlarmIds, nowMs);
            }
        }

        // Phase 3: execute planned gateway cancellations and schedules against committed state.
        for (PlannedAction action : plannedActions) {
            if (action.kind == ActionKind.PRE_COMMIT_FAILURE) {
                entries.add(action.failedEntry);
                failedAlarmIds.add(action.original.id);
                continue;
            }
            try {
                if (action.kind == ActionKind.CANCEL_ONLY) {
                    registrationGateway.cancel(action.original.id);
                    registrationGateway.cancelAdvanceNotification(action.original.id);
                    if (action.failedEntry != null) {
                        entries.add(action.failedEntry);
                        failedAlarmIds.add(action.original.id);
                    }
                } else {
                    if (action.cancelAdvanceFirst) {
                        registrationGateway.cancelAdvanceNotification(action.alarmToSchedule.id);
                    }
                    Registration result = registrationGateway.schedule(action.alarmToSchedule);
                    entries.add(result);
                    if (result.isRegistered()) {
                        registrationGateway.scheduleAdvanceNotification(
                                action.alarmToSchedule, action.alarmToSchedule.nextTriggerAtMs);
                    } else {
                        failedAlarmIds.add(action.alarmToSchedule.id);
                    }
                }
            } catch (RuntimeException failure) {
                entries.add(failedRegistration(action.original, failure.getMessage()));
                failedAlarmIds.add(action.original.id);
            }
        }
        return new ReconcileReport(reason, true, entries, failedAlarmIds, nowMs);
    }

    private AlarmPlan planAlarm(StoredAlarm original, ReconcileReason reason, long nowMs) {
        MissedAlarmOutcome stagedOutcome = null;
        StoredAlarm stagedUpsert = null;
        Long stagedDeleteId = null;
        boolean cancelAdvanceFirst = false;

        StoredAlarm alarm = original;
        AlarmDeliveryPolicy.ExpirationDecision expiration =
                AlarmDeliveryPolicy.expireOccurrence(original, nowMs);
        if (expiration.action != AlarmDeliveryPolicy.ExpirationAction.NONE) {
            stagedOutcome = MissedAlarmOutcome.create(original, expiration.missedState, nowMs);
            if (expiration.action == AlarmDeliveryPolicy.ExpirationAction.DELETE) {
                stagedDeleteId = original.id;
                alarm = null;
            } else if (expiration.action == AlarmDeliveryPolicy.ExpirationAction.DISABLE) {
                if (deleteExpiredAlarms.test(original)) {
                    stagedDeleteId = original.id;
                    alarm = null;
                } else {
                    alarm = original.withMissedState(expiration.missedState).withEnabled(false);
                    stagedUpsert = alarm;
                }
            } else {
                long nextTrigger = calculator.calculateNextTriggerAtMs(
                        original, Instant.ofEpochMilli(nowMs), zoneSupplier.get());
                if (nextTrigger <= nowMs) {
                    if (deleteExpiredAlarms.test(original)) {
                        stagedDeleteId = original.id;
                        alarm = null;
                    } else {
                        // No future occurrence can be computed: disabling the alarm prevents the
                        // missed outcome from being re-recorded on every reconcile pass.
                        alarm = original.withMissedState(expiration.missedState).withEnabled(false);
                        stagedUpsert = alarm;
                    }
                } else {
                    alarm = AlarmDeliveryPolicy.createNextOccurrence(original, nextTrigger)
                            .withSnoozeCount(0);
                    stagedUpsert = alarm;
                    cancelAdvanceFirst = true;
                }
            }
        }

        if (alarm == null || !alarm.enabled) {
            return new AlarmPlan(
                    stagedOutcome,
                    stagedUpsert,
                    stagedDeleteId,
                    PlannedAction.cancelOnly(original, null));
        }

        if (alarm.nextTriggerAtMs <= nowMs || alarm.occurrenceId.isEmpty()
                || needsCalendarRefresh(alarm, reason)) {
            long nextTrigger = calculator.calculateNextTriggerAtMs(
                    alarm, Instant.ofEpochMilli(nowMs), zoneSupplier.get());
            if (nextTrigger <= nowMs) {
                if (alarm.repeatMode == 0 && !alarm.quickNap) {
                    // A skipped single occurrence has no implicit second date.
                    stagedUpsert = alarm.withEnabled(false);
                    return new AlarmPlan(
                            stagedOutcome,
                            stagedUpsert,
                            stagedDeleteId,
                            PlannedAction.cancelOnly(original, null));
                }
                Registration failed = failedRegistration(alarm, "No future occurrence");
                return new AlarmPlan(
                        stagedOutcome,
                        stagedUpsert,
                        stagedDeleteId,
                        PlannedAction.cancelOnly(original, failed));
            }
            if (alarm.nextTriggerAtMs != nextTrigger || alarm.occurrenceId.isEmpty()) {
                alarm = AlarmDeliveryPolicy.createNextOccurrence(alarm, nextTrigger)
                        .withClaimedOccurrence(alarm.lastClaimedOccurrenceId);
                stagedUpsert = alarm;
                cancelAdvanceFirst = true;
            }
        }

        return new AlarmPlan(
                stagedOutcome,
                stagedUpsert,
                stagedDeleteId,
                PlannedAction.schedule(original, alarm, cancelAdvanceFirst));
    }

    private boolean needsCalendarRefresh(StoredAlarm alarm, ReconcileReason reason) {
        // Naps and snoozes are duration-based. Reinterpreting them as local clock
        // alarms would silently replace a pending snooze with tomorrow's ring.
        if (alarm.quickNap || alarm.isSnoozed()) {
            return false;
        }
        return reason == ReconcileReason.TIMEZONE_CHANGED
                || reason == ReconcileReason.TIME_CHANGED
                || (alarm.repeatMode == 2 && (reason == ReconcileReason.HOLIDAY_RULES_CHANGED
                        || reason == ReconcileReason.PACKAGE_REPLACED
                        || reason == ReconcileReason.APP_LAUNCH));
    }

    private enum ActionKind {
        PRE_COMMIT_FAILURE,
        CANCEL_ONLY,
        SCHEDULE
    }

    private static final class PlannedAction {
        final ActionKind kind;
        final StoredAlarm original;
        final StoredAlarm alarmToSchedule;
        final boolean cancelAdvanceFirst;
        final Registration failedEntry;

        private PlannedAction(
                ActionKind kind,
                StoredAlarm original,
                StoredAlarm alarmToSchedule,
                boolean cancelAdvanceFirst,
                Registration failedEntry) {
            this.kind = kind;
            this.original = original;
            this.alarmToSchedule = alarmToSchedule;
            this.cancelAdvanceFirst = cancelAdvanceFirst;
            this.failedEntry = failedEntry;
        }

        static PlannedAction failed(StoredAlarm original, Registration failedEntry) {
            return new PlannedAction(
                    ActionKind.PRE_COMMIT_FAILURE, original, null, false, failedEntry);
        }

        static PlannedAction cancelOnly(StoredAlarm original, Registration failedEntry) {
            return new PlannedAction(ActionKind.CANCEL_ONLY, original, null, false, failedEntry);
        }

        static PlannedAction schedule(
                StoredAlarm original, StoredAlarm alarmToSchedule, boolean cancelAdvanceFirst) {
            return new PlannedAction(
                    ActionKind.SCHEDULE, original, alarmToSchedule, cancelAdvanceFirst, null);
        }
    }

    private static final class AlarmPlan {
        final MissedAlarmOutcome stagedOutcome;
        final StoredAlarm stagedUpsert;
        final Long stagedDeleteId;
        final PlannedAction action;

        AlarmPlan(
                MissedAlarmOutcome stagedOutcome,
                StoredAlarm stagedUpsert,
                Long stagedDeleteId,
                PlannedAction action) {
            this.stagedOutcome = stagedOutcome;
            this.stagedUpsert = stagedUpsert;
            this.stagedDeleteId = stagedDeleteId;
            this.action = action;
        }
    }

    private Registration failedRegistration(StoredAlarm alarm, String message) {
        AlarmDeliveryPolicy.TriggerDescriptor identity =
                AlarmDeliveryPolicy.createTriggerDescriptor(alarm.id);
        return new Registration(
                alarm.id,
                alarm.occurrenceId,
                alarm.nextTriggerAtMs,
                RegistrationMode.NOT_REGISTERED,
                identity.requestCode,
                identity.action,
                identity.dataUri,
                message == null ? "Registration failed" : message);
    }
}
