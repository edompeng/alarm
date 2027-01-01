package com.edom.alarm.ui;

import com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import com.edom.alarm.core.scheduler.DefaultNextOccurrenceCalculator;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class HolidayRulesTest {
    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite("HolidayRulesTest", HolidayRulesTest::run));
    }

    private static void run() throws IOException {
        HolidayRules old = new HolidayRules(
                Set.of("2026-01-01", "2027-01-04"), Set.of("2027-01-01", "2027-01-02"));
        HolidayRules rules = old.replaceYears(Set.of("2027"), new HolidayRules(
                Set.of("2027-01-01", "2027-01-02", "2027-01-03"), Set.of("2027-01-31")));
        AlarmDeliveryTestSupport.assertFalse(rules.isWorkday(LocalDate.of(2026, 1, 1)),
                "an untouched year survives a partial sync");
        AlarmDeliveryTestSupport.assertFalse(rules.isWorkday(LocalDate.of(2027, 1, 1)),
                "a holiday replaces a previously published makeup date");
        AlarmDeliveryTestSupport.assertTrue(rules.isWorkday(LocalDate.of(2027, 1, 4)),
                "removed holidays become regular weekdays");
        AlarmDeliveryTestSupport.assertTrue(rules.isWorkday(LocalDate.of(2027, 1, 31)),
                "a makeup Sunday rings");
        AlarmDeliveryTestSupport.assertTrue(old.isWorkday(LocalDate.of(2027, 1, 1)),
                "readers of the previous snapshot see a complete calendar");
        HolidayRules partial = rules.overlay(new HolidayRules(Set.of("2027-01-31"), Set.of("2027-01-02")));
        AlarmDeliveryTestSupport.assertFalse(partial.isWorkday(LocalDate.of(2027, 1, 31)),
                "a partial update can correct a previous makeup workday");
        AlarmDeliveryTestSupport.assertTrue(partial.isWorkday(LocalDate.of(2027, 1, 2)),
                "a partial update can correct a previous holiday");
        AlarmDeliveryTestSupport.assertFalse(partial.isWorkday(LocalDate.of(2027, 1, 1)),
                "a partial source must not erase other rules in that year");
        AlarmDeliveryTestSupport.assertFalse(HolidayRules.acceptsResponse("A", "A", "B"),
                "discard stale responses after switching subscription");
        AlarmDeliveryTestSupport.assertTrue(HolidayRules.acceptsResponse("A", "B", "B"),
                "a manual request remains valid if that URL has just been saved");
        AlarmDeliveryTestSupport.assertTrue(HolidayRules.validSubscription("https://example.org/a.json"),
                "valid remote calendar");
        for (String url : Set.of("http://example.org", "https:///x", "file:///x", "https://a@b.org")) {
            AlarmDeliveryTestSupport.assertFalse(HolidayRules.validSubscription(url), "invalid URL");
        }
        StoredAlarm alarm = new StoredAlarm(1L, 7, 30, true, 2, 0, "", false, "", "", true,
                Set.of(), 0L, 0L, "", "", null, "");
        long next = new DefaultNextOccurrenceCalculator(rules::isWorkday).calculateNextTriggerAtMs(
                alarm, Instant.parse("2026-12-31T01:00:00Z"), ZoneId.of("Asia/Shanghai"));
        AlarmDeliveryTestSupport.assertEquals(Instant.parse("2027-01-03T23:30:00Z").toEpochMilli(),
                next, "year-end statutory alarms wait for Monday, January 4");
        HolidayRules.readPayload(new ByteArrayInputStream(new byte[HolidayRules.MAX_BYTES]));
        try {
            HolidayRules.readPayload(new ByteArrayInputStream(new byte[HolidayRules.MAX_BYTES + 1]));
            throw new AssertionError("a single oversized line must be rejected");
        } catch (IOException expected) {
            AlarmDeliveryTestSupport.assertTrue(expected.getMessage().contains("1 MiB"),
                    "the limit includes every byte");
        }

        Set<String> dirtyHolidays = new HashSet<>();
        dirtyHolidays.add("not-a-date");
        dirtyHolidays.add("");
        dirtyHolidays.add(null);
        dirtyHolidays.add("2027-05-01");
        dirtyHolidays.add("2027-05-02");
        Set<String> dirtyWorkdays = new HashSet<>();
        dirtyWorkdays.add("bad-workday");
        dirtyWorkdays.add(null);
        dirtyWorkdays.add("2027-05-02");
        HolidayRules dirty = new HolidayRules(dirtyHolidays, dirtyWorkdays);
        AlarmDeliveryTestSupport.assertFalse(dirty.isWorkday(LocalDate.of(2027, 5, 1)),
                "valid holidays still apply when malformed or null entries are present");
        AlarmDeliveryTestSupport.assertTrue(dirty.isWorkday(LocalDate.of(2027, 5, 2)),
                "workdays take precedence over holidays on the same date");
        AlarmDeliveryTestSupport.assertTrue(dirty.holidays.contains("2027-05-01")
                        && dirty.workdays.contains("2027-05-02"),
                "raw string sets remain available for persistence and getters");

        // Statutory holiday / compensatory workday classification and metadata helpers
        AlarmDeliveryTestSupport.assertTrue(dirty.isStatutoryHoliday(LocalDate.of(2027, 5, 1)),
                "2027-05-01 is classified as a statutory holiday");
        AlarmDeliveryTestSupport.assertFalse(dirty.isCompensatoryWorkday(LocalDate.of(2027, 5, 1)),
                "2027-05-01 is not a compensatory workday");
        AlarmDeliveryTestSupport.assertTrue(dirty.isCompensatoryWorkday(LocalDate.of(2027, 5, 2)),
                "workdays override holidays for compensatory workday classification");
        AlarmDeliveryTestSupport.assertFalse(dirty.isStatutoryHoliday(LocalDate.of(2027, 5, 2)),
                "overlapping workday date is not classified as statutory holiday");
        AlarmDeliveryTestSupport.assertFalse(dirty.isStatutoryHoliday(null),
                "null date is not a statutory holiday");
        AlarmDeliveryTestSupport.assertFalse(dirty.isCompensatoryWorkday(null),
                "null date is not a compensatory workday");
        AlarmDeliveryTestSupport.assertEquals(2, dirty.holidayCount(),
                "holidayCount counts only valid parsed holiday dates");
        AlarmDeliveryTestSupport.assertEquals(1, dirty.workdayCount(),
                "workdayCount counts only valid parsed workday dates");
        AlarmDeliveryTestSupport.assertEquals(List.of(2027), dirty.coveredYears(),
                "coveredYears returns sorted distinct years from valid dates");
        AlarmDeliveryTestSupport.assertEquals(List.of(2026, 2027), rules.coveredYears(),
                "coveredYears spans multiple sorted years");
        AlarmDeliveryTestSupport.assertEquals("", HolidayRules.formatYearRange(List.of()),
                "empty year range formats to empty string");
        AlarmDeliveryTestSupport.assertEquals("2026", HolidayRules.formatYearRange(List.of(2026)),
                "single year formats without range separator");
        AlarmDeliveryTestSupport.assertEquals("2026–2027", HolidayRules.formatYearRange(List.of(2026, 2027)),
                "contiguous years format with en-dash range");
        AlarmDeliveryTestSupport.assertEquals("2025, 2027", HolidayRules.formatYearRange(List.of(2025, 2027)),
                "non-contiguous years format as comma-separated list");

        try {
            HolidayRules.readPayload(new ByteArrayInputStream(new byte[HolidayRules.MAX_BYTES + 1]));
            throw new AssertionError("oversized payload must throw PayloadTooLargeException");
        } catch (HolidayRules.PayloadTooLargeException expected) {
            AlarmDeliveryTestSupport.assertTrue(expected.getMessage().contains("1 MiB"),
                    "PayloadTooLargeException preserves size limit message");
        }
    }
}
