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
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.ToggleButton;
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.R;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import com.edom.alarm.core.scheduler.DirectBootStorage;
import com.edom.alarm.core.scheduler.NextOccurrenceCalculator;
import com.edom.alarm.ui.HolidaySyncCoordinator.FailurePhase;
import com.edom.alarm.ui.HolidaySyncCoordinator.SyncSnapshot;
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
import java.util.Date;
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
    private static final String STATE_CONFIRM_OPEN = "confirm_open";

    private final long mAlarmId;
    private final AlarmListAdapter.AlarmItemModel mAlarm;
    private final Set<LocalDate> mSkippedDates = new TreeSet<>();
    private final NextOccurrenceCalculator mCalculator;
    private final OnVacationDatesSavedListener mListener;
    private final HolidaySyncState mSyncState;
    private final Runnable mSyncObserver = this::renderSyncFooter;
    private final HolidaySyncManager.OnHolidayRulesUpdatedListener mRulesListener =
            this::onHolidayRulesUpdated;

    private Calendar mCalendar;
    private TextView mTvMonthTitle;
    private TextView mTvCalendarStatus;
    private TextView mTvRulesCoverage;
    private Button mBtnRefreshRules;
    private GridView mGvCalendarDays;
    private CalendarGridAdapter mAdapter;
    private AlertDialog mConfirmDialog;

    private void onHolidayRulesUpdated() {
        if (mAdapter != null) {
            mAdapter.notifyDataSetChanged();
        }
        renderSyncFooter();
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
        AlarmApplication app = AlarmApplication.from(context);
        mCalculator = app.nextOccurrenceCalculator();
        mSyncState = app.holidaySync();
    }

    private boolean isStatutoryWorkdaysMode() {
        return mAlarm != null && mAlarm.repeatMode == 2;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.dialog_vacation_calendar);

        mCalendar = Calendar.getInstance();

        mTvMonthTitle = findViewById(R.id.tv_month_title);
        mTvCalendarStatus = findViewById(R.id.tv_calendar_status);
        mGvCalendarDays = findViewById(R.id.gv_calendar_days);
        mGvCalendarDays.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);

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

        setupLegendAndFooter();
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
    protected void onStart() {
        super.onStart();
        if (isStatutoryWorkdaysMode()) {
            HolidaySyncManager.addRulesUpdatedListener(mRulesListener);
            mSyncState.observe(mSyncObserver);
        }
    }

    @Override
    protected void onStop() {
        if (isStatutoryWorkdaysMode()) {
            mSyncState.remove(mSyncObserver);
            HolidaySyncManager.removeRulesUpdatedListener(mRulesListener);
        }
        dismissConfirmDialog();
        super.onStop();
    }

    private void setupLegendAndFooter() {
        Context context = getContext();
        float density = context.getResources().getDisplayMetrics().density;

        View dotRing = findViewById(R.id.dot_legend_ring);
        if (dotRing != null) {
            dotRing.setBackground(createLegendDot(
                    context.getColor(R.color.surface_tint),
                    context.getColor(R.color.primary),
                    Math.max(1, Math.round(1f * density))));
        }
        View dotHoliday = findViewById(R.id.dot_legend_holiday);
        if (dotHoliday != null) {
            dotHoliday.setBackground(createLegendDot(
                    context.getColor(R.color.warning),
                    context.getColor(R.color.warning_text),
                    Math.max(1, Math.round(1f * density))));
        }
        View dotWorkday = findViewById(R.id.dot_legend_workday);
        if (dotWorkday != null) {
            dotWorkday.setBackground(createLegendDot(
                    context.getColor(R.color.surface_tint),
                    context.getColor(R.color.primary),
                    Math.max(2, Math.round(2f * density))));
        }
        TextView skippedSample = findViewById(R.id.tv_legend_skipped_sample);
        if (skippedSample != null) {
            skippedSample.setPaintFlags(skippedSample.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
        }

        boolean statutory = isStatutoryWorkdaysMode();
        View legendHoliday = findViewById(R.id.legend_item_holiday);
        if (legendHoliday != null) {
            legendHoliday.setVisibility(statutory ? View.VISIBLE : View.GONE);
        }
        View legendWorkday = findViewById(R.id.legend_item_workday);
        if (legendWorkday != null) {
            legendWorkday.setVisibility(statutory ? View.VISIBLE : View.GONE);
        }

        View rulesFooter = findViewById(R.id.layout_calendar_rules_footer);
        mTvRulesCoverage = findViewById(R.id.tv_calendar_rules_coverage);
        mBtnRefreshRules = findViewById(R.id.btn_refresh_calendar_rules);
        if (rulesFooter != null) {
            rulesFooter.setVisibility(statutory ? View.VISIBLE : View.GONE);
        }
        if (mBtnRefreshRules != null) {
            mBtnRefreshRules.setOnClickListener(v -> {
                String url = HolidaySyncManager.getSyncUrl(
                        DirectBootStorage.alarmPreferences(getContext()));
                mSyncState.startSync(url);
            });
        }
        if (statutory) {
            renderSyncFooter();
        }
    }

    private void renderSyncFooter() {
        if (mTvRulesCoverage == null || mBtnRefreshRules == null) {
            return;
        }
        Context context = getContext();
        SyncSnapshot snapshot = HolidaySyncManager.getSyncSnapshot(context);
        String yearRange = snapshot.yearRangeText();
        if (yearRange.isEmpty()) {
            mTvRulesCoverage.setText(R.string.calendar_rules_footer_empty);
            mTvRulesCoverage.setTextColor(context.getColor(R.color.warning_text));
        } else if (snapshot.hasFailure()) {
            mTvRulesCoverage.setText(context.getString(R.string.calendar_rules_footer_failed, yearRange));
            mTvRulesCoverage.setTextColor(context.getColor(R.color.warning_text));
        } else if (snapshot.hasSynced()) {
            String dateText = formatShortSyncDate(context, snapshot.lastSyncTimeMs);
            mTvRulesCoverage.setText(context.getString(
                    R.string.calendar_rules_footer_synced, yearRange, dateText));
            mTvRulesCoverage.setTextColor(context.getColor(R.color.text_secondary));
        } else {
            mTvRulesCoverage.setText(context.getString(
                    R.string.calendar_rules_footer_baseline, yearRange));
            mTvRulesCoverage.setTextColor(context.getColor(R.color.text_secondary));
        }

        boolean syncing = mSyncState.isSyncing();
        mBtnRefreshRules.setEnabled(!syncing);
        mBtnRefreshRules.setText(syncing ? R.string.sync_in_progress : R.string.calendar_refresh_rules);
        if (syncing || !isShowing()) {
            return;
        }
        HolidaySyncState.Outcome outcome = mSyncState.consumeOutcome();
        if (outcome == null) {
            return;
        }
        if (outcome.success) {
            if (mAdapter != null) {
                mAdapter.notifyDataSetChanged();
            }
            String successMsg = String.format(
                    context.getString(R.string.sync_success),
                    outcome.holidayCount,
                    outcome.workdayCount);
            Toast.makeText(context, successMsg, Toast.LENGTH_SHORT).show();
            renderSyncFooter();
        } else {
            String errorMsg = outcome.failurePhase != FailurePhase.NONE
                    ? HolidaySyncManager.localizedFailureMessage(context, outcome.failurePhase, false)
                    : outcome.errorMessage;
            if (mTvCalendarStatus != null) {
                mTvCalendarStatus.setText(errorMsg);
            }
        }
    }

    private static Drawable createLegendDot(int fillColor, int strokeColor, int strokeWidthPx) {
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(fillColor);
        dot.setStroke(strokeWidthPx, strokeColor);
        return dot;
    }

    static String formatShortSyncDate(Context context, long timestampMs) {
        Locale locale = LocalizationManager.getTargetLocale(context);
        SimpleDateFormat sdf = "zh".equals(locale.getLanguage())
                ? new SimpleDateFormat("M月d日", locale)
                : new SimpleDateFormat("MMM d", locale);
        return sdf.format(new Date(timestampMs));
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

        private final class CellViewHolder {
            final LinearLayout container;
            final TextView dayText;
            final TextView badgeText;

            CellViewHolder(LinearLayout container, TextView dayText, TextView badgeText) {
                this.container = container;
                this.dayText = dayText;
                this.badgeText = badgeText;
            }
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Context context = getContext();
            float density = context.getResources().getDisplayMetrics().density;
            CellViewHolder holder;
            if (convertView != null && convertView.getTag() instanceof CellViewHolder) {
                holder = (CellViewHolder) convertView.getTag();
            } else {
                LinearLayout container = new LinearLayout(context);
                container.setOrientation(LinearLayout.VERTICAL);
                container.setGravity(Gravity.CENTER);
                container.setMinimumHeight(Math.round(44 * density));
                int vPad = Math.round(2 * density);
                container.setPadding(0, vPad, 0, vPad);

                TextView dayText = new TextView(context);
                dayText.setGravity(Gravity.CENTER);
                dayText.setTextSize(14);
                dayText.setIncludeFontPadding(false);
                dayText.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

                TextView badgeText = new TextView(context);
                badgeText.setGravity(Gravity.CENTER);
                badgeText.setTextSize(10);
                badgeText.setIncludeFontPadding(false);
                badgeText.setSingleLine(true);
                badgeText.setVisibility(View.GONE);
                badgeText.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

                container.addView(dayText, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                container.addView(badgeText, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                holder = new CellViewHolder(container, dayText, badgeText);
                container.setTag(holder);
            }

            LinearLayout cell = holder.container;
            TextView tvDay = holder.dayText;
            TextView tvBadge = holder.badgeText;

            // Reset recycled cell state unconditionally before binding.
            cell.setOnClickListener(null);
            cell.setClickable(false);
            cell.setFocusable(false);
            cell.setEnabled(false);
            cell.setSelected(false);
            cell.setStateDescription(null);
            cell.setAccessibilityDelegate(null);
            cell.setContentDescription(null);
            cell.setBackground(null);
            cell.setForeground(null);
            tvDay.setPaintFlags(tvDay.getPaintFlags() & ~Paint.STRIKE_THRU_TEXT_FLAG);
            tvBadge.setVisibility(View.GONE);
            tvBadge.setText("");

            Calendar cal = (Calendar) mCalendar.clone();
            cal.set(Calendar.DAY_OF_MONTH, 1);
            int firstDayOfWeek = cal.get(Calendar.DAY_OF_WEEK);
            int offset = (firstDayOfWeek - Calendar.SUNDAY + 7) % 7;

            if (position < offset) {
                CellState blankState = VacationCalendarAccessibilityHelper.describeCell(
                        true, false, false, false);
                tvDay.setText("");
                cell.setImportantForAccessibility(blankState.importantForAccessibility
                        ? View.IMPORTANT_FOR_ACCESSIBILITY_YES
                        : View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                return cell;
            }

            int day = position - offset + 1;
            LocalDate date = LocalDate.of(
                    cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, day);
            boolean isToday = date.equals(LocalDate.now());
            boolean editable = isEditableDate(date);
            boolean skipped = mSkippedDates.contains(date);
            CellState cellState = VacationCalendarAccessibilityHelper.describeCell(
                    false, editable, skipped, isToday);

            boolean statutoryMode = isStatutoryWorkdaysMode();
            HolidayRules rules = statutoryMode ? HolidaySyncManager.rules(context) : null;
            boolean isStatutoryHoliday = rules != null && rules.isStatutoryHoliday(date);
            boolean isMakeupWorkday = rules != null && rules.isCompensatoryWorkday(date);

            tvDay.setText(String.valueOf(day));
            cell.setImportantForAccessibility(cellState.importantForAccessibility
                    ? View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    : View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            if (cellState.skipped) {
                tvDay.setPaintFlags(tvDay.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
            }

            cell.setBackground(createCellBackground(
                    context, density, cellState, isStatutoryHoliday, isMakeupWorkday));

            if (isStatutoryHoliday && !cellState.ringing && !cellState.skipped) {
                int holidayColor = context.getColor(R.color.warning_text);
                tvDay.setTextColor(holidayColor);
                tvDay.setTypeface(null, android.graphics.Typeface.BOLD);
                tvBadge.setText(R.string.calendar_badge_holiday);
                tvBadge.setTextColor(holidayColor);
                tvBadge.setTypeface(null, android.graphics.Typeface.NORMAL);
                tvBadge.setVisibility(View.VISIBLE);
            } else {
                int dayColor = cellState.ringing && cellState.today ? Color.WHITE : context.getColor(
                        cellState.ringing ? R.color.primary
                                : cellState.skipped ? R.color.danger : R.color.text_secondary);
                tvDay.setTextColor(dayColor);
                tvDay.setTypeface(null, cellState.ringing || cellState.today
                        ? android.graphics.Typeface.BOLD
                        : android.graphics.Typeface.NORMAL);

                if (isMakeupWorkday) {
                    tvBadge.setText(R.string.calendar_badge_workday);
                    tvBadge.setTextColor(dayColor);
                    tvBadge.setTypeface(null, cellState.ringing
                            ? android.graphics.Typeface.BOLD
                            : android.graphics.Typeface.NORMAL);
                    tvBadge.setVisibility(View.VISIBLE);
                }
            }

            String dayTypeLabel = null;
            if (isStatutoryHoliday) {
                dayTypeLabel = context.getString(R.string.calendar_a11y_statutory_holiday);
            } else if (isMakeupWorkday) {
                dayTypeLabel = context.getString(R.string.calendar_a11y_makeup_workday);
            }

            Locale targetLocale = LocalizationManager.getTargetLocale(context);
            cell.setContentDescription(VacationCalendarAccessibilityHelper.buildCellContentDescription(
                    date, targetLocale, cellState.today,
                    context.getString(R.string.next_day_today), dayTypeLabel));
            cell.setStateDescription(context.getString(statusResId(cellState.status)));

            cell.setEnabled(cellState.enabled);
            cell.setFocusable(cellState.focusable);
            if (cellState.focusable) {
                cell.setForeground(context.getDrawable(R.drawable.fg_focus_calendar));
            }
            if (cellState.clickable) {
                cell.setOnClickListener(v -> toggleDate(date));
                cell.setClickable(true);
            }
            if (cellState.checkable) {
                boolean isChecked = cellState.checked;
                cell.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                    @Override
                    public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                        super.onInitializeAccessibilityNodeInfo(host, info);
                        info.setClassName(ToggleButton.class.getName());
                        info.setCheckable(true);
                        info.setChecked(isChecked);
                    }
                });
            }
            return cell;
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

        private Drawable createCellBackground(
                Context context,
                float density,
                CellState state,
                boolean isStatutoryHoliday,
                boolean isMakeupWorkday) {
            boolean showHolidayTint = isStatutoryHoliday && !state.ringing && !state.skipped;
            if (!state.ringing && !state.today && !showHolidayTint) {
                return null;
            }
            GradientDrawable shape = new GradientDrawable();
            shape.setShape(GradientDrawable.RECTANGLE);
            shape.setCornerRadius(10f * density);
            if (state.today && state.ringing) {
                shape.setColor(context.getColor(R.color.primary_button));
                shape.setStroke(Math.max(2, Math.round(2f * density)),
                        context.getColor(R.color.text_primary));
            } else if (showHolidayTint) {
                shape.setColor(context.getColor(R.color.warning));
                if (state.today) {
                    shape.setStroke(Math.max(2, Math.round(2f * density)),
                            context.getColor(R.color.text_primary));
                }
            } else if (state.today) {
                shape.setColor(Color.TRANSPARENT);
                shape.setStroke(Math.max(2, Math.round(2f * density)),
                        context.getColor(R.color.text_primary));
            } else {
                shape.setColor(context.getColor(R.color.surface_tint));
                float strokeDp = isMakeupWorkday ? 2f : 1.5f;
                shape.setStroke(Math.max(1, Math.round(strokeDp * density)),
                        context.getColor(R.color.primary));
            }
            int inset = Math.max(1, Math.round(2f * density));
            return new InsetDrawable(shape, inset, inset, inset, inset);
        }
    }
}
