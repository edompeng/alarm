package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/** Deterministic recurrence calculator with no Android framework dependency. */
public final class DefaultNextOccurrenceCalculator implements NextOccurrenceCalculator {
    private static final int MAX_SEARCH_DAYS = 370;
    private final HolidayCalendar holidayCalendar;

    public DefaultNextOccurrenceCalculator(HolidayCalendar holidayCalendar) {
        this.holidayCalendar = Objects.requireNonNull(holidayCalendar);
    }

    @Override
    public long calculateNextTriggerAtMs(StoredAlarm alarm, Instant now, ZoneId zoneId) {
        Objects.requireNonNull(alarm);
        Objects.requireNonNull(now);
        Objects.requireNonNull(zoneId);
        if (!alarm.enabled) {
            return 0L;
        }
        if (alarm.quickNap) {
            return alarm.nextTriggerAtMs > now.toEpochMilli() ? alarm.nextTriggerAtMs : 0L;
        }
        if (alarm.repeatMode == AlarmDeliveryModels.REPEAT_CUSTOM_WEEKDAYS
                && (alarm.daysBitmask & 0x7f) == 0) {
            return 0L;
        }

        ZonedDateTime zonedNow = now.atZone(zoneId);
        LocalDate startDate = zonedNow.toLocalDate();
        LocalTime alarmTime = LocalTime.of(alarm.hour, alarm.minute);
        Set<LocalDate> skippedDates = parseSkippedDates(alarm.skippedDates);

        if (alarm.repeatMode == AlarmDeliveryModels.REPEAT_ONCE && !alarm.targetDate.isEmpty()) {
            LocalDate target = parseIsoDate(alarm.targetDate);
            if (target == null || skippedDates.contains(target)) {
                return 0L;
            }
            ZonedDateTime candidate = ZonedDateTime.of(
                    LocalDateTime.of(target, alarmTime), zoneId);
            return candidate.toInstant().isAfter(now) ? candidate.toInstant().toEpochMilli() : 0L;
        }

        LocalDate searchStart = startDate;
        if (alarm.repeatMode == AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL) {
            if (alarm.intervalDays < AlarmDeliveryModels.MIN_INTERVAL_DAYS
                    || alarm.intervalDays > AlarmDeliveryModels.MAX_INTERVAL_DAYS) {
                return 0L;
            }
            LocalDate anchor = parseIsoDate(alarm.anchorDate);
            if (anchor == null) {
                return 0L;
            }
            if (anchor.isAfter(searchStart)) {
                searchStart = anchor;
            }
        }

        // A "Ring Once" alarm without a targetDate has a single occurrence: today when
        // the time is still ahead, otherwise tomorrow. Skipping that occurrence must
        // not roll the one-shot alarm over to another day.
        int lastOffset = alarm.repeatMode == AlarmDeliveryModels.REPEAT_ONCE ? 1 : MAX_SEARCH_DAYS;
        for (int offset = 0; offset <= lastOffset; offset++) {
            LocalDate candidateDate = searchStart.plusDays(offset);
            if (!matchesRecurrence(alarm, candidateDate)) {
                continue;
            }
            ZonedDateTime candidate = ZonedDateTime.of(
                    LocalDateTime.of(candidateDate, alarmTime), zoneId);
            if (candidate.toInstant().isAfter(now)) {
                if (skippedDates.contains(candidateDate)) {
                    if (alarm.repeatMode == AlarmDeliveryModels.REPEAT_ONCE) {
                        return 0L;
                    }
                    continue;
                }
                return candidate.toInstant().toEpochMilli();
            }
        }
        return 0L;
    }

    @Override
    public boolean isScheduledOnDate(
            StoredAlarm alarm, LocalDate date, Instant now, ZoneId zoneId) {
        Objects.requireNonNull(alarm);
        Objects.requireNonNull(date);
        Objects.requireNonNull(now);
        Objects.requireNonNull(zoneId);
        if (hasFixedSingleTrigger(alarm)) {
            return alarm.nextTriggerAtMs > now.toEpochMilli()
                    && Instant.ofEpochMilli(alarm.nextTriggerAtMs)
                            .atZone(zoneId)
                            .toLocalDate()
                            .equals(date);
        }
        LocalTime alarmTime = LocalTime.of(alarm.hour, alarm.minute);
        if (alarm.repeatMode == AlarmDeliveryModels.REPEAT_ONCE) {
            if (!alarm.targetDate.isEmpty()) {
                LocalDate target = parseIsoDate(alarm.targetDate);
                if (target == null || !date.equals(target)) {
                    return false;
                }
                ZonedDateTime candidate = ZonedDateTime.of(
                        LocalDateTime.of(target, alarmTime), zoneId);
                return candidate.toInstant().isAfter(now);
            }
            LocalDate startDate = now.atZone(zoneId).toLocalDate();
            ZonedDateTime todayCandidate = ZonedDateTime.of(
                    LocalDateTime.of(startDate, alarmTime), zoneId);
            LocalDate singleDate = todayCandidate.toInstant().isAfter(now)
                    ? startDate : startDate.plusDays(1);
            return date.equals(singleDate);
        }
        if (!matchesRecurrence(alarm, date)) {
            return false;
        }
        ZonedDateTime candidate = ZonedDateTime.of(LocalDateTime.of(date, alarmTime), zoneId);
        return candidate.toInstant().isAfter(now);
    }

    @Override
    public boolean hasFutureOccurrence(StoredAlarm alarm, Instant now, ZoneId zoneId) {
        Objects.requireNonNull(alarm);
        Objects.requireNonNull(now);
        Objects.requireNonNull(zoneId);
        if (hasFixedSingleTrigger(alarm)) {
            if (alarm.nextTriggerAtMs <= now.toEpochMilli()) {
                return false;
            }
            LocalDate triggerDate = Instant.ofEpochMilli(alarm.nextTriggerAtMs)
                    .atZone(zoneId)
                    .toLocalDate();
            return !alarm.skippedDates.contains(triggerDate.toString());
        }
        return calculateNextTriggerAtMs(alarm.withEnabled(true), now, zoneId) > 0L;
    }

    private static boolean hasFixedSingleTrigger(StoredAlarm alarm) {
        return alarm.quickNap
                || (alarm.repeatMode == 0 && alarm.enabled && alarm.nextTriggerAtMs > 0L);
    }

    private static Set<LocalDate> parseSkippedDates(Set<String> rawDates) {
        if (rawDates == null || rawDates.isEmpty()) {
            return Collections.emptySet();
        }
        Set<LocalDate> parsed = new HashSet<>(rawDates.size() * 2);
        for (String raw : rawDates) {
            LocalDate date = parseIsoDate(raw);
            if (date != null) {
                parsed.add(date);
            }
        }
        return parsed;
    }

    private static LocalDate parseIsoDate(String raw) {
        if (raw == null) {
            return null;
        }
        if (raw.length() == 10 && raw.charAt(4) == '-' && raw.charAt(7) == '-') {
            int year = parseDigits(raw, 0, 4);
            int month = parseDigits(raw, 5, 2);
            int day = parseDigits(raw, 8, 2);
            if (year >= 0 && month >= 1 && month <= 12 && day >= 1 && day <= 31) {
                try {
                    return LocalDate.of(year, month, day);
                } catch (DateTimeException ignored) {
                    return null;
                }
            }
            return null;
        }
        try {
            return LocalDate.parse(raw);
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    private static int parseDigits(String value, int offset, int length) {
        int result = 0;
        for (int i = 0; i < length; i++) {
            char c = value.charAt(offset + i);
            if (c < '0' || c > '9') {
                return -1;
            }
            result = result * 10 + (c - '0');
        }
        return result;
    }

    private boolean matchesRecurrence(StoredAlarm alarm, LocalDate date) {
        if (alarm.repeatMode == AlarmDeliveryModels.REPEAT_ONCE) {
            if (alarm.targetDate.isEmpty()) {
                return true;
            }
            LocalDate target = parseIsoDate(alarm.targetDate);
            return target != null && target.equals(date);
        }
        if (alarm.repeatMode == AlarmDeliveryModels.REPEAT_STATUTORY_WORKDAYS) {
            return holidayCalendar.isStatutoryWorkday(date);
        }
        if (alarm.repeatMode == AlarmDeliveryModels.REPEAT_STATUTORY_REST_DAYS) {
            return !holidayCalendar.isStatutoryWorkday(date);
        }
        if (alarm.repeatMode == AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL) {
            if (alarm.intervalDays < AlarmDeliveryModels.MIN_INTERVAL_DAYS
                    || alarm.intervalDays > AlarmDeliveryModels.MAX_INTERVAL_DAYS) {
                return false;
            }
            LocalDate anchor = parseIsoDate(alarm.anchorDate);
            if (anchor == null) {
                return false;
            }
            long daysBetween = ChronoUnit.DAYS.between(anchor, date);
            return daysBetween >= 0 && daysBetween % alarm.intervalDays == 0;
        }
        int sundayBasedIndex = date.getDayOfWeek().getValue() % 7;
        return (alarm.daysBitmask & (1 << sundayBasedIndex)) != 0;
    }
}
