package com.edom.alarm.core.scheduler;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.R;
import com.edom.alarm.core.audio.AlarmAudioCrescendo;
import com.edom.alarm.core.audio.HapticWaveformFactory;
import com.edom.alarm.core.audio.HapticWaveformFactory.HapticWaveform;
import com.edom.alarm.core.audio.HapticWaveformFactory.VibrationPattern;
import com.edom.alarm.core.challenge.MathChallenge;
import com.edom.alarm.core.challenge.RingingKeyPolicy;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.Registration;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import com.edom.alarm.ui.LocalizationManager;
import com.edom.alarm.ui.RingingActivity;
import com.edom.alarm.ui.RingCountdownFormatter;
import com.edom.alarm.ui.SettingsActivity;

/** Owns bounded ringing resources for one claimed occurrence. */
public final class AlarmRingingService extends Service {
    public static final String ACTION_START = "com.edom.alarm.ACTION_START_RINGING";
    public static final String ACTION_STOP = "com.edom.alarm.ACTION_STOP_RINGING";
    public static final String ACTION_SNOOZE = "com.edom.alarm.ACTION_SNOOZE";
    public static final String ACTION_DISMISS = "com.edom.alarm.ACTION_DISMISS";
    public static final String EXTRA_ALARM_ID = "extra_alarm_id";
    public static final String EXTRA_OCCURRENCE_ID = "extra_occurrence_id";
    public static final String EXTRA_RINGTONE_URI = "extra_ringtone_uri";
    public static final String EXTRA_VIBRATE_ENABLED = "extra_vibrate_enabled";
    public static final String EXTRA_CHALLENGE_SOLVED = "extra_challenge_solved";
    public static final String EXTRA_CRESCENDO_SECONDS = "extra_crescendo_seconds";
    public static final String EXTRA_TARGET_VOLUME_PERCENT = "extra_target_volume_percent";
    public static final String EXTRA_VIBRATION_PATTERN = "extra_vibration_pattern";
    public static final String EXTRA_VIBRATION_INTENSITY = "extra_vibration_intensity";
    public static final String SILENT_RINGTONE_URI = AlarmRingtoneMode.SILENT_RINGTONE_URI;

    static final String CHANNEL_ID = "channel_smart_alarm_high_priority";
    private static final String TAG = "SmartAlarm:Ringing";
    private static final long RINGING_SCREEN_GRACE_MS = 5_000L;

    private PowerManager.WakeLock wakeLock;
    private MediaPlayer mediaPlayer;
    private AudioFocusRequest audioFocusRequest;
    private Vibrator vibrator;
    private BroadcastReceiver powerButtonReceiver;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Runnable timeoutAction;
    private Runnable volumeRampAction;
    private long activeAlarmId = -1L;
    private String activeOccurrenceId = "";
    private long activeTriggerAtMs;
    private long activeSessionToken;
    private boolean audioFallbackAttempted;
    private CrescendoPolicy activeCrescendoPolicy =
            new CrescendoPolicy(CrescendoPolicy.USE_GLOBAL_DEFAULT, CrescendoPolicy.DEFAULT_SECONDS);
    private int activeTargetVolumePercent = AlarmAudioCrescendo.DEFAULT_TARGET_VOLUME_PERCENT;
    private VibrationPattern activeVibrationPattern = HapticWaveformFactory.DEFAULT_VIBRATION_PATTERN;
    private int activeVibrationIntensity = HapticWaveformFactory.DEFAULT_VIBRATION_INTENSITY;
    private long audioRampStartElapsedMs;
    private final Runnable checkClaim = () -> {
        if (activeAlarmId >= 0 && !AlarmDeliveryPolicy.ownsClaim(
                AlarmApplication.from(this).alarmStore().findById(activeAlarmId), activeOccurrenceId)) {
            stopSelf();
        }
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener alarmChanges = (prefs, key) -> {
        if (SharedPreferencesAlarmScheduleStore.ALARMS_KEY.equals(key)) {
            // Wait for the registration attempt and any rollback to finish.
            mainHandler.removeCallbacks(checkClaim);
            mainHandler.post(checkClaim);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        DirectBootStorage.alarmPreferences(this)
                .registerOnSharedPreferenceChangeListener(alarmChanges);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (ACTION_STOP.equals(intent.getAction()) || ACTION_DISMISS.equals(intent.getAction())
                || ACTION_SNOOZE.equals(intent.getAction())) {
            if (isActiveCommand(intent)) {
                if (ACTION_SNOOZE.equals(intent.getAction())
                        && !scheduleSnooze(activeAlarmId, activeOccurrenceId)) {
                    return START_NOT_STICKY;
                }
                if (ACTION_DISMISS.equals(intent.getAction())) {
                    if (requiresChallengeForDismiss(intent)) {
                        openChallengeActivity(activeAlarmId, activeOccurrenceId, activeTriggerAtMs);
                        return START_NOT_STICKY;
                    }
                    completeActiveOccurrence(activeAlarmId, activeOccurrenceId);
                }
                stopSelf();
            } else if (handleClaimedOccurrenceCommand(intent)) {
                if (activeAlarmId < 0L) {
                    // Never tear down a different alarm that is still ringing.
                    stopSelf();
                }
            } else if (activeAlarmId < 0L) {
                // Stale command for an already finished session: do not leave an empty
                // started service alive without a foreground notification.
                stopSelf(startId);
            }
            return START_NOT_STICKY;
        }
        if (!ACTION_START.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }

        long alarmId = intent.getLongExtra(EXTRA_ALARM_ID, -1L);
        String occurrenceId = intent.getStringExtra(EXTRA_OCCURRENCE_ID);
        if (alarmId < 0L || occurrenceId == null || occurrenceId.isEmpty()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (alarmId == activeAlarmId && occurrenceId.equals(activeOccurrenceId)) {
            return START_NOT_STICKY;
        }
        StoredAlarm current = AlarmApplication.from(this).alarmStore().findById(alarmId);
        if (!AlarmDeliveryPolicy.ownsClaim(current, occurrenceId)) {
            if (activeAlarmId < 0L) {
                stopSelf(startId);
            }
            return START_NOT_STICKY;
        }
        if (activeAlarmId >= 0L && activeAlarmId != alarmId) {
            // A second ring takes over audio, not ownership of the first alarm.
            // Leave the first notification actionable until its original timeout.
            stopForeground(STOP_FOREGROUND_DETACH);
        }
        releaseResources();
        activeAlarmId = alarmId;
        activeOccurrenceId = occurrenceId;
        long sessionToken = ++activeSessionToken;

        long trigger = intent.getLongExtra(AlarmTriggerReceiver.EXTRA_TRIGGER_AT_MS,
                System.currentTimeMillis());
        activeTriggerAtMs = trigger;
        try {
            ensureChannel(this);
            Notification notification = buildNotification(
                    this, CHANNEL_ID, current, occurrenceId, trigger, null);
            startForeground(
                    AlarmDeliveryPolicy.deterministicRequestCode(alarmId),
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } catch (RuntimeException rejection) {
            // Android 12+ may refuse a background foreground-service start. Degrade to
            // an audible high-priority notification instead of crashing silently.
            Log.e(TAG, "Foreground ringing service was rejected", rejection);
            AlarmTriggerReceiver.postFallbackNotification(this, current, occurrenceId, trigger);
            releaseResources();
            stopSelf();
            return START_NOT_STICKY;
        }
        acquireWakeLock();
        registerPowerButtonDismiss();
        AlarmApplication.from(this).audioGate().begin(alarmId, occurrenceId, trigger);
        int requestedCrescendo = intent.getIntExtra(EXTRA_CRESCENDO_SECONDS, current.crescendoSeconds);
        activeCrescendoPolicy = requestedCrescendo == CrescendoPolicy.USE_GLOBAL_DEFAULT
                ? SharedPreferencesAlarmScheduleStore.crescendoPolicy(this, current)
                : new CrescendoPolicy(requestedCrescendo, CrescendoPolicy.DEFAULT_SECONDS);
        activeTargetVolumePercent = AlarmAudioCrescendo.clampVolumePercent(
                intent.getIntExtra(EXTRA_TARGET_VOLUME_PERCENT, current.targetVolumePercent));
        String patternRaw = intent.getStringExtra(EXTRA_VIBRATION_PATTERN);
        activeVibrationPattern = patternRaw == null || patternRaw.isEmpty()
                ? HapticWaveformFactory.parsePattern(current.vibrationPattern)
                : HapticWaveformFactory.parsePattern(patternRaw);
        activeVibrationIntensity = HapticWaveformFactory.clampIntensityPercent(
                intent.getIntExtra(EXTRA_VIBRATION_INTENSITY, current.vibrationIntensity));
        audioRampStartElapsedMs = 0L;

        String ringtoneUri = intent.getStringExtra(EXTRA_RINGTONE_URI);
        if (AlarmRingtoneMode.shouldPlayAudio(ringtoneUri)) {
            startAudio(ringtoneUri, sessionToken);
        }
        if (intent.getBooleanExtra(EXTRA_VIBRATE_ENABLED, true)) {
            startVibration(false);
        }
        scheduleSafetyTimeout(sessionToken);
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        DirectBootStorage.alarmPreferences(this)
                .unregisterOnSharedPreferenceChangeListener(alarmChanges);
        mainHandler.removeCallbacks(checkClaim);
        releaseResources();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    static Notification buildNotification(Context context, String channelId,
            StoredAlarm alarm, String occurrence, long trigger, PendingIntent onFallbackDismiss) {
        return buildNotification(context, channelId, alarm, occurrence, trigger,
                onFallbackDismiss, false);
    }

    static Notification buildNotification(Context context, String channelId,
            StoredAlarm alarm, String occurrence, long trigger, PendingIntent onFallbackDismiss,
            boolean audioFailed) {
        Context localized = LocalizationManager.wrapContext(context);
        Intent presentation = createRingingActivityIntent(
                context, alarm.id, occurrence, trigger, false);
        PendingIntent fullScreen = PendingIntent.getActivity(context,
                AlarmDeliveryPolicy.deterministicRequestCode(alarm.id), presentation,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String contentText;
        if (audioFailed) {
            String fallbackCue = localized.getString(R.string.alarm_audio_fallback_hint);
            contentText = alarm.label.isEmpty()
                    ? fallbackCue : alarm.label + " · " + fallbackCue;
        } else {
            contentText = alarm.label.isEmpty()
                    ? localized.getString(R.string.alarm_ringing) : alarm.label;
        }

        Notification.Builder builder = new Notification.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(localized.getString(R.string.alarm_at_time,
                        RingCountdownFormatter.time(localized, trigger)))
                .setContentText(contentText)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setCategory(Notification.CATEGORY_ALARM)
                .setOngoing(true)
                .setContentIntent(fullScreen);
        boolean mathChallengeEnabled = isMathChallengeEnabled(context);
        if (onFallbackDismiss != null
                && RingingKeyPolicy.shouldBindFallbackDeleteToTimeout(mathChallengeEnabled)) {
            // The receiver removes a fallback only after it has finalized the claim.
            builder.setDeleteIntent(onFallbackDismiss);
        } else {
            builder.setTimeoutAfter(RingTimeoutPolicy.timeoutMs(context));
        }
        if (AlarmApplication.from(context).capabilityEvaluator().evaluate().fullScreenAvailable) {
            builder.setFullScreenIntent(fullScreen, true);
        }
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        SnoozePolicy policy = SharedPreferencesAlarmScheduleStore.snoozePolicy(context, alarm);
        if (policy.available()) {
            builder.addAction(commandAction(context, alarm.id, occurrence, ACTION_SNOOZE,
                    localized.getString(R.string.snooze_action, policy.minutes),
                    android.R.drawable.ic_lock_idle_alarm));
        }
        Notification.Action dismissAction;
        if (RingingKeyPolicy.resolveNotificationDismiss(mathChallengeEnabled)
                == RingingKeyPolicy.ActionOutcome.OPEN_CHALLENGE) {
            Intent challengeIntent = createRingingActivityIntent(
                    context, alarm.id, occurrence, trigger, true);
            PendingIntent challengePending = PendingIntent.getActivity(context,
                    AlarmDeliveryPolicy.deterministicRequestCode(alarm.id), challengeIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            dismissAction = new Notification.Action.Builder(
                    Icon.createWithResource(context, android.R.drawable.ic_menu_close_clear_cancel),
                    localized.getString(R.string.dismiss_alarm),
                    challengePending).build();
        } else {
            dismissAction = commandAction(context, alarm.id, occurrence, ACTION_DISMISS,
                    localized.getString(R.string.dismiss_alarm),
                    android.R.drawable.ic_menu_close_clear_cancel);
        }
        return builder.addAction(dismissAction).build();
    }

    static boolean isMathChallengeEnabled(Context context) {
        return DirectBootStorage.alarmPreferences(context).getBoolean(
                MathChallenge.KEY_ENABLED, MathChallenge.DEFAULT_ENABLED);
    }

    private boolean requiresChallengeForDismiss(Intent intent) {
        return !intent.getBooleanExtra(EXTRA_CHALLENGE_SOLVED, false)
                && RingingKeyPolicy.resolveDismissRequest(isMathChallengeEnabled(this))
                        == RingingKeyPolicy.ActionOutcome.OPEN_CHALLENGE;
    }

    private void openChallengeActivity(long alarmId, String occurrenceId, long triggerAtMs) {
        try {
            startActivity(createRingingActivityIntent(
                    this, alarmId, occurrenceId, triggerAtMs, true));
        } catch (RuntimeException failure) {
            Log.w(TAG, "Unable to open math challenge activity", failure);
        }
    }

    private static Intent createRingingActivityIntent(Context context, long alarmId,
            String occurrence, long trigger, boolean openChallenge) {
        Intent intent = new Intent(context, RingingActivity.class)
                .setAction(ACTION_START)
                .setData(new Uri.Builder().scheme("alarm")
                        .authority(openChallenge ? "challenge" : "show")
                        .appendPath(occurrence).build())
                .putExtra(EXTRA_ALARM_ID, alarmId)
                .putExtra(EXTRA_OCCURRENCE_ID, occurrence)
                .putExtra(AlarmTriggerReceiver.EXTRA_TRIGGER_AT_MS, trigger)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (openChallenge) {
            intent.putExtra(RingingActivity.EXTRA_OPEN_CHALLENGE, true);
        }
        return intent;
    }

    private static Notification.Action commandAction(Context context, long alarmId, String occurrence,
            String action, String label, int icon) {
        Intent intent = new Intent(context, AlarmRingingService.class)
                .setAction(action)
                .putExtra(EXTRA_ALARM_ID, alarmId)
                .putExtra(EXTRA_OCCURRENCE_ID, occurrence)
                .setData(new Uri.Builder().scheme("alarm").authority("command")
                        .appendPath(action).appendPath(occurrence).build());
        PendingIntent command = PendingIntent.getService(context,
                AlarmDeliveryPolicy.deterministicRequestCode(alarmId), intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(
                Icon.createWithResource(context, icon), label, command).build();
    }

    public static void ensureChannel(Context context) {
        Context localizedContext = LocalizationManager.wrapContext(context);
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                localizedContext.getString(R.string.alarm_notification_channel),
                NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription(
                localizedContext.getString(R.string.alarm_notification_channel_description));
        channel.enableVibration(true);
        channel.setSound(null, null);
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.createNotificationChannel(channel);
        }
    }

    private void acquireWakeLock() {
        PowerManager manager = getSystemService(PowerManager.class);
        if (manager != null) {
            wakeLock = manager.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK, "SmartAlarm:RingingService");
            wakeLock.acquire(RingTimeoutPolicy.timeoutMs(this));
        }
    }

    private static AudioAttributes alarmAudioAttributes() {
        return new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
    }

    private void requestAudioFocus() {
        abandonAudioFocus();
        AudioManager manager = getSystemService(AudioManager.class);
        if (manager == null) {
            return;
        }
        AudioFocusRequest request = new AudioFocusRequest.Builder(
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(alarmAudioAttributes())
                .setAcceptsDelayedFocusGain(false)
                .build();
        int result = manager.requestAudioFocus(request);
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            audioFocusRequest = request;
        } else {
            Log.w(TAG, "Audio focus not granted (" + result + "); continuing alarm playback");
        }
    }

    private void abandonAudioFocus() {
        if (audioFocusRequest == null) {
            return;
        }
        AudioManager manager = getSystemService(AudioManager.class);
        if (manager != null) {
            try {
                manager.abandonAudioFocusRequest(audioFocusRequest);
            } catch (RuntimeException ignored) {
                // Best-effort cleanup during teardown.
            }
        }
        audioFocusRequest = null;
    }

    private void startAudio(String ringtoneUri, long sessionToken) {
        if (AlarmRingtoneMode.isSilent(ringtoneUri)) {
            return;
        }
        audioFallbackAttempted = false;
        requestAudioFocus();
        Uri primary = ringtoneUri == null || ringtoneUri.isEmpty()
                ? Settings.System.DEFAULT_ALARM_ALERT_URI : Uri.parse(ringtoneUri);
        if (!prepareAudio(primary, sessionToken) && !tryDefaultAudio(primary, sessionToken)) {
            handleAudioFailure();
        }
    }

    private boolean tryDefaultAudio(Uri failedUri, long sessionToken) {
        Uri fallback = Settings.System.DEFAULT_ALARM_ALERT_URI;
        if (audioFallbackAttempted || fallback == null || fallback.equals(failedUri)) {
            return false;
        }
        audioFallbackAttempted = true;
        Log.w(TAG, "Falling back to the system alarm sound");
        return prepareAudio(fallback, sessionToken);
    }

    private boolean prepareAudio(Uri uri, long sessionToken) {
        if (uri == null) {
            return false;
        }
        try {
            mediaPlayer = new MediaPlayer();
            mediaPlayer.setAudioAttributes(alarmAudioAttributes());
            mediaPlayer.setDataSource(this, uri);
            mediaPlayer.setLooping(true);
            mediaPlayer.setOnPreparedListener(player -> {
                if (player != mediaPlayer || sessionToken != activeSessionToken || activeAlarmId < 0L) {
                    return;
                }
                try {
                    audioRampStartElapsedMs = SystemClock.elapsedRealtime();
                    float initialVolume = activeCrescendoPolicy.volumeAtElapsedMs(
                            0L, activeTargetVolumePercent);
                    player.setVolume(initialVolume, initialVolume);
                    player.start();
                    scheduleVolumeRampIfNeeded(sessionToken);
                } catch (IllegalStateException failure) {
                    Log.e(TAG, "Unable to start prepared alarm audio", failure);
                    releasePlayer();
                    if (!tryDefaultAudio(uri, sessionToken)) {
                        handleAudioFailure();
                    }
                }
            });
            mediaPlayer.setOnErrorListener((player, what, extra) -> {
                if (player != mediaPlayer || sessionToken != activeSessionToken || activeAlarmId < 0L) {
                    return true;
                }
                Log.e(TAG, "MediaPlayer error " + what + "/" + extra);
                releasePlayer();
                if (!tryDefaultAudio(uri, sessionToken)) {
                    handleAudioFailure();
                }
                return true;
            });
            mediaPlayer.prepareAsync();
            return true;
        } catch (Exception failure) {
            Log.e(TAG, "Unable to prepare alarm audio: " + failure.getClass().getSimpleName());
            releasePlayer();
            return false;
        }
    }

    private void scheduleVolumeRampIfNeeded(long sessionToken) {
        cancelVolumeRamp();
        if (!activeCrescendoPolicy.enabled()) {
            return;
        }
        long durationMs = activeCrescendoPolicy.effectiveDurationMs();
        long currentElapsedMs = Math.max(0L, SystemClock.elapsedRealtime() - audioRampStartElapsedMs);
        if (currentElapsedMs >= durationMs) {
            return;
        }
        volumeRampAction = new Runnable() {
            @Override
            public void run() {
                if (sessionToken != activeSessionToken || mediaPlayer == null || activeAlarmId < 0L) {
                    return;
                }
                long elapsedMs = Math.max(
                        0L, SystemClock.elapsedRealtime() - audioRampStartElapsedMs);
                float volume = activeCrescendoPolicy.volumeAtElapsedMs(
                        elapsedMs, activeTargetVolumePercent);
                try {
                    mediaPlayer.setVolume(volume, volume);
                } catch (IllegalStateException ignored) {
                    return;
                }
                if (elapsedMs < durationMs) {
                    mainHandler.postDelayed(this, CrescendoPolicy.RAMP_INTERVAL_MS);
                } else {
                    volumeRampAction = null;
                }
            }
        };
        mainHandler.postDelayed(volumeRampAction, CrescendoPolicy.RAMP_INTERVAL_MS);
    }

    private void cancelVolumeRamp() {
        if (volumeRampAction != null) {
            mainHandler.removeCallbacks(volumeRampAction);
            volumeRampAction = null;
        }
    }

    private void handleAudioFailure() {
        if (activeAlarmId < 0L) {
            return;
        }
        Log.e(TAG, "Unable to play any alarm sound for the active occurrence");
        if (vibrator == null) {
            startVibration(true);
        }
        AlarmApplication application = AlarmApplication.from(this);
        application.audioGate().markAudioFailed(activeAlarmId, activeOccurrenceId);
        StoredAlarm current = application.alarmStore().findById(activeAlarmId);
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (current != null && manager != null) {
            try {
                Notification updated = buildNotification(this, CHANNEL_ID, current,
                        activeOccurrenceId, activeTriggerAtMs, null, true);
                manager.notify(AlarmDeliveryPolicy.deterministicRequestCode(activeAlarmId), updated);
            } catch (RuntimeException failure) {
                Log.w(TAG, "Unable to update notification with audio fallback cue", failure);
            }
        }
    }

    private void releasePlayer() {
        cancelVolumeRamp();
        audioRampStartElapsedMs = 0L;
        if (mediaPlayer != null) {
            try {
                mediaPlayer.release();
            } catch (RuntimeException ignored) {
                // Release is best-effort during error recovery.
            }
            mediaPlayer = null;
        }
    }

    private void startVibration(boolean forceFallback) {
        if (vibrator != null) {
            return;
        }
        int effectiveIntensity = activeVibrationIntensity;
        if (effectiveIntensity <= 0) {
            if (!forceFallback) {
                return;
            }
            effectiveIntensity = HapticWaveformFactory.DEFAULT_VIBRATION_INTENSITY;
        }
        Vibrator candidate = getSystemService(Vibrator.class);
        if (candidate != null && candidate.hasVibrator()) {
            vibrator = candidate;
            HapticWaveform waveform = HapticWaveformFactory.createWaveform(
                    activeVibrationPattern, effectiveIntensity);
            VibrationEffect effect = candidate.hasAmplitudeControl()
                    ? VibrationEffect.createWaveform(
                            waveform.timingsMs(), waveform.amplitudes(), waveform.repeatIndex)
                    : VibrationEffect.createWaveform(waveform.timingsMs(), waveform.repeatIndex);
            vibrator.vibrate(effect);
        }
    }

    private boolean isActiveCommand(Intent intent) {
        return AlarmDeliveryPolicy.targetsActiveRing(activeAlarmId, activeOccurrenceId,
                intent.getLongExtra(EXTRA_ALARM_ID, -1L), intent.getStringExtra(EXTRA_OCCURRENCE_ID));
    }

    private boolean scheduleSnooze(long alarmId, String occurrenceId) {
        if (!trySnooze(alarmId, occurrenceId)) {
            Toast.makeText(LocalizationManager.wrapContext(this),
                    R.string.snooze_failure, Toast.LENGTH_LONG).show();
            return false;
        }
        return true;
    }

    private boolean trySnooze(long alarmId, String occurrenceId) {
        AlarmApplication application = AlarmApplication.from(this);
        if (!(application.alarmStore() instanceof SharedPreferencesAlarmScheduleStore)) {
            Log.e(TAG, "Alarm store does not support an atomic snooze transition");
            return false;
        }
        SharedPreferencesAlarmScheduleStore store =
                (SharedPreferencesAlarmScheduleStore) application.alarmStore();
        StoredAlarm claimed = store.findById(alarmId);
        if (!AlarmDeliveryPolicy.ownsClaim(claimed, occurrenceId)) {
            return false;
        }
        StoredAlarm snoozed = store.createSnoozedOccurrence(
                alarmId, occurrenceId, System.currentTimeMillis());
        if (snoozed == null) {
            Log.i(TAG, "Snooze rejected for alarm " + alarmId);
            return false;
        }
        Registration registration = AlarmDeliveryPolicy.registerSnooze(
                store,
                application.registrationGateway(),
                application.reconciler(),
                claimed,
                snoozed,
                System.currentTimeMillis());
        if (!registration.isRegistered()) {
            Log.e(TAG, "Failed to register snooze for alarm " + alarmId
                    + ": " + registration.failureMessage);
            return false;
        }
        AlarmTriggerReceiver.cancelClaimTimeout(this, alarmId, occurrenceId);
        Context localized = LocalizationManager.wrapContext(this);
        Toast.makeText(localized, localized.getString(R.string.snooze_success,
                RingCountdownFormatter.time(localized, snoozed.nextTriggerAtMs)), Toast.LENGTH_SHORT).show();
        return true;
    }

    private void completeActiveOccurrence(long alarmId, String occurrenceId) {
        AlarmApplication application = AlarmApplication.from(this);
        boolean deleteExpired = ExpiredAlarmPolicy.shouldDeleteExpired(this);
        if (application.alarmStore() instanceof SharedPreferencesAlarmScheduleStore) {
            ((SharedPreferencesAlarmScheduleStore) application.alarmStore())
                    .completeRingingOccurrence(alarmId, occurrenceId, deleteExpired);
        } else {
            StoredAlarm alarm = application.alarmStore().findById(alarmId);
            if (!AlarmDeliveryPolicy.ownsClaim(alarm, occurrenceId)) {
                return;
            }
            if (alarm.quickNap || (deleteExpired && alarm.repeatMode == 0)) {
                application.alarmStore().applyAlarmIfUnchanged(alarm, null, true);
            } else if (alarm.repeatMode == 0) {
                application.alarmStore().applyAlarmIfUnchanged(alarm, alarm.withEnabled(false), false);
            }
        }
        AlarmTriggerReceiver.cancelClaimTimeout(this, alarmId, occurrenceId);
        StoredAlarm remaining;
        synchronized (AlarmScheduleReconciler.gatewayLockFor(alarmId)) {
            remaining = application.alarmStore().findById(alarmId);
            if (remaining == null || !remaining.enabled) {
                application.registrationGateway().cancel(alarmId);
                application.registrationGateway().cancelAdvanceNotification(alarmId);
                if (application.reconciler() != null) {
                    application.reconciler().clearVerifiedRegistration(alarmId);
                }
            }
        }
        if (remaining == null) {
            application.ringtoneUriPermissionManager()
                    .pruneUnreferencedPermissions(application.alarmStore().loadAll());
        }
    }

    /**
     * Honors snooze/dismiss for an occurrence that was already claimed but whose ringing
     * session is no longer running (reclaimed process or rejected foreground handoff).
     */
    private boolean handleClaimedOccurrenceCommand(Intent intent) {
        long alarmId = intent.getLongExtra(EXTRA_ALARM_ID, -1L);
        String occurrenceId = intent.getStringExtra(EXTRA_OCCURRENCE_ID);
        if (alarmId < 0L || occurrenceId == null || occurrenceId.isEmpty()) {
            return false;
        }
        StoredAlarm alarm = AlarmApplication.from(this).alarmStore().findById(alarmId);
        if (!AlarmDeliveryPolicy.ownsClaim(alarm, occurrenceId)) {
            return false;
        }
        if (ACTION_SNOOZE.equals(intent.getAction())) {
            if (!scheduleSnooze(alarmId, occurrenceId)) {
                return false;
            }
        } else if (ACTION_DISMISS.equals(intent.getAction()) && requiresChallengeForDismiss(intent)) {
            openChallengeActivity(alarmId, occurrenceId,
                    alarm.nextTriggerAtMs > 0L ? alarm.nextTriggerAtMs : System.currentTimeMillis());
            return false;
        } else {
            completeActiveOccurrence(alarmId, occurrenceId);
        }
        cancelRingingNotification(alarmId);
        return true;
    }

    private void cancelRingingNotification(long alarmId) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.cancel(AlarmDeliveryPolicy.deterministicRequestCode(alarmId));
        }
    }

    private void scheduleSafetyTimeout(long sessionToken) {
        timeoutAction = () -> {
            if (sessionToken != activeSessionToken || activeAlarmId < 0L) {
                return;
            }
            completeActiveOccurrence(activeAlarmId, activeOccurrenceId);
            stopSelf();
        };
        mainHandler.postDelayed(timeoutAction, RingTimeoutPolicy.timeoutMs(this));
    }

    private void releaseResources() {
        unregisterPowerButtonDismiss();
        cancelVolumeRamp();
        audioRampStartElapsedMs = 0L;
        if (timeoutAction != null) {
            mainHandler.removeCallbacks(timeoutAction);
            timeoutAction = null;
        }
        if (mediaPlayer != null) {
            try {
                if (mediaPlayer.isPlaying()) {
                    mediaPlayer.stop();
                }
            } catch (RuntimeException ignored) {
                // An asynchronous prepare may still be in flight; release remains authoritative.
            }
            mediaPlayer.release();
            mediaPlayer = null;
        }
        abandonAudioFocus();
        if (vibrator != null) {
            vibrator.cancel();
            vibrator = null;
        }
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        wakeLock = null;
        AlarmApplication.from(this).audioGate().end(activeAlarmId, activeOccurrenceId);
        activeAlarmId = -1L;
        activeOccurrenceId = "";
        activeTriggerAtMs = 0L;
        activeSessionToken++;
    }

    /**
     * Dismissing with the power button is observed through ACTION_SCREEN_OFF: the
     * platform consumes KEYCODE_POWER before it reaches application windows, so the
     * screen-off broadcast is the only reliable signal available to a normal app.
     */
    private void registerPowerButtonDismiss() {
        SharedPreferences preferences = DirectBootStorage.alarmPreferences(this);
        if (!preferences.getBoolean(
                SettingsActivity.KEY_POWER_DISMISS, SettingsActivity.DEFAULT_POWER_DISMISS)) {
            return;
        }
        if (powerButtonReceiver != null) {
            return;
        }
        powerButtonReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (!Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                    return;
                }
                long alarmId = activeAlarmId;
                if (alarmId < 0L) {
                    return;
                }
                if (!RingingActivity.isOnScreenOrRecentlyShown(
                        activeOccurrenceId, RINGING_SCREEN_GRACE_MS)) {
                    // The ringing screen was not on top (for example the display just
                    // timed out); keep ringing instead of dismissing silently.
                    Log.i(TAG, "Ignoring screen-off without a visible ringing screen");
                    return;
                }
                RingingKeyPolicy.ActionOutcome outcome = RingingKeyPolicy.resolvePowerKey(
                        true, isMathChallengeEnabled(AlarmRingingService.this));
                if (outcome == RingingKeyPolicy.ActionOutcome.OPEN_CHALLENGE) {
                    Log.i(TAG, "Power button pressed with math challenge active; opening challenge for alarm "
                            + alarmId);
                    openChallengeActivity(alarmId, activeOccurrenceId, activeTriggerAtMs);
                    return;
                }
                Log.i(TAG, "Power button pressed; dismissing alarm " + alarmId);
                completeActiveOccurrence(alarmId, activeOccurrenceId);
                stopSelf();
            }
        };
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(powerButtonReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(powerButtonReceiver, filter);
        }
    }

    private void unregisterPowerButtonDismiss() {
        if (powerButtonReceiver != null) {
            try {
                unregisterReceiver(powerButtonReceiver);
            } catch (IllegalArgumentException ignored) {
                // Already unregistered by the framework.
            }
            powerButtonReceiver = null;
        }
    }
}
