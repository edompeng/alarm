package com.edom.alarm.core.challenge;

import java.util.Locale;

/**
 * Pure-Java routing policy for ringing screen hardware keys, notification dismiss actions,
 * and optional math-challenge gating.
 */
public final class RingingKeyPolicy {

    public static final String KEY_VOLUME_ACTION = "volume_key_action";
    public static final String VOLUME_ACTION_SNOOZE = "snooze";
    public static final String VOLUME_ACTION_DISMISS = "dismiss";
    public static final String VOLUME_ACTION_VOLUME = "volume";
    public static final String VOLUME_ACTION_NONE = "none";
    public static final String DEFAULT_VOLUME_ACTION = VOLUME_ACTION_SNOOZE;

    public static final String KEY_MATH_CHALLENGE_ENABLED = "math_challenge_enabled";
    public static final boolean DEFAULT_MATH_CHALLENGE_ENABLED = false;
    private RingingKeyPolicy() {}

    /** User-configurable behavior for pressing volume up/down on the ringing screen. */
    public enum VolumeAction {
        SNOOZE(VOLUME_ACTION_SNOOZE),
        DISMISS(VOLUME_ACTION_DISMISS),
        VOLUME(VOLUME_ACTION_VOLUME),
        NONE(VOLUME_ACTION_NONE);

        private final String preferenceValue;

        VolumeAction(String preferenceValue) {
            this.preferenceValue = preferenceValue;
        }

        public String toPreference() {
            return preferenceValue;
        }

        public static VolumeAction fromPreference(String value) {
            if (value == null) {
                return SNOOZE;
            }
            String normalized = value.trim().toLowerCase(Locale.ROOT);
            if (VOLUME_ACTION_DISMISS.equals(normalized)) {
                return DISMISS;
            }
            if (VOLUME_ACTION_VOLUME.equals(normalized)) {
                return VOLUME;
            }
            if (VOLUME_ACTION_NONE.equals(normalized)) {
                return NONE;
            }
            return SNOOZE;
        }
    }

    /** Resolved ringing action after applying snooze availability and math-challenge rules. */
    public enum ActionOutcome {
        NO_OP,
        SNOOZE,
        DISMISS_DIRECT,
        OPEN_CHALLENGE,
        ADJUST_VOLUME
    }

    /**
     * Resolves a volume-key press on the ringing screen.
     *
     * <p>Volume adjustment ({@link VolumeAction#VOLUME}) always resolves to
     * {@link ActionOutcome#ADJUST_VOLUME} and never dismisses the alarm or bypasses an active
     * math challenge.
     */
    public static ActionOutcome resolveVolumeKey(
            VolumeAction configuredAction, boolean canSnooze, boolean mathChallengeEnabled) {
        VolumeAction effective = configuredAction == null ? VolumeAction.SNOOZE : configuredAction;
        switch (effective) {
            case SNOOZE:
                return canSnooze ? ActionOutcome.SNOOZE : ActionOutcome.NO_OP;
            case DISMISS:
                return resolveDismissRequest(mathChallengeEnabled);
            case VOLUME:
                return ActionOutcome.ADJUST_VOLUME;
            case NONE:
            default:
                return ActionOutcome.NO_OP;
        }
    }

    /**
     * Returns {@code true} when {@code RingingActivity.onKeyDown} should consume the volume key
     * event, or {@code false} when it should pass through to {@code super.onKeyDown} so the
     * system can adjust {@code AudioManager.STREAM_ALARM} volume (WCAG 2.2 SC 1.4.2 / PR #51).
     */
    public static boolean shouldConsumeVolumeKey(ActionOutcome outcome) {
        return outcome == ActionOutcome.SNOOZE
                || outcome == ActionOutcome.DISMISS_DIRECT
                || outcome == ActionOutcome.OPEN_CHALLENGE;
    }

    /** Resolves an intentional dismiss gesture on the ringing screen. */
    public static ActionOutcome resolveDismissRequest(boolean mathChallengeEnabled) {
        return mathChallengeEnabled ? ActionOutcome.OPEN_CHALLENGE : ActionOutcome.DISMISS_DIRECT;
    }

    /** Resolves a power-button screen-off event while the ringing screen is visible. */
    public static ActionOutcome resolvePowerKey(
            boolean powerDismissEnabled, boolean mathChallengeEnabled) {
        if (!powerDismissEnabled) {
            return ActionOutcome.NO_OP;
        }
        return resolveDismissRequest(mathChallengeEnabled);
    }

    /** Resolves tapping the Dismiss action button on the ringing notification. */
    public static ActionOutcome resolveNotificationDismiss(boolean mathChallengeEnabled) {
        return resolveDismissRequest(mathChallengeEnabled);
    }

    /**
     * Returns {@code true} when a fallback ringing notification may bind its delete intent to
     * immediate claim-timeout completion. When the math challenge is enabled, swiping away an
     * ongoing fallback notification must not complete the occurrence and bypass the challenge;
     * the independent scheduled safety timeout still finalizes unattended claims.
     */
    public static boolean shouldBindFallbackDeleteToTimeout(boolean mathChallengeEnabled) {
        return !mathChallengeEnabled;
    }
}
