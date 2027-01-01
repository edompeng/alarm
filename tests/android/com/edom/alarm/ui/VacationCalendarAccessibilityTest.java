package com.edom.alarm.ui;

import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertEquals;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertFalse;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertTrue;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport;
import com.edom.alarm.core.scheduler.DefaultNextOccurrenceCalculator;
import com.edom.alarm.ui.VacationCalendarAccessibilityHelper.CellState;
import com.edom.alarm.ui.VacationCalendarAccessibilityHelper.CellStatus;
import com.edom.alarm.ui.VacationCalendarAccessibilityHelper.DayBadge;
import com.edom.alarm.ui.VacationCalendarAccessibilityHelper.MonthMetadata;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;

public final class VacationCalendarAccessibilityTest {
    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "VacationCalendarAccessibilityTest", VacationCalendarAccessibilityTest::run));
    }

    private static void run() {
        LocalDate sampleDate = LocalDate.of(2026, 12, 30);

        // 1. Localized date formatting (English and Simplified Chinese)
        String enDate = VacationCalendarAccessibilityHelper.formatAccessibleDate(sampleDate, Locale.ENGLISH);
        assertFalse(enDate.contains("2026-12-30"), "English label must not expose raw ISO date");
        assertTrue(enDate.contains("December") && enDate.contains("30") && enDate.contains("2026"),
                "English full date should include month, day, and year: " + enDate);
        assertTrue(enDate.contains("Wednesday"),
                "English full date should include weekday: " + enDate);

        String zhDate = VacationCalendarAccessibilityHelper.formatAccessibleDate(
                sampleDate, Locale.SIMPLIFIED_CHINESE);
        assertFalse(zhDate.contains("2026-12-30"), "Chinese label must not expose raw ISO date");
        assertTrue(zhDate.contains("2026年12月30日"),
                "Chinese full date should include localized year, month, and day: " + zhDate);
        assertTrue(zhDate.contains("星期三"),
                "Chinese full date should include weekday: " + zhDate);

        // 2. Today labeling in contentDescription (status kept separate for stateDescription)
        String enToday = VacationCalendarAccessibilityHelper.buildCellContentDescription(
                sampleDate, Locale.ENGLISH, true, "Today");
        assertEquals("Today, " + enDate, enToday, "English today cell should prepend Today label");

        String enNotToday = VacationCalendarAccessibilityHelper.buildCellContentDescription(
                sampleDate, Locale.ENGLISH, false, "Today");
        assertEquals(enDate, enNotToday, "Non-today English cell should omit Today label");

        String zhToday = VacationCalendarAccessibilityHelper.buildCellContentDescription(
                sampleDate, Locale.SIMPLIFIED_CHINESE, true, "今天");
        assertEquals("今天，" + zhDate, zhToday, "Chinese today cell should prepend 今天 label");

        String zhNotToday = VacationCalendarAccessibilityHelper.buildCellContentDescription(
                sampleDate, Locale.SIMPLIFIED_CHINESE, false, "今天");
        assertEquals(zhDate, zhNotToday, "Non-today Chinese cell should omit 今天 label");

        // 2b. Statutory holiday and compensatory workday reason labels in contentDescription
        assertEquals(enDate + ", Statutory holiday",
                VacationCalendarAccessibilityHelper.buildCellContentDescription(
                        sampleDate, Locale.ENGLISH, false, "Today", "Statutory holiday"),
                "English statutory holiday label appended");
        assertEquals("Today, " + enDate + ", Compensatory workday",
                VacationCalendarAccessibilityHelper.buildCellContentDescription(
                        sampleDate, Locale.ENGLISH, true, "Today", "Compensatory workday"),
                "English today + compensatory workday labels combined");
        assertEquals(enDate,
                VacationCalendarAccessibilityHelper.buildCellContentDescription(
                        sampleDate, Locale.ENGLISH, false, "Today", ""),
                "Empty dayTypeLabel omitted in English");
        assertEquals(zhDate + "，法定节假日",
                VacationCalendarAccessibilityHelper.buildCellContentDescription(
                        sampleDate, Locale.SIMPLIFIED_CHINESE, false, "今天", "法定节假日"),
                "Chinese statutory holiday label appended with Chinese comma");
        assertEquals("今天，" + zhDate + "，调休补班",
                VacationCalendarAccessibilityHelper.buildCellContentDescription(
                        sampleDate, Locale.SIMPLIFIED_CHINESE, true, "今天", "调休补班"),
                "Chinese today + compensatory workday labels combined");

        // 3. Cell actionability flags and status mapping
        CellState blank = VacationCalendarAccessibilityHelper.describeCell(true, false, false, false);
        assertFalse(blank.importantForAccessibility, "blank offset cell should be hidden from TalkBack");
        assertFalse(blank.clickable, "blank offset cell must not be clickable");
        assertFalse(blank.focusable, "blank offset cell must not be focusable");
        assertFalse(blank.enabled, "blank offset cell must not be enabled");
        assertFalse(blank.checkable, "blank offset cell must not be checkable");
        assertFalse(blank.checked, "blank offset cell must not be checked");
        assertEquals(CellStatus.BLANK, blank.status, "blank cell status");

        CellState editableRinging = VacationCalendarAccessibilityHelper.describeCell(false, true, false, true);
        assertTrue(editableRinging.importantForAccessibility, "editable ringing cell is accessible");
        assertTrue(editableRinging.clickable, "editable ringing cell is clickable");
        assertTrue(editableRinging.focusable, "editable ringing cell is focusable");
        assertTrue(editableRinging.enabled, "editable ringing cell is enabled");
        assertTrue(editableRinging.checkable, "editable ringing cell exposes toggle checkable state");
        assertFalse(editableRinging.checked, "unskipped editable cell is unchecked");
        assertTrue(editableRinging.ringing, "unskipped editable cell is ringing");
        assertTrue(editableRinging.today, "today flag is preserved");
        assertEquals(CellStatus.RINGING, editableRinging.status, "editable ringing cell status");

        CellState editableSkipped = VacationCalendarAccessibilityHelper.describeCell(false, true, true, false);
        assertTrue(editableSkipped.importantForAccessibility, "editable skipped cell is accessible");
        assertTrue(editableSkipped.clickable, "editable skipped cell is clickable");
        assertTrue(editableSkipped.focusable, "editable skipped cell is focusable");
        assertTrue(editableSkipped.enabled, "editable skipped cell is enabled");
        assertTrue(editableSkipped.checkable, "editable skipped cell is checkable");
        assertTrue(editableSkipped.checked, "skipped editable cell is checked");
        assertFalse(editableSkipped.ringing, "skipped cell is not ringing");
        assertEquals(CellStatus.SKIPPED, editableSkipped.status, "editable skipped cell status");

        CellState nonEditableOff = VacationCalendarAccessibilityHelper.describeCell(false, false, false, false);
        assertTrue(nonEditableOff.importantForAccessibility, "non-editable date stays readable");
        assertFalse(nonEditableOff.clickable, "non-editable date must not be clickable");
        assertFalse(nonEditableOff.focusable, "non-editable date must not be focusable");
        assertFalse(nonEditableOff.enabled, "non-editable date must not be enabled");
        assertFalse(nonEditableOff.checkable, "non-editable date must not be checkable");
        assertFalse(nonEditableOff.checked, "non-editable date must not be checked");
        assertEquals(CellStatus.OFF, nonEditableOff.status, "non-editable off status");

        CellState nonEditableSkipped = VacationCalendarAccessibilityHelper.describeCell(false, false, true, false);
        assertTrue(nonEditableSkipped.importantForAccessibility, "non-editable skipped date stays readable");
        assertFalse(nonEditableSkipped.clickable, "non-editable skipped date must not be clickable");
        assertFalse(nonEditableSkipped.enabled, "non-editable skipped date must not be enabled");
        assertFalse(nonEditableSkipped.checkable, "non-editable skipped date must not be checkable");
        assertEquals(CellStatus.SKIPPED, nonEditableSkipped.status, "non-editable skipped status");

        // 4. Toggle status announcements
        assertEquals("Skipped " + enDate,
                VacationCalendarAccessibilityHelper.formatToggleAnnouncement(
                        sampleDate, Locale.ENGLISH, true, "Skipped %1$s", "Restored %1$s"),
                "English skipped announcement");
        assertEquals("Restored " + enDate,
                VacationCalendarAccessibilityHelper.formatToggleAnnouncement(
                        sampleDate, Locale.ENGLISH, false, "Skipped %1$s", "Restored %1$s"),
                "English restored announcement");
        assertEquals("已跳过 " + zhDate,
                VacationCalendarAccessibilityHelper.formatToggleAnnouncement(
                        sampleDate, Locale.SIMPLIFIED_CHINESE, true, "已跳过 %1$s", "已恢复 %1$s"),
                "Chinese skipped announcement");
        assertEquals("已恢复 " + zhDate,
                VacationCalendarAccessibilityHelper.formatToggleAnnouncement(
                        sampleDate, Locale.SIMPLIFIED_CHINESE, false, "已跳过 %1$s", "已恢复 %1$s"),
                "Chinese restored announcement");

        // 5. Clear status announcements
        assertEquals("No skipped dates to clear",
                VacationCalendarAccessibilityHelper.formatClearAnnouncement(
                        0, Locale.ENGLISH,
                        "No skipped dates to clear",
                        "Cleared 1 skipped date",
                        "Cleared %1$d skipped dates"),
                "English clear none announcement");
        assertEquals("Cleared 1 skipped date",
                VacationCalendarAccessibilityHelper.formatClearAnnouncement(
                        1, Locale.ENGLISH,
                        "No skipped dates to clear",
                        "Cleared 1 skipped date",
                        "Cleared %1$d skipped dates"),
                "English clear one announcement");
        assertEquals("Cleared 3 skipped dates",
                VacationCalendarAccessibilityHelper.formatClearAnnouncement(
                        3, Locale.ENGLISH,
                        "No skipped dates to clear",
                        "Cleared 1 skipped date",
                        "Cleared %1$d skipped dates"),
                "English clear many announcement");
        assertEquals("没有可清除的跳过日期",
                VacationCalendarAccessibilityHelper.formatClearAnnouncement(
                        0, Locale.SIMPLIFIED_CHINESE,
                        "没有可清除的跳过日期",
                        "已清除 1 个跳过日期",
                        "已清除 %1$d 个跳过日期"),
                "Chinese clear none announcement");
        assertEquals("已清除 1 个跳过日期",
                VacationCalendarAccessibilityHelper.formatClearAnnouncement(
                        1, Locale.SIMPLIFIED_CHINESE,
                        "没有可清除的跳过日期",
                        "已清除 1 个跳过日期",
                        "已清除 %1$d 个跳过日期"),
                "Chinese clear one announcement");
        assertEquals("已清除 4 个跳过日期",
                VacationCalendarAccessibilityHelper.formatClearAnnouncement(
                        4, Locale.SIMPLIFIED_CHINESE,
                        "没有可清除的跳过日期",
                        "已清除 1 个跳过日期",
                        "已清除 %1$d 个跳过日期"),
                "Chinese clear many announcement");

        // 6. Cached formatter reuse and prebuilt-formatter overloads
        DateTimeFormatter cachedEn = VacationCalendarAccessibilityHelper.fullDateFormatter(Locale.ENGLISH);
        DateTimeFormatter cachedEnSecond = VacationCalendarAccessibilityHelper.fullDateFormatter(Locale.ENGLISH);
        assertTrue(cachedEn == cachedEnSecond, "fullDateFormatter should reuse cached English instance");

        DateTimeFormatter cachedZh =
                VacationCalendarAccessibilityHelper.fullDateFormatter(Locale.SIMPLIFIED_CHINESE);
        DateTimeFormatter cachedZhSecond =
                VacationCalendarAccessibilityHelper.fullDateFormatter(Locale.SIMPLIFIED_CHINESE);
        assertTrue(cachedZh == cachedZhSecond, "fullDateFormatter should reuse cached Chinese instance");

        DateTimeFormatter baselineEn = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)
                .withLocale(Locale.ENGLISH);
        DateTimeFormatter baselineZh = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)
                .withLocale(Locale.SIMPLIFIED_CHINESE);
        for (int day = 1; day <= 31; day++) {
            LocalDate date = LocalDate.of(2027, 1, day);
            String expectedEn = date.format(baselineEn);
            String expectedZh = date.format(baselineZh);
            assertEquals(expectedEn,
                    VacationCalendarAccessibilityHelper.formatAccessibleDate(date, Locale.ENGLISH),
                    "Cached English date formatting must match baseline for " + date);
            assertEquals(expectedEn,
                    VacationCalendarAccessibilityHelper.formatAccessibleDate(date, cachedEn),
                    "Prebuilt English formatter overload must match baseline for " + date);
            assertEquals(expectedZh,
                    VacationCalendarAccessibilityHelper.formatAccessibleDate(date, Locale.SIMPLIFIED_CHINESE),
                    "Cached Chinese date formatting must match baseline for " + date);
            assertEquals(expectedZh,
                    VacationCalendarAccessibilityHelper.formatAccessibleDate(date, cachedZh),
                    "Prebuilt Chinese formatter overload must match baseline for " + date);
            assertEquals(
                    VacationCalendarAccessibilityHelper.buildCellContentDescription(
                            date, Locale.ENGLISH, day == 15, "Today"),
                    VacationCalendarAccessibilityHelper.buildCellContentDescription(
                            date, Locale.ENGLISH, cachedEn, day == 15, "Today"),
                    "Prebuilt English cell description overload must match baseline for " + date);
            assertEquals(
                    VacationCalendarAccessibilityHelper.buildCellContentDescription(
                            date, Locale.SIMPLIFIED_CHINESE, day == 15, "今天"),
                    VacationCalendarAccessibilityHelper.buildCellContentDescription(
                            date, Locale.SIMPLIFIED_CHINESE, cachedZh, day == 15, "今天"),
                    "Prebuilt Chinese cell description overload must match baseline for " + date);
            assertEquals(
                    VacationCalendarAccessibilityHelper.buildCellContentDescription(
                            date, Locale.SIMPLIFIED_CHINESE, day == 15, "今天", "调休补班"),
                    VacationCalendarAccessibilityHelper.buildCellContentDescription(
                            date, Locale.SIMPLIFIED_CHINESE, cachedZh, day == 15, "今天", "调休补班"),
                    "Prebuilt Chinese cell description with dayTypeLabel must match baseline for " + date);
        }

        // 7. Month header formatting matches SimpleDateFormat baseline across locales
        int[][] sampleMonths = {
                {2026, 2}, // 28-day month
                {2028, 2}, // 29-day leap-year month
                {2026, 4}, // 30-day month
                {2027, 1}  // 31-day month
        };
        for (int[] ym : sampleMonths) {
            int year = ym[0];
            int month = ym[1];
            Calendar cal = Calendar.getInstance();
            cal.clear();
            cal.set(year, month - 1, 1);

            String expectedEnHeader = new SimpleDateFormat("MMMM yyyy", Locale.ENGLISH).format(cal.getTime());
            String expectedZhHeader = new SimpleDateFormat("yyyy年M月", Locale.SIMPLIFIED_CHINESE)
                    .format(cal.getTime());
            assertEquals(expectedEnHeader,
                    VacationCalendarAccessibilityHelper.formatMonthHeader(year, month, Locale.ENGLISH),
                    "English month header must match SimpleDateFormat for " + year + "-" + month);
            assertEquals(expectedZhHeader,
                    VacationCalendarAccessibilityHelper.formatMonthHeader(year, month, Locale.SIMPLIFIED_CHINESE),
                    "Chinese month header must match SimpleDateFormat for " + year + "-" + month);

            // 8. MonthMetadata matches Calendar-based offset, day count, dates, and item IDs
            int expectedOffset = (cal.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY + 7) % 7;
            int expectedDays = cal.getActualMaximum(Calendar.DAY_OF_MONTH);
            MonthMetadata metadata = VacationCalendarAccessibilityHelper.buildMonthMetadata(year, month);
            assertEquals(year, metadata.year, "metadata year");
            assertEquals(month, metadata.month, "metadata month");
            assertEquals(expectedOffset, metadata.firstDayOffset, "firstDayOffset for " + year + "-" + month);
            assertEquals(expectedDays, metadata.daysInMonth, "daysInMonth for " + year + "-" + month);
            assertEquals(expectedOffset + expectedDays, metadata.cellCount(),
                    "cellCount for " + year + "-" + month);
            assertEquals(expectedDays, metadata.dates.length, "dates length for " + year + "-" + month);

            for (int pos = 0; pos < metadata.cellCount(); pos++) {
                if (pos < expectedOffset) {
                    assertTrue(metadata.isBlankPosition(pos), "position " + pos + " should be blank");
                    assertTrue(metadata.dateForPosition(pos) == null, "blank date should be null");
                    assertEquals(-1L - pos, metadata.itemIdForPosition(pos),
                            "blank item ID at position " + pos);
                } else {
                    int expectedDay = pos - expectedOffset + 1;
                    LocalDate expectedDate = LocalDate.of(year, month, expectedDay);
                    long expectedItemId = year * 10000L + month * 100L + expectedDay;
                    assertFalse(metadata.isBlankPosition(pos), "position " + pos + " should not be blank");
                    assertEquals(expectedDay, metadata.dayForPosition(pos), "dayForPosition at " + pos);
                    assertEquals(expectedDate, metadata.dateForPosition(pos), "dateForPosition at " + pos);
                    assertEquals(expectedDate, metadata.dates[expectedDay - 1], "dates[] entry");
                    assertEquals(expectedItemId, metadata.itemIdForPosition(pos),
                            "itemIdForPosition at " + pos);
                }
            }
        }

        // 9. Compensatory workdays (调休) and statutory holidays across month switches
        HolidayRules rules = new HolidayRules(
                new HashSet<>(Arrays.asList("2026-05-01", "2026-10-01")),
                new HashSet<>(Arrays.asList("2026-05-09", "2026-09-20", "2026-10-10")));

        // April 2026 (no holidays/workdays) -> May 2026 (holiday + 调休) -> September 2026 (调休) -> October 2026 (holiday + 调休)
        MonthMetadata april2026 = VacationCalendarAccessibilityHelper.buildMonthMetadata(2026, 4);
        DayBadge[] aprilBadges = VacationCalendarAccessibilityHelper.classifyMonthBadges(
                april2026, true, rules::isStatutoryHoliday, rules::isCompensatoryWorkday);
        for (int i = 0; i < april2026.daysInMonth; i++) {
            assertEquals(DayBadge.NONE, aprilBadges[i],
                    "April 2026 day " + (i + 1) + " should have no statutory badge");
        }

        MonthMetadata may2026 = VacationCalendarAccessibilityHelper.buildMonthMetadata(2026, 5);
        DayBadge[] mayBadges = VacationCalendarAccessibilityHelper.classifyMonthBadges(
                may2026, true, rules::isStatutoryHoliday, rules::isCompensatoryWorkday);
        assertEquals(DayBadge.STATUTORY_HOLIDAY, mayBadges[0], "2026-05-01 should be STATUTORY_HOLIDAY");
        assertEquals(DayBadge.COMPENSATORY_WORKDAY, mayBadges[8], "2026-05-09 (Saturday 调休) should be COMPENSATORY_WORKDAY");
        assertEquals(DayBadge.NONE, mayBadges[10], "2026-05-11 normal Monday should be NONE");

        // Non-statutory alarm mode suppresses all badges on the same month
        DayBadge[] mayNonStatutory = VacationCalendarAccessibilityHelper.classifyMonthBadges(
                may2026, false, rules::isStatutoryHoliday, rules::isCompensatoryWorkday);
        assertEquals(DayBadge.NONE, mayNonStatutory[0], "Non-statutory mode hides holiday badge");
        assertEquals(DayBadge.NONE, mayNonStatutory[8], "Non-statutory mode hides compensatory workday badge");

        MonthMetadata sept2026 = VacationCalendarAccessibilityHelper.buildMonthMetadata(2026, 9);
        DayBadge[] septBadges = VacationCalendarAccessibilityHelper.classifyMonthBadges(
                sept2026, true, rules::isStatutoryHoliday, rules::isCompensatoryWorkday);
        assertEquals(DayBadge.COMPENSATORY_WORKDAY, septBadges[19],
                "2026-09-20 (Sunday 调休) should be COMPENSATORY_WORKDAY after month switch");

        MonthMetadata oct2026 = VacationCalendarAccessibilityHelper.buildMonthMetadata(2026, 10);
        DayBadge[] octBadges = VacationCalendarAccessibilityHelper.classifyMonthBadges(
                oct2026, true, rules::isStatutoryHoliday, rules::isCompensatoryWorkday);
        assertEquals(DayBadge.STATUTORY_HOLIDAY, octBadges[0],
                "2026-10-01 should be STATUTORY_HOLIDAY after month switch");
        assertEquals(DayBadge.COMPENSATORY_WORKDAY, octBadges[9],
                "2026-10-10 (Saturday 调休) should be COMPENSATORY_WORKDAY after month switch");

        // Verify scheduling editability aligns with badges for both Statutory Workdays (mode 2) and Statutory Rest Days (mode 3)
        DefaultNextOccurrenceCalculator calculator = new DefaultNextOccurrenceCalculator(rules::isWorkday);
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        Instant beforeMay = LocalDate.of(2026, 4, 1).atStartOfDay(zone).toInstant();

        StoredAlarm workdayAlarm = new StoredAlarm(
                1L, 8, 0, true, AlarmDeliveryModels.REPEAT_STATUTORY_WORKDAYS, 0,
                "Work", false, null, "", true, Collections.emptySet(),
                0L, 0L, "", "", MissedState.NONE, "", "", 0, "");
        assertFalse(calculator.isScheduledOnDate(workdayAlarm, LocalDate.of(2026, 5, 1), beforeMay, zone),
                "Workday alarm does not ring on statutory holiday 2026-05-01");
        assertTrue(calculator.isScheduledOnDate(workdayAlarm, LocalDate.of(2026, 5, 9), beforeMay, zone),
                "Workday alarm rings on Saturday compensatory workday 2026-05-09");

        StoredAlarm restDayAlarm = new StoredAlarm(
                2L, 9, 0, true, AlarmDeliveryModels.REPEAT_STATUTORY_REST_DAYS, 0,
                "Rest", false, null, "", true, Collections.emptySet(),
                0L, 0L, "", "", MissedState.NONE, "", "", 0, "");
        assertTrue(calculator.isScheduledOnDate(restDayAlarm, LocalDate.of(2026, 5, 1), beforeMay, zone),
                "Rest-day alarm rings on statutory holiday 2026-05-01");
        assertFalse(calculator.isScheduledOnDate(restDayAlarm, LocalDate.of(2026, 5, 9), beforeMay, zone),
                "Rest-day alarm does not ring on Saturday compensatory workday 2026-05-09");
    }
}
