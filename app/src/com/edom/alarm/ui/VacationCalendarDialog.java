package com.edom.alarm.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.GridView;
import android.widget.TextView;
import com.edom.alarm.R;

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
    private static final String STATE_SKIPPED_DATES = "skipped_dates";
    private static final String STATE_DISPLAY_YEAR = "display_year";
    private static final String STATE_DISPLAY_MONTH = "display_month";
    private static final String STATE_CONFIRM_OPEN = "confirm_open";

    private final long mAlarmId;
    private final AlarmListAdapter.AlarmItemModel mAlarm;
    private final Set<LocalDate> mSkippedDates = new TreeSet<>();
    private final HolidayRules mRules;
    private final OnVacationDatesSavedListener mListener;

    private Calendar mCalendar;
    private TextView mTvMonthTitle;
    private GridView mGvCalendarDays;
    private CalendarGridAdapter mAdapter;
    private AlertDialog mConfirmDialog;

    public VacationCalendarDialog(Context context, AlarmListAdapter.AlarmItemModel alarm,
                                  OnVacationDatesSavedListener listener) {
        super(context);
        mAlarm = alarm;
        mAlarmId = alarm != null ? alarm.id : -1L;
        if (alarm != null) {
            addParsedSkippedDates(alarm.skippedDates);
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
                mSkippedDates.clear();
                if (mAdapter != null) {
                    mAdapter.notifyDataSetChanged();
                }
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
        showSkipConfirmation(skippedDates);
    }

    private void showSkipConfirmation(List<String> skippedDates) {
        if (mConfirmDialog != null && mConfirmDialog.isShowing()) {
            return;
        }
        AlertDialog dialog = SkipConfirmationDialog.show(getContext(), skippedDates,
                () -> {
                    notifySaved(hasFutureRingingDate());
                    dismiss();
                });
        mConfirmDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (mConfirmDialog == d) {
                mConfirmDialog = null;
            }
        });
    }

    private void dismissConfirmDialog() {
        if (mConfirmDialog != null) {
            AlertDialog dialog = mConfirmDialog;
            mConfirmDialog = null;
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
        state.putBoolean(STATE_CONFIRM_OPEN, mConfirmDialog != null && mConfirmDialog.isShowing());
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
        if (state.getBoolean(STATE_CONFIRM_OPEN, false) && !mSkippedDates.isEmpty()) {
            showSkipConfirmation(getSkippedDates());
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
        dismissConfirmDialog();
        super.dismiss();
    }

    @Override
    protected void onStop() {
        dismissConfirmDialog();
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
        mTvMonthTitle.setText(sdf.format(mCalendar.getTime()));
        if (mAdapter != null) {
            mAdapter.notifyDataSetChanged();
        }
    }

    private void toggleDate(LocalDate date) {
        if (!isEditableDate(date)) {
            return;
        }
        if (!mSkippedDates.remove(date)) {
            mSkippedDates.add(date);
        }
        if (mAdapter != null) {
            mAdapter.notifyDataSetChanged();
        }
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
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView tv;
            if (convertView instanceof TextView) {
                tv = (TextView) convertView;
            } else {
                tv = new TextView(getContext());
                tv.setGravity(Gravity.CENTER);
                tv.setTextSize(15);
                tv.setMinHeight(Math.round(42 * getContext().getResources().getDisplayMetrics().density));
            }

            Calendar cal = (Calendar) mCalendar.clone();
            cal.set(Calendar.DAY_OF_MONTH, 1);
            int firstDayOfWeek = cal.get(Calendar.DAY_OF_WEEK);
            int offset = (firstDayOfWeek - Calendar.SUNDAY + 7) % 7;

            if (position < offset) {
                tv.setText("");
                tv.setBackgroundColor(Color.TRANSPARENT);
                tv.setContentDescription(null);
                tv.setOnClickListener(null);
                return tv;
            }

            int day = position - offset + 1;
            LocalDate date = LocalDate.of(
                    cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, day);
            boolean isToday = date.equals(LocalDate.now());
            boolean editable = isEditableDate(date);
            boolean skipped = mSkippedDates.contains(date);

            tv.setText(String.valueOf(day));
            boolean ringing = editable && !skipped;
            tv.setPaintFlags(skipped ? tv.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG
                    : tv.getPaintFlags() & ~Paint.STRIKE_THRU_TEXT_FLAG);
            tv.setBackgroundColor(ringing ? getContext().getColor(
                    isToday ? R.color.primary_button : R.color.surface_tint) : Color.TRANSPARENT);
            tv.setTextColor(ringing && isToday ? Color.WHITE : getContext().getColor(
                    ringing ? R.color.primary : skipped ? R.color.danger : R.color.text_secondary));
            tv.setTypeface(null, ringing || isToday ? android.graphics.Typeface.BOLD
                    : android.graphics.Typeface.NORMAL);
            int status = ringing ? R.string.calendar_ring
                    : skipped ? R.string.calendar_skip : R.string.calendar_off;
            tv.setContentDescription(date + " " + getContext().getString(status));

            if (editable) {
                tv.setOnClickListener(v -> toggleDate(date));
            } else {
                tv.setOnClickListener(null);
            }
            return tv;
        }
    }
}
