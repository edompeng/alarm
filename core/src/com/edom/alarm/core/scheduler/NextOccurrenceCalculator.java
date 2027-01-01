package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collections;
import java.util.Objects;

/** Sole core boundary for resolving a logical alarm to its next valid occurrence. */
public interface NextOccurrenceCalculator {
    interface HolidayCalendar {
        boolean isStatutoryWorkday(LocalDate date);
    }

    long calculateNextTriggerAtMs(StoredAlarm alarm, Instant now, ZoneId zoneId);

    /**
     * Reports whether {@code alarm} has a future occurrence on {@code date},
     * independent of {@code alarm.enabled} and {@code alarm.skippedDates}.
     */
    default boolean isScheduledOnDate(
            StoredAlarm alarm, LocalDate date, Instant now, ZoneId zoneId) {
        Objects.requireNonNull(alarm);
        Objects.requireNonNull(date);
        Objects.requireNonNull(now);
        Objects.requireNonNull(zoneId);
        StoredAlarm query = new StoredAlarm(
                alarm.id, alarm.hour, alarm.minute, true, alarm.repeatMode, alarm.daysBitmask,
                alarm.label, alarm.quickNap, alarm.ringtoneUri, alarm.ringtoneTitle,
                alarm.vibrateEnabled, Collections.emptySet(), alarm.nextTriggerAtMs,
                alarm.occurrenceGeneration, alarm.occurrenceId, alarm.lastClaimedOccurrenceId,
                alarm.missedState, alarm.sourceJson)
                .withSnoozeCount(alarm.snoozeCount)
                .withAudioHaptics(
                        alarm.crescendoSeconds,
                        alarm.targetVolumePercent,
                        alarm.vibrationPattern,
                        alarm.vibrationIntensity);
        Instant probe = now;
        if (!alarm.quickNap && alarm.repeatMode != 0) {
            Instant dayStart = date.atStartOfDay(zoneId).toInstant();
            if (dayStart.isAfter(now)) {
                probe = dayStart.minusNanos(1);
            }
        }
        long trigger = calculateNextTriggerAtMs(query, probe, zoneId);
        return trigger > now.toEpochMilli()
                && Instant.ofEpochMilli(trigger).atZone(zoneId).toLocalDate().equals(date);
    }

    /**
     * Reports whether {@code alarm} has at least one unskipped future occurrence
     * within the calculator's search horizon, independent of {@code alarm.enabled}.
     */
    default boolean hasFutureOccurrence(StoredAlarm alarm, Instant now, ZoneId zoneId) {
        Objects.requireNonNull(alarm);
        Objects.requireNonNull(now);
        Objects.requireNonNull(zoneId);
        long trigger = calculateNextTriggerAtMs(alarm.withEnabled(true), now, zoneId);
        if (trigger <= now.toEpochMilli()) {
            return false;
        }
        if (alarm.quickNap) {
            LocalDate triggerDate = Instant.ofEpochMilli(trigger).atZone(zoneId).toLocalDate();
            return !alarm.skippedDates.contains(triggerDate.toString());
        }
        return true;
    }
}
