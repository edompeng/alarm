package com.edom.alarm.ui;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Framework-free formatting helpers and locale-keyed {@link DateTimeFormatter} caches
 * shared by {@link RingCountdownFormatter} and {@link AlarmListAdapter}.
 */
final class AlarmDisplayFormatter {

    private static final ConcurrentHashMap<Locale, DateTimeFormatter> TIME_FORMATTERS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Locale, DateTimeFormatter> DATE_FORMATTERS =
            new ConcurrentHashMap<>();

    private AlarmDisplayFormatter() {}

    static DateTimeFormatter timeFormatter(Locale locale) {
        Locale key = locale != null ? locale : Locale.getDefault();
        return TIME_FORMATTERS.computeIfAbsent(
                key, target -> DateTimeFormatter.ofPattern("HH:mm", target));
    }

    static DateTimeFormatter dateFormatter(Locale locale) {
        Locale key = locale != null ? locale : Locale.getDefault();
        return DATE_FORMATTERS.computeIfAbsent(key, target -> {
            String pattern = "zh".equals(target.getLanguage()) ? "M月d日 E" : "EEE, MMM d";
            return DateTimeFormatter.ofPattern(pattern, target);
        });
    }

    static String formatTime(long triggerMs, ZoneId zone, Locale locale) {
        return Instant.ofEpochMilli(triggerMs).atZone(zone).format(timeFormatter(locale));
    }

    static String formatDate(LocalDate date, Locale locale) {
        return date.format(dateFormatter(locale));
    }

    static String formatDate(
            long nowMs,
            long triggerMs,
            ZoneId zone,
            Locale locale,
            String todayLabel,
            String tomorrowLabel) {
        LocalDate today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate();
        LocalDate date = Instant.ofEpochMilli(triggerMs).atZone(zone).toLocalDate();
        if (date.equals(today)) {
            return todayLabel;
        }
        if (date.equals(today.plusDays(1))) {
            return tomorrowLabel;
        }
        return formatDate(date, locale);
    }

    /**
     * Formats a custom 7-bit Sunday..Saturday bitmask using pre-resolved weekday names.
     * Returns {@code null} when no weekday bit is set so callers can supply a fallback label.
     */
    static String formatCustomDaysBitmask(int bitmask, String[] weekdayNames) {
        if (weekdayNames == null || weekdayNames.length < 7) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 7; i++) {
            if ((bitmask & (1 << i)) != 0) {
                if (sb.length() > 0) {
                    sb.append(", ");
                }
                sb.append(weekdayNames[i]);
            }
        }
        return sb.length() > 0 ? sb.toString() : null;
    }
}
