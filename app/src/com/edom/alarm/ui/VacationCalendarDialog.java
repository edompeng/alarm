package com.edom.alarm.ui;

import android.app.AlertDialog;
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
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.R;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import com.edom.alarm.core.scheduler.NextOccurrenceCalculator;
import com.edom.alarm.ui.VacationCalendarAccessibilityHelper.CellState;
import com.edom.alarm.ui.VacationCalendarAccessibilityHelper.CellStatus;

import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;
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

    private static final String STATE_SKIPPED_DATES = "skipped_dates";
    private static final String STATE_DISPLAY_YEAR = "display_year";
    private static final String STATE_DISPLAY_MONTH = "display_month";
    private static final String STATE_CLEAR_CONFIRM_OPEN = "clear_confirm_open";

    private final long mAlarmId;
    private final AlarmListAdapter.AlarmItemModel mAlarm;
    private final Set<LocalDate> mSkippedDates = new TreeSet<>();
    private final NextOccurrenceCalculator mCalculator;
    private final OnVacationDatesSavedListener mListener;

    private Calendar mCalendar;
    private TextView mTvMonthTitle;
    private TextView mTvCalendarSummary;
    private TextView mTvCalendarStatus;
    private GridView mGvCalendarDays;
    private CalendarGridAdapter mAdapter;
    private AlertDialog mClearConfirmDialog;

    public VacationCalendarDialog(Context context, AlarmListAdapter.AlarmItemModel alarm,
                                  OnVacationDatesSavedListener listener) {
        super(context);
        mAlarm = alarm;
        mAlarmId = alarm != null ? alarm.id : -1L;
        if (alarm != null) {
            addParsedSkippedDates(alarm.skippedDates);
        }
        mListener = listener;
        mCalculator = AlarmApplication.from(context).nextOccurrenceCalculator();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.dialog_vacation_calendar);

        mCalendar = Calendar.getInstance();

        mTvMonthTitle = findViewById(R.id.tv_month_title);
        mTvCalendarSummary = findViewById(R.id.tv_calendar_summary);
        mTvCalendarStatus = findViewById(R.id.tv_calendar_status);
        mGvCalendarDays = findViewById(R.id.gv_calendar_days);
        mGvCalendarDays.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);

        TextView tvLegendSkip = findViewById(R.id.tv_legend_skip);
        if (tvLegendSkip != null) {
            tvLegendSkip.setPaintFlags(tvLegendSkip.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
        }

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
        updateSummary();

        Button btnClear = findViewById(R.id.btn_clear_calendar);
        if (btnClear != null) {
            btnClear.setOnClickListener(v -> {
                if (AlarmSkipUiPolicy.shouldConfirmClearSkips(mSkippedDates.size())) {
                    showClearConfirmation();
                } else {
                    announceClearStatus(0);
                }
            });
        }

        findViewById(R.id.btn_cancel_calendar).setOnClickListener(v -> dismiss());
        findViewById(R.id.btn_save_calendar).setOnClickListener(v -> saveSkips());
    }

    private void saveSkips() {
        notifySaved(hasFutureRingingDate());
        dismiss();
    }

    private void showClearConfirmation() {
        if (mClearConfirmDialog != null && mClearConfirmDialog.isShowing()) {
            return;
        }
        AlertDialog dialog = new AlertDialog.Builder(getContext())
                .setTitle(R.string.clear_skips)
                .setMessage(R.string.clear_skips_confirm)
                .setPositiveButton(R.string.confirm, (d, which) -> performClearSkips())
                .setNegativeButton(R.string.cancel, null)
                .show();
        mClearConfirmDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (mClearConfirmDialog == d) {
                mClearConfirmDialog = null;
            }
        });
    }

    private void performClearSkips() {
        int clearedCount = mSkippedDates.size();
        mSkippedDates.clear();
        if (clearedCount > 0 && mAdapter != null) {
            mAdapter.notifyDataSetChanged();
        }
        updateSummary();
        announceClearStatus(clearedCount);
    }

    private void dismissClearConfirmDialog() {
        if (mClearConfirmDialog != null) {
            AlertDialog dialog = mClearConfirmDialog;
            mClearConfirmDialog = null;
            if (dialog.isShowing()) {
                dialog.dismiss();
            }
        }
    }

    @Override
    public Bundle onSaveInstanceState() {
        Bundle state = super.onSaveInstanceState();
        state.putStringArrayList(STATE_SKIPPED_DATES, new ArrayList<>(getSkippedDates()));
        if (mCalendar != null) {
            state.putInt(STATE_DISPLAY_YEAR, mCalendar.get(Calendar.YEAR));
            state.putInt(STATE_DISPLAY_MONTH, mCalendar.get(Calendar.MONTH));
        }
        state.putBoolean(STATE_CLEAR_CONFIRM_OPEN,
                mClearConfirmDialog != null && mClearConfirmDialog.isShowing());
        return state;
    }

    @Override
    public void onRestoreInstanceState(Bundle state) {
        super.onRestoreInstanceState(state);
        ArrayList<String> skipped = state.getStringArrayList(STATE_SKIPPED_DATES);
        if (skipped != null) {
            mSkippedDates.clear();
            addParsedSkippedDates(skipped);
        }
        if (mCalendar != null
                && state.containsKey(STATE_DISPLAY_YEAR)
                && state.containsKey(STATE_DISPLAY_MONTH)) {
            mCalendar.set(Calendar.DAY_OF_MONTH, 1);
            mCalendar.set(Calendar.YEAR, state.getInt(STATE_DISPLAY_YEAR));
            mCalendar.set(Calendar.MONTH, state.getInt(STATE_DISPLAY_MONTH));
        }
        updateCalendarDisplay();
        updateSummary();
        if (state.getBoolean(STATE_CLEAR_CONFIRM_OPEN, false)
                && AlarmSkipUiPolicy.shouldConfirmClearSkips(mSkippedDates.size())) {
            showClearConfirmation();
        }
    }

    private void addParsedSkippedDates(List<String> rawDates) {
        if (rawDates == null) {
            return;
        }
        for (String raw : rawDates) {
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

    @Override
    public void dismiss() {
        dismissClearConfirmDialog();
        super.dismiss();
    }

    @Override
    protected void onStop() {
        dismissClearConfirmDialog();
        super.onStop();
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
        updateSummary();
        announceToggleStatus(date, nowSkipped);
    }

    private void updateSummary() {
        if (mTvCalendarSummary == null) {
            return;
        }
        Context context = getContext();
        Locale targetLocale = LocalizationManager.getTargetLocale(context);
        String nextRingLabel = "";
        if (mAlarm != null) {
            long nowMs = System.currentTimeMillis();
            long nextTriggerAtMs = mCalculator.calculateNextTriggerAtMs(
                    alarmSnapshot(new HashSet<>(getSkippedDates())).withEnabled(true),
                    Instant.ofEpochMilli(nowMs),
                    ZoneId.systemDefault());
            if (nextTriggerAtMs > nowMs) {
                nextRingLabel = RingCountdownFormatter.date(context, nowMs, nextTriggerAtMs)
                        + " " + RingCountdownFormatter.time(context, nextTriggerAtMs);
            }
        }
        mTvCalendarSummary.setText(AlarmSkipUiPolicy.formatCalendarSummary(
                mSkippedDates.size(),
                nextRingLabel,
                targetLocale,
                context.getString(R.string.edit_skips_none),
                context.getString(R.string.edit_skips_one),
                context.getString(R.string.edit_skips_many),
                context.getString(R.string.calendar_summary_with_next),
                context.getString(R.string.calendar_summary_no_next)));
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

    /**
     * A date can be toggled only while its occurrence is still ahead: today counts
     * only until the alarm time has passed.
     */
    private boolean isEditableDate(LocalDate date) {
        if (mAlarm == null) {
            return false;
        }
        return mCalculator.isScheduledOnDate(
                alarmSnapshot(Collections.emptySet()), date, Instant.now(), ZoneId.systemDefault());
    }

    private boolean hasFutureRingingDate() {
        if (mAlarm == null) {
            return false;
        }
        return mCalculator.hasFutureOccurrence(
                alarmSnapshot(new HashSet<>(getSkippedDates())),
                Instant.now(),
                ZoneId.systemDefault());
    }

    private StoredAlarm alarmSnapshot(Set<String> skippedDates) {
        return new StoredAlarm(
                mAlarm.id,
                mAlarm.hour,
                mAlarm.minute,
                mAlarm.isEnabled,
                mAlarm.repeatMode,
                mAlarm.daysBitmask,
                mAlarm.label,
                mAlarm.isQuickNap,
                mAlarm.ringtoneUri,
                mAlarm.ringtoneTitle,
                mAlarm.vibrateEnabled,
                skippedDates,
                mAlarm.nextTriggerAtMs,
                0L,
                "",
                "",
                MissedState.NONE,
                "",
                mAlarm.targetDate,
                mAlarm.intervalDays,
                mAlarm.anchorDate);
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
        public boolean areAllItemsEnabled() {
            return false;
        }

        @Override
        public boolean isEnabled(int position) {
            Calendar cal = (Calendar) mCalendar.clone();
            cal.set(Calendar.DAY_OF_MONTH, 1);
            int firstDayOfWeek = cal.get(Calendar.DAY_OF_WEEK);
            int offset = (firstDayOfWeek - Calendar.SUNDAY + 7) % 7;
            if (position < offset) {
                return false;
            }
            int day = position - offset + 1;
            LocalDate date = LocalDate.of(
                    cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, day);
            return isEditableDate(date);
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
            tv.setForeground(null);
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
            if (cellState.focusable) {
                tv.setForeground(context.getDrawable(R.drawable.fg_focus_calendar));
            }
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
