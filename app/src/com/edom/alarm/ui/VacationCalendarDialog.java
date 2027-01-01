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
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.ToggleButton;
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.R;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import com.edom.alarm.core.scheduler.DirectBootStorage;
import com.edom.alarm.core.scheduler.NextOccurrenceCalculator;
import com.edom.alarm.ui.HolidaySyncCoordinator.FailurePhase;
import com.edom.alarm.ui.HolidaySyncCoordinator.SyncSnapshot;
import com.edom.alarm.ui.VacationCalendarAccessibilityHelper.CellState;
import com.edom.alarm.ui.VacationCalendarAccessibilityHelper.CellStatus;
import com.edom.alarm.ui.VacationCalendarAccessibilityHelper.DayBadge;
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
    private MonthSnapshot mMonthSnapshot;
    private TextView mTvMonthTitle;
    private TextView mTvCalendarStatus;
    private TextView mTvRulesCoverage;
    private Button mBtnRefreshRules;
    private GridView mGvCalendarDays;
    private CalendarGridAdapter mAdapter;
    private AlertDialog mConfirmDialog;

    private void onHolidayRulesUpdated() {
        updateCalendarDisplay();
        renderSyncFooter();
    }

    private static final class MonthSnapshot {
        final MonthMetadata metadata;
        final LocalDate today;
        final Locale locale;
        final DateTimeFormatter fullDateFormatter;
        final String monthTitle;
        final boolean[] editableByDay;
        final DayBadge[] badgesByDay;

        MonthSnapshot(MonthMetadata metadata,
                      LocalDate today,
                      Locale locale,
                      DateTimeFormatter fullDateFormatter,
                      String monthTitle,
                      boolean[] editableByDay,
                      DayBadge[] badgesByDay) {
            this.metadata = metadata;
            this.today = today;
            this.locale = locale;
            this.fullDateFormatter = fullDateFormatter;
            this.monthTitle = monthTitle;
            this.editableByDay = editableByDay;
            this.badgesByDay = badgesByDay;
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
        AlarmApplication app = AlarmApplication.from(context);
        mCalculator = app.nextOccurrenceCalculator();
        mSyncState = app.holidaySync();
    }

    private boolean isStatutoryRulesMode() {
        return mAlarm != null
                && (mAlarm.repeatMode == AlarmDeliveryModels.REPEAT_STATUTORY_WORKDAYS
                        || mAlarm.repeatMode == AlarmDeliveryModels.REPEAT_STATUTORY_REST_DAYS);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.dialog_vacation_calendar);

        mCalendar = Calendar.getInstance();

        mTvMonthTitle = findViewById(R.id.tv_month_title);
        applyDialogTitle(R.string.vacation_mode, mTvMonthTitle);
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
        setupLegendAndFooter();
        updateCalendarDisplay();
        mGvCalendarDays.setAdapter(mAdapter);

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
        if (isStatutoryRulesMode()) {
            HolidaySyncManager.addRulesUpdatedListener(mRulesListener);
            mSyncState.observe(mSyncObserver);
        }
    }

    @Override
    protected void onStop() {
        if (isStatutoryRulesMode()) {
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

        boolean statutory = isStatutoryRulesMode();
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
            updateCalendarDisplay();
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
        Locale effectiveLocale = locale != null ? locale : Locale.getDefault();
        String pattern = "zh".equals(effectiveLocale.getLanguage()) ? "M月d日" : "MMM d";
        LocalDate date = Instant.ofEpochMilli(timestampMs)
                .atZone(ZoneId.systemDefault())
                .toLocalDate();
        return date.format(DateTimeFormatter.ofPattern(pattern, effectiveLocale));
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
        boolean statutoryMode = isStatutoryRulesMode();
        HolidayRules rules = statutoryMode ? HolidaySyncManager.rules(getContext()) : null;
        DayBadge[] badgesByDay = VacationCalendarAccessibilityHelper.classifyMonthBadges(
                metadata,
                statutoryMode,
                rules != null ? rules::isStatutoryHoliday : null,
                rules != null ? rules::isCompensatoryWorkday : null);
        return new MonthSnapshot(
                metadata, today, effectiveLocale, fullDateFormatter, monthTitle,
                editableByDay, badgesByDay);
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
        announceToggleStatus(date, nowSkipped);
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
    private static final int BG_MAKEUP_RINGING = 4;
    private static final int BG_HOLIDAY = 5;
    private static final int BG_TODAY_HOLIDAY = 6;

    private static final class CellHolder {
        final LinearLayout container;
        final TextView dayText;
        final TextView badgeText;
        LocalDate boundDate;
        int backgroundType = BG_NONE;
        Drawable backgroundDrawable;
        Drawable focusForegroundDrawable;
        boolean hasFocusForeground;

        CellHolder(LinearLayout container, TextView dayText, TextView badgeText) {
            this.container = container;
            this.dayText = dayText;
            this.badgeText = badgeText;
        }
    }

    private class CalendarGridAdapter extends BaseAdapter {

        private final Resources mResources;
        private final Resources.Theme mTheme;
        private final float mDensity;
        private final int mCellMinHeightPx;
        private final int mCellVerticalPaddingPx;
        private final int mColorPrimary;
        private final int mColorPrimaryButton;
        private final int mColorTextPrimary;
        private final int mColorSurfaceTint;
        private final int mColorDanger;
        private final int mColorTextSecondary;
        private final int mColorWarning;
        private final int mColorWarningText;
        private final String mTodayLabel;
        private final String mStatusRinging;
        private final String mStatusSkipped;
        private final String mStatusOff;
        private final String mBadgeHoliday;
        private final String mBadgeWorkday;
        private final String mA11yStatutoryHoliday;
        private final String mA11yMakeupWorkday;
        private final Drawable.ConstantState mTodayRingingBgState;
        private final Drawable.ConstantState mTodayBgState;
        private final Drawable.ConstantState mRingingBgState;
        private final Drawable.ConstantState mMakeupRingingBgState;
        private final Drawable.ConstantState mHolidayBgState;
        private final Drawable.ConstantState mTodayHolidayBgState;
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
            mCellMinHeightPx = Math.round(44 * mDensity);
            mCellVerticalPaddingPx = Math.round(2 * mDensity);
            mColorPrimary = context.getColor(R.color.primary);
            mColorPrimaryButton = context.getColor(R.color.primary_button);
            mColorTextPrimary = context.getColor(R.color.text_primary);
            mColorSurfaceTint = context.getColor(R.color.surface_tint);
            mColorDanger = context.getColor(R.color.danger);
            mColorTextSecondary = context.getColor(R.color.text_secondary);
            mColorWarning = context.getColor(R.color.warning);
            mColorWarningText = context.getColor(R.color.warning_text);
            mTodayLabel = context.getString(R.string.next_day_today);
            mStatusRinging = context.getString(R.string.calendar_ring);
            mStatusSkipped = context.getString(R.string.calendar_skip);
            mStatusOff = context.getString(R.string.calendar_off);
            mBadgeHoliday = context.getString(R.string.calendar_badge_holiday);
            mBadgeWorkday = context.getString(R.string.calendar_badge_workday);
            mA11yStatutoryHoliday = context.getString(R.string.calendar_a11y_statutory_holiday);
            mA11yMakeupWorkday = context.getString(R.string.calendar_a11y_makeup_workday);
            mTodayRingingBgState = createCellBackgroundDrawable(BG_TODAY_RINGING).getConstantState();
            mTodayBgState = createCellBackgroundDrawable(BG_TODAY).getConstantState();
            mRingingBgState = createCellBackgroundDrawable(BG_RINGING).getConstantState();
            mMakeupRingingBgState = createCellBackgroundDrawable(BG_MAKEUP_RINGING).getConstantState();
            mHolidayBgState = createCellBackgroundDrawable(BG_HOLIDAY).getConstantState();
            mTodayHolidayBgState = createCellBackgroundDrawable(BG_TODAY_HOLIDAY).getConstantState();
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
            CellHolder holder;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof CellHolder) {
                holder = (CellHolder) convertView.getTag();
            } else {
                Context context = getContext();
                LinearLayout container = new LinearLayout(context);
                container.setOrientation(LinearLayout.VERTICAL);
                container.setGravity(Gravity.CENTER);
                container.setMinimumHeight(mCellMinHeightPx);
                container.setPadding(0, mCellVerticalPaddingPx, 0, mCellVerticalPaddingPx);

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

                holder = new CellHolder(container, dayText, badgeText);
                container.setTag(holder);
            }

            LinearLayout cell = holder.container;
            TextView tvDay = holder.dayText;
            TextView tvBadge = holder.badgeText;

            // Reset recycled cell state unconditionally before binding.
            holder.boundDate = null;
            cell.setOnClickListener(null);
            cell.setClickable(false);
            cell.setFocusable(false);
            cell.setEnabled(false);
            cell.setSelected(false);
            cell.setStateDescription(null);
            cell.setAccessibilityDelegate(null);
            cell.setContentDescription(null);
            tvDay.setPaintFlags(tvDay.getPaintFlags() & ~Paint.STRIKE_THRU_TEXT_FLAG);
            tvBadge.setVisibility(View.GONE);
            tvBadge.setText("");

            MonthSnapshot snapshot = getMonthSnapshot();
            MonthMetadata metadata = snapshot.metadata;
            if (metadata.isBlankPosition(position)) {
                CellState blankState = VacationCalendarAccessibilityHelper.describeCell(
                        true, false, false, false);
                applyCellBackground(cell, holder, BG_NONE);
                applyFocusForeground(cell, holder, false);
                tvDay.setText("");
                cell.setImportantForAccessibility(blankState.importantForAccessibility
                        ? View.IMPORTANT_FOR_ACCESSIBILITY_YES
                        : View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                return cell;
            }

            int day = metadata.dayForPosition(position);
            int dayIndex = day - 1;
            LocalDate date = metadata.dates[dayIndex];
            boolean isToday = date.equals(snapshot.today);
            boolean editable = snapshot.editableByDay[dayIndex];
            boolean skipped = mSkippedDates.contains(date);
            CellState cellState = VacationCalendarAccessibilityHelper.describeCell(
                    false, editable, skipped, isToday);
            DayBadge badge = snapshot.badgesByDay[dayIndex];
            boolean isStatutoryHoliday = badge == DayBadge.STATUTORY_HOLIDAY;
            boolean isMakeupWorkday = badge == DayBadge.COMPENSATORY_WORKDAY;

            tvDay.setText(day >= 1 && day < DAY_LABELS.length ? DAY_LABELS[day] : String.valueOf(day));
            cell.setImportantForAccessibility(cellState.importantForAccessibility
                    ? View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    : View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            if (cellState.skipped) {
                tvDay.setPaintFlags(tvDay.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
            }

            applyCellBackground(cell, holder,
                    backgroundTypeFor(cellState, isStatutoryHoliday, isMakeupWorkday));

            if (isStatutoryHoliday && !cellState.ringing && !cellState.skipped) {
                tvDay.setTextColor(mColorWarningText);
                tvDay.setTypeface(null, android.graphics.Typeface.BOLD);
                tvBadge.setText(mBadgeHoliday);
                tvBadge.setTextColor(mColorWarningText);
                tvBadge.setTypeface(null, android.graphics.Typeface.NORMAL);
                tvBadge.setVisibility(View.VISIBLE);
            } else {
                int dayColor = cellState.ringing && cellState.today ? Color.WHITE
                        : cellState.ringing ? mColorPrimary
                                : cellState.skipped ? mColorDanger : mColorTextSecondary;
                tvDay.setTextColor(dayColor);
                tvDay.setTypeface(null, cellState.ringing || cellState.today
                        ? android.graphics.Typeface.BOLD
                        : android.graphics.Typeface.NORMAL);

                if (isMakeupWorkday) {
                    tvBadge.setText(mBadgeWorkday);
                    tvBadge.setTextColor(dayColor);
                    tvBadge.setTypeface(null, cellState.ringing
                            ? android.graphics.Typeface.BOLD
                            : android.graphics.Typeface.NORMAL);
                    tvBadge.setVisibility(View.VISIBLE);
                } else if (isStatutoryHoliday) {
                    tvBadge.setText(mBadgeHoliday);
                    tvBadge.setTextColor(dayColor);
                    tvBadge.setTypeface(null, cellState.ringing
                            ? android.graphics.Typeface.BOLD
                            : android.graphics.Typeface.NORMAL);
                    tvBadge.setVisibility(View.VISIBLE);
                }
            }

            String dayTypeLabel = null;
            if (isStatutoryHoliday) {
                dayTypeLabel = mA11yStatutoryHoliday;
            } else if (isMakeupWorkday) {
                dayTypeLabel = mA11yMakeupWorkday;
            }

            cell.setContentDescription(VacationCalendarAccessibilityHelper.buildCellContentDescription(
                    date, snapshot.locale, snapshot.fullDateFormatter,
                    cellState.today, mTodayLabel, dayTypeLabel));
            cell.setStateDescription(statusLabel(cellState.status));

            cell.setEnabled(cellState.enabled);
            cell.setFocusable(cellState.focusable);
            applyFocusForeground(cell, holder, cellState.focusable);
            if (cellState.clickable) {
                holder.boundDate = date;
                cell.setOnClickListener(mCellClickListener);
                cell.setClickable(true);
            }
            if (cellState.checkable) {
                cell.setAccessibilityDelegate(
                        cellState.checked ? CHECKED_TOGGLE_DELEGATE : UNCHECKED_TOGGLE_DELEGATE);
            }
            return cell;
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

        private int backgroundTypeFor(
                CellState state, boolean isStatutoryHoliday, boolean isMakeupWorkday) {
            boolean showHolidayTint = isStatutoryHoliday && !state.ringing && !state.skipped;
            if (!state.ringing && !state.today && !showHolidayTint) {
                return BG_NONE;
            }
            if (state.today && state.ringing) {
                return BG_TODAY_RINGING;
            }
            if (showHolidayTint) {
                return state.today ? BG_TODAY_HOLIDAY : BG_HOLIDAY;
            }
            if (state.today) {
                return BG_TODAY;
            }
            return isMakeupWorkday ? BG_MAKEUP_RINGING : BG_RINGING;
        }

        private void applyCellBackground(View view, CellHolder holder, int bgType) {
            if (bgType == BG_NONE) {
                if (holder.backgroundType != BG_NONE) {
                    view.setBackground(null);
                    holder.backgroundDrawable = null;
                    holder.backgroundType = BG_NONE;
                }
                return;
            }
            if (holder.backgroundType != bgType || holder.backgroundDrawable == null) {
                holder.backgroundDrawable = instantiateCellBackground(bgType);
                holder.backgroundType = bgType;
                view.setBackground(holder.backgroundDrawable);
            }
        }

        private void applyFocusForeground(View view, CellHolder holder, boolean focusable) {
            if (focusable) {
                if (!holder.hasFocusForeground) {
                    if (holder.focusForegroundDrawable == null) {
                        holder.focusForegroundDrawable = instantiateFocusForeground();
                    }
                    view.setForeground(holder.focusForegroundDrawable);
                    holder.hasFocusForeground = true;
                }
            } else if (holder.hasFocusForeground) {
                view.setForeground(null);
                holder.hasFocusForeground = false;
            }
        }

        private Drawable instantiateCellBackground(int bgType) {
            Drawable.ConstantState state;
            if (bgType == BG_TODAY_RINGING) {
                state = mTodayRingingBgState;
            } else if (bgType == BG_TODAY) {
                state = mTodayBgState;
            } else if (bgType == BG_MAKEUP_RINGING) {
                state = mMakeupRingingBgState;
            } else if (bgType == BG_HOLIDAY) {
                state = mHolidayBgState;
            } else if (bgType == BG_TODAY_HOLIDAY) {
                state = mTodayHolidayBgState;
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
            } else if (bgType == BG_TODAY_HOLIDAY) {
                shape.setColor(mColorWarning);
                shape.setStroke(Math.max(2, Math.round(2f * mDensity)), mColorTextPrimary);
            } else if (bgType == BG_HOLIDAY) {
                shape.setColor(mColorWarning);
            } else if (bgType == BG_TODAY) {
                shape.setColor(Color.TRANSPARENT);
                shape.setStroke(Math.max(2, Math.round(2f * mDensity)), mColorTextPrimary);
            } else if (bgType == BG_MAKEUP_RINGING) {
                shape.setColor(mColorSurfaceTint);
                shape.setStroke(Math.max(1, Math.round(2f * mDensity)), mColorPrimary);
            } else {
                shape.setColor(mColorSurfaceTint);
                shape.setStroke(Math.max(1, Math.round(1.5f * mDensity)), mColorPrimary);
            }
            int inset = Math.max(1, Math.round(2f * mDensity));
            return new InsetDrawable(shape, inset, inset, inset, inset);
        }
    }
}
