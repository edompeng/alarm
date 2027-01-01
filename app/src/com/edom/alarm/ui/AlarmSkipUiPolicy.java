package com.edom.alarm.ui;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Pure-Java UI policy helpers for inline skip controls, overflow options,
 * clear confirmation, and calendar live summaries.
 *
 * <p>Kept free of Android framework runtime dependencies so it can be verified
 * directly in the JVM policy test suite.
 */
public final class AlarmSkipUiPolicy {

    public enum OverflowAction {
        SKIP_NEXT,
        VACATION_MODE,
        EDIT_ALARM,
        DELETE_ALARM
    }

    private AlarmSkipUiPolicy() {
    }

    /**
     * Only repeating non-nap alarms expose inline skip and Vacation Mode controls.
     * Quick Naps and one-shot alarms are cancelled by toggling them off.
     */
    public static boolean supportsSkipControls(int repeatMode, boolean isQuickNap) {
        return repeatMode != AlarmDeliveryModels.REPEAT_ONCE && !isQuickNap;
    }

    public static boolean canSkipNext(
            int repeatMode,
            boolean isQuickNap,
            boolean enabled,
            long nextTriggerAtMs,
            long nowMs) {
        return supportsSkipControls(repeatMode, isQuickNap)
                && enabled
                && nextTriggerAtMs > nowMs;
    }

    public static boolean isNextRingToday(long nextTriggerAtMs, long nowMs, ZoneId zone) {
        Objects.requireNonNull(zone, "zone");
        if (nextTriggerAtMs <= 0L) {
            return false;
        }
        LocalDate today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate();
        LocalDate nextDate = Instant.ofEpochMilli(nextTriggerAtMs).atZone(zone).toLocalDate();
        return today.equals(nextDate);
    }

    public static boolean shouldShowVacationBadge(
            int repeatMode,
            boolean isQuickNap,
            boolean enabled,
            int skippedCount) {
        if (!supportsSkipControls(repeatMode, isQuickNap)) {
            return false;
        }
        return enabled || skippedCount > 0;
    }

    public static boolean shouldConfirmClearSkips(int skippedCount) {
        return skippedCount > 0;
    }

    public static List<OverflowAction> overflowActions(
            int repeatMode,
            boolean isQuickNap,
            boolean enabled,
            long nextTriggerAtMs,
            long nowMs) {
        List<OverflowAction> actions = new ArrayList<>(4);
        if (supportsSkipControls(repeatMode, isQuickNap)) {
            if (canSkipNext(repeatMode, isQuickNap, enabled, nextTriggerAtMs, nowMs)) {
                actions.add(OverflowAction.SKIP_NEXT);
            }
            actions.add(OverflowAction.VACATION_MODE);
        }
        actions.add(OverflowAction.EDIT_ALARM);
        actions.add(OverflowAction.DELETE_ALARM);
        return actions;
    }

    public static String formatSkipCount(
            int skippedCount,
            Locale locale,
            String noneLabel,
            String oneLabel,
            String manyTemplate) {
        if (skippedCount <= 0) {
            return noneLabel;
        }
        if (skippedCount == 1) {
            return oneLabel;
        }
        Locale effectiveLocale = locale != null ? locale : Locale.getDefault();
        return String.format(effectiveLocale, manyTemplate, skippedCount);
    }

    public static String formatCalendarSummary(
            int skippedCount,
            String nextRingLabel,
            Locale locale,
            String noneLabel,
            String oneLabel,
            String manyTemplate,
            String withNextTemplate,
            String noNextTemplate) {
        Locale effectiveLocale = locale != null ? locale : Locale.getDefault();
        String countPart = formatSkipCount(
                skippedCount, effectiveLocale, noneLabel, oneLabel, manyTemplate);
        if (nextRingLabel == null || nextRingLabel.isEmpty()) {
            return String.format(effectiveLocale, noNextTemplate, countPart);
        }
        return String.format(effectiveLocale, withNextTemplate, countPart, nextRingLabel);
    }
}
