package com.edom.alarm.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.R;
import com.edom.alarm.core.challenge.MathChallenge;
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
    public static final String EXTRA_OPEN_CHALLENGE = "extra_open_challenge";

    private static final String STATE_CHALLENGE_VISIBLE = "state_challenge_visible";
    private static final String STATE_CHALLENGE_QUESTION = "state_challenge_question";
    private static final String STATE_CHALLENGE_ANSWER = "state_challenge_answer";
    private static final String STATE_CHALLENGE_DIFFICULTY = "state_challenge_difficulty";
    private static final String STATE_CHALLENGE_INPUT = "state_challenge_input";

    private long alarmId;
    private String occurrenceId;
    private boolean canSnooze;
    private boolean commandPending;
    private boolean challengeVisible;
    private MathChallenge.Problem activeProblem;
    private RingingSwipeBar swipeBar;
    private TextView statusBanner;
    private TextView tvSwipeHint;
    private View challengeContainer;
    private TextView tvMathQuestion;
    private EditText etMathAnswer;
    private TextView tvMathError;
    private Button btnMathSubmit;
    private Button btnMathSnooze;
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
        tvSwipeHint = findViewById(R.id.tv_ring_swipe_hint);
        challengeContainer = findViewById(R.id.layout_math_challenge);
        tvMathQuestion = findViewById(R.id.tv_math_question);
        etMathAnswer = findViewById(R.id.et_math_answer);
        tvMathError = findViewById(R.id.tv_math_error);
        btnMathSubmit = findViewById(R.id.btn_math_submit);
        btnMathSnooze = findViewById(R.id.btn_math_snooze);
        swipeBar.setOnSwipeActionListener(new RingingSwipeBar.OnSwipeActionListener() {
            @Override
            public void onSnooze() {
                if (canSnooze) {
                    sendCommand(AlarmRingingService.ACTION_SNOOZE, false);
                }
            }

            @Override
            public void onDismiss() {
                handleDismissRequest();
            }
        });
        btnMathSubmit.setOnClickListener(v -> submitMathAnswer());
        btnMathSnooze.setOnClickListener(v -> {
            if (canSnooze) {
                hideSoftKeyboard();
                sendCommand(AlarmRingingService.ACTION_SNOOZE, false);
            }
        });
        etMathAnswer.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                            && event.getAction() == KeyEvent.ACTION_UP)) {
                submitMathAnswer();
                return true;
            }
            return false;
        });

        if (savedInstanceState != null && savedInstanceState.getBoolean(STATE_CHALLENGE_VISIBLE, false)) {
            String savedQuestion = savedInstanceState.getString(STATE_CHALLENGE_QUESTION);
            if (savedQuestion != null && !savedQuestion.isEmpty()) {
                activeProblem = new MathChallenge.Problem(
                        savedQuestion,
                        savedInstanceState.getInt(STATE_CHALLENGE_ANSWER, 0),
                        savedInstanceState.getInt(STATE_CHALLENGE_DIFFICULTY, MathChallenge.DEFAULT_DIFFICULTY));
            }
            showMathChallenge(false);
            etMathAnswer.setText(savedInstanceState.getString(STATE_CHALLENGE_INPUT, ""));
        } else if (getIntent() != null && getIntent().getBooleanExtra(EXTRA_OPEN_CHALLENGE, false)) {
            handleDismissRequest();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(STATE_CHALLENGE_VISIBLE, challengeVisible);
        if (activeProblem != null) {
            outState.putString(STATE_CHALLENGE_QUESTION, activeProblem.question);
            outState.putInt(STATE_CHALLENGE_ANSWER, activeProblem.answer);
            outState.putInt(STATE_CHALLENGE_DIFFICULTY, activeProblem.difficulty);
        }
        if (etMathAnswer != null) {
            outState.putString(STATE_CHALLENGE_INPUT, etMathAnswer.getText().toString());
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String previousOccurrence = occurrenceId;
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
        if (!occurrenceId.equals(previousOccurrence)) {
            resetMathChallenge();
        }
        renderAlarmDetails();
        if (intent != null && intent.getBooleanExtra(EXTRA_OPEN_CHALLENGE, false)) {
            handleDismissRequest();
        }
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
                    hideSoftKeyboard();
                    sendCommand(AlarmRingingService.ACTION_SNOOZE, false);
                } else if (outcome == RingingKeyPolicy.ActionOutcome.DISMISS_DIRECT) {
                    sendCommand(AlarmRingingService.ACTION_DISMISS, false);
                } else if (outcome == RingingKeyPolicy.ActionOutcome.OPEN_CHALLENGE) {
                    showMathChallenge(true);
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
        String snoozeLabel = getString(R.string.snooze_action, policy.minutes);
        if (swipeBar != null) {
            swipeBar.setSnoozeEnabled(canSnooze);
            swipeBar.setSnoozeLabel(snoozeLabel);
            swipeBar.setDismissLabel(getString(R.string.dismiss_alarm));
        }
        if (btnMathSnooze != null) {
            btnMathSnooze.setVisibility(canSnooze ? View.VISIBLE : View.GONE);
            btnMathSnooze.setText(snoozeLabel);
        }
        if (tvSwipeHint != null) {
            tvSwipeHint.setText(
                    canSnooze ? R.string.ring_swipe_hint_both : R.string.ring_swipe_hint_dismiss_only);
        }

        SharedPreferences prefs = DirectBootStorage.alarmPreferences(this);
        boolean mathChallengeEnabled = isMathChallengeEnabled(prefs);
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
            hint = appendHintLine(hint, getString(mathChallengeEnabled
                    ? R.string.volume_dismiss_challenge : R.string.volume_dismiss));
        } else if (volumeAction == RingingKeyPolicy.VolumeAction.VOLUME) {
            hint = appendHintLine(hint, getString(R.string.volume_control_hint));
        }
        if (prefs.getBoolean(SettingsActivity.KEY_POWER_DISMISS, SettingsActivity.DEFAULT_POWER_DISMISS)) {
            hint = appendHintLine(hint, getString(mathChallengeEnabled
                    ? R.string.dismiss_power_challenge_hint : R.string.dismiss_power_hint));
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
                    SettingsActivity.KEY_MATH_CHALLENGE_ENABLED,
                    SettingsActivity.DEFAULT_MATH_CHALLENGE_ENABLED);
        } catch (ClassCastException ignored) {
            return SettingsActivity.DEFAULT_MATH_CHALLENGE_ENABLED;
        }
    }

    private static String appendHintLine(String existing, String line) {
        if (line == null || line.isEmpty()) {
            return existing;
        }
        return existing.isEmpty() ? line : existing + "\n" + line;
    }

    private boolean isMathChallengeEnabled() {
        return isMathChallengeEnabled(DirectBootStorage.alarmPreferences(this));
    }

    private void handleDismissRequest() {
        RingingKeyPolicy.ActionOutcome outcome =
                RingingKeyPolicy.resolveDismissRequest(isMathChallengeEnabled());
        if (outcome == RingingKeyPolicy.ActionOutcome.OPEN_CHALLENGE) {
            showMathChallenge(true);
        } else {
            sendCommand(AlarmRingingService.ACTION_DISMISS, false);
        }
    }

    private void showMathChallenge(boolean focusInput) {
        if (challengeContainer == null) {
            return;
        }
        if (activeProblem == null) {
            int difficulty = DirectBootStorage.alarmPreferences(this).getInt(
                    SettingsActivity.KEY_MATH_CHALLENGE_DIFFICULTY,
                    SettingsActivity.DEFAULT_MATH_CHALLENGE_DIFFICULTY);
            activeProblem = MathChallenge.generateProblem(difficulty);
        }
        challengeVisible = true;
        if (swipeBar != null) {
            swipeBar.resetPosition();
            swipeBar.setVisibility(View.GONE);
        }
        if (tvSwipeHint != null) {
            tvSwipeHint.setVisibility(View.GONE);
        }
        tvMathQuestion.setText(activeProblem.question);
        clearMathError();
        challengeContainer.setVisibility(View.VISIBLE);
        if (focusInput && etMathAnswer != null) {
            etMathAnswer.requestFocus();
            etMathAnswer.post(() -> {
                InputMethodManager imm = getSystemService(InputMethodManager.class);
                if (imm != null) {
                    imm.showSoftInput(etMathAnswer, InputMethodManager.SHOW_IMPLICIT);
                }
            });
        }
    }

    private void resetMathChallenge() {
        challengeVisible = false;
        activeProblem = null;
        if (challengeContainer != null) {
            challengeContainer.setVisibility(View.GONE);
        }
        if (etMathAnswer != null) {
            etMathAnswer.setText("");
        }
        clearMathError();
        if (swipeBar != null) {
            swipeBar.setVisibility(View.VISIBLE);
            swipeBar.resetPosition();
        }
        if (tvSwipeHint != null) {
            tvSwipeHint.setVisibility(View.VISIBLE);
        }
    }

    private void clearMathError() {
        if (tvMathError == null) {
            return;
        }
        tvMathError.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_NONE);
        tvMathError.setText("");
        tvMathError.setVisibility(View.GONE);
    }

    private void submitMathAnswer() {
        if (commandPending || activeProblem == null || etMathAnswer == null) {
            return;
        }
        String input = etMathAnswer.getText().toString();
        if (MathChallenge.verify(activeProblem, input)) {
            clearMathError();
            hideSoftKeyboard();
            sendCommand(AlarmRingingService.ACTION_DISMISS, true);
        } else {
            String message = getString(R.string.math_challenge_wrong);
            tvMathError.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
            if (tvMathError.getVisibility() == View.VISIBLE
                    && message.contentEquals(tvMathError.getText())) {
                tvMathError.setText("");
            }
            tvMathError.setText(message);
            tvMathError.setVisibility(View.VISIBLE);
            etMathAnswer.setText("");
            AccessibilityFeedback.focusForValidationError(etMathAnswer);
        }
    }

    private void hideSoftKeyboard() {
        if (etMathAnswer == null) {
            return;
        }
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) {
            imm.hideSoftInputFromWindow(etMathAnswer.getWindowToken(), 0);
        }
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
        if (btnMathSubmit != null) {
            btnMathSubmit.setEnabled(!pending);
            btnMathSubmit.setAlpha(pending ? 0.5f : 1.0f);
        }
        if (btnMathSnooze != null) {
            btnMathSnooze.setEnabled(!pending);
            btnMathSnooze.setAlpha(pending ? 0.5f : 1.0f);
        }
        if (etMathAnswer != null) {
            etMathAnswer.setEnabled(!pending);
        }
    }

    private void sendCommand(String action, boolean challengeSolved) {
        if (commandPending) {
            return;
        }
        setCommandPending(true);
        Intent command = new Intent(this, AlarmRingingService.class)
                .setAction(action)
                .putExtra(AlarmRingingService.EXTRA_ALARM_ID, alarmId)
                .putExtra(AlarmRingingService.EXTRA_OCCURRENCE_ID, occurrenceId);
        if (challengeSolved) {
            command.putExtra(AlarmRingingService.EXTRA_CHALLENGE_SOLVED, true);
        }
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
