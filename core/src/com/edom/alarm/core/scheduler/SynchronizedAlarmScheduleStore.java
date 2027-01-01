package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ClaimResult;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedAlarmOutcome;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/** Framework-free synchronized store semantics over an injected durable persistence adapter. */
public final class SynchronizedAlarmScheduleStore implements AlarmScheduleStore {
    public interface Persistence {
        List<StoredAlarm> readAlarms();

        void writeAlarms(List<StoredAlarm> alarms);

        List<MissedAlarmOutcome> readOutcomes();

        void writeOutcomes(List<MissedAlarmOutcome> outcomes);
    }

    private final Persistence persistence;

    public SynchronizedAlarmScheduleStore(Persistence persistence) {
        this.persistence = Objects.requireNonNull(persistence);
    }

    @Override
    public synchronized List<StoredAlarm> loadAll() {
        return new ArrayList<>(persistence.readAlarms());
    }

    @Override
    public synchronized StoredAlarm findById(long alarmId) {
        for (StoredAlarm alarm : persistence.readAlarms()) {
            if (alarm.id == alarmId) {
                return alarm;
            }
        }
        return null;
    }

    @Override
    public synchronized void save(StoredAlarm alarm) {
        List<StoredAlarm> alarms = new ArrayList<>(persistence.readAlarms());
        boolean replaced = false;
        for (int i = 0; i < alarms.size(); i++) {
            if (alarms.get(i).id == alarm.id) {
                alarms.set(i, alarm);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            alarms.add(alarm);
        }
        persistence.writeAlarms(alarms);
    }

    @Override
    public synchronized void delete(long alarmId) {
        List<StoredAlarm> alarms = new ArrayList<>(persistence.readAlarms());
        alarms.removeIf(alarm -> alarm.id == alarmId);
        persistence.writeAlarms(alarms);
    }

    @Override
    public synchronized ClaimResult claimOccurrence(
            long alarmId, String occurrenceId, long triggerAtMs, String localDate) {
        List<StoredAlarm> alarms = new ArrayList<>(persistence.readAlarms());
        for (int i = 0; i < alarms.size(); i++) {
            StoredAlarm alarm = alarms.get(i);
            if (alarm.id != alarmId) {
                continue;
            }
            boolean skipped = localDate != null && alarm.skippedDates.contains(localDate);
            if (triggerAtMs != alarm.nextTriggerAtMs) {
                return ClaimResult.STALE;
            }
            AlarmDeliveryPolicy.ClaimDecision decision =
                    AlarmDeliveryPolicy.claimOccurrence(alarm, occurrenceId, skipped);
            if (decision.result == ClaimResult.CLAIMED) {
                alarms.set(i, decision.updatedAlarm);
                persistence.writeAlarms(alarms);
            }
            return decision.result;
        }
        return ClaimResult.MISSING;
    }

    @Override
    public synchronized void applyMissedTransition(
            MissedAlarmOutcome outcome, StoredAlarm updatedAlarm, boolean deleteAlarm) {
        List<MissedAlarmOutcome> outcomes = new ArrayList<>(persistence.readOutcomes());
        boolean duplicate = outcomes.stream()
                .anyMatch(existing -> existing.outcomeId.equals(outcome.outcomeId));
        if (!duplicate) {
            outcomes.add(outcome);
            persistence.writeOutcomes(outcomes);
        }
        if (deleteAlarm) {
            delete(outcome.alarmId);
        } else if (updatedAlarm != null) {
            save(updatedAlarm);
        }
    }

    @Override
    public synchronized void applyBatch(
            List<MissedAlarmOutcome> outcomes,
            List<StoredAlarm> updatedAlarms,
            List<Long> deletedAlarmIds) {
        applyBatchInternal(null, outcomes, updatedAlarms, deletedAlarmIds);
    }

    @Override
    public synchronized boolean applyBatchIfUnchanged(
            List<StoredAlarm> expectedAlarms,
            List<MissedAlarmOutcome> outcomes,
            List<StoredAlarm> updatedAlarms,
            List<Long> deletedAlarmIds) {
        Objects.requireNonNull(expectedAlarms, "expectedAlarms");
        return applyBatchInternal(expectedAlarms, outcomes, updatedAlarms, deletedAlarmIds);
    }

    @Override
    public synchronized boolean applyAlarmIfUnchanged(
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
        List<StoredAlarm> alarms = new ArrayList<>(persistence.readAlarms());
        int matchIndex = -1;
        for (int i = 0; i < alarms.size(); i++) {
            StoredAlarm current = alarms.get(i);
            if (current.id == expectedAlarm.id) {
                if (!AlarmBackupCodec.hasSameAlarmState(expectedAlarm, current)) {
                    return false;
                }
                matchIndex = i;
                break;
            }
        }
        if (matchIndex < 0) {
            return false;
        }
        if (deleteAlarm) {
            alarms.remove(matchIndex);
        } else {
            alarms.set(matchIndex, updatedAlarm);
        }
        persistence.writeAlarms(alarms);
        return true;
    }

    private boolean applyBatchInternal(
            List<StoredAlarm> expectedAlarms,
            List<MissedAlarmOutcome> outcomes,
            List<StoredAlarm> updatedAlarms,
            List<Long> deletedAlarmIds) {
        List<MissedAlarmOutcome> outcomeList =
                outcomes == null ? Collections.emptyList() : outcomes;
        List<StoredAlarm> upsertList =
                updatedAlarms == null ? Collections.emptyList() : updatedAlarms;
        List<Long> deleteList =
                deletedAlarmIds == null ? Collections.emptyList() : deletedAlarmIds;

        for (MissedAlarmOutcome outcome : outcomeList) {
            Objects.requireNonNull(outcome, "outcome");
        }
        Map<Long, StoredAlarm> upsertsById = new LinkedHashMap<>();
        for (StoredAlarm alarm : upsertList) {
            Objects.requireNonNull(alarm, "alarm");
            upsertsById.put(alarm.id, alarm);
        }
        Set<Long> deleteIds = new LinkedHashSet<>();
        for (Long alarmId : deleteList) {
            Objects.requireNonNull(alarmId, "alarmId");
            if (upsertsById.containsKey(alarmId)) {
                throw new IllegalArgumentException(
                        "A batch cannot update and delete the same alarm: " + alarmId);
            }
            deleteIds.add(alarmId);
        }

        List<StoredAlarm> currentAlarms = null;
        if (expectedAlarms != null) {
            currentAlarms = new ArrayList<>(persistence.readAlarms());
            if (!AlarmBackupCodec.hasSameAlarmState(expectedAlarms, currentAlarms)) {
                return false;
            }
        }

        if (outcomeList.isEmpty() && upsertList.isEmpty() && deleteList.isEmpty()) {
            return true;
        }

        if (!outcomeList.isEmpty()) {
            List<MissedAlarmOutcome> currentOutcomes = new ArrayList<>(persistence.readOutcomes());
            Set<String> existingOutcomeIds = new LinkedHashSet<>(currentOutcomes.size());
            for (MissedAlarmOutcome existing : currentOutcomes) {
                existingOutcomeIds.add(existing.outcomeId);
            }
            boolean outcomesChanged = false;
            for (MissedAlarmOutcome outcome : outcomeList) {
                if (existingOutcomeIds.add(outcome.outcomeId)) {
                    currentOutcomes.add(outcome);
                    outcomesChanged = true;
                }
            }
            if (outcomesChanged) {
                persistence.writeOutcomes(currentOutcomes);
            }
        }

        if (!upsertsById.isEmpty() || !deleteIds.isEmpty()) {
            if (currentAlarms == null) {
                currentAlarms = new ArrayList<>(persistence.readAlarms());
            }
            List<StoredAlarm> nextAlarms =
                    new ArrayList<>(currentAlarms.size() + upsertsById.size());
            Set<Long> handledUpserts = new LinkedHashSet<>();
            boolean alarmsChanged = false;
            for (StoredAlarm existing : currentAlarms) {
                if (deleteIds.contains(existing.id)) {
                    alarmsChanged = true;
                    continue;
                }
                StoredAlarm replacement = upsertsById.get(existing.id);
                if (replacement != null) {
                    if (handledUpserts.add(existing.id)) {
                        nextAlarms.add(replacement);
                    }
                    alarmsChanged = true;
                } else {
                    nextAlarms.add(existing);
                }
            }
            for (StoredAlarm alarm : upsertsById.values()) {
                if (!handledUpserts.contains(alarm.id)) {
                    nextAlarms.add(alarm);
                    alarmsChanged = true;
                }
            }
            if (alarmsChanged) {
                persistence.writeAlarms(nextAlarms);
            }
        }
        return true;
    }

    @Override
    public synchronized AlarmBackupCodec.ImportCommitResult applyBackupImportAtomically(
            List<StoredAlarm> importedAlarms,
            AlarmBackupCodec.ImportMode mode,
            List<StoredAlarm> expectedExisting,
            Predicate<String> isRingtoneAvailable,
            String defaultRingtoneTitle) {
        Objects.requireNonNull(importedAlarms, "importedAlarms");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(isRingtoneAvailable, "isRingtoneAvailable");
        List<StoredAlarm> currentExisting = new ArrayList<>(persistence.readAlarms());
        if (mode == AlarmBackupCodec.ImportMode.REPLACE
                && expectedExisting != null
                && !AlarmBackupCodec.hasSameAlarmState(expectedExisting, currentExisting)) {
            return AlarmBackupCodec.ImportCommitResult.conflict(currentExisting);
        }
        AlarmBackupCodec.MergeResult mergeResult = AlarmBackupCodec.mergeAlarmsWithReport(
                currentExisting, importedAlarms, mode, isRingtoneAvailable, defaultRingtoneTitle);
        persistence.writeAlarms(mergeResult.alarms);
        if (mode == AlarmBackupCodec.ImportMode.REPLACE) {
            persistence.writeOutcomes(Collections.emptyList());
        }
        return AlarmBackupCodec.ImportCommitResult.committed(
                currentExisting, mergeResult.alarms, mergeResult.ringtoneFallbackCount);
    }

    @Override
    public synchronized List<MissedAlarmOutcome> loadPendingMissedOutcomes() {
        return new ArrayList<>(persistence.readOutcomes());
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
        Set<String> targetIds = new HashSet<>(outcomeIds.size());
        for (String outcomeId : outcomeIds) {
            if (outcomeId != null) {
                targetIds.add(outcomeId);
            }
        }
        if (targetIds.isEmpty()) {
            return;
        }
        List<MissedAlarmOutcome> outcomes = new ArrayList<>(persistence.readOutcomes());
        if (outcomes.removeIf(outcome -> targetIds.contains(outcome.outcomeId))) {
            persistence.writeOutcomes(outcomes);
        }
    }
}
