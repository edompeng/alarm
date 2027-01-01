package com.edom.alarm.ui;

import com.edom.alarm.core.scheduler.AlarmAudioGate;

/**
 * Coordinates ringtone preview playback with {@link AlarmAudioGate} and system audio focus.
 *
 * <p>Guarantees that:
 * <ul>
 *   <li>Preview never requests audio focus or starts playback while an alarm is ringing.</li>
 *   <li>Preview never creates or starts a player unless audio focus is granted.</li>
 *   <li>Cancellation, stop, errors, and audio focus loss release the player and abandon focus cleanly.</li>
 * </ul>
 */
final class RingtonePreviewAudioController {

    enum FocusChange {
        LOSS,
        LOSS_TRANSIENT,
        LOSS_TRANSIENT_CAN_DUCK,
        GAIN
    }

    enum StartOutcome {
        STARTED,
        BLOCKED_BY_RINGING_ALARM,
        FOCUS_DENIED,
        PLAYER_FAILED
    }

    interface FocusChangeListener {
        void onFocusChange(FocusChange change);
    }

    interface FocusSession {
        void abandon();
    }

    interface FocusGateway {
        /**
         * Requests transient audio focus.
         *
         * @return a non-null {@link FocusSession} only when {@code AUDIOFOCUS_REQUEST_GRANTED}
         *     is obtained; {@code null} when focus is denied, delayed, unavailable, or throws.
         */
        FocusSession requestFocus(FocusChangeListener listener);
    }

    interface PlayerSession {
        void release();
    }

    interface PlayerFactory {
        PlayerSession createAndPrepare(long sessionId) throws Exception;
    }

    interface UiCallbacks {
        void onPreviewStarted();
        void onPreviewStopped();
        void onFocusDenied();
        void onPreviewError();
    }

    private final AlarmAudioGate audioGate;
    private final FocusGateway focusGateway;
    private final UiCallbacks ui;

    private long generation;
    private FocusSession activeFocus;
    private PlayerSession activePlayer;

    RingtonePreviewAudioController(
            AlarmAudioGate audioGate,
            FocusGateway focusGateway,
            UiCallbacks ui) {
        this.audioGate = audioGate;
        this.focusGateway = focusGateway;
        this.ui = ui;
    }

    boolean isActive() {
        return activePlayer != null || activeFocus != null;
    }

    long activeSessionId() {
        return generation;
    }

    boolean canStartPrepared(long sessionId) {
        return sessionId == generation
                && activePlayer != null
                && activeFocus != null
                && (audioGate == null || !audioGate.isRinging());
    }

    StartOutcome start(PlayerFactory playerFactory) {
        if (audioGate != null && audioGate.isRinging()) {
            stop();
            return StartOutcome.BLOCKED_BY_RINGING_ALARM;
        }

        stop();
        long sessionId = ++generation;

        FocusSession focus;
        try {
            focus = focusGateway.requestFocus(change -> onFocusChange(sessionId, change));
        } catch (RuntimeException unavailable) {
            focus = null;
        }

        if (focus == null) {
            ui.onPreviewStopped();
            ui.onFocusDenied();
            return StartOutcome.FOCUS_DENIED;
        }

        activeFocus = focus;

        // If an alarm began ringing or stop() was called while requesting focus, do not start playback.
        if (generation != sessionId || (audioGate != null && audioGate.isRinging())) {
            stop();
            return StartOutcome.BLOCKED_BY_RINGING_ALARM;
        }

        try {
            PlayerSession player = playerFactory.createAndPrepare(sessionId);
            if (player == null) {
                stop();
                ui.onPreviewError();
                return StartOutcome.PLAYER_FAILED;
            }
            if (generation != sessionId || (audioGate != null && audioGate.isRinging())) {
                safeRelease(player);
                stop();
                return StartOutcome.BLOCKED_BY_RINGING_ALARM;
            }
            activePlayer = player;
            ui.onPreviewStarted();
            return StartOutcome.STARTED;
        } catch (Exception unavailable) {
            stop();
            ui.onPreviewError();
            return StartOutcome.PLAYER_FAILED;
        }
    }

    void failSession(long sessionId) {
        if (sessionId != generation) {
            return;
        }
        stop();
        ui.onPreviewError();
    }

    void completeSession(long sessionId) {
        if (sessionId != generation) {
            return;
        }
        stop();
    }

    void stop() {
        generation++;
        PlayerSession oldPlayer = activePlayer;
        activePlayer = null;
        safeRelease(oldPlayer);

        FocusSession oldFocus = activeFocus;
        activeFocus = null;
        safeAbandon(oldFocus);

        ui.onPreviewStopped();
    }

    private void onFocusChange(long sessionId, FocusChange change) {
        if (sessionId != generation || change == null) {
            return;
        }
        if (change == FocusChange.LOSS || change == FocusChange.LOSS_TRANSIENT) {
            stop();
        }
    }

    private static void safeRelease(PlayerSession player) {
        if (player == null) {
            return;
        }
        try {
            player.release();
        } catch (RuntimeException ignored) {
            // A failed preview cleanup must never interrupt a real alarm.
        }
    }

    private static void safeAbandon(FocusSession focus) {
        if (focus == null) {
            return;
        }
        try {
            focus.abandon();
        } catch (RuntimeException ignored) {
            // Best-effort cleanup during preview teardown.
        }
    }
}
