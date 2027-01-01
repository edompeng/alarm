package com.edom.alarm.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.SystemClock;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.widget.TextView;
import com.edom.alarm.R;
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.core.challenge.RingingKeyPolicy;
import com.edom.alarm.core.scheduler.AlarmAudioGate;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import com.edom.alarm.core.scheduler.AlarmRingingService;
import com.edom.alarm.core.scheduler.AlarmDeliveryPolicy;
import com.edom.alarm.core.scheduler.AlarmTriggerReceiver;
import com.edom.alarm.core.scheduler.DirectBootStorage;
import com.edom.alarm.core.scheduler.SharedPreferencesAlarmScheduleStore;
import com.edom.alarm.core.scheduler.SnoozePolicy;

/** Lockscreen presentation and user-command surface for the active ringing service. */
public final class RingingActivity extends Activity {
    private long alarmId;
    private String occurrenceId;
    private boolean canSnooze;
    private boolean commandPending;
    private RingingSwipeBar swipeBar;
    private TextView statusBanner;
    private final Runnable audioStateChanged = this::renderAlarmDetails;
    private final SharedPreferences.OnSharedPreferenceChangeListener alarmChanges = (prefs, key) -> {
        if (SharedPreferencesAlarmScheduleStore.ALARMS_KEY.equals(key)) {
            // A failed registration may restore the original claim in the same event.
            getWindow().getDecorView().post(this::renderAlarmDetails);
        }
    };

    private static volatile boolean sVisible;
    private static volatile String sVisibleOccurrence;
    private static volatile long sHiddenAtMs;

    /**
     * True while this screen is on top, or was on top within {@code windowMs}. The
     * ringing service uses this to tell a real power-button press apart from an
     * unrelated display timeout before dismissing the alarm.
     */
    public static boolean isOnScreenOrRecentlyShown(String occurrence, long windowMs) {
        if (!occurrence.equals(sVisibleOccurrence)) {
            return false;
        }
        if (sVisible) {
            return true;
        }
        long hiddenAt = sHiddenAtMs;
        return hiddenAt > 0L && SystemClock.elapsedRealtime() - hiddenAt <= windowMs;
    }

    /** A user can always reach the live controls even if notifications are blocked. */
    static void openCurrent(Activity host) {
        AlarmAudioGate.Ring ring = AlarmApplication.from(host).audioGate().currentRing();
        if (ring == null) return;
        host.startActivity(new Intent(host, RingingActivity.class)
                .setAction(AlarmRingingService.ACTION_START)
                .putExtra(AlarmRingingService.EXTRA_ALARM_ID, ring.alarmId)
                .putExtra(AlarmRingingService.EXTRA_OCCURRENCE_ID, ring.occurrenceId)
                .putExtra(AlarmTriggerReceiver.EXTRA_TRIGGER_AT_MS, ring.triggerAtMs));
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LocalizationManager.wrapContext(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setVolumeControlStream(AudioManager.STREAM_ALARM);
        setShowWhenLocked(true);
        setTurnScreenOn(true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(0xff0a2025);
        getWindow().setNavigationBarColor(0xff0a2025);
        if (!bindRingingIntent(getIntent())) {
            finish();
            return;
        }

        setContentView(R.layout.activity_ringing);
        android.view.WindowInsetsController bars = getWindow().getInsetsController();
        if (bars != null) {
            bars.setSystemBarsAppearance(0,
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        }
        swipeBar = findViewById(R.id.ringing_swipe_bar);
        statusBanner = findViewById(R.id.tv_status_banner);
        swipeBar.setOnSwipeActionListener(new RingingSwipeBar.OnSwipeActionListener() {
            @Override
            public void onSnooze() {
                if (canSnooze) {
                    sendCommand(AlarmRingingService.ACTION_SNOOZE);
                }
            }

            @Override
            public void onDismiss() {
                sendCommand(AlarmRingingService.ACTION_DISMISS);
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        setCommandPending(false);
        AccessibilityFeedback.clearBanner(statusBanner);
        // A second alarm can reuse this singleInstance activity; re-bind so the
        // dismiss/snooze commands always carry the active occurrence.
        if (!bindRingingIntent(intent)) {
            finish();
            return;
        }
        sVisibleOccurrence = occurrenceId;
        renderAlarmDetails();
    }

    @Override
    protected void onStart() {
        super.onStart();
        DirectBootStorage.alarmPreferences(this)
                .registerOnSharedPreferenceChangeListener(alarmChanges);
        AlarmApplication.from(this).audioGate().observe(audioStateChanged);
    }

    @Override
    protected void onStop() {
        AlarmApplication.from(this).audioGate().remove(audioStateChanged);
        DirectBootStorage.alarmPreferences(this)
                .unregisterOnSharedPreferenceChangeListener(alarmChanges);
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        sVisibleOccurrence = occurrenceId;
        sVisible = true;
    }

    @Override
    protected void onPause() {
        sVisible = false;
        sHiddenAtMs = SystemClock.elapsedRealtime();
        super.onPause();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            SharedPreferences prefs = DirectBootStorage.alarmPreferences(this);
            RingingKeyPolicy.VolumeAction volumeAction = readVolumeKeyAction(prefs);
            RingingKeyPolicy.ActionOutcome outcome = RingingKeyPolicy.resolveVolumeKey(
                    volumeAction, canSnooze, isMathChallengeEnabled(prefs));
            if (!RingingKeyPolicy.shouldConsumeVolumeKey(outcome)) {
                return super.onKeyDown(keyCode, event);
            }
            if (event.getRepeatCount() == 0) {
                if (outcome == RingingKeyPolicy.ActionOutcome.SNOOZE) {
                    sendCommand(AlarmRingingService.ACTION_SNOOZE);
                } else if (outcome == RingingKeyPolicy.ActionOutcome.DISMISS_DIRECT) {
                    sendCommand(AlarmRingingService.ACTION_DISMISS);
                }
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private boolean bindRingingIntent(Intent intent) {
        alarmId = intent == null ? -1L
                : intent.getLongExtra(AlarmRingingService.EXTRA_ALARM_ID, -1L);
        occurrenceId = intent == null
                ? null : intent.getStringExtra(AlarmRingingService.EXTRA_OCCURRENCE_ID);
        return alarmId >= 0L && occurrenceId != null && !occurrenceId.isEmpty();
    }

    private void renderAlarmDetails() {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        StoredAlarm alarm = AlarmApplication.from(this).alarmStore().findById(alarmId);
        if (!AlarmDeliveryPolicy.ownsClaim(alarm, occurrenceId)) {
            finish();
            return;
        }
        long trigger = getIntent().getLongExtra(AlarmTriggerReceiver.EXTRA_TRIGGER_AT_MS,
                System.currentTimeMillis());
        ((TextView) findViewById(R.id.tv_ring_time)).setText(RingCountdownFormatter.time(this, trigger));
        ((TextView) findViewById(R.id.tv_ring_label)).setText(
                AlarmUiFormatter.resolveDisplayLabel(
                        alarm.label, getString(R.string.default_alarm_label)));

        SnoozePolicy policy = SharedPreferencesAlarmScheduleStore.snoozePolicy(this, alarm);
        canSnooze = policy.available();
        if (swipeBar != null) {
            swipeBar.setSnoozeEnabled(canSnooze);
            swipeBar.setSnoozeLabel(getString(R.string.snooze_action, policy.minutes));
            swipeBar.setDismissLabel(getString(R.string.dismiss_alarm));
        }
        ((TextView) findViewById(R.id.tv_ring_swipe_hint)).setText(
                canSnooze ? R.string.ring_swipe_hint_both : R.string.ring_swipe_hint_dismiss_only);
        SharedPreferences prefs = DirectBootStorage.alarmPreferences(this);
        RingingKeyPolicy.VolumeAction volumeAction = readVolumeKeyAction(prefs);
        String hint = "";
        if (AlarmApplication.from(this).audioGate().isAudioFailed(alarmId, occurrenceId)) {
            hint = getString(R.string.alarm_audio_fallback_hint);
        }
        if (!canSnooze && policy.limit > 0) {
            hint = appendHintLine(hint, getString(R.string.snooze_exhausted));
        }
        if (volumeAction == RingingKeyPolicy.VolumeAction.SNOOZE && canSnooze) {
            hint = appendHintLine(hint, getString(R.string.volume_snooze));
        } else if (volumeAction == RingingKeyPolicy.VolumeAction.DISMISS) {
            hint = appendHintLine(hint, getString(R.string.volume_dismiss));
        } else if (volumeAction == RingingKeyPolicy.VolumeAction.VOLUME) {
            hint = appendHintLine(hint, getString(R.string.volume_control_hint));
        }
        if (prefs.getBoolean(SettingsActivity.KEY_POWER_DISMISS, SettingsActivity.DEFAULT_POWER_DISMISS)) {
            hint = appendHintLine(hint, getString(R.string.dismiss_power_hint));
        }
        ((TextView) findViewById(R.id.tv_ring_hint)).setText(hint);
    }

    private static RingingKeyPolicy.VolumeAction readVolumeKeyAction(SharedPreferences prefs) {
        try {
            return RingingKeyPolicy.VolumeAction.fromPreference(prefs.getString(
                    SettingsActivity.KEY_VOLUME_KEY_ACTION,
                    SettingsActivity.DEFAULT_VOLUME_KEY_ACTION));
        } catch (ClassCastException ignored) {
            return RingingKeyPolicy.VolumeAction.SNOOZE;
        }
    }

    private static boolean isMathChallengeEnabled(SharedPreferences prefs) {
        try {
            return prefs.getBoolean(
                    RingingKeyPolicy.KEY_MATH_CHALLENGE_ENABLED,
                    RingingKeyPolicy.DEFAULT_MATH_CHALLENGE_ENABLED);
        } catch (ClassCastException ignored) {
            return RingingKeyPolicy.DEFAULT_MATH_CHALLENGE_ENABLED;
        }
    }

    private static String appendHintLine(String existing, String line) {
        if (line == null || line.isEmpty()) {
            return existing;
        }
        return existing.isEmpty() ? line : existing + "\n" + line;
    }

    private void setCommandPending(boolean pending) {
        commandPending = pending;
        if (swipeBar != null) {
            swipeBar.setLocked(pending);
            swipeBar.setAlpha(pending ? 0.5f : 1.0f);
            if (!pending) {
                swipeBar.resetPosition();
            }
        }
    }

    private void sendCommand(String action) {
        if (commandPending) {
            return;
        }
        setCommandPending(true);
        Intent command = new Intent(this, AlarmRingingService.class)
                .setAction(action)
                .putExtra(AlarmRingingService.EXTRA_ALARM_ID, alarmId)
                .putExtra(AlarmRingingService.EXTRA_OCCURRENCE_ID, occurrenceId);
        try {
            // The claim listener closes this screen only after the command succeeds.
            AccessibilityFeedback.clearBanner(statusBanner);
            startService(command);
            String submitted = occurrenceId;
            getWindow().getDecorView().postDelayed(() -> {
                if (!isFinishing() && !isDestroyed() && submitted.equals(occurrenceId)) {
                    setCommandPending(false);
                    renderAlarmDetails();
                }
            }, 1_000L);
        } catch (IllegalStateException failure) {
            setCommandPending(false);
            AccessibilityFeedback.showBannerError(statusBanner, R.string.ring_command_retry);
        }
    }
}
