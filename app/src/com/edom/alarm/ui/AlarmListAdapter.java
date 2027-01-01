package com.edom.alarm.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ListView;
import android.widget.Switch;
import android.widget.TextView;
import com.edom.alarm.R;
import com.edom.alarm.core.audio.AlarmAudioCrescendo;
import com.edom.alarm.core.audio.HapticWaveformFactory;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import com.edom.alarm.core.scheduler.CrescendoPolicy;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

public class AlarmListAdapter extends BaseAdapter {

    public static class AlarmItemModel {
        public long id;
        public int hour;
        public int minute;
        public boolean isEnabled;
        /** 0=Once, 1=Custom Weekdays, 2=Statutory Workdays, 3=Statutory Rest Days, 4=Custom Interval. */
        public int repeatMode;
        public int daysBitmask;
        public String label;
        public boolean isQuickNap;
        public String ringtoneUri;
        public String ringtoneTitle;
        public boolean vibrateEnabled;
        public int crescendoSeconds;
        public int targetVolumePercent;
        public String vibrationPattern;
        public int vibrationIntensity;
        public List<String> skippedDates;
        public Integer snoozeIntervalMinutes;
        public Integer snoozeMaxCount;
        /** Optional ISO-8601 date (YYYY-MM-DD) for repeatMode 0; empty when unset. */
        public String targetDate;
        /** Optional interval in days (2..365) for repeatMode 4; 0 when unset. */
        public int intervalDays;
        /** Optional ISO-8601 anchor date (YYYY-MM-DD) for repeatMode 4; empty when unset. */
        public String anchorDate;
        /** Durable next trigger; 0 when the alarm has no scheduled occurrence. */
        public long nextTriggerAtMs;
        StoredAlarm original;

        public AlarmItemModel(long id, int hour, int minute, boolean isEnabled,
                              int repeatMode, int daysBitmask, String label) {
            this(id, hour, minute, isEnabled, repeatMode, daysBitmask, label, false, null,
                    null, true, new ArrayList<>());
        }

        public AlarmItemModel(long id, int hour, int minute, boolean isEnabled,
                              int repeatMode, int daysBitmask, String label,
                              boolean isQuickNap, String ringtoneUri, String ringtoneTitle,
                              boolean vibrateEnabled, List<String> skippedDates) {
            this(id, hour, minute, isEnabled, repeatMode, daysBitmask, label, isQuickNap,
                    ringtoneUri, ringtoneTitle, vibrateEnabled,
                    CrescendoPolicy.USE_GLOBAL_DEFAULT,
                    AlarmAudioCrescendo.DEFAULT_TARGET_VOLUME_PERCENT,
                    HapticWaveformFactory.DEFAULT_VIBRATION_PATTERN.name(),
                    HapticWaveformFactory.DEFAULT_VIBRATION_INTENSITY,
                    skippedDates, "", 0, "", null, null);
        }

        public AlarmItemModel(long id, int hour, int minute, boolean isEnabled,
                              int repeatMode, int daysBitmask, String label,
                              boolean isQuickNap, String ringtoneUri, String ringtoneTitle,
                              boolean vibrateEnabled, int crescendoSeconds,
                              int targetVolumePercent, String vibrationPattern,
                              int vibrationIntensity, List<String> skippedDates,
                              String targetDate, int intervalDays, String anchorDate) {
            this(id, hour, minute, isEnabled, repeatMode, daysBitmask, label, isQuickNap,
                    ringtoneUri, ringtoneTitle, vibrateEnabled, crescendoSeconds,
                    targetVolumePercent, vibrationPattern, vibrationIntensity, skippedDates,
                    targetDate, intervalDays, anchorDate, null, null);
        }

        public AlarmItemModel(long id, int hour, int minute, boolean isEnabled,
                              int repeatMode, int daysBitmask, String label,
                              boolean isQuickNap, String ringtoneUri, String ringtoneTitle,
                              boolean vibrateEnabled, List<String> skippedDates,
                              String targetDate, int intervalDays, String anchorDate,
                              Integer snoozeIntervalMinutes, Integer snoozeMaxCount) {
            this(id, hour, minute, isEnabled, repeatMode, daysBitmask, label, isQuickNap,
                    ringtoneUri, ringtoneTitle, vibrateEnabled,
                    AlarmAudioCrescendo.DEFAULT_CRESCENDO_SECONDS,
                    AlarmAudioCrescendo.DEFAULT_TARGET_VOLUME_PERCENT,
                    HapticWaveformFactory.DEFAULT_VIBRATION_PATTERN.name(),
                    HapticWaveformFactory.DEFAULT_VIBRATION_INTENSITY,
                    skippedDates, targetDate, intervalDays, anchorDate,
                    snoozeIntervalMinutes, snoozeMaxCount);
        }

        public AlarmItemModel(long id, int hour, int minute, boolean isEnabled,
                              int repeatMode, int daysBitmask, String label,
                              boolean isQuickNap, String ringtoneUri, String ringtoneTitle,
                              boolean vibrateEnabled, int crescendoSeconds,
                              int targetVolumePercent, String vibrationPattern,
                              int vibrationIntensity, List<String> skippedDates,
                              String targetDate, int intervalDays, String anchorDate,
                              Integer snoozeIntervalMinutes, Integer snoozeMaxCount) {
            this.id = id;
            this.hour = hour;
            this.minute = minute;
            this.isEnabled = isEnabled;
            this.repeatMode = repeatMode;
            this.daysBitmask = daysBitmask;
            this.label = label;
            this.isQuickNap = isQuickNap;
            this.ringtoneUri = ringtoneUri;
            this.ringtoneTitle = ringtoneTitle;
            this.vibrateEnabled = vibrateEnabled;
            this.crescendoSeconds = CrescendoPolicy.normalizeAlarmOverride(crescendoSeconds);
            this.targetVolumePercent = AlarmAudioCrescendo.clampVolumePercent(targetVolumePercent);
            this.vibrationPattern = HapticWaveformFactory.normalizePatternName(vibrationPattern);
            this.vibrationIntensity = HapticWaveformFactory.clampIntensityPercent(vibrationIntensity);
            this.skippedDates = skippedDates != null ? new ArrayList<>(skippedDates) : new ArrayList<>();
            this.snoozeIntervalMinutes = snoozeIntervalMinutes;
            this.snoozeMaxCount = snoozeMaxCount;
            this.targetDate = targetDate == null ? "" : targetDate.trim();
            this.intervalDays = intervalDays;
            this.anchorDate = anchorDate == null ? "" : anchorDate.trim();
        }

        /** Both the editor preview and save path must preserve the same occurrence. */
        StoredAlarm toStoredAlarm() {
            StoredAlarm existing = original;
            String safeTarget = targetDate == null ? "" : targetDate.trim();
            String safeAnchor = anchorDate == null ? "" : anchorDate.trim();
            boolean scheduleChanged = existing == null
                    || existing.hour != hour
                    || existing.minute != minute
                    || existing.enabled != isEnabled
                    || existing.repeatMode != repeatMode
                    || existing.daysBitmask != daysBitmask
                    || existing.quickNap != isQuickNap
                    || !existing.targetDate.equals(safeTarget)
                    || existing.intervalDays != intervalDays
                    || !existing.anchorDate.equals(safeAnchor)
                    || !existing.skippedDates.equals(new LinkedHashSet<>(skippedDates));
            return new StoredAlarm(
                    id,
                    hour,
                    minute,
                    isEnabled,
                    repeatMode,
                    daysBitmask,
                    label,
                    isQuickNap,
                    ringtoneUri,
                    ringtoneTitle,
                    vibrateEnabled,
                    new LinkedHashSet<>(skippedDates),
                    scheduleChanged ? 0L : existing.nextTriggerAtMs,
                    existing == null ? 0L : existing.occurrenceGeneration,
                    scheduleChanged ? "" : existing.occurrenceId,
                    scheduleChanged ? "" : existing.lastClaimedOccurrenceId,
                    existing == null ? MissedState.NONE : existing.missedState,
                    existing == null ? "" : existing.sourceJson,
                    safeTarget,
                    intervalDays,
                    safeAnchor)
                    .withSnoozeCount(scheduleChanged ? 0 : existing.snoozeCount)
                    .withSnoozeOverrides(snoozeIntervalMinutes, snoozeMaxCount)
                    .withAudioHaptics(
                            crescendoSeconds,
                            targetVolumePercent,
                            vibrationPattern,
                            vibrationIntensity);
        }
    }

    public interface OnAlarmToggleListener {
        void onToggle(AlarmItemModel item, boolean isChecked);
    }

    public interface OnAlarmClickListener {
        void onClick(AlarmItemModel item);
        void onLongClick(AlarmItemModel item);
    }

    public interface OnVacationBadgeClickListener {
        void onVacationBadgeClick(AlarmItemModel item);
    }

    public interface OnSkipNextClickListener {
        void onSkipNext(AlarmItemModel item);
    }

    private final Context mContext;
    private final String[] mWeekdayNames;
    private final List<AlarmItemModel> mItems = new ArrayList<>();
    private OnAlarmToggleListener mToggleListener;
    private OnAlarmClickListener mClickListener;
    private OnVacationBadgeClickListener mVacationBadgeClickListener;
    private OnSkipNextClickListener mSkipNextClickListener;

    public AlarmListAdapter(Context context) {
        mContext = context;
        mWeekdayNames = new String[] {
            context.getString(R.string.sun),
            context.getString(R.string.mon),
            context.getString(R.string.tue),
            context.getString(R.string.wed),
            context.getString(R.string.thu),
            context.getString(R.string.fri),
            context.getString(R.string.sat)
        };
    }

    public void setItems(List<AlarmItemModel> items) {
        mItems.clear();
        if (items != null) {
            mItems.addAll(items);
        }
        notifyDataSetChanged();
    }

    public void setOnAlarmToggleListener(OnAlarmToggleListener listener) {
        mToggleListener = listener;
    }

    public void setOnAlarmClickListener(OnAlarmClickListener listener) {
        mClickListener = listener;
    }

    public void setOnVacationBadgeClickListener(OnVacationBadgeClickListener listener) {
        mVacationBadgeClickListener = listener;
    }

    public void setOnSkipNextClickListener(OnSkipNextClickListener listener) {
        mSkipNextClickListener = listener;
    }

    @Override
    public int getCount() {
        return mItems.size();
    }

    @Override
    public AlarmItemModel getItem(int position) {
        return mItems.get(position);
    }

    @Override
    public long getItemId(int position) {
        return mItems.get(position).id;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        ViewHolder holder;
        if (convertView == null) {
            convertView = LayoutInflater.from(mContext).inflate(R.layout.item_alarm_card, parent, false);
            holder = new ViewHolder();
            holder.summaryContainer = convertView.findViewById(R.id.alarm_summary_container);
            holder.tvTime = convertView.findViewById(R.id.tv_alarm_time);
            holder.tvLabel = convertView.findViewById(R.id.tv_alarm_label);
            holder.tvRepeat = convertView.findViewById(R.id.tv_alarm_repeat);
            holder.layoutActions = convertView.findViewById(R.id.layout_alarm_actions);
            holder.btnSkipNext = convertView.findViewById(R.id.btn_alarm_skip_next);
            holder.tvVacation = convertView.findViewById(R.id.tv_alarm_vacation);
            holder.options = convertView.findViewById(R.id.btn_alarm_options);
            holder.tvCountdown = convertView.findViewById(R.id.tv_alarm_countdown);
            holder.swEnabled = convertView.findViewById(R.id.sw_alarm_enabled);
            AccessibilityHelper.applyButtonRole(
                    holder.summaryContainer,
                    mContext.getString(R.string.action_edit_alarm),
                    mContext.getString(R.string.action_open_alarm_options));
            convertView.setTag(holder);
        } else {
            holder = (ViewHolder) convertView.getTag();
        }

        AlarmItemModel item = getItem(position);
        boolean snoozed = item.original != null && item.original.isSnoozed();
        String time = (item.isQuickNap || snoozed) && item.nextTriggerAtMs > 0
                ? RingCountdownFormatter.time(mContext, item.nextTriggerAtMs)
                : AlarmUiFormatter.formatClockTime(item.hour, item.minute);
        boolean automaticLabel = AlarmUiFormatter.isDefaultAlarmLabel(item.label);
        String label = AlarmUiFormatter.resolveDisplayLabel(
                item.label, mContext.getString(R.string.default_alarm_label));
        holder.tvTime.setText(time);
        holder.tvTime.setTextColor(mContext.getColor(
                item.isEnabled ? R.color.text_primary : R.color.text_secondary));
        holder.tvLabel.setText(label);
        holder.tvLabel.setVisibility(automaticLabel && !item.isQuickNap ? View.GONE : View.VISIBLE);
        holder.swEnabled.setContentDescription(mContext.getString(R.string.alarm_switch, time, label));
        holder.options.setContentDescription(mContext.getString(R.string.alarm_options_for, time, label));
        holder.options.setOnClickListener(v -> {
            if (mClickListener != null) {
                mClickListener.onLongClick(item);
            }
        });

        // Format recurrence summary
        holder.tvRepeat.setVisibility(View.VISIBLE);
        boolean elapsedNap = item.isQuickNap && !item.isEnabled;
        // A ringing nap retains its claim until dismissal. Re-enabling it as
        // a duration without a future trigger would display a phantom alarm.
        holder.swEnabled.setEnabled(!elapsedNap);
        if (elapsedNap) {
            holder.tvRepeat.setText(R.string.nap_expired);
        } else if (snoozed) {
            holder.tvRepeat.setText(mContext.getString(R.string.snoozed_until, time));
        } else if (item.isQuickNap) {
            holder.tvRepeat.setVisibility(View.GONE);
        } else if (item.repeatMode == AlarmDeliveryModels.REPEAT_STATUTORY_WORKDAYS) {
            holder.tvRepeat.setText(mContext.getString(R.string.statutory_workdays));
        } else if (item.repeatMode == AlarmDeliveryModels.REPEAT_STATUTORY_REST_DAYS) {
            holder.tvRepeat.setText(mContext.getString(R.string.statutory_rest_days));
        } else if (item.repeatMode == AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL) {
            int interval = Math.max(AlarmDeliveryModels.MIN_INTERVAL_DAYS, item.intervalDays);
            holder.tvRepeat.setText(mContext.getString(R.string.repeat_every_n_days, interval));
        } else if (item.repeatMode == AlarmDeliveryModels.REPEAT_ONCE) {
            if (item.targetDate != null && !item.targetDate.isEmpty()) {
                holder.tvRepeat.setText(mContext.getString(
                        R.string.repeat_once_on_date, formatIsoDate(item.targetDate)));
            } else {
                holder.tvRepeat.setText(mContext.getString(R.string.repeat_once));
            }
        } else {
            holder.tvRepeat.setText(formatDaysBitmask(item.daysBitmask));
        }

        long nowMs = System.currentTimeMillis();
        boolean canSkipNext = !elapsedNap && AlarmSkipUiPolicy.canSkipNext(
                item.repeatMode, item.isQuickNap, item.isEnabled, item.nextTriggerAtMs, nowMs);
        int skippedCount = item.skippedDates == null ? 0 : item.skippedDates.size();
        boolean showVacation = !elapsedNap && AlarmSkipUiPolicy.shouldShowVacationBadge(
                item.repeatMode, item.isQuickNap, item.isEnabled, skippedCount);

        if (canSkipNext) {
            boolean nextRingToday = AlarmSkipUiPolicy.isNextRingToday(
                    item.nextTriggerAtMs, nowMs, ZoneId.systemDefault());
            holder.btnSkipNext.setVisibility(View.VISIBLE);
            holder.btnSkipNext.setText(nextRingToday ? R.string.skip_today : R.string.skip_next);
            holder.btnSkipNext.setContentDescription(mContext.getString(
                    nextRingToday ? R.string.skip_today_for : R.string.skip_next_for, time, label));
            holder.btnSkipNext.setOnClickListener(v -> {
                if (mSkipNextClickListener != null) {
                    mSkipNextClickListener.onSkipNext(item);
                }
            });
        } else {
            holder.btnSkipNext.setVisibility(View.GONE);
            holder.btnSkipNext.setOnClickListener(null);
        }

        // Render Vacation Badge / Action
        if (showVacation) {
            holder.tvVacation.setVisibility(View.VISIBLE);
            if (skippedCount > 0) {
                holder.tvVacation.setText(mContext.getString(
                        R.string.vacation_badge_format, skippedCount));
                holder.tvVacation.setCompoundDrawablesRelativeWithIntrinsicBounds(
                        R.drawable.ic_calendar, 0, 0, 0);
                holder.tvVacation.setBackgroundResource(R.drawable.bg_soft);
                holder.tvVacation.setTextColor(mContext.getColor(R.color.primary));
            } else {
                holder.tvVacation.setText(R.string.vacation_short);
                holder.tvVacation.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0);
                holder.tvVacation.setBackgroundResource(R.drawable.bg_chip_outline);
                holder.tvVacation.setTextColor(mContext.getColor(R.color.text_secondary));
            }
            holder.tvVacation.setClickable(true);
            ViewGroup.MarginLayoutParams lp =
                    (ViewGroup.MarginLayoutParams) holder.tvVacation.getLayoutParams();
            lp.setMarginStart(canSkipNext
                    ? Math.round(10 * mContext.getResources().getDisplayMetrics().density) : 0);
            holder.tvVacation.setLayoutParams(lp);
            holder.tvVacation.setOnClickListener(v -> {
                if (mVacationBadgeClickListener != null) {
                    mVacationBadgeClickListener.onVacationBadgeClick(item);
                }
            });
            AccessibilityHelper.applyButtonRole(
                    holder.tvVacation, mContext.getString(R.string.action_manage_vacation_skips));
        } else {
            holder.tvVacation.setVisibility(View.GONE);
            holder.tvVacation.setOnClickListener(null);
            holder.tvVacation.setClickable(false);
            AccessibilityHelper.clearAccessibilityDelegate(holder.tvVacation);
        }

        holder.layoutActions.setVisibility(canSkipNext || showVacation ? View.VISIBLE : View.GONE);

        bindCountdown(holder, item, nowMs);

        // Avoid triggering listener during view recycling
        holder.swEnabled.setOnCheckedChangeListener(null);
        holder.swEnabled.setChecked(item.isEnabled);
        holder.swEnabled.setOnCheckedChangeListener((buttonView, isChecked) -> {
            item.isEnabled = isChecked;
            if (mToggleListener != null) {
                mToggleListener.onToggle(item, isChecked);
            }
        });

        holder.summaryContainer.setOnClickListener(v -> {
            if (mClickListener != null) {
                mClickListener.onClick(item);
            }
        });

        holder.summaryContainer.setOnLongClickListener(v -> {
            if (mClickListener != null) {
                mClickListener.onLongClick(item);
                return true;
            }
            return false;
        });

        return convertView;
    }

    /**
     * Refreshes only the countdown text on currently visible alarm rows without
     * triggering a full {@link #notifyDataSetChanged()} rebind.
     */
    public void updateVisibleCountdowns(ListView listView, long nowMs) {
        if (listView == null) {
            return;
        }
        int firstVisible = listView.getFirstVisiblePosition();
        int headerCount = listView.getHeaderViewsCount();
        int childCount = listView.getChildCount();
        for (int i = 0; i < childCount; i++) {
            int adapterPosition = firstVisible + i - headerCount;
            if (adapterPosition < 0 || adapterPosition >= mItems.size()) {
                continue;
            }
            View child = listView.getChildAt(i);
            if (child == null) {
                continue;
            }
            Object tag = child.getTag();
            if (!(tag instanceof ViewHolder)) {
                continue;
            }
            bindCountdown((ViewHolder) tag, mItems.get(adapterPosition), nowMs);
        }
    }

    private void bindCountdown(ViewHolder holder, AlarmItemModel item, long nowMs) {
        if (item.isEnabled && item.nextTriggerAtMs > nowMs) {
            holder.tvCountdown.setVisibility(View.VISIBLE);
            holder.tvCountdown.setText(mContext.getString(
                    R.string.next_ring_summary,
                    RingCountdownFormatter.date(mContext, nowMs, item.nextTriggerAtMs),
                    mContext.getString(R.string.ring_in_short,
                            RingCountdownFormatter.format(mContext, item.nextTriggerAtMs - nowMs))));
        } else {
            holder.tvCountdown.setVisibility(View.GONE);
        }
    }

    private String formatIsoDate(String isoDate) {
        try {
            LocalDate parsed = LocalDate.parse(isoDate);
            Locale locale = LocalizationManager.getTargetLocale(mContext);
            String pattern = "zh".equals(locale.getLanguage()) ? "yyyy年M月d日" : "MMM d, yyyy";
            return parsed.format(DateTimeFormatter.ofPattern(pattern, locale));
        } catch (DateTimeParseException ignored) {
            return isoDate;
        }
    }

    private String formatDaysBitmask(int bitmask) {
        return AlarmUiFormatter.formatCustomDays(
                bitmask,
                mWeekdayNames,
                mContext.getString(R.string.day_list_separator),
                mContext.getString(R.string.repeat_every_day),
                mContext.getString(R.string.repeat_mon_to_fri),
                mContext.getString(R.string.repeat_weekends),
                mContext.getString(R.string.repeat_once));
    }

    private static class ViewHolder {
        View summaryContainer;
        TextView tvTime;
        TextView tvLabel;
        TextView tvRepeat;
        View layoutActions;
        Button btnSkipNext;
        TextView tvVacation;
        View options;
        TextView tvCountdown;
        Switch swEnabled;
    }
}
