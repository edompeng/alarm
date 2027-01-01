package com.edom.alarm.ui;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** An immutable calendar snapshot. A sync replaces complete years, including removed dates. */
final class HolidayRules {
    static final int MAX_BYTES = 1 << 20;

    static final class PayloadTooLargeException extends IOException {
        PayloadTooLargeException(String message) {
            super(message);
        }
    }

    final Set<String> holidays;
    final Set<String> workdays;
    private final Set<LocalDate> holidayDates;
    private final Set<LocalDate> workdayDates;
    private final List<Integer> coveredYears;

    HolidayRules(Set<String> holidays, Set<String> workdays) {
        this.holidays = Collections.unmodifiableSet(new HashSet<>(holidays));
        this.workdays = Collections.unmodifiableSet(new HashSet<>(workdays));
        this.holidayDates = parseDates(this.holidays);
        this.workdayDates = parseDates(this.workdays);
        this.coveredYears = computeCoveredYears(this.holidayDates, this.workdayDates);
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

    boolean isStatutoryHoliday(LocalDate date) {
        return date != null && holidayDates.contains(date) && !workdayDates.contains(date);
    }

    boolean isCompensatoryWorkday(LocalDate date) {
        return date != null && workdayDates.contains(date);
    }

    int holidayCount() {
        return holidayDates.size();
    }

    int workdayCount() {
        return workdayDates.size();
    }

    List<Integer> coveredYears() {
        return coveredYears;
    }

    static String formatYearRange(List<Integer> years) {
        if (years == null || years.isEmpty()) {
            return "";
        }
        int first = years.get(0);
        int last = years.get(years.size() - 1);
        if (first == last) {
            return String.valueOf(first);
        }
        boolean contiguous = true;
        for (int i = 1; i < years.size(); i++) {
            if (years.get(i) != years.get(i - 1) + 1) {
                contiguous = false;
                break;
            }
        }
        if (contiguous) {
            return first + "–" + last;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < years.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(years.get(i));
        }
        return sb.toString();
    }

    private static List<Integer> computeCoveredYears(
            Set<LocalDate> holidayDates, Set<LocalDate> workdayDates) {
        if (holidayDates.isEmpty() && workdayDates.isEmpty()) {
            return Collections.emptyList();
        }
        TreeSet<Integer> years = new TreeSet<>();
        for (LocalDate d : holidayDates) {
            years.add(d.getYear());
        }
        for (LocalDate d : workdayDates) {
            years.add(d.getYear());
        }
        return Collections.unmodifiableList(new ArrayList<>(years));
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
                throw new PayloadTooLargeException("Holiday payload exceeds 1 MiB");
            }
            out.write(buffer, 0, count);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
    }
}
