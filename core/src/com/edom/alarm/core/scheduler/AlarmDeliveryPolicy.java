package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.CapabilitySnapshot;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ClaimResult;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedAlarmOutcome;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ProtectionLevel;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReport;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.Registration;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.RegistrationMode;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Framework-free occurrence, registration, and protection decisions. */
public final class AlarmDeliveryPolicy {
    public static final String ACTION_ALARM_TRIGGER =
            "com.edom.alarm.ACTION_ALARM_TRIGGER";
    public static final int FLAG_UPDATE_CURRENT = 0x08000000;
    public static final int FLAG_IMMUTABLE = 0x04000000;

    private AlarmDeliveryPolicy() {}

    public enum ExpirationAction {
        NONE,
        DISABLE,
        DELETE,
        ADVANCE_RECURRING
    }

    public enum HandoffDecision {
        START_SERVICE,
        POST_NOTIFICATION_FALLBACK,
        RECORD_UNDELIVERABLE
    }

    public static class TriggerDescriptor {
        public final String receiverClassName;
        public final String action;
        public final int requestCode;
        public final String dataUri;
        public final int flags;

        TriggerDescriptor(long alarmId) {
            receiverClassName = "com.edom.alarm.core.scheduler.AlarmTriggerReceiver";
            action = ACTION_ALARM_TRIGGER;
            requestCode = deterministicRequestCode(alarmId);
            dataUri = "alarm://trigger/" + alarmId;
            flags = FLAG_UPDATE_CURRENT | FLAG_IMMUTABLE;
        }
    }

    public static final class PendingIntentIdentity extends TriggerDescriptor {
        public final boolean immutable = true;
        public final boolean updateCurrent = true;

        PendingIntentIdentity(long alarmId) {
            super(alarmId);
        }
    }

    public static final class ClaimDecision {
        public final ClaimResult result;
        public final StoredAlarm updatedAlarm;

        ClaimDecision(ClaimResult result, StoredAlarm updatedAlarm) {
            this.result = result;
            this.updatedAlarm = updatedAlarm;
        }
    }

    public static final class ExpirationDecision {
        public final ExpirationAction action;
        public final MissedState missedState;

        ExpirationDecision(ExpirationAction action, MissedState missedState) {
            this.action = action;
            this.missedState = missedState;
        }
    }

    public static StoredAlarm upgradeLegacyOccurrence(StoredAlarm alarm, long triggerAtMs) {
        if (alarm.nextTriggerAtMs > 0L && !alarm.occurrenceId.isEmpty()) {
            return alarm;
        }
        return alarm.withOccurrence(triggerAtMs, Math.max(1L, alarm.occurrenceGeneration + 1L));
    }

    public static StoredAlarm createNextOccurrence(StoredAlarm alarm, long triggerAtMs) {
        return alarm.withOccurrence(triggerAtMs, alarm.occurrenceGeneration + 1L);
    }

    public static ClaimDecision claimOccurrence(
            StoredAlarm alarm, String payloadOccurrenceId, boolean skipped) {
        if (alarm == null) {
            return new ClaimDecision(ClaimResult.MISSING, null);
        }
        if (!alarm.enabled) {
            return new ClaimDecision(ClaimResult.DISABLED, alarm);
        }
        if (skipped) {
            return new ClaimDecision(ClaimResult.SKIPPED, alarm);
        }
        if (payloadOccurrenceId == null || payloadOccurrenceId.isEmpty()
                || !payloadOccurrenceId.equals(alarm.occurrenceId)) {
            return new ClaimDecision(ClaimResult.STALE, alarm);
        }
        if (payloadOccurrenceId.equals(alarm.lastClaimedOccurrenceId)) {
            return new ClaimDecision(ClaimResult.ALREADY_CLAIMED, alarm);
        }
        return new ClaimDecision(
                ClaimResult.CLAIMED, alarm.withClaimedOccurrence(payloadOccurrenceId));
    }

    static boolean targetsActiveRing(long activeId, String activeOccurrence, long commandId,
            String commandOccurrence) {
        return activeId >= 0 && activeId == commandId && activeOccurrence != null
                && !activeOccurrence.isEmpty() && activeOccurrence.equals(commandOccurrence);
    }

    public static boolean ownsClaim(StoredAlarm alarm, String occurrenceId) {
        return alarm != null && occurrenceId != null && !occurrenceId.isEmpty()
                && occurrenceId.equals(alarm.lastClaimedOccurrenceId);
    }

    /**
     * Returns whether {@code alarm} is currently enabled and holds an active claim on its own
     * current {@code occurrenceId} (the transient window between {@code claimOccurrence} and
     * {@code transitionClaimedOccurrence}).
     */
    public static boolean isClaimedCurrentOccurrence(StoredAlarm alarm) {
        return alarm != null
                && alarm.enabled
                && !alarm.occurrenceId.isEmpty()
                && alarm.occurrenceId.equals(alarm.lastClaimedOccurrenceId);
    }

    /**
     * Returns whether {@code alarm} still represents the exact enabled occurrence that was just
     * claimed by {@link AlarmTriggerReceiver} and has not been replaced, disabled, or advanced.
     */
    public static boolean matchesClaimedTrigger(
            StoredAlarm alarm, String occurrenceId, long triggerAtMs) {
        return alarm != null
                && alarm.enabled
                && ownsClaim(alarm, occurrenceId)
                && occurrenceId.equals(alarm.occurrenceId)
                && alarm.nextTriggerAtMs == triggerAtMs;
    }

    /**
     * Transitions a freshly claimed occurrence after verifying {@code claimed} still owns
     * {@code occurrenceId} with matching {@code occurrenceId} and {@code triggerAtMs}.
     */
    static Registration transitionClaimedOccurrence(
            AlarmScheduleStore store,
            NextOccurrenceCalculator calculator,
            AlarmRegistrationGateway gateway,
            AlarmScheduleReconciler reconciler,
            StoredAlarm claimed,
            String occurrenceId,
            long triggerAtMs,
            long nowMs,
            ZoneId zone) {
        if (!matchesClaimedTrigger(claimed, occurrenceId, triggerAtMs)) {
            return supersededRegistration(
                    claimed == null ? -1L : claimed.id, occurrenceId, triggerAtMs);
        }
        if (claimed.quickNap || claimed.repeatMode == 0) {
            disableClaimedOneTimeOccurrence(store, reconciler, claimed);
            return null;
        }
        return scheduleFollowingOccurrence(
                store, calculator, gateway, reconciler, claimed, nowMs, zone);
    }

    /** A failed replacement must not leave an unregistered snooze in durable state. */
    static Registration registerSnooze(AlarmScheduleStore store, AlarmRegistrationGateway gateway,
            StoredAlarm claimed, StoredAlarm snoozed, long nowMs) {
        return registerSnooze(store, gateway, null, claimed, snoozed, nowMs);
    }

    /**
     * Registers a persisted snooze occurrence under the shared per-alarm gateway lock, verifying
     * the store still holds {@code snoozed} before touching the gateway and recording registration
     * outcomes with {@code reconciler} when provided.
     */
    static Registration registerSnooze(
            AlarmScheduleStore store,
            AlarmRegistrationGateway gateway,
            AlarmScheduleReconciler reconciler,
            StoredAlarm claimed,
            StoredAlarm snoozed,
            long nowMs) {
        synchronized (AlarmScheduleReconciler.gatewayLockFor(claimed.id)) {
            StoredAlarm current = store.findById(claimed.id);
            if (!AlarmBackupCodec.hasSameAlarmState(snoozed, current)) {
                return supersededRegistration(snoozed.id, snoozed.occurrenceId, snoozed.nextTriggerAtMs);
            }
            gateway.cancelAdvanceNotification(claimed.id);
            Registration result = gateway.schedule(snoozed);
            if (result.isRegistered()) {
                if (reconciler != null) {
                    reconciler.recordRegistrationOutcome(snoozed.id, result);
                }
            } else if (store.applyAlarmIfUnchanged(snoozed, claimed, false)) {
                if (claimed.enabled && claimed.nextTriggerAtMs > nowMs) {
                    Registration restored = gateway.schedule(claimed);
                    if (reconciler != null) {
                        reconciler.recordRegistrationOutcome(claimed.id, restored);
                    }
                    if (restored.isRegistered()) {
                        gateway.scheduleAdvanceNotification(claimed, claimed.nextTriggerAtMs);
                    }
                } else if (reconciler != null) {
                    reconciler.clearVerifiedRegistration(claimed.id);
                }
            }
            return result;
        }
    }

    /**
     * Conditionally persists and registers the next occurrence for a recurring alarm after trigger
     * or skip, verifying the store still holds {@code alarm} before writing or touching the
     * gateway, serialized under the shared per-alarm lock.
     */
    static Registration scheduleFollowingOccurrence(
            AlarmScheduleStore store,
            NextOccurrenceCalculator calculator,
            AlarmRegistrationGateway gateway,
            AlarmScheduleReconciler reconciler,
            StoredAlarm alarm,
            long nowMs,
            ZoneId zone) {
        long nextTriggerAtMs = calculator.calculateNextTriggerAtMs(
                alarm, Instant.ofEpochMilli(nowMs), zone);
        if (nextTriggerAtMs <= nowMs) {
            synchronized (AlarmScheduleReconciler.gatewayLockFor(alarm.id)) {
                StoredAlarm current = store.findById(alarm.id);
                if (current == null || !current.enabled
                        || AlarmBackupCodec.hasSameAlarmState(alarm, current)) {
                    gateway.cancel(alarm.id);
                    gateway.cancelAdvanceNotification(alarm.id);
                    if (reconciler != null) {
                        reconciler.clearVerifiedRegistration(alarm.id);
                    }
                }
            }
            return null;
        }
        StoredAlarm next = createNextOccurrence(alarm, nextTriggerAtMs)
                .withClaimedOccurrence(alarm.lastClaimedOccurrenceId);
        synchronized (AlarmScheduleReconciler.gatewayLockFor(next.id)) {
            if (!store.applyAlarmIfUnchanged(alarm, next, false)) {
                return supersededRegistration(next.id, next.occurrenceId, next.nextTriggerAtMs);
            }
            return registerFollowingOccurrenceLocked(gateway, reconciler, next, nextTriggerAtMs);
        }
    }

    /**
     * Disables a claimed one-time or quick-nap occurrence only if the store still holds
     * {@code claimed}, preventing stale overwrites or resurrection of concurrently edited or
     * deleted alarms.
     */
    static boolean disableClaimedOneTimeOccurrence(
            AlarmScheduleStore store,
            AlarmScheduleReconciler reconciler,
            StoredAlarm claimed) {
        if (claimed == null) {
            return false;
        }
        synchronized (AlarmScheduleReconciler.gatewayLockFor(claimed.id)) {
            if (!store.applyAlarmIfUnchanged(claimed, claimed.withEnabled(false), false)) {
                return false;
            }
            if (reconciler != null) {
                reconciler.clearVerifiedRegistration(claimed.id);
            }
            return true;
        }
    }

    /**
     * Skips today's occurrence for a recurring alarm in one atomic conditional store transition
     * (recording the skipped date and advancing to the next occurrence together) under the shared
     * per-alarm gateway lock.
     */
    static Registration skipTodayRecurring(
            AlarmScheduleStore store,
            NextOccurrenceCalculator calculator,
            AlarmRegistrationGateway gateway,
            AlarmScheduleReconciler reconciler,
            long alarmId,
            String occurrenceId,
            long triggerAtMs,
            long nowMs,
            ZoneId zone) {
        StoredAlarm alarm = store.findById(alarmId);
        if (alarm == null || !alarm.enabled || alarm.repeatMode == 0
                || occurrenceId == null || !occurrenceId.equals(alarm.occurrenceId)
                || triggerAtMs != alarm.nextTriggerAtMs) {
            return supersededRegistration(alarmId, occurrenceId, triggerAtMs);
        }
        Set<String> skipped = new LinkedHashSet<>(alarm.skippedDates);
        skipped.add(Instant.ofEpochMilli(triggerAtMs).atZone(zone).toLocalDate().toString());
        StoredAlarm updated = alarm.withSkippedDates(skipped);
        long nextTriggerAtMs = calculator.calculateNextTriggerAtMs(
                updated, Instant.ofEpochMilli(nowMs), zone);
        synchronized (AlarmScheduleReconciler.gatewayLockFor(alarmId)) {
            if (nextTriggerAtMs <= nowMs) {
                if (!store.applyAlarmIfUnchanged(alarm, updated, false)) {
                    return supersededRegistration(alarmId, occurrenceId, triggerAtMs);
                }
                gateway.cancel(alarmId);
                gateway.cancelAdvanceNotification(alarmId);
                if (reconciler != null) {
                    reconciler.clearVerifiedRegistration(alarmId);
                }
                return null;
            }
            StoredAlarm next = createNextOccurrence(updated, nextTriggerAtMs)
                    .withClaimedOccurrence(updated.lastClaimedOccurrenceId);
            if (!store.applyAlarmIfUnchanged(alarm, next, false)) {
                return supersededRegistration(next.id, next.occurrenceId, next.nextTriggerAtMs);
            }
            return registerFollowingOccurrenceLocked(gateway, reconciler, next, nextTriggerAtMs);
        }
    }

    /**
     * Skips a one-time or quick-nap alarm occurrence under the shared per-alarm gateway lock,
     * atomically validating the current occurrence before mutating durable state and cancelling OS
     * registrations.
     *
     * @return {@code true} if the alarm record was deleted from the store.
     */
    static boolean skipTodayOneTime(
            AlarmScheduleStore store,
            AlarmRegistrationGateway gateway,
            AlarmScheduleReconciler reconciler,
            long alarmId,
            String occurrenceId,
            long triggerAtMs,
            boolean deleteExpired) {
        synchronized (AlarmScheduleReconciler.gatewayLockFor(alarmId)) {
            StoredAlarm current = store.findById(alarmId);
            if (current == null || !current.enabled || current.repeatMode != 0
                    || occurrenceId == null || !occurrenceId.equals(current.occurrenceId)
                    || triggerAtMs != current.nextTriggerAtMs) {
                return false;
            }
            boolean deleted = current.quickNap || deleteExpired;
            boolean committed = store.applyAlarmIfUnchanged(
                    current,
                    deleted ? null : current.withEnabled(false),
                    deleted);
            if (!committed) {
                return false;
            }
            gateway.cancel(alarmId);
            gateway.cancelAdvanceNotification(alarmId);
            if (reconciler != null) {
                reconciler.clearVerifiedRegistration(alarmId);
            }
            return deleted;
        }
    }

    private static Registration registerFollowingOccurrenceLocked(
            AlarmRegistrationGateway gateway,
            AlarmScheduleReconciler reconciler,
            StoredAlarm next,
            long nextTriggerAtMs) {
        Registration registration;
        try {
            gateway.cancelAdvanceNotification(next.id);
            registration = gateway.schedule(next);
        } catch (RuntimeException failure) {
            if (reconciler != null) {
                reconciler.recordRegistrationOutcome(next.id, null);
            }
            TriggerDescriptor descriptor = createTriggerDescriptor(next.id);
            return new Registration(
                    next.id,
                    next.occurrenceId,
                    next.nextTriggerAtMs,
                    RegistrationMode.NOT_REGISTERED,
                    descriptor.requestCode,
                    descriptor.action,
                    descriptor.dataUri,
                    failure.getMessage() == null ? failure.toString() : failure.getMessage());
        }
        if (reconciler != null) {
            reconciler.recordRegistrationOutcome(next.id, registration);
        }
        if (registration.isRegistered()) {
            gateway.scheduleAdvanceNotification(next, nextTriggerAtMs);
        }
        return registration;
    }

    private static Registration supersededRegistration(
            long alarmId, String occurrenceId, long triggerAtMs) {
        TriggerDescriptor descriptor = createTriggerDescriptor(alarmId);
        return new Registration(
                alarmId,
                occurrenceId == null ? "" : occurrenceId,
                triggerAtMs,
                RegistrationMode.NOT_REGISTERED,
                descriptor.requestCode,
                descriptor.action,
                descriptor.dataUri,
                "Superseded by concurrent update");
    }

    public static ExpirationDecision expireOccurrence(StoredAlarm alarm, long nowMs) {
        if (alarm == null || alarm.nextTriggerAtMs <= 0L || alarm.nextTriggerAtMs > nowMs) {
            return new ExpirationDecision(ExpirationAction.NONE, MissedState.NONE);
        }
        if (alarm.quickNap) {
            return new ExpirationDecision(
                    ExpirationAction.DELETE, MissedState.MISSED_QUICK_NAP);
        }
        if (alarm.repeatMode == 0) {
            return new ExpirationDecision(ExpirationAction.DISABLE, MissedState.MISSED_ONCE);
        }
        return new ExpirationDecision(
                ExpirationAction.ADVANCE_RECURRING, MissedState.MISSED_RECURRING);
    }

    public static RegistrationMode chooseRegistrationMode(
            boolean exactAvailable, boolean enabled, long triggerAtMs, long nowMs) {
        if (!enabled || triggerAtMs <= nowMs) {
            return RegistrationMode.NOT_REGISTERED;
        }
        return exactAvailable
                ? RegistrationMode.EXACT_ALARM_CLOCK
                : RegistrationMode.BEST_EFFORT_IDLE_ALLOWED;
    }

    public static TriggerDescriptor createTriggerDescriptor(long alarmId) {
        return new TriggerDescriptor(alarmId);
    }

    public static PendingIntentIdentity triggerIdentity(long alarmId) {
        return new PendingIntentIdentity(alarmId);
    }

    public static ProtectionLevel deriveProtection(
            CapabilitySnapshot capabilities,
            ReconcileReport report,
            List<Long> enabledAlarmIds) {
        if (enabledAlarmIds == null || enabledAlarmIds.isEmpty()) {
            return ProtectionLevel.FULL;
        }
        if (capabilities == null || !capabilities.exactAlarmAvailable
                || !capabilities.notificationsAvailable || !capabilities.fullScreenAvailable
                || report == null || !report.completed || !report.failedAlarmIds.isEmpty()) {
            return ProtectionLevel.LIMITED;
        }
        Set<Long> successful = new HashSet<>();
        for (Registration entry : report.entries) {
            if (entry != null && entry.isRegistered()) {
                successful.add(entry.alarmId);
            }
        }
        return successful.containsAll(enabledAlarmIds)
                ? ProtectionLevel.FULL : ProtectionLevel.LIMITED;
    }

    public static int countMissingCoreCapabilities(
            CapabilitySnapshot capabilities, boolean ringChannelLimited) {
        if (capabilities == null) {
            return 3;
        }
        int missing = 0;
        if (!capabilities.exactAlarmAvailable) {
            missing++;
        }
        if (!capabilities.notificationsAvailable || ringChannelLimited) {
            missing++;
        }
        if (!capabilities.fullScreenAvailable) {
            missing++;
        }
        return missing;
    }

    public static int countRemainingSetupSteps(
            CapabilitySnapshot capabilities,
            boolean ringChannelLimited,
            boolean batteryOptimizationIgnored) {
        int missing = countMissingCoreCapabilities(capabilities, ringChannelLimited);
        if (!batteryOptimizationIgnored) {
            missing++;
        }
        return missing;
    }

    public static boolean shouldShowSetupWarning(
            CapabilitySnapshot capabilities, boolean ringChannelLimited) {
        return countMissingCoreCapabilities(capabilities, ringChannelLimited) > 0;
    }

    public static boolean isForceStopGuidanceRequired(int apiLevel) {
        return apiLevel >= 30;
    }

    public static HandoffDecision decideHandoff(
            boolean serviceStartRejected, CapabilitySnapshot capabilities) {
        if (!serviceStartRejected) {
            return HandoffDecision.START_SERVICE;
        }
        // A full-screen intent is part of a notification and cannot replace one.
        if (capabilities != null && capabilities.notificationsAvailable) {
            return HandoffDecision.POST_NOTIFICATION_FALLBACK;
        }
        return HandoffDecision.RECORD_UNDELIVERABLE;
    }

    static boolean recordUndeliverable(AlarmScheduleStore store, long id, String occurrence,
            long nowMs, boolean deleteExpired) {
        StoredAlarm current = store.findById(id);
        if (!ownsClaim(current, occurrence)) return false;

        // The receiver advances recurring alarms before handing off the current ring.
        // Record the rejected claim, never tomorrow's occurrence, and keep its schedule.
        MissedState reason = current.quickNap ? MissedState.MISSED_QUICK_NAP
                : current.repeatMode == 0 ? MissedState.MISSED_ONCE : MissedState.MISSED_RECURRING;
        MissedAlarmOutcome outcome = new MissedAlarmOutcome("undelivered:" + id + ":" + occurrence,
                id, occurrence, reason, nowMs, current.label);
        boolean remove = current.quickNap || (current.repeatMode == 0 && deleteExpired);
        StoredAlarm remaining = current.withClaimedOccurrence("").withSnoozeCount(0);
        if (current.repeatMode == 0) {
            remaining = remaining.withEnabled(false).withMissedState(reason);
        }
        store.applyMissedTransition(outcome, remove ? null : remaining, remove);
        return true;
    }

    public static int deterministicRequestCode(long alarmId) {
        return (int) (alarmId ^ (alarmId >>> 32));
    }
}
