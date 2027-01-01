package com.edom.alarm.ui;

import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertEquals;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertTrue;

import com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

public final class AlarmDisplayFormatterTest {

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "AlarmDisplayFormatterTest", AlarmDisplayFormatterTest::run));
    }

    private static void run() {
        testFormatterCacheReuse();
        testEnglishAndChineseParity();
        testTodayTomorrowAndFutureDate();
        testCustomWeekdayBitmask();
    }

    private static void testFormatterCacheReuse() {
        DateTimeFormatter enTime1 = AlarmDisplayFormatter.timeFormatter(Locale.ENGLISH);
        DateTimeFormatter enTime2 = AlarmDisplayFormatter.timeFormatter(Locale.ENGLISH);
        DateTimeFormatter zhTime1 = AlarmDisplayFormatter.timeFormatter(Locale.SIMPLIFIED_CHINESE);
        DateTimeFormatter zhTime2 = AlarmDisplayFormatter.timeFormatter(Locale.SIMPLIFIED_CHINESE);

        assertTrue(enTime1 == enTime2, "English time formatter must be reused from cache");
        assertTrue(zhTime1 == zhTime2, "Chinese time formatter must be reused from cache");
        assertTrue(enTime1 != zhTime1, "Distinct locales must have distinct cached time formatters");

        DateTimeFormatter enDate1 = AlarmDisplayFormatter.dateFormatter(Locale.ENGLISH);
        DateTimeFormatter enDate2 = AlarmDisplayFormatter.dateFormatter(Locale.ENGLISH);
        DateTimeFormatter zhDate1 = AlarmDisplayFormatter.dateFormatter(Locale.SIMPLIFIED_CHINESE);
        DateTimeFormatter zhDate2 = AlarmDisplayFormatter.dateFormatter(Locale.SIMPLIFIED_CHINESE);

        assertTrue(enDate1 == enDate2, "English date formatter must be reused from cache");
        assertTrue(zhDate1 == zhDate2, "Chinese date formatter must be reused from cache");
        assertTrue(enDate1 != zhDate1, "Distinct locales must have distinct cached date formatters");
    }

    private static void testEnglishAndChineseParity() {
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        ZonedDateTime sample = ZonedDateTime.of(2026, 12, 30, 7, 5, 0, 0, zone);
        long triggerMs = sample.toInstant().toEpochMilli();
        LocalDate sampleDate = sample.toLocalDate();

        String expectedEnTime = Instant.ofEpochMilli(triggerMs).atZone(zone)
                .format(DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH));
        assertEquals(expectedEnTime,
                AlarmDisplayFormatter.formatTime(triggerMs, zone, Locale.ENGLISH),
                "English formatted time must match uncached DateTimeFormatter");

        String expectedZhTime = Instant.ofEpochMilli(triggerMs).atZone(zone)
                .format(DateTimeFormatter.ofPattern("HH:mm", Locale.SIMPLIFIED_CHINESE));
        assertEquals(expectedZhTime,
                AlarmDisplayFormatter.formatTime(triggerMs, zone, Locale.SIMPLIFIED_CHINESE),
                "Chinese formatted time must match uncached DateTimeFormatter");

        String expectedEnDate = sampleDate.format(
                DateTimeFormatter.ofPattern("EEE, MMM d", Locale.ENGLISH));
        assertEquals(expectedEnDate,
                AlarmDisplayFormatter.formatDate(sampleDate, Locale.ENGLISH),
                "English formatted date must match uncached DateTimeFormatter");

        String expectedZhDate = sampleDate.format(
                DateTimeFormatter.ofPattern("M月d日 E", Locale.SIMPLIFIED_CHINESE));
        assertEquals(expectedZhDate,
                AlarmDisplayFormatter.formatDate(sampleDate, Locale.SIMPLIFIED_CHINESE),
                "Chinese formatted date must match uncached DateTimeFormatter");
    }

    private static void testTodayTomorrowAndFutureDate() {
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        long nowMs = ZonedDateTime.of(2026, 12, 30, 8, 0, 0, 0, zone).toInstant().toEpochMilli();
        long sameDayMs = ZonedDateTime.of(2026, 12, 30, 21, 30, 0, 0, zone).toInstant().toEpochMilli();
        long tomorrowMs = ZonedDateTime.of(2026, 12, 31, 6, 45, 0, 0, zone).toInstant().toEpochMilli();
        long futureMs = ZonedDateTime.of(2027, 1, 3, 9, 0, 0, 0, zone).toInstant().toEpochMilli();

        assertEquals("Today",
                AlarmDisplayFormatter.formatDate(nowMs, sameDayMs, zone, Locale.ENGLISH, "Today", "Tomorrow"),
                "Same-day trigger returns today label");
        assertEquals("Tomorrow",
                AlarmDisplayFormatter.formatDate(nowMs, tomorrowMs, zone, Locale.ENGLISH, "Today", "Tomorrow"),
                "Next-day trigger returns tomorrow label");
        assertEquals(LocalDate.of(2027, 1, 3).format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.ENGLISH)),
                AlarmDisplayFormatter.formatDate(nowMs, futureMs, zone, Locale.ENGLISH, "Today", "Tomorrow"),
                "Future English trigger uses cached English date pattern");
        assertEquals(LocalDate.of(2027, 1, 3).format(DateTimeFormatter.ofPattern("M月d日 E", Locale.SIMPLIFIED_CHINESE)),
                AlarmDisplayFormatter.formatDate(nowMs, futureMs, zone, Locale.SIMPLIFIED_CHINESE, "今天", "明天"),
                "Future Chinese trigger uses cached Chinese date pattern");
    }

    private static void testCustomWeekdayBitmask() {
        String[] enDays = {"Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"};
        String[] zhDays = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};

        assertEquals(null,
                AlarmDisplayFormatter.formatCustomDaysBitmask(0, enDays),
                "Empty bitmask returns null so adapter falls back to repeat_once");
        assertEquals("Mon",
                AlarmDisplayFormatter.formatCustomDaysBitmask(1 << 1, enDays),
                "Single-day bitmask formats without trailing comma");
        assertEquals("Mon, Wed, Fri",
                AlarmDisplayFormatter.formatCustomDaysBitmask((1 << 1) | (1 << 3) | (1 << 5), enDays),
                "Custom English weekday bitmask formats in Sunday..Saturday order");
        assertEquals("周日, 周二, 周六",
                AlarmDisplayFormatter.formatCustomDaysBitmask((1 << 0) | (1 << 2) | (1 << 6), zhDays),
                "Custom Chinese weekday bitmask formats in Sunday..Saturday order");
        assertEquals("Sun, Mon, Tue, Wed, Thu, Fri, Sat",
                AlarmDisplayFormatter.formatCustomDaysBitmask(0x7F, enDays),
                "All 7 bits set formats every weekday");
    }
}
