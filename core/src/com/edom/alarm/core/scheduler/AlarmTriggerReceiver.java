package com.edom.alarm.core.scheduler;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.R;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.CapabilitySnapshot;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ClaimResult;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.Registration;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import com.edom.alarm.ui.LocalizationManager;
import com.edom.alarm.ui.RingCountdownFormatter;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashSet;
import java.util.Set;

/** Canonical AlarmManager entry point; claims an occurrence before service handoff. */
public final class AlarmTriggerReceiver extends BroadcastReceiver {
    public static final String ACTION_ALARM_TRIGGER = AlarmDeliveryPolicy.ACTION_ALARM_TRIGGER;
    public static final String ACTION_ADVANCE_NOTIFICATION =
            "com.edom.alarm.ACTION_ADVANCE_NOTIFICATION";
    public static final String ACTION_SKIP_TODAY = "com.edom.alarm.ACTION_SKIP_TODAY";
    public static final String ACTION_SNOOZE = AlarmRingingService.ACTION_SNOOZE;
    public static final String ACTION_DISMISS = AlarmRingingService.ACTION_DISMISS;
    public static final String EXTRA_ALARM_ID = "extra_alarm_id";
    public static final String EXTRA_OCCURRENCE_ID = "extra_occurrence_id";
    public static final String EXTRA_TRIGGER_AT_MS = "extra_trigger_at_ms";
    public static final String EXTRA_ADVANCE_MINUTES = "extra_advance_minutes";
    public static final String EXTRA_RINGTONE_URI = "extra_ringtone_uri";
    public static final String EXTRA_VIBRATE_ENABLED = "extra_vibrate_enabled";

    private static final String ACTION_EXPIRE_CLAIM = "com.edom.alarm.ACTION_EXPIRE_CLAIM";
    private static final String TAG = "SmartAlarm:Trigger";

    /** Injection seam used by deterministic boundary tests and the application composition root. */
    public interface ServiceHandoff {
        void start(StoredAlarm alarm);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) {
            return;
        }
        AlarmApplication application = AlarmApplication.from(context);
        long alarmId = intent.getLongExtra(EXTRA_ALARM_ID, -1L);
        switch (intent.getAction()) {
            case ACTION_ALARM_TRIGGER:
                handleAlarmTrigger(application, intent, alarmId);
                break;
            case ACTION_EXPIRE_CLAIM:
                expireAbandonedClaim(application, alarmId, intent.getStringExtra(EXTRA_OCCURRENCE_ID));
                break;
            case ACTION_ADVANCE_NOTIFICATION:
                showAdvance(application, intent, alarmId);
                break;
            case ACTION_SKIP_TODAY:
                skipToday(application, intent, alarmId);
                break;
            case ACTION_SNOOZE:
            case ACTION_DISMISS:
                application.startService(new Intent(application, AlarmRingingService.class)
                        .setAction(intent.getAction())
                        .putExtras(intent));
                break;
            default:
                break;
        }
    }

    private void handleAlarmTrigger(
            AlarmApplication application, Intent intent, long alarmId) {
        String occurrenceId = intent.getStringExtra(EXTRA_OCCURRENCE_ID);
        long triggerAtMs = intent.getLongExtra(EXTRA_TRIGGER_AT_MS, 0L);
        String scheduledDate = Instant.ofEpochMilli(triggerAtMs)
                .atZone(ZoneId.systemDefault()).toLocalDate().toString();
        ClaimResult claim = application.alarmStore().claimOccurrence(
                alarmId, occurrenceId, triggerAtMs, scheduledDate);
        if (claim != ClaimResult.CLAIMED) {
            Log.i(TAG, "Rejected alarm " + alarmId + " claim=" + claim);
            return;
        }

        StoredAlarm claimed = application.alarmStore().findById(alarmId);
        if (claimed == null) {
            return;
        }
        application.registrationGateway().cancelAdvanceNotification(alarmId);
        transitionClaimedOccurrence(application, claimed);
        scheduleClaimTimeout(application, alarmId, occurrenceId);
        try {
            application.serviceHandoff().start(claimed);
        } catch (RuntimeException rejection) {
            Log.e(TAG, "Foreground service handoff rejected", rejection);
            postFallbackNotification(application, claimed, occurrenceId, triggerAtMs);
        }
    }

    private static PendingIntent claimTimeout(
            Context context, long id, String occurrence, int flags) {
        Intent intent = new Intent(context, AlarmTriggerReceiver.class)
                .setAction(ACTION_EXPIRE_CLAIM)
                .setData(new Uri.Builder().scheme("alarm").authority("expire")
                        .appendPath(Long.toString(id)).appendPath(occurrence).build())
                .putExtra(EXTRA_ALARM_ID, id)
                .putExtra(EXTRA_OCCURRENCE_ID, occurrence);
        return PendingIntent.getBroadcast(context, AlarmDeliveryPolicy.deterministicRequestCode(id),
                intent, flags | PendingIntent.FLAG_IMMUTABLE);
    }

    // A fallback, detached notification or reclaimed player has no service timer.
    // Cleanup uses elapsed time and does not wake the phone or become its next alarm.
    private static void scheduleClaimTimeout(AlarmApplication app, long id, String occurrence) {
        try {
            AlarmManager manager = app.getSystemService(AlarmManager.class);
            PendingIntent timeout = claimTimeout(app, id, occurrence, PendingIntent.FLAG_UPDATE_CURRENT);
            long deadline = SystemClock.elapsedRealtime() + AlarmRingingService.SAFETY_TIMEOUT_MS;
            if (app.capabilityEvaluator().evaluate().exactAlarmAvailable) {
                try {
                    manager.setExact(AlarmManager.ELAPSED_REALTIME, deadline, timeout);
                    return;
                } catch (SecurityException revoked) {
                    // Exact access can be revoked between the capability check and registration.
                }
            }
            manager.set(AlarmManager.ELAPSED_REALTIME, deadline, timeout);
        } catch (RuntimeException failure) {
            Log.w(TAG, "Cannot schedule unattended alarm cleanup", failure);
        }
    }

    static void cancelClaimTimeout(Context context, long id, String occurrence) {
        try {
            PendingIntent timeout = claimTimeout(context, id, occurrence, PendingIntent.FLAG_NO_CREATE);
            if (timeout != null) {
                AlarmManager manager = context.getSystemService(AlarmManager.class);
                if (manager != null) manager.cancel(timeout);
                timeout.cancel();
            }
        } catch (RuntimeException failure) {
            // A late callback still has to own the original claim before doing anything.
            Log.w(TAG, "Cannot cancel alarm cleanup", failure);
        }
    }

    static void expireAbandonedClaim(AlarmApplication app, long id, String occurrence) {
        AlarmAudioGate.Ring active = app.audioGate().currentRing();
        if (active != null && AlarmDeliveryPolicy.targetsActiveRing(
                active.alarmId, active.occurrenceId, id, occurrence)) return;
        if (AlarmDeliveryPolicy.recordUndeliverable(app.alarmStore(), id, occurrence,
                System.currentTimeMillis(), ExpiredAlarmPolicy.shouldDeleteExpired(app))) {
            cancelClaimTimeout(app, id, occurrence);
            NotificationManager manager = app.getSystemService(NotificationManager.class);
            if (manager != null) manager.cancel(AlarmDeliveryPolicy.deterministicRequestCode(id));
        }
    }

    private void transitionClaimedOccurrence(
            AlarmApplication application, StoredAlarm claimed) {
        if (claimed.quickNap || claimed.repeatMode == 0) {
            // Keep the disabled record until completion so snooze can re-enable it. Quick Naps
            // are deleted only when the active ringing occurrence is dismissed or times out.
            application.alarmStore().save(claimed.withEnabled(false));
            return;
        }
        scheduleFollowingOccurrence(application, claimed, System.currentTimeMillis());
    }

    private void showAdvance(AlarmApplication application, Intent intent, long alarmId) {
        StoredAlarm alarm = application.alarmStore().findById(alarmId);
        String occurrenceId = intent.getStringExtra(EXTRA_OCCURRENCE_ID);
        long triggerAtMs = intent.getLongExtra(EXTRA_TRIGGER_AT_MS, 0L);
        int minutes = intent.getIntExtra(EXTRA_ADVANCE_MINUTES, 0);
        long remaining = triggerAtMs - System.currentTimeMillis();
        if (!isCurrentOccurrence(alarm, occurrenceId, triggerAtMs) || minutes <= 0 || remaining <= 0) {
            return;
        }
        Context localized = LocalizationManager.wrapContext(application);
        int actualMinutes = (int) ((remaining + 59_999L) / 60_000L);
        AdvanceNotificationManager.showAdvanceNotification(localized, alarm.id, alarm.occurrenceId,
                triggerAtMs, actualMinutes, RingCountdownFormatter.time(localized, triggerAtMs));
    }

    private void skipToday(AlarmApplication application, Intent intent, long alarmId) {
        StoredAlarm alarm = application.alarmStore().findById(alarmId);
        String occurrenceId = intent.getStringExtra(EXTRA_OCCURRENCE_ID);
        long triggerAtMs = intent.getLongExtra(EXTRA_TRIGGER_AT_MS, 0L);
        if (!isCurrentOccurrence(alarm, occurrenceId, triggerAtMs)) {
            return;
        }
        application.registrationGateway().cancelAdvanceNotification(alarmId);
        if (alarm.repeatMode == 0) {
            application.registrationGateway().cancel(alarmId);
            if (alarm.quickNap || ExpiredAlarmPolicy.shouldDeleteExpired(application)) {
                application.alarmStore().delete(alarmId);
                application.ringtoneUriPermissionManager()
                        .pruneUnreferencedPermissions(application.alarmStore().loadAll());
            } else {
                application.alarmStore().save(alarm.withEnabled(false));
            }
            return;
        }

        Set<String> skipped = new LinkedHashSet<>(alarm.skippedDates);
        skipped.add(Instant.ofEpochMilli(triggerAtMs)
                .atZone(ZoneId.systemDefault()).toLocalDate().toString());
        StoredAlarm updated = copyWithSkippedDates(alarm, skipped);
        application.alarmStore().save(updated);
        scheduleFollowingOccurrence(application, updated, System.currentTimeMillis());
    }

    private boolean isCurrentOccurrence(
            StoredAlarm alarm, String occurrenceId, long triggerAtMs) {
        return alarm != null && alarm.enabled && occurrenceId != null
                && occurrenceId.equals(alarm.occurrenceId)
                && triggerAtMs == alarm.nextTriggerAtMs;
    }

    private void scheduleFollowingOccurrence(
            AlarmApplication application, StoredAlarm alarm, long nowMs) {
        long nextTriggerAtMs = application.nextOccurrenceCalculator().calculateNextTriggerAtMs(
                alarm, Instant.ofEpochMilli(nowMs), ZoneId.systemDefault());
        if (nextTriggerAtMs <= nowMs) {
            Log.e(TAG, "No future occurrence for recurring alarm " + alarm.id);
            application.registrationGateway().cancel(alarm.id);
            return;
        }
        StoredAlarm next = AlarmDeliveryPolicy.createNextOccurrence(alarm, nextTriggerAtMs)
                .withClaimedOccurrence(alarm.lastClaimedOccurrenceId);
        application.alarmStore().save(next);
        Registration registration = application.registrationGateway().schedule(next);
        if (registration.isRegistered()) {
            application.registrationGateway().scheduleAdvanceNotification(next, nextTriggerAtMs);
        } else {
            Log.e(TAG, "Failed to register next occurrence for alarm " + alarm.id
                    + ": " + registration.failureMessage);
        }
    }

    private StoredAlarm copyWithSkippedDates(StoredAlarm alarm, Set<String> skippedDates) {
        return new StoredAlarm(
                alarm.id, alarm.hour, alarm.minute, alarm.enabled, alarm.repeatMode,
                alarm.daysBitmask, alarm.label, alarm.quickNap, alarm.ringtoneUri,
                alarm.ringtoneTitle, alarm.vibrateEnabled, skippedDates,
                alarm.nextTriggerAtMs, alarm.occurrenceGeneration, alarm.occurrenceId,
                alarm.lastClaimedOccurrenceId, alarm.missedState, alarm.sourceJson)
                .withSnoozeCount(alarm.snoozeCount)
                .withAudioHaptics(
                        alarm.crescendoSeconds,
                        alarm.targetVolumePercent,
                        alarm.vibrationPattern,
                        alarm.vibrationIntensity);
    }

    /** Fallback surface for a claimed occurrence that cannot start its ringing service. */
    static void postFallbackNotification(Context context, StoredAlarm alarm,
            String occurrence, long triggerAtMs) {
        AlarmApplication application = AlarmApplication.from(context);
        if (!AlarmDeliveryPolicy.ownsClaim(application.alarmStore().findById(alarm.id), occurrence)) {
            return;
        }
        CapabilitySnapshot capabilities = application.capabilityEvaluator().evaluate();
        if (AlarmDeliveryPolicy.decideHandoff(true, capabilities)
                == AlarmDeliveryPolicy.HandoffDecision.POST_NOTIFICATION_FALLBACK) {
            try {
                NotificationManager manager = context.getSystemService(NotificationManager.class);
                ensureFallbackChannel(LocalizationManager.wrapContext(context));
                NotificationChannel channel = manager == null ? null
                        : manager.getNotificationChannel(CHANNEL_ID_FALLBACK);
                if (channel != null && channel.getImportance() != NotificationManager.IMPORTANCE_NONE) {
                    Notification notification = AlarmRingingService.buildNotification(
                            context, CHANNEL_ID_FALLBACK, alarm, occurrence, triggerAtMs,
                            claimTimeout(context, alarm.id, occurrence, PendingIntent.FLAG_UPDATE_CURRENT));
                    application.audioGate().interruptPreviews();
                    manager.notify(AlarmDeliveryPolicy.deterministicRequestCode(alarm.id), notification);
                    return;
                }
            } catch (RuntimeException failure) {
                // Permission and channel availability can change after evaluation.
                Log.w(TAG, "Could not display the fallback alarm notification", failure);
            }
        }
        expireAbandonedClaim(application, alarm.id, occurrence);
    }

    private static final String CHANNEL_ID_FALLBACK = "channel_smart_alarm_fallback";

    private static void ensureFallbackChannel(Context context) {
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID_FALLBACK,
                context.getString(R.string.alarm_notification_channel),
                NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription(context.getString(R.string.alarm_notification_channel_description));
        Uri sound = Settings.System.DEFAULT_ALARM_ALERT_URI;
        if (sound != null) {
            channel.setSound(sound, new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build());
        }
        channel.enableVibration(true);
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.createNotificationChannel(channel);
        }
    }
}
