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
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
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
    private final Object stateLock = new Object();
    private final Set<Long> lastFailedAlarmIds = new HashSet<>();
    private Boolean lastExactAlarmAvailable;
    private boolean lastPassIncomplete;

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
            synchronized (stateLock) {
                lastPassIncomplete = true;
            }
            return new ReconcileReport(reason, false, entries, failedAlarmIds, nowMs);
        }

        Set<Long> previouslyFailed;
        Boolean previousExactAvailable;
        boolean previousIncomplete;
        synchronized (stateLock) {
            previouslyFailed = new HashSet<>(lastFailedAlarmIds);
            previousExactAvailable = lastExactAlarmAvailable;
            previousIncomplete = lastPassIncomplete;
        }

        boolean hasEnabled = false;
        for (StoredAlarm alarm : alarms) {
            if (alarm.enabled) {
                hasEnabled = true;
                break;
            }
        }

        Boolean evaluatedExact = hasEnabled ? registrationGateway.canScheduleExactAlarms() : null;
        boolean exactAlarmAvailable = evaluatedExact != null && evaluatedExact;
        boolean exactCapabilityChanged = evaluatedExact != null
                && previousExactAvailable != null
                && previousExactAvailable.booleanValue() != exactAlarmAvailable;
        boolean allowSkipUnchanged = reason == ReconcileReason.APP_RESUME
                && !previousIncomplete
                && !exactCapabilityChanged;

        for (StoredAlarm original : alarms) {
            if (!original.enabled) {
                continue;
            }
            reconcileEnabledAlarm(
                    original,
                    reason,
                    nowMs,
                    exactAlarmAvailable,
                    allowSkipUnchanged && !previouslyFailed.contains(original.id),
                    entries,
                    failedAlarmIds);
        }

        synchronized (stateLock) {
            lastFailedAlarmIds.clear();
            lastFailedAlarmIds.addAll(failedAlarmIds);
            lastPassIncomplete = false;
            if (evaluatedExact != null) {
                lastExactAlarmAvailable = evaluatedExact;
            }
        }
        return new ReconcileReport(reason, true, entries, failedAlarmIds, nowMs);
    }

    /**
     * Reconciles a single alarm (created, edited, toggled, or deleted) without issuing
     * AlarmManager gateway calls for other unchanged enabled alarms.
     */
    public ReconcileReport reconcileAlarm(long alarmId) {
        long nowMs = clock.getAsLong();
        List<Registration> entries = new ArrayList<>();
        List<Long> failedAlarmIds = new ArrayList<>();
        List<StoredAlarm> alarms;
        try {
            alarms = store.loadAll();
        } catch (RuntimeException failure) {
            return new ReconcileReport(ReconcileReason.APP_RESUME, false, entries, failedAlarmIds, nowMs);
        }

        Set<Long> previouslyFailed;
        synchronized (stateLock) {
            previouslyFailed = new HashSet<>(lastFailedAlarmIds);
        }

        boolean hasEnabled = false;
        StoredAlarm target = null;
        for (StoredAlarm alarm : alarms) {
            if (alarm.enabled) {
                hasEnabled = true;
            }
            if (alarm.id == alarmId) {
                target = alarm;
            }
        }

        Boolean evaluatedExact = hasEnabled ? registrationGateway.canScheduleExactAlarms() : null;
        boolean exactAlarmAvailable = evaluatedExact != null && evaluatedExact;

        if (target == null || !target.enabled) {
            registrationGateway.cancel(alarmId);
            registrationGateway.cancelAdvanceNotification(alarmId);
        }

        boolean targetFailed = false;
        for (StoredAlarm original : alarms) {
            if (!original.enabled) {
                continue;
            }
            if (original.id == alarmId) {
                int failuresBefore = failedAlarmIds.size();
                reconcileEnabledAlarm(
                        original,
                        ReconcileReason.APP_RESUME,
                        nowMs,
                        exactAlarmAvailable,
                        false,
                        entries,
                        failedAlarmIds);
                targetFailed = failedAlarmIds.size() > failuresBefore;
            } else if (previouslyFailed.contains(original.id)) {
                entries.add(failedRegistration(original, "Registration failed"));
                failedAlarmIds.add(original.id);
            } else if (original.nextTriggerAtMs > nowMs && !original.occurrenceId.isEmpty()) {
                entries.add(unchangedRegistration(original, exactAlarmAvailable, nowMs));
            }
        }

        synchronized (stateLock) {
            if (targetFailed) {
                lastFailedAlarmIds.add(alarmId);
            } else {
                lastFailedAlarmIds.remove(alarmId);
            }
            if (evaluatedExact != null && lastExactAlarmAvailable == null) {
                lastExactAlarmAvailable = evaluatedExact;
            }
        }
        return new ReconcileReport(ReconcileReason.APP_RESUME, true, entries, failedAlarmIds, nowMs);
    }

    /** Reschedules only advance notifications without re-registering main alarm triggers. */
    public void rescheduleAdvanceNotifications() {
        long nowMs = clock.getAsLong();
        List<StoredAlarm> alarms;
        try {
            alarms = store.loadAll();
        } catch (RuntimeException failure) {
            return;
        }
        for (StoredAlarm alarm : alarms) {
            if (alarm.enabled && alarm.nextTriggerAtMs > nowMs && !alarm.occurrenceId.isEmpty()) {
                registrationGateway.scheduleAdvanceNotification(alarm, alarm.nextTriggerAtMs);
            } else {
                registrationGateway.cancelAdvanceNotification(alarm.id);
            }
        }
    }

    private void reconcileEnabledAlarm(
            StoredAlarm original,
            ReconcileReason reason,
            long nowMs,
            boolean exactAlarmAvailable,
            boolean canSkipIfUnchanged,
            List<Registration> entries,
            List<Long> failedAlarmIds) {
        try {
            boolean changed = false;
            StoredAlarm alarm = applyExpiredPolicy(original, nowMs);
            if (alarm == null || !alarm.enabled) {
                registrationGateway.cancel(original.id);
                registrationGateway.cancelAdvanceNotification(original.id);
                return;
            }
            if (alarm != original) {
                changed = true;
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
                        return;
                    }
                    Registration failed = failedRegistration(alarm, "No future occurrence");
                    entries.add(failed);
                    failedAlarmIds.add(alarm.id);
                    return;
                }
                if (alarm.nextTriggerAtMs != nextTrigger || alarm.occurrenceId.isEmpty()) {
                    alarm = AlarmDeliveryPolicy.createNextOccurrence(alarm, nextTrigger)
                            .withClaimedOccurrence(alarm.lastClaimedOccurrenceId);
                    store.save(alarm);
                    registrationGateway.cancelAdvanceNotification(alarm.id);
                    changed = true;
                }
            }

            if (canSkipIfUnchanged && !changed && alarm.nextTriggerAtMs > nowMs
                    && !alarm.occurrenceId.isEmpty()) {
                entries.add(unchangedRegistration(alarm, exactAlarmAvailable, nowMs));
                return;
            }

            Registration result = registrationGateway.schedule(alarm, exactAlarmAvailable);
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

    private Registration unchangedRegistration(
            StoredAlarm alarm, boolean exactAlarmAvailable, long nowMs) {
        AlarmDeliveryPolicy.TriggerDescriptor identity =
                AlarmDeliveryPolicy.createTriggerDescriptor(alarm.id);
        RegistrationMode mode = AlarmDeliveryPolicy.chooseRegistrationMode(
                exactAlarmAvailable, alarm.enabled, alarm.nextTriggerAtMs, nowMs);
        return new Registration(
                alarm.id,
                alarm.occurrenceId,
                alarm.nextTriggerAtMs,
                mode,
                identity.requestCode,
                identity.action,
                identity.dataUri,
                "");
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
