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
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Restores derived AlarmManager registrations from durable logical alarm state. */
public final class AlarmScheduleReconciler {
    static final int MAX_CONFLICT_RETRIES = 3;
    public static final long CLAIM_HANDOFF_GRACE_MS = 30_000L;
    private static final int GATEWAY_LOCK_STRIPES = 16;
    private static final Object[] GATEWAY_LOCKS = new Object[GATEWAY_LOCK_STRIPES];
    private static final Object ACTIVE_HANDOFFS_LOCK = new Object();
    private static final Map<String, Integer> ACTIVE_CLAIM_HANDOFFS = new HashMap<>();

    static {
        for (int i = 0; i < GATEWAY_LOCKS.length; i++) {
            GATEWAY_LOCKS[i] = new Object();
        }
    }

    private final AlarmScheduleStore store;
    private final NextOccurrenceCalculator calculator;
    private final AlarmRegistrationGateway registrationGateway;
    private final LongSupplier clock;
    private final Supplier<ZoneId> zoneSupplier;
    private final Predicate<StoredAlarm> deleteExpiredAlarms;
    private final Object stateLock = new Object();
    private final Set<Long> lastFailedAlarmIds = new HashSet<>();
    private final Map<Long, Registration> verifiedRegistrations = new HashMap<>();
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
        for (int attempt = 0; attempt <= MAX_CONFLICT_RETRIES; attempt++) {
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

            List<MissedAlarmOutcome> stagedOutcomes = new ArrayList<>();
            List<StoredAlarm> stagedUpserts = new ArrayList<>();
            List<Long> stagedDeletes = new ArrayList<>();
            List<PlannedAction> plannedActions = new ArrayList<>();
            boolean hasEnabled = false;

            // Phase 1: compute per-alarm decisions, stage store mutations, and plan gateway actions.
            for (StoredAlarm original : alarms) {
                if (!original.enabled) {
                    continue;
                }
                hasEnabled = true;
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

            // Phase 2: atomically validate the original snapshot and commit all staged mutations.
            if (!stagedOutcomes.isEmpty() || !stagedUpserts.isEmpty() || !stagedDeletes.isEmpty()) {
                boolean committed;
                try {
                    committed = store.applyBatchIfUnchanged(
                            alarms, stagedOutcomes, stagedUpserts, stagedDeletes);
                } catch (RuntimeException failure) {
                    synchronized (stateLock) {
                        lastPassIncomplete = true;
                    }
                    return new ReconcileReport(reason, false, entries, failedAlarmIds, nowMs);
                }
                if (!committed) {
                    // Snapshot changed concurrently; discard stale plan and recompute.
                    continue;
                }
            }

            Boolean evaluatedExact = hasEnabled ? registrationGateway.canScheduleExactAlarms() : null;
            boolean exactAlarmAvailable = evaluatedExact != null && evaluatedExact;
            boolean exactCapabilityChanged = evaluatedExact != null
                    && previousExactAvailable != null
                    && previousExactAvailable.booleanValue() != exactAlarmAvailable;
            boolean allowSkipUnchanged = attempt == 0
                    && reason == ReconcileReason.APP_RESUME
                    && !previousIncomplete
                    && !exactCapabilityChanged;

            // Phase 3: execute planned gateway cancellations and schedules against verified state.
            boolean conflicted = false;
            for (PlannedAction action : plannedActions) {
                boolean executed = executePlannedAction(
                        action,
                        nowMs,
                        exactAlarmAvailable,
                        allowSkipUnchanged && !previouslyFailed.contains(action.original.id),
                        entries,
                        failedAlarmIds);
                if (!executed) {
                    conflicted = true;
                    break;
                }
            }
            if (conflicted) {
                continue;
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

        synchronized (stateLock) {
            lastPassIncomplete = true;
        }
        return new ReconcileReport(
                reason,
                false,
                Collections.emptyList(),
                Collections.emptyList(),
                clock.getAsLong());
    }

    /**
     * Reconciles a single alarm (created, edited, toggled, or deleted) without issuing
     * AlarmManager gateway calls for other unchanged enabled alarms.
     */
    public ReconcileReport reconcileAlarm(long alarmId) {
        for (int attempt = 0; attempt <= MAX_CONFLICT_RETRIES; attempt++) {
            long nowMs = clock.getAsLong();
            List<Registration> entries = new ArrayList<>();
            List<Long> failedAlarmIds = new ArrayList<>();
            List<StoredAlarm> alarms;
            try {
                alarms = store.loadAll();
            } catch (RuntimeException failure) {
                return new ReconcileReport(
                        ReconcileReason.APP_RESUME, false, entries, failedAlarmIds, nowMs);
            }

            Set<Long> previouslyFailed;
            Map<Long, Registration> verifiedSnapshot;
            synchronized (stateLock) {
                previouslyFailed = new HashSet<>(lastFailedAlarmIds);
                verifiedSnapshot = new HashMap<>(verifiedRegistrations);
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

            PlannedAction targetAction = null;
            if (target != null && target.enabled) {
                List<MissedAlarmOutcome> stagedOutcomes = new ArrayList<>();
                List<StoredAlarm> stagedUpserts = new ArrayList<>();
                List<Long> stagedDeletes = new ArrayList<>();
                try {
                    AlarmPlan plan = planAlarm(target, ReconcileReason.APP_RESUME, nowMs);
                    if (plan.stagedOutcome != null) {
                        stagedOutcomes.add(plan.stagedOutcome);
                    }
                    if (plan.stagedDeleteId != null) {
                        stagedDeletes.add(plan.stagedDeleteId);
                    } else if (plan.stagedUpsert != null) {
                        stagedUpserts.add(plan.stagedUpsert);
                    }
                    targetAction = plan.action;
                } catch (RuntimeException failure) {
                    targetAction = PlannedAction.failed(
                            target, failedRegistration(target, failure.getMessage()));
                }
                if (!stagedOutcomes.isEmpty() || !stagedUpserts.isEmpty() || !stagedDeletes.isEmpty()) {
                    boolean committed;
                    try {
                        committed = store.applyBatchIfUnchanged(
                                alarms, stagedOutcomes, stagedUpserts, stagedDeletes);
                    } catch (RuntimeException failure) {
                        return new ReconcileReport(
                                ReconcileReason.APP_RESUME, false, entries, failedAlarmIds, nowMs);
                    }
                    if (!committed) {
                        continue;
                    }
                }
            }

            Boolean evaluatedExact = hasEnabled ? registrationGateway.canScheduleExactAlarms() : null;
            boolean exactAlarmAvailable = evaluatedExact != null && evaluatedExact;

            if (target == null || !target.enabled) {
                CancelStatus cancelStatus = executeGuardedCancel(alarmId, target);
                if (cancelStatus == CancelStatus.CONFLICT) {
                    continue;
                }
                if (cancelStatus == CancelStatus.STORE_ERROR) {
                    synchronized (stateLock) {
                        lastPassIncomplete = true;
                    }
                    return new ReconcileReport(
                            ReconcileReason.APP_RESUME, false, entries, failedAlarmIds, nowMs);
                }
            }

            boolean targetFailed = false;
            boolean targetConflicted = false;
            for (StoredAlarm original : alarms) {
                if (!original.enabled) {
                    continue;
                }
                if (original.id == alarmId && targetAction != null) {
                    int failuresBefore = failedAlarmIds.size();
                    boolean executed = executePlannedAction(
                            targetAction,
                            nowMs,
                            exactAlarmAvailable,
                            false,
                            entries,
                            failedAlarmIds);
                    if (!executed) {
                        targetConflicted = true;
                        break;
                    }
                    targetFailed = failedAlarmIds.size() > failuresBefore;
                } else if (previouslyFailed.contains(original.id)) {
                    entries.add(failedRegistration(original, "Registration failed"));
                    failedAlarmIds.add(original.id);
                } else {
                    Registration verified = verifiedSnapshot.get(original.id);
                    if (matchesVerifiedRegistration(
                            verified, original, exactAlarmAvailable, nowMs)) {
                        entries.add(verified);
                    }
                }
            }
            if (targetConflicted) {
                continue;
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
            return new ReconcileReport(
                    ReconcileReason.APP_RESUME, true, entries, failedAlarmIds, nowMs);
        }

        synchronized (stateLock) {
            lastPassIncomplete = true;
        }
        return new ReconcileReport(
                ReconcileReason.APP_RESUME,
                false,
                Collections.emptyList(),
                Collections.emptyList(),
                clock.getAsLong());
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
            synchronized (gatewayLockFor(alarm.id)) {
                StoredAlarm current;
                try {
                    current = store.findById(alarm.id);
                } catch (RuntimeException failure) {
                    continue;
                }
                if (current != null
                        && current.enabled
                        && current.nextTriggerAtMs > nowMs
                        && !current.occurrenceId.isEmpty()
                        && !isClaimHandoffProtected(current, nowMs)) {
                    registrationGateway.scheduleAdvanceNotification(
                            current, current.nextTriggerAtMs);
                } else {
                    registrationGateway.cancelAdvanceNotification(alarm.id);
                }
            }
        }
    }

    /**
     * Records the outcome of an external gateway registration (e.g., following-occurrence scheduling
     * from {@link AlarmTriggerReceiver}) so recovery knows whether the current occurrence has a
     * confirmed system registration or needs retry.
     */
    public void recordRegistrationOutcome(long alarmId, Registration registration) {
        synchronized (stateLock) {
            if (registration != null && registration.isRegistered()) {
                verifiedRegistrations.put(alarmId, registration);
                lastFailedAlarmIds.remove(alarmId);
            } else {
                verifiedRegistrations.remove(alarmId);
                lastFailedAlarmIds.add(alarmId);
            }
        }
    }

    /** Clears any cached verified registration record for a cancelled or disabled alarm. */
    public void clearVerifiedRegistration(long alarmId) {
        synchronized (stateLock) {
            verifiedRegistrations.remove(alarmId);
            lastFailedAlarmIds.remove(alarmId);
        }
    }

    /**
     * Returns the shared per-alarm striped monitor used to serialize store freshness checks and
     * {@link AlarmRegistrationGateway} mutations across the reconciler and direct callers
     * (receiver, ringing service, UI, backup import).
     *
     * <p>Lock ordering is strictly {@code gatewayLockFor(alarmId) -> store -> gateway -> stateLock}
     * to prevent lock inversion.
     */
    public static Object gatewayLockFor(long alarmId) {
        return GATEWAY_LOCKS[Math.floorMod(Long.hashCode(alarmId), GATEWAY_LOCKS.length)];
    }

    /**
     * Marks an in-process trigger handoff ({@code claimOccurrence -> transitionClaimedOccurrence})
     * as active so concurrent reconciliation defers instead of expiring or deleting the claimed
     * occurrence mid-handoff. Always pair with {@link #endClaimHandoff(long, String)} in a
     * {@code finally} block.
     */
    public static void beginClaimHandoff(long alarmId, String occurrenceId) {
        if (occurrenceId == null || occurrenceId.isEmpty()) {
            return;
        }
        String key = claimHandoffKey(alarmId, occurrenceId);
        synchronized (ACTIVE_HANDOFFS_LOCK) {
            Integer count = ACTIVE_CLAIM_HANDOFFS.get(key);
            ACTIVE_CLAIM_HANDOFFS.put(key, count == null ? 1 : count + 1);
        }
    }

    /** Clears an in-process trigger handoff marker registered via {@link #beginClaimHandoff}. */
    public static void endClaimHandoff(long alarmId, String occurrenceId) {
        if (occurrenceId == null || occurrenceId.isEmpty()) {
            return;
        }
        String key = claimHandoffKey(alarmId, occurrenceId);
        synchronized (ACTIVE_HANDOFFS_LOCK) {
            Integer count = ACTIVE_CLAIM_HANDOFFS.get(key);
            if (count == null || count <= 1) {
                ACTIVE_CLAIM_HANDOFFS.remove(key);
            } else {
                ACTIVE_CLAIM_HANDOFFS.put(key, count - 1);
            }
        }
    }

    static boolean isActiveClaimHandoff(long alarmId, String occurrenceId) {
        if (occurrenceId == null || occurrenceId.isEmpty()) {
            return false;
        }
        String key = claimHandoffKey(alarmId, occurrenceId);
        synchronized (ACTIVE_HANDOFFS_LOCK) {
            return ACTIVE_CLAIM_HANDOFFS.containsKey(key);
        }
    }

    private static String claimHandoffKey(long alarmId, String occurrenceId) {
        return alarmId + "|" + occurrenceId;
    }

    private static boolean isClaimHandoffProtected(StoredAlarm alarm, long nowMs) {
        if (!AlarmDeliveryPolicy.isClaimedCurrentOccurrence(alarm)) {
            return false;
        }
        if (isActiveClaimHandoff(alarm.id, alarm.occurrenceId)) {
            return true;
        }
        if (alarm.nextTriggerAtMs <= 0L) {
            return false;
        }
        long elapsedSinceTrigger = nowMs - alarm.nextTriggerAtMs;
        return elapsedSinceTrigger >= 0L && elapsedSinceTrigger <= CLAIM_HANDOFF_GRACE_MS;
    }

    private static boolean matchesVerifiedRegistration(
            Registration verified,
            StoredAlarm alarm,
            boolean exactAlarmAvailable,
            long nowMs) {
        if (verified == null || !verified.isRegistered() || alarm == null || !alarm.enabled) {
            return false;
        }
        if (alarm.nextTriggerAtMs <= nowMs || alarm.occurrenceId.isEmpty()) {
            return false;
        }
        RegistrationMode expectedMode = AlarmDeliveryPolicy.chooseRegistrationMode(
                exactAlarmAvailable, alarm.enabled, alarm.nextTriggerAtMs, nowMs);
        if (expectedMode == RegistrationMode.NOT_REGISTERED) {
            return false;
        }
        return verified.alarmId == alarm.id
                && verified.triggerAtMs == alarm.nextTriggerAtMs
                && verified.mode == expectedMode
                && alarm.occurrenceId.equals(verified.occurrenceId);
    }

    private enum CancelStatus {
        APPLIED,
        CONFLICT,
        STORE_ERROR
    }

    private CancelStatus executeGuardedCancel(long alarmId, StoredAlarm expectedStoreState) {
        synchronized (gatewayLockFor(alarmId)) {
            StoredAlarm current;
            try {
                current = store.findById(alarmId);
            } catch (RuntimeException failure) {
                return CancelStatus.STORE_ERROR;
            }
            if (!AlarmBackupCodec.hasSameAlarmState(expectedStoreState, current)) {
                return CancelStatus.CONFLICT;
            }
            registrationGateway.cancel(alarmId);
            registrationGateway.cancelAdvanceNotification(alarmId);
            clearVerifiedRegistration(alarmId);
            return CancelStatus.APPLIED;
        }
    }

    /**
     * Executes a single planned gateway action after verifying under a per-alarm lock that the
     * durable store still holds {@code action.expectedStoreState}.
     *
     * @return {@code true} if the action was applied or skipped without conflict; {@code false} if
     *         a concurrent store mutation superseded the plan and no gateway call was issued.
     */
    private boolean executePlannedAction(
            PlannedAction action,
            long nowMs,
            boolean exactAlarmAvailable,
            boolean canSkipIfUnchanged,
            List<Registration> entries,
            List<Long> failedAlarmIds) {
        if (action.kind == ActionKind.DEFER_CLAIM_HANDOFF) {
            return true;
        }
        if (action.kind == ActionKind.PRE_COMMIT_FAILURE) {
            recordRegistrationOutcome(action.original.id, null);
            entries.add(action.failedEntry);
            failedAlarmIds.add(action.original.id);
            return true;
        }
        synchronized (gatewayLockFor(action.original.id)) {
            StoredAlarm current;
            try {
                current = store.findById(action.original.id);
            } catch (RuntimeException failure) {
                recordRegistrationOutcome(action.original.id, null);
                entries.add(failedRegistration(action.original, failure.getMessage()));
                failedAlarmIds.add(action.original.id);
                return true;
            }
            if (!AlarmBackupCodec.hasSameAlarmState(action.expectedStoreState, current)) {
                return false;
            }
            if (action.kind == ActionKind.SCHEDULE
                    && canSkipIfUnchanged
                    && !action.changed) {
                Registration liveVerified;
                boolean liveFailed;
                synchronized (stateLock) {
                    liveVerified = verifiedRegistrations.get(action.original.id);
                    liveFailed = lastFailedAlarmIds.contains(action.original.id);
                }
                if (!liveFailed
                        && matchesVerifiedRegistration(
                                liveVerified,
                                current,
                                exactAlarmAvailable,
                                nowMs)) {
                    entries.add(liveVerified);
                    return true;
                }
            }
            try {
                if (action.kind == ActionKind.CANCEL_ONLY) {
                    registrationGateway.cancel(action.original.id);
                    registrationGateway.cancelAdvanceNotification(action.original.id);
                    if (action.failedEntry != null) {
                        recordRegistrationOutcome(action.original.id, null);
                        entries.add(action.failedEntry);
                        failedAlarmIds.add(action.original.id);
                    } else {
                        clearVerifiedRegistration(action.original.id);
                    }
                } else {
                    if (action.cancelAdvanceFirst) {
                        registrationGateway.cancelAdvanceNotification(action.alarmToSchedule.id);
                    }
                    Registration result = registrationGateway.schedule(
                            action.alarmToSchedule, exactAlarmAvailable);
                    recordRegistrationOutcome(action.alarmToSchedule.id, result);
                    entries.add(result);
                    if (result.isRegistered()) {
                        registrationGateway.scheduleAdvanceNotification(
                                action.alarmToSchedule, action.alarmToSchedule.nextTriggerAtMs);
                    } else {
                        failedAlarmIds.add(action.alarmToSchedule.id);
                    }
                }
            } catch (RuntimeException failure) {
                recordRegistrationOutcome(action.original.id, null);
                entries.add(failedRegistration(action.original, failure.getMessage()));
                failedAlarmIds.add(action.original.id);
            }
            return true;
        }
    }

    private AlarmPlan planAlarm(StoredAlarm original, ReconcileReason reason, long nowMs) {
        if (isClaimHandoffProtected(original, nowMs)) {
            return new AlarmPlan(
                    null,
                    null,
                    null,
                    PlannedAction.deferClaimHandoff(original));
        }

        MissedAlarmOutcome stagedOutcome = null;
        StoredAlarm stagedUpsert = null;
        Long stagedDeleteId = null;
        boolean cancelAdvanceFirst = false;
        boolean changed = false;

        StoredAlarm alarm = original;
        boolean recoveringClaimedCurrent = AlarmDeliveryPolicy.isClaimedCurrentOccurrence(original);
        AlarmDeliveryPolicy.ExpirationDecision expiration =
                AlarmDeliveryPolicy.expireOccurrence(original, nowMs);
        if (expiration.action != AlarmDeliveryPolicy.ExpirationAction.NONE) {
            changed = true;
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
                    if (recoveringClaimedCurrent) {
                        alarm = alarm.withClaimedOccurrence("");
                    }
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
                        if (recoveringClaimedCurrent) {
                            alarm = alarm.withClaimedOccurrence("");
                        }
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
                    PlannedAction.cancelOnly(original, alarm, null));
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
                            PlannedAction.cancelOnly(original, stagedUpsert, null));
                }
                Registration failed = failedRegistration(alarm, "No future occurrence");
                return new AlarmPlan(
                        stagedOutcome,
                        stagedUpsert,
                        stagedDeleteId,
                        PlannedAction.cancelOnly(original, alarm, failed));
            }
            if (alarm.nextTriggerAtMs != nextTrigger || alarm.occurrenceId.isEmpty()) {
                alarm = AlarmDeliveryPolicy.createNextOccurrence(alarm, nextTrigger)
                        .withClaimedOccurrence(alarm.lastClaimedOccurrenceId);
                stagedUpsert = alarm;
                cancelAdvanceFirst = true;
                changed = true;
            }
        }

        return new AlarmPlan(
                stagedOutcome,
                stagedUpsert,
                stagedDeleteId,
                PlannedAction.schedule(original, alarm, cancelAdvanceFirst, changed));
    }

    private boolean needsCalendarRefresh(StoredAlarm alarm, ReconcileReason reason) {
        // Naps and snoozes are duration-based. Reinterpreting them as local clock
        // alarms would silently replace a pending snooze with tomorrow's ring.
        if (alarm.quickNap || alarm.isSnoozed()) {
            return false;
        }
        return reason == ReconcileReason.TIMEZONE_CHANGED
                || reason == ReconcileReason.TIME_CHANGED
                || ((alarm.repeatMode == AlarmDeliveryModels.REPEAT_STATUTORY_WORKDAYS
                        || alarm.repeatMode == AlarmDeliveryModels.REPEAT_STATUTORY_REST_DAYS)
                        && (reason == ReconcileReason.HOLIDAY_RULES_CHANGED
                                || reason == ReconcileReason.PACKAGE_REPLACED
                                || reason == ReconcileReason.APP_LAUNCH
                                || reason == ReconcileReason.BACKUP_RESTORED));
    }

    private enum ActionKind {
        DEFER_CLAIM_HANDOFF,
        PRE_COMMIT_FAILURE,
        CANCEL_ONLY,
        SCHEDULE
    }

    private static final class PlannedAction {
        final ActionKind kind;
        final StoredAlarm original;
        final StoredAlarm expectedStoreState;
        final StoredAlarm alarmToSchedule;
        final boolean cancelAdvanceFirst;
        final boolean changed;
        final Registration failedEntry;

        private PlannedAction(
                ActionKind kind,
                StoredAlarm original,
                StoredAlarm expectedStoreState,
                StoredAlarm alarmToSchedule,
                boolean cancelAdvanceFirst,
                boolean changed,
                Registration failedEntry) {
            this.kind = kind;
            this.original = original;
            this.expectedStoreState = expectedStoreState;
            this.alarmToSchedule = alarmToSchedule;
            this.cancelAdvanceFirst = cancelAdvanceFirst;
            this.changed = changed;
            this.failedEntry = failedEntry;
        }

        static PlannedAction deferClaimHandoff(StoredAlarm original) {
            return new PlannedAction(
                    ActionKind.DEFER_CLAIM_HANDOFF,
                    original,
                    original,
                    null,
                    false,
                    false,
                    null);
        }

        static PlannedAction failed(StoredAlarm original, Registration failedEntry) {
            return new PlannedAction(
                    ActionKind.PRE_COMMIT_FAILURE,
                    original,
                    original,
                    null,
                    false,
                    false,
                    failedEntry);
        }

        static PlannedAction cancelOnly(
                StoredAlarm original, StoredAlarm expectedStoreState, Registration failedEntry) {
            return new PlannedAction(
                    ActionKind.CANCEL_ONLY,
                    original,
                    expectedStoreState,
                    null,
                    false,
                    true,
                    failedEntry);
        }

        static PlannedAction schedule(
                StoredAlarm original,
                StoredAlarm alarmToSchedule,
                boolean cancelAdvanceFirst,
                boolean changed) {
            return new PlannedAction(
                    ActionKind.SCHEDULE,
                    original,
                    alarmToSchedule,
                    alarmToSchedule,
                    cancelAdvanceFirst,
                    changed,
                    null);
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
