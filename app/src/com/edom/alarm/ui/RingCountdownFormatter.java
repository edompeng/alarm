package com.edom.alarm.ui;

import android.content.Context;
import com.edom.alarm.R;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Locale;

/** Formats the remaining time until the next alarm ring for cards and toasts. */
public final class RingCountdownFormatter {

    private RingCountdownFormatter() {}

    public static String time(Context context, long trigger) {
        return time(trigger, LocalizationManager.getTargetLocale(context));
    }

    static String time(long trigger, Locale locale) {
        return AlarmDisplayFormatter.formatTime(trigger, ZoneId.systemDefault(), locale);
    }

    public static String date(Context context, long now, long trigger) {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        LocalDate date = Instant.ofEpochMilli(trigger).atZone(zone).toLocalDate();
        if (date.equals(today)) {
            return context.getString(R.string.next_day_today);
        }
        if (date.equals(today.plusDays(1))) {
            return context.getString(R.string.next_day_tomorrow);
        }
        return AlarmDisplayFormatter.formatDate(date, LocalizationManager.getTargetLocale(context));
    }

    static String date(
            long now, long trigger, Locale locale, String todayLabel, String tomorrowLabel) {
        return AlarmDisplayFormatter.formatDate(
                now, trigger, ZoneId.systemDefault(), locale, todayLabel, tomorrowLabel);
    }

    /**
     * Formats a positive duration such as "1 day 2 hours 30 minutes". The minute
     * component is always present so the countdown can be read at minute precision.
     */
    public static String format(Context context, long deltaMs) {
        long safeDelta = Math.max(0L, deltaMs);
        // Round up so a pending ring never renders as "0 minutes".
        long totalMinutes = (safeDelta + 59999L) / 60000L;
        long days = totalMinutes / (24L * 60L);
        long hours = (totalMinutes % (24L * 60L)) / 60L;
        long minutes = totalMinutes % 60L;
        if (days > 0 && hours == 0) {
            return context.getString(R.string.ring_in_days_minutes, days, minutes);
        }
        if (days > 0) {
            return context.getString(R.string.ring_in_days_hours_minutes, days, hours, minutes);
        }
        if (hours > 0) {
            return context.getString(R.string.ring_in_hours_minutes, hours, minutes);
        }
        return context.getString(R.string.ring_in_minutes, minutes);
    }
}
