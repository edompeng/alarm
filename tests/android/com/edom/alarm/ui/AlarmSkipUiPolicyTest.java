package com.edom.alarm.ui;

import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertEquals;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertFalse;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertTrue;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels;
import com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport;
import com.edom.alarm.ui.AlarmSkipUiPolicy.OverflowAction;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Locale;

public final class AlarmSkipUiPolicyTest {
    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "AlarmSkipUiPolicyTest", AlarmSkipUiPolicyTest::run));
    }

    private static void run() {
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        long nowMs = ZonedDateTime.of(2026, 6, 15, 7, 0, 0, 0, zone).toInstant().toEpochMilli();
        long todayLaterMs = ZonedDateTime.of(2026, 6, 15, 8, 30, 0, 0, zone).toInstant().toEpochMilli();
        long tomorrowMs = ZonedDateTime.of(2026, 6, 16, 7, 0, 0, 0, zone).toInstant().toEpochMilli();
        long pastMs = Instant.ofEpochMilli(nowMs - 60_000L).toEpochMilli();

        // 1. Quick Naps and one-shot alarms never expose skip or vacation controls.
        assertFalse(AlarmSkipUiPolicy.supportsSkipControls(AlarmDeliveryModels.REPEAT_ONCE, false),
                "one-shot alarm must not support skip controls");
        assertFalse(AlarmSkipUiPolicy.supportsSkipControls(AlarmDeliveryModels.REPEAT_ONCE, true),
                "Quick Nap must not support skip controls");
        assertFalse(AlarmSkipUiPolicy.supportsSkipControls(AlarmDeliveryModels.REPEAT_CUSTOM_WEEKDAYS, true),
                "Quick Nap flag must always disable skip controls");

        assertTrue(AlarmSkipUiPolicy.supportsSkipControls(AlarmDeliveryModels.REPEAT_CUSTOM_WEEKDAYS, false),
                "weekday repeating alarm supports skip controls");
        assertTrue(AlarmSkipUiPolicy.supportsSkipControls(AlarmDeliveryModels.REPEAT_STATUTORY_WORKDAYS, false),
                "statutory workdays alarm supports skip controls");
        assertTrue(AlarmSkipUiPolicy.supportsSkipControls(AlarmDeliveryModels.REPEAT_STATUTORY_REST_DAYS, false),
                "statutory rest days alarm supports skip controls");
        assertTrue(AlarmSkipUiPolicy.supportsSkipControls(AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL, false),
                "interval repeating alarm supports skip controls");

        // 2. One-tap skip eligibility.
        assertTrue(AlarmSkipUiPolicy.canSkipNext(
                AlarmDeliveryModels.REPEAT_CUSTOM_WEEKDAYS, false, true, todayLaterMs, nowMs),
                "enabled repeating alarm with future trigger can skip next");
        assertFalse(AlarmSkipUiPolicy.canSkipNext(
                AlarmDeliveryModels.REPEAT_CUSTOM_WEEKDAYS, false, false, todayLaterMs, nowMs),
                "disabled repeating alarm cannot skip next");
        assertFalse(AlarmSkipUiPolicy.canSkipNext(
                AlarmDeliveryModels.REPEAT_CUSTOM_WEEKDAYS, false, true, pastMs, nowMs),
                "repeating alarm without future trigger cannot skip next");
        assertFalse(AlarmSkipUiPolicy.canSkipNext(
                AlarmDeliveryModels.REPEAT_ONCE, false, true, todayLaterMs, nowMs),
                "one-shot alarm cannot use one-tap skip");
        assertFalse(AlarmSkipUiPolicy.canSkipNext(
                AlarmDeliveryModels.REPEAT_ONCE, true, true, todayLaterMs, nowMs),
                "Quick Nap cannot use one-tap skip");

        // 3. Skip Today vs Skip Next label selection.
        assertTrue(AlarmSkipUiPolicy.isNextRingToday(todayLaterMs, nowMs, zone),
                "trigger later on the same local date is today");
        assertFalse(AlarmSkipUiPolicy.isNextRingToday(tomorrowMs, nowMs, zone),
                "trigger on the next local date is not today");
        assertFalse(AlarmSkipUiPolicy.isNextRingToday(0L, nowMs, zone),
                "unset trigger is not today");

        // 4. Vacation badge visibility on cards.
        assertTrue(AlarmSkipUiPolicy.shouldShowVacationBadge(
                AlarmDeliveryModels.REPEAT_STATUTORY_WORKDAYS, false, true, 0),
                "enabled repeating alarm shows Vacation entry");
        assertTrue(AlarmSkipUiPolicy.shouldShowVacationBadge(
                AlarmDeliveryModels.REPEAT_STATUTORY_WORKDAYS, false, false, 2),
                "disabled repeating alarm with skipped dates still shows badge");
        assertFalse(AlarmSkipUiPolicy.shouldShowVacationBadge(
                AlarmDeliveryModels.REPEAT_STATUTORY_WORKDAYS, false, false, 0),
                "disabled repeating alarm with no skipped dates hides badge");
        assertFalse(AlarmSkipUiPolicy.shouldShowVacationBadge(
                AlarmDeliveryModels.REPEAT_ONCE, false, true, 1),
                "one-shot alarm never shows Vacation badge");
        assertFalse(AlarmSkipUiPolicy.shouldShowVacationBadge(
                AlarmDeliveryModels.REPEAT_ONCE, true, true, 0),
                "Quick Nap never shows Vacation badge");

        // 5. Overflow menu actions: Quick Nap & one-shot show only Edit + Delete.
        List<OverflowAction> quickNapActions = AlarmSkipUiPolicy.overflowActions(
                AlarmDeliveryModels.REPEAT_ONCE, true, true, todayLaterMs, nowMs);
        assertEquals(List.of(OverflowAction.EDIT_ALARM, OverflowAction.DELETE_ALARM), quickNapActions,
                "Quick Nap overflow must contain only Edit and Delete");

        List<OverflowAction> oneShotActions = AlarmSkipUiPolicy.overflowActions(
                AlarmDeliveryModels.REPEAT_ONCE, false, true, todayLaterMs, nowMs);
        assertEquals(List.of(OverflowAction.EDIT_ALARM, OverflowAction.DELETE_ALARM), oneShotActions,
                "one-shot overflow must contain only Edit and Delete");

        List<OverflowAction> enabledRepeatingActions = AlarmSkipUiPolicy.overflowActions(
                AlarmDeliveryModels.REPEAT_CUSTOM_WEEKDAYS, false, true, todayLaterMs, nowMs);
        assertEquals(
                List.of(
                        OverflowAction.SKIP_NEXT,
                        OverflowAction.VACATION_MODE,
                        OverflowAction.EDIT_ALARM,
                        OverflowAction.DELETE_ALARM),
                enabledRepeatingActions,
                "enabled repeating alarm overflow includes Skip, Vacation, Edit, Delete");

        List<OverflowAction> disabledRepeatingActions = AlarmSkipUiPolicy.overflowActions(
                AlarmDeliveryModels.REPEAT_CUSTOM_WEEKDAYS, false, false, 0L, nowMs);
        assertEquals(
                List.of(
                        OverflowAction.VACATION_MODE,
                        OverflowAction.EDIT_ALARM,
                        OverflowAction.DELETE_ALARM),
                disabledRepeatingActions,
                "disabled repeating alarm overflow includes Vacation, Edit, Delete");

        // 6. Clear skips confirmation gate.
        assertFalse(AlarmSkipUiPolicy.shouldConfirmClearSkips(0),
                "clearing empty skip list must not prompt for confirmation");
        assertTrue(AlarmSkipUiPolicy.shouldConfirmClearSkips(1),
                "clearing 1 skipped date requires confirmation");
        assertTrue(AlarmSkipUiPolicy.shouldConfirmClearSkips(4),
                "clearing multiple skipped dates requires confirmation");

        // 7. Live calendar summary formatting (English and Simplified Chinese).
        assertEquals("No skipped dates · Next ring: Tomorrow 07:00",
                AlarmSkipUiPolicy.formatCalendarSummary(
                        0, "Tomorrow 07:00", Locale.ENGLISH,
                        "No skipped dates", "1 skipped date", "%1$d skipped dates",
                        "%1$s · Next ring: %2$s", "%1$s · No upcoming ring"),
                "English 0-skip summary with next ring");

        assertEquals("1 skipped date · Next ring: Tue 07:00",
                AlarmSkipUiPolicy.formatCalendarSummary(
                        1, "Tue 07:00", Locale.ENGLISH,
                        "No skipped dates", "1 skipped date", "%1$d skipped dates",
                        "%1$s · Next ring: %2$s", "%1$s · No upcoming ring"),
                "English 1-skip summary with next ring");

        assertEquals("3 skipped dates · No upcoming ring",
                AlarmSkipUiPolicy.formatCalendarSummary(
                        3, "", Locale.ENGLISH,
                        "No skipped dates", "1 skipped date", "%1$d skipped dates",
                        "%1$s · Next ring: %2$s", "%1$s · No upcoming ring"),
                "English many-skip summary without next ring");

        assertEquals("已跳过 2 天 · 下次响铃：明天 07:00",
                AlarmSkipUiPolicy.formatCalendarSummary(
                        2, "明天 07:00", Locale.SIMPLIFIED_CHINESE,
                        "未跳过任何日期", "已跳过 1 天", "已跳过 %1$d 天",
                        "%1$s · 下次响铃：%2$s", "%1$s · 暂无响铃计划"),
                "Chinese 2-skip summary with next ring");
    }
}
