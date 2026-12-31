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

        for (StoredAlarm original : alarms) {
            if (!original.enabled) {
                continue;
            }
            try {
                StoredAlarm alarm = applyExpiredPolicy(original, nowMs);
                if (alarm == null || !alarm.enabled) {
                    registrationGateway.cancel(original.id);
                    registrationGateway.cancelAdvanceNotification(original.id);
                    continue;
                }

                if (alarm.nextTriggerAtMs <= nowMs || alarm.occurrenceId.isEmpty()
                        || needsCalendarRefresh(alarm, reason)) {
                    long nextTrigger = calculator.calculateNextTriggerAtMs(
                            alarm, Instant.ofEpochMilli(nowMs), zoneSupplier.get());
                    if (nextTrigger <= nowMs) {
                        registrationGateway.cancel(alarm.id);
                        registrationGateway.cancelAdvanceNotification(alarm.id);
                        if (alarm.repeatMode == 0 && !alarm.quickNap) {
                            // A skipped single occurrence has no implicit second date.
                            store.save(alarm.withEnabled(false));
                            continue;
                        }
                        Registration failed = failedRegistration(alarm, "No future occurrence");
                        entries.add(failed);
                        failedAlarmIds.add(alarm.id);
                        continue;
                    }
                    if (alarm.nextTriggerAtMs != nextTrigger || alarm.occurrenceId.isEmpty()) {
                        alarm = AlarmDeliveryPolicy.createNextOccurrence(alarm, nextTrigger)
                                .withClaimedOccurrence(alarm.lastClaimedOccurrenceId);
                        store.save(alarm);
                        registrationGateway.cancelAdvanceNotification(alarm.id);
                    }
                }

                Registration result = registrationGateway.schedule(alarm);
                entries.add(result);
                if (result.isRegistered()) {
                    registrationGateway.scheduleAdvanceNotification(alarm, alarm.nextTriggerAtMs);
                } else {
                    failedAlarmIds.add(alarm.id);
                }
            } catch (RuntimeException failure) {
                entries.add(failedRegistration(original, failure.getMessage()));
                failedAlarmIds.add(original.id);
            }
        }
        return new ReconcileReport(reason, true, entries, failedAlarmIds, nowMs);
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
                        || reason == ReconcileReason.APP_LAUNCH
                        || reason == ReconcileReason.BACKUP_RESTORED));
    }

    private StoredAlarm applyExpiredPolicy(StoredAlarm alarm, long nowMs) {
        AlarmDeliveryPolicy.ExpirationDecision expiration =
                AlarmDeliveryPolicy.expireOccurrence(alarm, nowMs);
        if (expiration.action == AlarmDeliveryPolicy.ExpirationAction.NONE) {
            return alarm;
        }
        MissedAlarmOutcome outcome =
                MissedAlarmOutcome.create(alarm, expiration.missedState, nowMs);
        if (expiration.action == AlarmDeliveryPolicy.ExpirationAction.DELETE) {
            store.applyMissedTransition(outcome, null, true);
            return null;
        }
        if (expiration.action == AlarmDeliveryPolicy.ExpirationAction.DISABLE) {
            if (deleteExpiredAlarms.test(alarm)) {
                store.applyMissedTransition(outcome, null, true);
                return null;
            }
            StoredAlarm disabled = alarm.withMissedState(expiration.missedState).withEnabled(false);
            store.applyMissedTransition(outcome, disabled, false);
            return disabled;
        }

        long nextTrigger = calculator.calculateNextTriggerAtMs(
                alarm, Instant.ofEpochMilli(nowMs), zoneSupplier.get());
        if (nextTrigger <= nowMs) {
            if (deleteExpiredAlarms.test(alarm)) {
                store.applyMissedTransition(outcome, null, true);
                return null;
            }
            // No future occurrence can be computed: disabling the alarm prevents the
            // missed outcome from being re-recorded on every reconcile pass.
            StoredAlarm exhausted =
                    alarm.withMissedState(expiration.missedState).withEnabled(false);
            store.applyMissedTransition(outcome, exhausted, false);
            return exhausted;
        }
        StoredAlarm advanced = AlarmDeliveryPolicy.createNextOccurrence(alarm, nextTrigger)
                .withSnoozeCount(0);
        store.applyMissedTransition(outcome, advanced, false);
        registrationGateway.cancelAdvanceNotification(alarm.id);
        return advanced;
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
