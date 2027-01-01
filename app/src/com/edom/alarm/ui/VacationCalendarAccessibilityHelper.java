package com.edom.alarm.ui;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.Locale;
import java.util.Objects;

/**
 * Pure-Java accessibility formatting and cell-state policy for {@link VacationCalendarDialog}.
 *
 * <p>Kept free of Android framework runtime dependencies so it can be verified directly in the
 * JVM policy test suite.
 */
public final class VacationCalendarAccessibilityHelper {

    public enum CellStatus {
        BLANK,
        RINGING,
        SKIPPED,
        OFF
    }

    public static final class CellState {
        public final boolean importantForAccessibility;
        public final boolean clickable;
        public final boolean focusable;
        public final boolean enabled;
        public final boolean checkable;
        public final boolean checked;
        public final boolean ringing;
        public final boolean skipped;
        public final boolean today;
        public final CellStatus status;

        CellState(boolean importantForAccessibility,
                  boolean clickable,
                  boolean focusable,
                  boolean enabled,
                  boolean checkable,
                  boolean checked,
                  boolean ringing,
                  boolean skipped,
                  boolean today,
                  CellStatus status) {
            this.importantForAccessibility = importantForAccessibility;
            this.clickable = clickable;
            this.focusable = focusable;
            this.enabled = enabled;
            this.checkable = checkable;
            this.checked = checked;
            this.ringing = ringing;
            this.skipped = skipped;
            this.today = today;
            this.status = status;
        }
    }

    private VacationCalendarAccessibilityHelper() {
    }

    public static CellState describeCell(boolean isBlank, boolean isEditable, boolean isSkipped, boolean isToday) {
        if (isBlank) {
            return new CellState(false, false, false, false, false, false,
                    false, false, false, CellStatus.BLANK);
        }
        boolean ringing = isEditable && !isSkipped;
        CellStatus status = ringing ? CellStatus.RINGING
                : isSkipped ? CellStatus.SKIPPED : CellStatus.OFF;
        if (isEditable) {
            return new CellState(true, true, true, true, true, isSkipped,
                    ringing, isSkipped, isToday, status);
        }
        return new CellState(true, false, false, false, false, false,
                false, isSkipped, isToday, status);
    }

    public static String formatAccessibleDate(LocalDate date, Locale locale) {
        Objects.requireNonNull(date, "date");
        Locale effectiveLocale = locale != null ? locale : Locale.getDefault();
        DateTimeFormatter formatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)
                .withLocale(effectiveLocale);
        return date.format(formatter);
    }

    public static String buildCellContentDescription(LocalDate date, Locale locale,
                                                     boolean isToday, String todayLabel) {
        return buildCellContentDescription(date, locale, isToday, todayLabel, null);
    }

    public static String buildCellContentDescription(LocalDate date, Locale locale,
                                                     boolean isToday, String todayLabel,
                                                     String dayTypeLabel) {
        Locale effectiveLocale = locale != null ? locale : Locale.getDefault();
        String formattedDate = formatAccessibleDate(date, effectiveLocale);
        String separator = "zh".equals(effectiveLocale.getLanguage()) ? "，" : ", ";
        StringBuilder builder = new StringBuilder();
        if (isToday && todayLabel != null && !todayLabel.isEmpty()) {
            builder.append(todayLabel).append(separator);
        }
        builder.append(formattedDate);
        if (dayTypeLabel != null && !dayTypeLabel.isEmpty()) {
            builder.append(separator).append(dayTypeLabel);
        }
        return builder.toString();
    }

    public static String formatToggleAnnouncement(LocalDate date, Locale locale, boolean skipped,
                                                  String skippedTemplate, String restoredTemplate) {
        Locale effectiveLocale = locale != null ? locale : Locale.getDefault();
        String formattedDate = formatAccessibleDate(date, effectiveLocale);
        String template = skipped ? skippedTemplate : restoredTemplate;
        return String.format(effectiveLocale, template, formattedDate);
    }

    public static String formatClearAnnouncement(int clearedCount, Locale locale,
                                                 String noneClearedMessage,
                                                 String oneClearedMessage,
                                                 String manyClearedTemplate) {
        if (clearedCount <= 0) {
            return noneClearedMessage;
        }
        if (clearedCount == 1) {
            return oneClearedMessage;
        }
        Locale effectiveLocale = locale != null ? locale : Locale.getDefault();
        return String.format(effectiveLocale, manyClearedTemplate, clearedCount);
    }
}
