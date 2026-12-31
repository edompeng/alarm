package com.edom.alarm.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.GridView;
import android.widget.TextView;
import android.widget.ToggleButton;
import com.edom.alarm.R;
import com.edom.alarm.ui.VacationCalendarAccessibilityHelper.CellState;
import com.edom.alarm.ui.VacationCalendarAccessibilityHelper.CellStatus;

import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * Vacation multi-day dismissal dialog.
 *
 * <p>Every date on which the alarm would still ring is highlighted; tapping a
 * highlighted date removes the highlight, which skips that occurrence. Tapping a
 * skipped date restores it. When no ringing date remains the alarm is reported as
 * exhausted so the dashboard can switch it off.
 */
public class VacationCalendarDialog extends AlarmDialog {

    public interface OnVacationDatesSavedListener {
        /**
         * @param hasFutureRing false when every remaining occurrence is skipped and the
         *                      alarm can therefore never ring again.
         */
        void onVacationDatesSaved(long alarmId, List<String> skippedDates, boolean hasFutureRing);
    }

    private static final int MAX_SEARCH_DAYS = 370;
    private final long mAlarmId;
    private final AlarmListAdapter.AlarmItemModel mAlarm;
    private final Set<LocalDate> mSkippedDates = new TreeSet<>();
    private final HolidayRules mRules;
    private final OnVacationDatesSavedListener mListener;

    private Calendar mCalendar;
    private TextView mTvMonthTitle;
    private TextView mTvCalendarStatus;
    private GridView mGvCalendarDays;
    private CalendarGridAdapter mAdapter;

    public VacationCalendarDialog(Context context, AlarmListAdapter.AlarmItemModel alarm,
                                  OnVacationDatesSavedListener listener) {
        super(context);
        mAlarm = alarm;
        mAlarmId = alarm != null ? alarm.id : -1L;
        if (alarm != null && alarm.skippedDates != null) {
            for (String raw : alarm.skippedDates) {
                if (raw == null) {
                    continue;
                }
                try {
                    mSkippedDates.add(LocalDate.parse(raw));
                } catch (DateTimeParseException ignored) {
                    // Ignore malformed persisted date strings.
                }
            }
        }
        mListener = listener;
        mRules = HolidaySyncManager.rules(context);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.dialog_vacation_calendar);

        mCalendar = Calendar.getInstance();

        mTvMonthTitle = findViewById(R.id.tv_month_title);
        mTvCalendarStatus = findViewById(R.id.tv_calendar_status);
        mGvCalendarDays = findViewById(R.id.gv_calendar_days);

        Button btnPrevMonth = findViewById(R.id.btn_prev_month);
        Button btnNextMonth = findViewById(R.id.btn_next_month);

        btnPrevMonth.setOnClickListener(v -> {
            mCalendar.add(Calendar.MONTH, -1);
            updateCalendarDisplay();
        });

        btnNextMonth.setOnClickListener(v -> {
            mCalendar.add(Calendar.MONTH, 1);
            updateCalendarDisplay();
        });

        mAdapter = new CalendarGridAdapter();
        mGvCalendarDays.setAdapter(mAdapter);

        updateCalendarDisplay();

        Button btnClear = findViewById(R.id.btn_clear_calendar);
        if (btnClear != null) {
            btnClear.setOnClickListener(v -> {
                int clearedCount = mSkippedDates.size();
                mSkippedDates.clear();
                if (clearedCount > 0 && mAdapter != null) {
                    mAdapter.notifyDataSetChanged();
                }
                announceClearStatus(clearedCount);
            });
        }

        findViewById(R.id.btn_cancel_calendar).setOnClickListener(v -> dismiss());
        findViewById(R.id.btn_save_calendar).setOnClickListener(v -> saveSkips());
    }

    private void saveSkips() {
        List<String> skippedDates = getSkippedDates();
        if (skippedDates.isEmpty()) {
            notifySaved(true);
            dismiss();
            return;
        }
        SkipConfirmationDialog.show(getContext(), skippedDates,
                () -> {
                    notifySaved(hasFutureRingingDate());
                    dismiss();
                });
    }

    private void notifySaved(boolean hasFutureRing) {
        if (mListener != null) {
            mListener.onVacationDatesSaved(mAlarmId, getSkippedDates(), hasFutureRing);
        }
    }

    public List<String> getSkippedDates() {
        List<String> formatted = new ArrayList<>(mSkippedDates.size());
        for (LocalDate date : mSkippedDates) {
            formatted.add(date.toString());
        }
        return formatted;
    }

    private void updateCalendarDisplay() {
        Locale targetLocale = LocalizationManager.getTargetLocale(getContext());
        SimpleDateFormat sdf;
        if ("zh".equals(targetLocale.getLanguage())) {
            sdf = new SimpleDateFormat("yyyy年M月", targetLocale);
        } else {
            sdf = new SimpleDateFormat("MMMM yyyy", targetLocale);
        }
        String monthTitle = sdf.format(mCalendar.getTime());
        CharSequence existingTitle = mTvMonthTitle.getText();
        if (existingTitle == null || !monthTitle.equals(existingTitle.toString())) {
            mTvMonthTitle.setText(monthTitle);
        }
        if (mAdapter != null) {
            mAdapter.notifyDataSetChanged();
        }
    }

    private void toggleDate(LocalDate date) {
        if (!isEditableDate(date)) {
            return;
        }
        boolean nowSkipped;
        if (mSkippedDates.remove(date)) {
            nowSkipped = false;
        } else {
            mSkippedDates.add(date);
            nowSkipped = true;
        }
        if (mAdapter != null) {
            mAdapter.notifyDataSetChanged();
        }
        announceToggleStatus(date, nowSkipped);
    }

    private void announceToggleStatus(LocalDate date, boolean skipped) {
        if (mTvCalendarStatus == null) {
            return;
        }
        Context context = getContext();
        Locale targetLocale = LocalizationManager.getTargetLocale(context);
        String message = VacationCalendarAccessibilityHelper.formatToggleAnnouncement(
                date,
                targetLocale,
                skipped,
                context.getString(R.string.calendar_status_skipped),
                context.getString(R.string.calendar_status_restored));
        mTvCalendarStatus.setText(message);
    }

    private void announceClearStatus(int clearedCount) {
        if (mTvCalendarStatus == null) {
            return;
        }
        Context context = getContext();
        Locale targetLocale = LocalizationManager.getTargetLocale(context);
        String message = VacationCalendarAccessibilityHelper.formatClearAnnouncement(
                clearedCount,
                targetLocale,
                context.getString(R.string.calendar_status_cleared_none),
                context.getString(R.string.calendar_status_cleared_one),
                context.getString(R.string.calendar_status_cleared_many));
        mTvCalendarStatus.setText(message);
    }

    private static boolean isFutureDate(LocalDate date) {
        return !date.isBefore(LocalDate.now());
    }

    /**
     * A date can be toggled only while its occurrence is still ahead: today counts
     * only until the alarm time has passed.
     */
    private boolean isEditableDate(LocalDate date) {
        if (!isFutureDate(date) || !wouldRingOn(date)) {
            return false;
        }
        if (date.equals(LocalDate.now()) && mAlarm != null) {
            if (mAlarm.repeatMode == 0 && mAlarm.isEnabled && mAlarm.nextTriggerAtMs > 0L) {
                // Durations can still be pending seconds into the displayed minute.
                return mAlarm.nextTriggerAtMs > System.currentTimeMillis();
            }
            return LocalTime.now().isBefore(LocalTime.of(mAlarm.hour, mAlarm.minute));
        }
        return true;
    }

    /** Mirrors the scheduling rule used by DefaultNextOccurrenceCalculator. */
    private boolean wouldRingOn(LocalDate date) {
        if (mAlarm == null) {
            return false;
        }
        if (mAlarm.repeatMode == 2) {
            return mRules.isWorkday(date);
        }
        if (mAlarm.repeatMode == 1) {
            int sundayBasedIndex = date.getDayOfWeek().getValue() % 7;
            return (mAlarm.daysBitmask & (1 << sundayBasedIndex)) != 0;
        }
        return date.equals(singleOccurrenceDate());
    }

    /** The single occurrence of a "Ring Once" alarm or Quick Nap. */
    private LocalDate singleOccurrenceDate() {
        if (mAlarm.nextTriggerAtMs > System.currentTimeMillis()) {
            return Instant.ofEpochMilli(mAlarm.nextTriggerAtMs)
                    .atZone(ZoneId.systemDefault()).toLocalDate();
        }
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime todayAt = LocalDateTime.of(
                now.toLocalDate(), LocalTime.of(mAlarm.hour, mAlarm.minute));
        return todayAt.isAfter(now) ? now.toLocalDate() : now.toLocalDate().plusDays(1);
    }

    private boolean hasFutureRingingDate() {
        if (mAlarm == null || (mAlarm.repeatMode == 1 && (mAlarm.daysBitmask & 0x7f) == 0)) {
            return false;
        }
        LocalDate today = LocalDate.now();
        for (int offset = 0; offset <= MAX_SEARCH_DAYS; offset++) {
            LocalDate date = today.plusDays(offset);
            if (!isEditableDate(date)) {
                continue;
            }
            if (!mSkippedDates.contains(date)) {
                return true;
            }
        }
        return false;
    }

    private class CalendarGridAdapter extends BaseAdapter {

        @Override
        public int getCount() {
            Calendar cal = (Calendar) mCalendar.clone();
            cal.set(Calendar.DAY_OF_MONTH, 1);
            int firstDayOfWeek = cal.get(Calendar.DAY_OF_WEEK);
            int offset = (firstDayOfWeek - Calendar.SUNDAY + 7) % 7;
            int maxDays = cal.getActualMaximum(Calendar.DAY_OF_MONTH);
            return offset + maxDays;
        }

        @Override
        public Object getItem(int position) {
            return position;
        }

        @Override
        public boolean hasStableIds() {
            return true;
        }

        @Override
        public long getItemId(int position) {
            Calendar cal = (Calendar) mCalendar.clone();
            cal.set(Calendar.DAY_OF_MONTH, 1);
            int firstDayOfWeek = cal.get(Calendar.DAY_OF_WEEK);
            int offset = (firstDayOfWeek - Calendar.SUNDAY + 7) % 7;
            if (position < offset) {
                return -1L - position;
            }
            int day = position - offset + 1;
            return cal.get(Calendar.YEAR) * 10000L
                    + (cal.get(Calendar.MONTH) + 1) * 100L
                    + day;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Context context = getContext();
            float density = context.getResources().getDisplayMetrics().density;
            TextView tv;
            if (convertView instanceof TextView) {
                tv = (TextView) convertView;
            } else {
                tv = new TextView(context);
                tv.setGravity(Gravity.CENTER);
                tv.setTextSize(15);
                tv.setMinHeight(Math.round(42 * density));
            }

            // Reset recycled cell state unconditionally before binding.
            tv.setOnClickListener(null);
            tv.setClickable(false);
            tv.setFocusable(false);
            tv.setEnabled(false);
            tv.setSelected(false);
            tv.setStateDescription(null);
            tv.setAccessibilityDelegate(null);
            tv.setContentDescription(null);
            tv.setBackground(null);
            tv.setPaintFlags(tv.getPaintFlags() & ~Paint.STRIKE_THRU_TEXT_FLAG);

            Calendar cal = (Calendar) mCalendar.clone();
            cal.set(Calendar.DAY_OF_MONTH, 1);
            int firstDayOfWeek = cal.get(Calendar.DAY_OF_WEEK);
            int offset = (firstDayOfWeek - Calendar.SUNDAY + 7) % 7;

            if (position < offset) {
                CellState blankState = VacationCalendarAccessibilityHelper.describeCell(
                        true, false, false, false);
                tv.setText("");
                tv.setImportantForAccessibility(blankState.importantForAccessibility
                        ? View.IMPORTANT_FOR_ACCESSIBILITY_YES
                        : View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                return tv;
            }

            int day = position - offset + 1;
            LocalDate date = LocalDate.of(
                    cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, day);
            boolean isToday = date.equals(LocalDate.now());
            boolean editable = isEditableDate(date);
            boolean skipped = mSkippedDates.contains(date);
            CellState cellState = VacationCalendarAccessibilityHelper.describeCell(
                    false, editable, skipped, isToday);

            tv.setText(String.valueOf(day));
            tv.setImportantForAccessibility(cellState.importantForAccessibility
                    ? View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    : View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            if (cellState.skipped) {
                tv.setPaintFlags(tv.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
            }
            tv.setBackground(createCellBackground(context, density, cellState));
            tv.setTextColor(cellState.ringing && cellState.today ? Color.WHITE : context.getColor(
                    cellState.ringing ? R.color.primary
                            : cellState.skipped ? R.color.danger : R.color.text_secondary));
            tv.setTypeface(null, cellState.ringing || cellState.today
                    ? android.graphics.Typeface.BOLD
                    : android.graphics.Typeface.NORMAL);
            Locale targetLocale = LocalizationManager.getTargetLocale(context);
            tv.setContentDescription(VacationCalendarAccessibilityHelper.buildCellContentDescription(
                    date, targetLocale, cellState.today, context.getString(R.string.next_day_today)));
            tv.setStateDescription(context.getString(statusResId(cellState.status)));

            tv.setEnabled(cellState.enabled);
            tv.setFocusable(cellState.focusable);
            if (cellState.clickable) {
                tv.setOnClickListener(v -> toggleDate(date));
                tv.setClickable(true);
            }
            if (cellState.checkable) {
                boolean isChecked = cellState.checked;
                tv.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                    @Override
                    public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                        super.onInitializeAccessibilityNodeInfo(host, info);
                        info.setClassName(ToggleButton.class.getName());
                        info.setCheckable(true);
                        info.setChecked(isChecked);
                    }
                });
            }
            return tv;
        }

        private int statusResId(CellStatus status) {
            if (status == CellStatus.RINGING) {
                return R.string.calendar_ring;
            }
            if (status == CellStatus.SKIPPED) {
                return R.string.calendar_skip;
            }
            return R.string.calendar_off;
        }

        private Drawable createCellBackground(Context context, float density, CellState state) {
            if (!state.ringing && !state.today) {
                return null;
            }
            GradientDrawable shape = new GradientDrawable();
            shape.setShape(GradientDrawable.RECTANGLE);
            shape.setCornerRadius(10f * density);
            if (state.today && state.ringing) {
                shape.setColor(context.getColor(R.color.primary_button));
                shape.setStroke(Math.max(2, Math.round(2f * density)),
                        context.getColor(R.color.text_primary));
            } else if (state.today) {
                shape.setColor(Color.TRANSPARENT);
                shape.setStroke(Math.max(2, Math.round(2f * density)),
                        context.getColor(R.color.text_primary));
            } else {
                shape.setColor(context.getColor(R.color.surface_tint));
                shape.setStroke(Math.max(1, Math.round(1.5f * density)),
                        context.getColor(R.color.primary));
            }
            int inset = Math.max(1, Math.round(2f * density));
            return new InsetDrawable(shape, inset, inset, inset, inset);
        }
    }
}
