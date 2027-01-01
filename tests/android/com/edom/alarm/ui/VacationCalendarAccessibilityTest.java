package com.edom.alarm.ui;

import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertEquals;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertFalse;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertTrue;

import com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport;
import com.edom.alarm.ui.VacationCalendarAccessibilityHelper.CellState;
import com.edom.alarm.ui.VacationCalendarAccessibilityHelper.CellStatus;
import java.time.LocalDate;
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
    }
}
