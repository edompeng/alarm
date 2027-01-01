package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ClaimResult;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedAlarmOutcome;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.util.Collection;
import java.util.List;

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
