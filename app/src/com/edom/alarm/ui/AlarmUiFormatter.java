package com.edom.alarm.ui;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.FormatStyle;
import java.util.Locale;

/**
 * Framework-free locale-aware text formatting helpers for alarm cards,
 * ringing screens, missed-alarm dialogs, and vacation skip confirmations.
 */
public final class AlarmUiFormatter {

    private static final String LEGACY_DEFAULT_LABEL_EN = "Alarm";
    private static final String LEGACY_DEFAULT_LABEL_ZH = "闹钟";

    private AlarmUiFormatter() {}

    /**
     * Returns true when a stored alarm label is blank or one of the legacy
     * auto-persisted default labels ("Alarm" or "闹钟").
     */
    public static boolean isDefaultAlarmLabel(String label) {
        if (label == null) {
            return true;
        }
        String trimmed = label.trim();
        return trimmed.isEmpty()
                || LEGACY_DEFAULT_LABEL_EN.equals(trimmed)
                || LEGACY_DEFAULT_LABEL_ZH.equals(trimmed);
    }

    /**
     * Resolves blank and legacy default alarm labels to the active locale's
     * default label at render time, preserving user-entered custom labels.
     */
    public static String resolveDisplayLabel(String label, String defaultLabel) {
        if (isDefaultAlarmLabel(label)) {
            return defaultLabel != null ? defaultLabel : "";
        }
        return label.trim();
    }

    /** Formats a 24-hour clock time using {@link Locale#ROOT} so ASCII digits are always used. */
    public static String formatClockTime(int hour, int minute) {
        return String.format(Locale.ROOT, "%02d:%02d", hour, minute);
    }

    /**
     * Formats a custom weekday bitmask (bit 0 = Sunday .. bit 6 = Saturday)
     * using localized day labels and a localized list separator.
     */
    public static String formatCustomDays(
            int bitmask,
            String[] days,
            String separator,
            String everyDay,
            String monToFri,
            String weekends,
            String once) {
        if (bitmask == 0x7F) {
            return everyDay;
        }
        if (bitmask == 0x3E) {
            return monToFri;
        }
        if (bitmask == 0x41) {
            return weekends;
        }
        String sep = separator != null ? separator : ", ";
        StringBuilder sb = new StringBuilder();
        int count = days != null ? Math.min(7, days.length) : 0;
        for (int i = 0; i < count; i++) {
            if ((bitmask & (1 << i)) != 0) {
                if (sb.length() > 0) {
                    sb.append(sep);
                }
                sb.append(days[i]);
            }
        }
        return sb.length() > 0 ? sb.toString() : once;
    }

    /**
     * Parses an ISO-8601 date string (YYYY-MM-DD) and formats it for the active
     * locale. Falls back to the raw string if parsing fails.
     */
    public static String formatSkippedDate(String isoDate, Locale locale) {
        if (isoDate == null) {
            return "";
        }
        try {
            LocalDate parsed = LocalDate.parse(isoDate);
            Locale target = locale != null ? locale : Locale.getDefault();
            return parsed.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(target));
        } catch (DateTimeParseException ignored) {
            return isoDate;
        }
    }
}
