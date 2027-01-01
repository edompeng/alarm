package com.edom.alarm.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.Resources;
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
import com.edom.alarm.ui.VacationCalendarAccessibilityHelper.MonthMetadata;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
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
    private MonthSnapshot mMonthSnapshot;
    private TextView mTvMonthTitle;
    private TextView mTvCalendarSummary;
    private TextView mTvCalendarStatus;
    private GridView mGvCalendarDays;
    private CalendarGridAdapter mAdapter;
    private AlertDialog mClearConfirmDialog;

    private static final class MonthSnapshot {
        final MonthMetadata metadata;
        final LocalDate today;
        final Locale locale;
        final DateTimeFormatter fullDateFormatter;
        final String monthTitle;
        final boolean[] editableByDay;

        MonthSnapshot(MonthMetadata metadata,
                      LocalDate today,
                      Locale locale,
                      DateTimeFormatter fullDateFormatter,
                      String monthTitle,
                      boolean[] editableByDay) {
            this.metadata = metadata;
            this.today = today;
            this.locale = locale;
            this.fullDateFormatter = fullDateFormatter;
            this.monthTitle = monthTitle;
            this.editableByDay = editableByDay;
        }

        boolean isEditablePosition(int position) {
            int dayIndex = position - metadata.firstDayOffset;
            return dayIndex >= 0 && dayIndex < editableByDay.length && editableByDay[dayIndex];
        }
    }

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
        applyDialogTitle(R.string.vacation_mode, mTvMonthTitle);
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
        updateCalendarDisplay();
        mGvCalendarDays.setAdapter(mAdapter);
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
        mMonthSnapshot = buildMonthSnapshot();
        String monthTitle = mMonthSnapshot.monthTitle;
        CharSequence existingTitle = mTvMonthTitle.getText();
        if (existingTitle == null || !monthTitle.equals(existingTitle.toString())) {
            mTvMonthTitle.setText(monthTitle);
        }
        if (mAdapter != null) {
            mAdapter.notifyDataSetChanged();
        }
    }

    private MonthSnapshot getMonthSnapshot() {
        if (mMonthSnapshot == null) {
            mMonthSnapshot = buildMonthSnapshot();
        }
        return mMonthSnapshot;
    }

    private MonthSnapshot buildMonthSnapshot() {
        return buildMonthSnapshot(Instant.now(), ZoneId.systemDefault());
    }

    private MonthSnapshot buildMonthSnapshot(Instant now, ZoneId zoneId) {
        int year = mCalendar.get(Calendar.YEAR);
        int month = mCalendar.get(Calendar.MONTH) + 1;
        MonthMetadata metadata = VacationCalendarAccessibilityHelper.buildMonthMetadata(year, month);
        Locale targetLocale = LocalizationManager.getTargetLocale(getContext());
        Locale effectiveLocale = targetLocale != null ? targetLocale : Locale.getDefault();
        DateTimeFormatter fullDateFormatter =
                VacationCalendarAccessibilityHelper.fullDateFormatter(effectiveLocale);
        String monthTitle =
                VacationCalendarAccessibilityHelper.formatMonthHeader(year, month, effectiveLocale);
        LocalDate today = now.atZone(zoneId).toLocalDate();
        boolean[] editableByDay = new boolean[metadata.daysInMonth];
        if (mAlarm != null) {
            StoredAlarm snapshot = alarmSnapshot(Collections.emptySet());
            for (int i = 0; i < metadata.daysInMonth; i++) {
                editableByDay[i] = mCalculator.isScheduledOnDate(
                        snapshot, metadata.dates[i], now, zoneId);
            }
        }
        return new MonthSnapshot(
                metadata, today, effectiveLocale, fullDateFormatter, monthTitle, editableByDay);
    }

    private void toggleDate(LocalDate date) {
        Instant now = Instant.now();
        ZoneId zoneId = ZoneId.systemDefault();
        LocalDate currentToday = now.atZone(zoneId).toLocalDate();
        boolean todayChanged = mMonthSnapshot == null || !currentToday.equals(mMonthSnapshot.today);
        if (!isEditableDate(date, now, zoneId)) {
            if (todayChanged || isCachedEditable(date)) {
                mMonthSnapshot = buildMonthSnapshot(now, zoneId);
                if (mAdapter != null) {
                    mAdapter.notifyDataSetChanged();
                }
            }
            return;
        }
        boolean nowSkipped;
        if (mSkippedDates.remove(date)) {
            nowSkipped = false;
        } else {
            mSkippedDates.add(date);
            nowSkipped = true;
        }
        if (todayChanged) {
            mMonthSnapshot = buildMonthSnapshot(now, zoneId);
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

    private boolean isCachedEditable(LocalDate date) {
        if (mMonthSnapshot == null) {
            return false;
        }
        MonthMetadata metadata = mMonthSnapshot.metadata;
        if (date.getYear() != metadata.year || date.getMonthValue() != metadata.month) {
            return false;
        }
        int dayIndex = date.getDayOfMonth() - 1;
        return dayIndex >= 0 && dayIndex < mMonthSnapshot.editableByDay.length
                && mMonthSnapshot.editableByDay[dayIndex];
    }

    private void announceToggleStatus(LocalDate date, boolean skipped) {
        if (mTvCalendarStatus == null) {
            return;
        }
        Context context = getContext();
        Locale targetLocale = mMonthSnapshot != null
                ? mMonthSnapshot.locale
                : LocalizationManager.getTargetLocale(context);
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
        Locale targetLocale = mMonthSnapshot != null
                ? mMonthSnapshot.locale
                : LocalizationManager.getTargetLocale(context);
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
    private boolean isEditableDate(LocalDate date, Instant now, ZoneId zoneId) {
        if (mAlarm == null) {
            return false;
        }
        return mCalculator.isScheduledOnDate(
                alarmSnapshot(Collections.emptySet()), date, now, zoneId);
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

    private static final View.AccessibilityDelegate CHECKED_TOGGLE_DELEGATE =
            createToggleAccessibilityDelegate(true);
    private static final View.AccessibilityDelegate UNCHECKED_TOGGLE_DELEGATE =
            createToggleAccessibilityDelegate(false);

    private static final String[] DAY_LABELS = createDayLabels();

    private static View.AccessibilityDelegate createToggleAccessibilityDelegate(boolean checked) {
        return new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(ToggleButton.class.getName());
                info.setCheckable(true);
                info.setChecked(checked);
            }
        };
    }

    private static String[] createDayLabels() {
        String[] labels = new String[32];
        for (int day = 1; day < labels.length; day++) {
            labels[day] = String.valueOf(day);
        }
        return labels;
    }

    private static final int BG_NONE = 0;
    private static final int BG_TODAY_RINGING = 1;
    private static final int BG_TODAY = 2;
    private static final int BG_RINGING = 3;

    private static final class CellHolder {
        LocalDate boundDate;
        int backgroundType = BG_NONE;
        Drawable backgroundDrawable;
        Drawable focusForegroundDrawable;
        boolean hasFocusForeground;
    }

    private class CalendarGridAdapter extends BaseAdapter {

        private final Resources mResources;
        private final Resources.Theme mTheme;
        private final float mDensity;
        private final int mCellMinHeightPx;
        private final int mColorPrimary;
        private final int mColorPrimaryButton;
        private final int mColorTextPrimary;
        private final int mColorSurfaceTint;
        private final int mColorDanger;
        private final int mColorTextSecondary;
        private final String mTodayLabel;
        private final String mStatusRinging;
        private final String mStatusSkipped;
        private final String mStatusOff;
        private final Drawable.ConstantState mTodayRingingBgState;
        private final Drawable.ConstantState mTodayBgState;
        private final Drawable.ConstantState mRingingBgState;
        private final Drawable.ConstantState mFocusForegroundState;
        private final View.OnClickListener mCellClickListener = v -> {
            Object tag = v.getTag();
            if (tag instanceof CellHolder) {
                LocalDate date = ((CellHolder) tag).boundDate;
                if (date != null) {
                    toggleDate(date);
                }
            }
        };

        CalendarGridAdapter() {
            Context context = getContext();
            mResources = context.getResources();
            mTheme = context.getTheme();
            mDensity = mResources.getDisplayMetrics().density;
            mCellMinHeightPx = Math.round(42 * mDensity);
            mColorPrimary = context.getColor(R.color.primary);
            mColorPrimaryButton = context.getColor(R.color.primary_button);
            mColorTextPrimary = context.getColor(R.color.text_primary);
            mColorSurfaceTint = context.getColor(R.color.surface_tint);
            mColorDanger = context.getColor(R.color.danger);
            mColorTextSecondary = context.getColor(R.color.text_secondary);
            mTodayLabel = context.getString(R.string.next_day_today);
            mStatusRinging = context.getString(R.string.calendar_ring);
            mStatusSkipped = context.getString(R.string.calendar_skip);
            mStatusOff = context.getString(R.string.calendar_off);
            mTodayRingingBgState = createCellBackgroundDrawable(BG_TODAY_RINGING).getConstantState();
            mTodayBgState = createCellBackgroundDrawable(BG_TODAY).getConstantState();
            mRingingBgState = createCellBackgroundDrawable(BG_RINGING).getConstantState();
            Drawable focusDrawable = context.getDrawable(R.drawable.fg_focus_calendar);
            mFocusForegroundState = focusDrawable != null ? focusDrawable.getConstantState() : null;
        }

        @Override
        public int getCount() {
            return getMonthSnapshot().metadata.cellCount();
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
            return getMonthSnapshot().metadata.itemIdForPosition(position);
        }

        @Override
        public boolean areAllItemsEnabled() {
            return false;
        }

        @Override
        public boolean isEnabled(int position) {
            return getMonthSnapshot().isEditablePosition(position);
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView tv;
            CellHolder holder;
            if (convertView instanceof TextView && convertView.getTag() instanceof CellHolder) {
                tv = (TextView) convertView;
                holder = (CellHolder) convertView.getTag();
            } else {
                tv = new TextView(getContext());
                tv.setGravity(Gravity.CENTER);
                tv.setTextSize(15);
                tv.setMinHeight(mCellMinHeightPx);
                holder = new CellHolder();
                tv.setTag(holder);
            }

            // Reset recycled cell state unconditionally before binding.
            holder.boundDate = null;
            tv.setOnClickListener(null);
            tv.setClickable(false);
            tv.setFocusable(false);
            tv.setEnabled(false);
            tv.setSelected(false);
            tv.setStateDescription(null);
            tv.setAccessibilityDelegate(null);
            tv.setContentDescription(null);
            tv.setPaintFlags(tv.getPaintFlags() & ~Paint.STRIKE_THRU_TEXT_FLAG);

            MonthSnapshot snapshot = getMonthSnapshot();
            MonthMetadata metadata = snapshot.metadata;
            if (metadata.isBlankPosition(position)) {
                CellState blankState = VacationCalendarAccessibilityHelper.describeCell(
                        true, false, false, false);
                applyCellBackground(tv, holder, BG_NONE);
                applyFocusForeground(tv, holder, false);
                tv.setText("");
                tv.setImportantForAccessibility(blankState.importantForAccessibility
                        ? View.IMPORTANT_FOR_ACCESSIBILITY_YES
                        : View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                return tv;
            }

            int day = metadata.dayForPosition(position);
            int dayIndex = day - 1;
            LocalDate date = metadata.dates[dayIndex];
            boolean isToday = date.equals(snapshot.today);
            boolean editable = snapshot.editableByDay[dayIndex];
            boolean skipped = mSkippedDates.contains(date);
            CellState cellState = VacationCalendarAccessibilityHelper.describeCell(
                    false, editable, skipped, isToday);

            tv.setText(day >= 1 && day < DAY_LABELS.length ? DAY_LABELS[day] : String.valueOf(day));
            tv.setImportantForAccessibility(cellState.importantForAccessibility
                    ? View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    : View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            if (cellState.skipped) {
                tv.setPaintFlags(tv.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
            }
            applyCellBackground(tv, holder, backgroundTypeFor(cellState));
            tv.setTextColor(cellState.ringing && cellState.today ? Color.WHITE
                    : cellState.ringing ? mColorPrimary
                            : cellState.skipped ? mColorDanger : mColorTextSecondary);
            tv.setTypeface(null, cellState.ringing || cellState.today
                    ? android.graphics.Typeface.BOLD
                    : android.graphics.Typeface.NORMAL);
            tv.setContentDescription(VacationCalendarAccessibilityHelper.buildCellContentDescription(
                    date, snapshot.locale, snapshot.fullDateFormatter, cellState.today, mTodayLabel));
            tv.setStateDescription(statusLabel(cellState.status));

            tv.setEnabled(cellState.enabled);
            tv.setFocusable(cellState.focusable);
            applyFocusForeground(tv, holder, cellState.focusable);
            if (cellState.clickable) {
                holder.boundDate = date;
                tv.setOnClickListener(mCellClickListener);
                tv.setClickable(true);
            }
            if (cellState.checkable) {
                tv.setAccessibilityDelegate(
                        cellState.checked ? CHECKED_TOGGLE_DELEGATE : UNCHECKED_TOGGLE_DELEGATE);
            }
            return tv;
        }

        private String statusLabel(CellStatus status) {
            if (status == CellStatus.RINGING) {
                return mStatusRinging;
            }
            if (status == CellStatus.SKIPPED) {
                return mStatusSkipped;
            }
            return mStatusOff;
        }

        private int backgroundTypeFor(CellState state) {
            if (!state.ringing && !state.today) {
                return BG_NONE;
            }
            if (state.today && state.ringing) {
                return BG_TODAY_RINGING;
            }
            if (state.today) {
                return BG_TODAY;
            }
            return BG_RINGING;
        }

        private void applyCellBackground(TextView tv, CellHolder holder, int bgType) {
            if (bgType == BG_NONE) {
                if (holder.backgroundType != BG_NONE) {
                    tv.setBackground(null);
                    holder.backgroundDrawable = null;
                    holder.backgroundType = BG_NONE;
                }
                return;
            }
            if (holder.backgroundType != bgType || holder.backgroundDrawable == null) {
                holder.backgroundDrawable = instantiateCellBackground(bgType);
                holder.backgroundType = bgType;
                tv.setBackground(holder.backgroundDrawable);
            }
        }

        private void applyFocusForeground(TextView tv, CellHolder holder, boolean focusable) {
            if (focusable) {
                if (!holder.hasFocusForeground) {
                    if (holder.focusForegroundDrawable == null) {
                        holder.focusForegroundDrawable = instantiateFocusForeground();
                    }
                    tv.setForeground(holder.focusForegroundDrawable);
                    holder.hasFocusForeground = true;
                }
            } else if (holder.hasFocusForeground) {
                tv.setForeground(null);
                holder.hasFocusForeground = false;
            }
        }

        private Drawable instantiateCellBackground(int bgType) {
            Drawable.ConstantState state;
            if (bgType == BG_TODAY_RINGING) {
                state = mTodayRingingBgState;
            } else if (bgType == BG_TODAY) {
                state = mTodayBgState;
            } else {
                state = mRingingBgState;
            }
            if (state != null) {
                return state.newDrawable(mResources, mTheme);
            }
            return createCellBackgroundDrawable(bgType);
        }

        private Drawable instantiateFocusForeground() {
            if (mFocusForegroundState != null) {
                return mFocusForegroundState.newDrawable(mResources, mTheme);
            }
            return getContext().getDrawable(R.drawable.fg_focus_calendar);
        }

        private Drawable createCellBackgroundDrawable(int bgType) {
            GradientDrawable shape = new GradientDrawable();
            shape.setShape(GradientDrawable.RECTANGLE);
            shape.setCornerRadius(10f * mDensity);
            if (bgType == BG_TODAY_RINGING) {
                shape.setColor(mColorPrimaryButton);
                shape.setStroke(Math.max(2, Math.round(2f * mDensity)), mColorTextPrimary);
            } else if (bgType == BG_TODAY) {
                shape.setColor(Color.TRANSPARENT);
                shape.setStroke(Math.max(2, Math.round(2f * mDensity)), mColorTextPrimary);
            } else {
                shape.setColor(mColorSurfaceTint);
                shape.setStroke(Math.max(1, Math.round(1.5f * mDensity)), mColorPrimary);
            }
            int inset = Math.max(1, Math.round(2f * mDensity));
            return new InsetDrawable(shape, inset, inset, inset, inset);
        }
    }
}
