package com.edom.alarm.ui;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** An immutable calendar snapshot. A sync replaces complete years, including removed dates. */
final class HolidayRules {
    static final int MAX_BYTES = 1 << 20;
    final Set<String> holidays;
    final Set<String> workdays;
    private final Set<LocalDate> holidayDates;
    private final Set<LocalDate> workdayDates;

    HolidayRules(Set<String> holidays, Set<String> workdays) {
        this.holidays = Collections.unmodifiableSet(new HashSet<>(holidays));
        this.workdays = Collections.unmodifiableSet(new HashSet<>(workdays));
        this.holidayDates = parseDates(this.holidays);
        this.workdayDates = parseDates(this.workdays);
    }

    boolean isWorkday(LocalDate date) {
        if (workdayDates.contains(date)) {
            return true;
        }
        if (holidayDates.contains(date)) {
            return false;
        }
        DayOfWeek day = date.getDayOfWeek();
        return day != DayOfWeek.SATURDAY && day != DayOfWeek.SUNDAY;
    }

    private static Set<LocalDate> parseDates(Set<String> rawDates) {
        if (rawDates.isEmpty()) {
            return Collections.emptySet();
        }
        Set<LocalDate> parsed = new HashSet<>(rawDates.size());
        for (String raw : rawDates) {
            if (raw == null) {
                continue;
            }
            try {
                parsed.add(LocalDate.parse(raw));
            } catch (DateTimeParseException ignored) {
                // Ignore malformed persisted date strings.
            }
        }
        return Collections.unmodifiableSet(parsed);
    }

    HolidayRules replaceYears(Set<String> years, HolidayRules replacement) {
        return new HolidayRules(
                replaceDates(holidays, years, replacement.holidays),
                replaceDates(workdays, years, replacement.workdays));
    }

    HolidayRules overlay(HolidayRules changes) {
        // Legacy custom sources may publish just one correction. Only a source
        // declaring a full snapshot may remove unmentioned dates.
        Set<String> mergedHolidays = new HashSet<>(holidays);
        Set<String> mergedWorkdays = new HashSet<>(workdays);
        mergedHolidays.removeAll(changes.workdays);
        mergedWorkdays.removeAll(changes.holidays);
        mergedHolidays.addAll(changes.holidays);
        mergedWorkdays.addAll(changes.workdays);
        return new HolidayRules(mergedHolidays, mergedWorkdays);
    }

    static boolean validSubscription(String value) {
        try {
            java.net.URI uri = java.net.URI.create(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && uri.getUserInfo() == null;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static boolean acceptsResponse(String originalUrl, String requestUrl, String currentUrl) {
        return currentUrl.equals(originalUrl) || currentUrl.equals(requestUrl);
    }

    private static Set<String> replaceDates(Set<String> existing, Set<String> years, Set<String> dates) {
        Set<String> merged = new HashSet<>(dates);
        for (String date : existing) {
            if (date.length() >= 4 && !years.contains(date.substring(0, 4))) {
                merged.add(date);
            }
        }
        return merged;
    }

    static String readPayload(InputStream stream) throws IOException {
        // readLine can allocate an unbounded string before a size check runs.
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = stream.read(buffer)) != -1) {
            if (out.size() + count > MAX_BYTES) {
                throw new IOException("Holiday payload exceeds 1 MiB");
            }
            out.write(buffer, 0, count);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
    }
}
