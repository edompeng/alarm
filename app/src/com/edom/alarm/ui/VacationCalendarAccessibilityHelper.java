package com.edom.alarm.ui;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Pure-Java accessibility formatting and cell-state policy for {@link VacationCalendarDialog}.
 *
 * <p>Kept free of Android framework runtime dependencies so it can be verified directly in the
 * JVM policy test suite.
 */
public final class VacationCalendarAccessibilityHelper {

    private static final ConcurrentHashMap<Locale, DateTimeFormatter> FULL_DATE_FORMATTERS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Locale, DateTimeFormatter> MONTH_HEADER_FORMATTERS =
            new ConcurrentHashMap<>();

    public enum CellStatus {
        BLANK,
        RINGING,
        SKIPPED,
        OFF
    }

    public enum DayBadge {
        NONE,
        STATUTORY_HOLIDAY,
        COMPENSATORY_WORKDAY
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

    public static final class MonthMetadata {
        public final int year;
        public final int month;
        public final int firstDayOffset;
        public final int daysInMonth;
        public final LocalDate[] dates;

        private MonthMetadata(int year,
                              int month,
                              int firstDayOffset,
                              int daysInMonth,
                              LocalDate[] dates) {
            this.year = year;
            this.month = month;
            this.firstDayOffset = firstDayOffset;
            this.daysInMonth = daysInMonth;
            this.dates = dates;
        }

        public int cellCount() {
            return firstDayOffset + daysInMonth;
        }

        public boolean isBlankPosition(int position) {
            return position < firstDayOffset;
        }

        public int dayForPosition(int position) {
            return position - firstDayOffset + 1;
        }

        public LocalDate dateForPosition(int position) {
            int dayIndex = position - firstDayOffset;
            if (dayIndex < 0 || dayIndex >= daysInMonth) {
                return null;
            }
            return dates[dayIndex];
        }

        public long itemIdForPosition(int position) {
            if (position < firstDayOffset) {
                return -1L - position;
            }
            int day = position - firstDayOffset + 1;
            return year * 10000L + month * 100L + day;
        }
    }

    private static final CellState BLANK_CELL_STATE = new CellState(
            false, false, false, false, false, false,
            false, false, false, CellStatus.BLANK);

    private VacationCalendarAccessibilityHelper() {
    }

    public static MonthMetadata buildMonthMetadata(int year, int month) {
        LocalDate firstDay = LocalDate.of(year, month, 1);
        int firstDayOffset = firstDay.getDayOfWeek().getValue() % 7;
        int daysInMonth = firstDay.lengthOfMonth();
        LocalDate[] dates = new LocalDate[daysInMonth];
        dates[0] = firstDay;
        for (int i = 1; i < daysInMonth; i++) {
            dates[i] = LocalDate.of(year, month, i + 1);
        }
        return new MonthMetadata(year, month, firstDayOffset, daysInMonth, dates);
    }

    public static DateTimeFormatter fullDateFormatter(Locale locale) {
        Locale effectiveLocale = locale != null ? locale : Locale.getDefault();
        return FULL_DATE_FORMATTERS.computeIfAbsent(
                effectiveLocale,
                l -> DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(l));
    }

    public static DateTimeFormatter monthHeaderFormatter(Locale locale) {
        Locale effectiveLocale = locale != null ? locale : Locale.getDefault();
        return MONTH_HEADER_FORMATTERS.computeIfAbsent(
                effectiveLocale,
                l -> DateTimeFormatter.ofPattern(
                        "zh".equals(l.getLanguage()) ? "yyyy年M月" : "MMMM yyyy", l));
    }

    public static String formatMonthHeader(int year, int month, Locale locale) {
        Locale effectiveLocale = locale != null ? locale : Locale.getDefault();
        return LocalDate.of(year, month, 1).format(monthHeaderFormatter(effectiveLocale));
    }

    public static CellState describeCell(boolean isBlank, boolean isEditable, boolean isSkipped, boolean isToday) {
        if (isBlank) {
            return BLANK_CELL_STATE;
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
        return date.format(fullDateFormatter(locale));
    }

    public static String formatAccessibleDate(LocalDate date, DateTimeFormatter formatter) {
        Objects.requireNonNull(date, "date");
        Objects.requireNonNull(formatter, "formatter");
        return date.format(formatter);
    }

    public static DayBadge[] classifyMonthBadges(
            MonthMetadata metadata,
            boolean statutoryRulesMode,
            Predicate<LocalDate> isStatutoryHoliday,
            Predicate<LocalDate> isCompensatoryWorkday) {
        Objects.requireNonNull(metadata, "metadata");
        DayBadge[] badges = new DayBadge[metadata.daysInMonth];
        for (int i = 0; i < metadata.daysInMonth; i++) {
            if (!statutoryRulesMode) {
                badges[i] = DayBadge.NONE;
                continue;
            }
            LocalDate date = metadata.dates[i];
            if (isStatutoryHoliday != null && isStatutoryHoliday.test(date)) {
                badges[i] = DayBadge.STATUTORY_HOLIDAY;
            } else if (isCompensatoryWorkday != null && isCompensatoryWorkday.test(date)) {
                badges[i] = DayBadge.COMPENSATORY_WORKDAY;
            } else {
                badges[i] = DayBadge.NONE;
            }
        }
        return badges;
    }

    public static String buildCellContentDescription(LocalDate date, Locale locale,
                                                     boolean isToday, String todayLabel) {
        return buildCellContentDescription(date, locale, isToday, todayLabel, null);
    }

    public static String buildCellContentDescription(LocalDate date, Locale locale,
                                                     boolean isToday, String todayLabel,
                                                     String dayTypeLabel) {
        Locale effectiveLocale = locale != null ? locale : Locale.getDefault();
        return buildCellContentDescription(
                date, effectiveLocale, fullDateFormatter(effectiveLocale),
                isToday, todayLabel, dayTypeLabel);
    }

    public static String buildCellContentDescription(LocalDate date, Locale locale,
                                                     DateTimeFormatter formatter,
                                                     boolean isToday, String todayLabel) {
        return buildCellContentDescription(date, locale, formatter, isToday, todayLabel, null);
    }

    public static String buildCellContentDescription(LocalDate date, Locale locale,
                                                     DateTimeFormatter formatter,
                                                     boolean isToday, String todayLabel,
                                                     String dayTypeLabel) {
        Locale effectiveLocale = locale != null ? locale : Locale.getDefault();
        DateTimeFormatter effectiveFormatter =
                formatter != null ? formatter : fullDateFormatter(effectiveLocale);
        String formattedDate = formatAccessibleDate(date, effectiveFormatter);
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
