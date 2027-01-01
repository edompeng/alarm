package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ClaimResult;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedAlarmOutcome;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/** Durable alarm state and atomic occurrence-claim boundary. */
public interface AlarmScheduleStore {
    List<StoredAlarm> loadAll();

    StoredAlarm findById(long alarmId);

    void save(StoredAlarm alarm);

    void delete(long alarmId);

    ClaimResult claimOccurrence(
            long alarmId, String occurrenceId, long triggerAtMs, String localDate);

    /** Persists the outcome before applying the alarm update or deletion in one critical section. */
    void applyMissedTransition(
            MissedAlarmOutcome outcome, StoredAlarm updatedAlarm, boolean deleteAlarm);

    /**
     * Persists missed outcomes before applying alarm upserts and deletions in one critical section.
     */
    default void applyBatch(
            List<MissedAlarmOutcome> outcomes,
            List<StoredAlarm> updatedAlarms,
            List<Long> deletedAlarmIds) {
        if (outcomes != null) {
            for (MissedAlarmOutcome outcome : outcomes) {
                applyMissedTransition(outcome, null, false);
            }
        }
        if (updatedAlarms != null) {
            for (StoredAlarm alarm : updatedAlarms) {
                save(alarm);
            }
        }
        if (deletedAlarmIds != null) {
            for (Long alarmId : deletedAlarmIds) {
                delete(alarmId);
            }
        }
    }

    /**
     * Atomically validates that the store's current alarm snapshot still matches
     * {@code expectedAlarms} before persisting missed outcomes, alarm upserts, and deletions in
     * one critical section.
     *
     * @return {@code true} if the expected snapshot matched and the batch was committed;
     *         {@code false} if a concurrent modification was detected and no changes were written.
     */
    default boolean applyBatchIfUnchanged(
            List<StoredAlarm> expectedAlarms,
            List<MissedAlarmOutcome> outcomes,
            List<StoredAlarm> updatedAlarms,
            List<Long> deletedAlarmIds) {
        Objects.requireNonNull(expectedAlarms, "expectedAlarms");
        if (!AlarmBackupCodec.hasSameAlarmState(expectedAlarms, loadAll())) {
            return false;
        }
        applyBatch(outcomes, updatedAlarms, deletedAlarmIds);
        return true;
    }

    /**
     * Atomically validates that the store still holds {@code expectedAlarm} before updating or
     * deleting that alarm in one critical section.
     *
     * @return {@code true} if {@code expectedAlarm} matched the current store state and the
     *         transition was committed; {@code false} if the alarm was concurrently modified or
     *         deleted and no changes were written.
     */
    default boolean applyAlarmIfUnchanged(
            StoredAlarm expectedAlarm,
            StoredAlarm updatedAlarm,
            boolean deleteAlarm) {
        Objects.requireNonNull(expectedAlarm, "expectedAlarm");
        if (!deleteAlarm) {
            Objects.requireNonNull(updatedAlarm, "updatedAlarm");
            if (updatedAlarm.id != expectedAlarm.id) {
                throw new IllegalArgumentException(
                        "updatedAlarm.id must match expectedAlarm.id");
            }
        }
        List<StoredAlarm> snapshot = loadAll();
        boolean matched = false;
        for (StoredAlarm alarm : snapshot) {
            if (alarm.id == expectedAlarm.id) {
                if (!AlarmBackupCodec.hasSameAlarmState(expectedAlarm, alarm)) {
                    return false;
                }
                matched = true;
                break;
            }
        }
        if (!matched) {
            return false;
        }
        return applyBatchIfUnchanged(
                snapshot,
                Collections.emptyList(),
                deleteAlarm ? Collections.emptyList() : Collections.singletonList(updatedAlarm),
                deleteAlarm
                        ? Collections.singletonList(expectedAlarm.id)
                        : Collections.emptyList());
    }

    /**
     * Re-reads current alarms, verifies REPLACE snapshot consistency, merges imported alarms using
     * pre-resolved ringtone availability (no external I/O), and commits within one critical section.
     */
    default AlarmBackupCodec.ImportCommitResult applyBackupImportAtomically(
            List<StoredAlarm> importedAlarms,
            AlarmBackupCodec.ImportMode mode,
            List<StoredAlarm> expectedExisting,
            Predicate<String> isRingtoneAvailable,
            String defaultRingtoneTitle) {
        List<StoredAlarm> currentExisting = loadAll();
        if (mode == AlarmBackupCodec.ImportMode.REPLACE
                && expectedExisting != null
                && !AlarmBackupCodec.hasSameAlarmState(expectedExisting, currentExisting)) {
            return AlarmBackupCodec.ImportCommitResult.conflict(currentExisting);
        }
        AlarmBackupCodec.MergeResult mergeResult = AlarmBackupCodec.mergeAlarmsWithReport(
                currentExisting, importedAlarms, mode, isRingtoneAvailable, defaultRingtoneTitle);
        if (mode == AlarmBackupCodec.ImportMode.REPLACE) {
            for (StoredAlarm old : currentExisting) {
                delete(old.id);
            }
        }
        for (StoredAlarm alarm : mergeResult.alarms) {
            save(alarm);
        }
        return AlarmBackupCodec.ImportCommitResult.committed(
                currentExisting, mergeResult.alarms, mergeResult.ringtoneFallbackCount);
    }

    List<MissedAlarmOutcome> loadPendingMissedOutcomes();

    void acknowledgeMissedOutcome(String outcomeId);

    /** Acknowledges multiple missed outcomes in one durable write when supported by the store. */
    default void acknowledgeMissedOutcomes(Collection<String> outcomeIds) {
        if (outcomeIds == null || outcomeIds.isEmpty()) {
            return;
        }
        for (String outcomeId : outcomeIds) {
            if (outcomeId != null) {
                acknowledgeMissedOutcome(outcomeId);
            }
        }
    }
}
