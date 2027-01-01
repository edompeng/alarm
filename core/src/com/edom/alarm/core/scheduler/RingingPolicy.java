package com.edom.alarm.core.scheduler;

import java.util.Locale;

/** One source for alarm ring timeout ("Silence after") and hardware volume-button behavior. */
public final class RingingPolicy {
    public static final String KEY_SILENCE_AFTER_MINUTES = "silence_after_minutes";
    public static final String KEY_VOLUME_BUTTON_ACTION = "volume_button_action";

    public static final int SILENCE_NEVER = -1;
    public static final int DEFAULT_SILENCE_AFTER_MINUTES = 10;

    public static final String ACTION_SNOOZE = "SNOOZE";
    public static final String ACTION_DISMISS = "DISMISS";
    public static final String ACTION_VOLUME = "VOLUME";
    public static final String ACTION_NONE = "NONE";
    public static final String DEFAULT_VOLUME_BUTTON_ACTION = ACTION_SNOOZE;

    private static final int[] VALID_SILENCE_AFTER_MINUTES = {
            1, 5, 10, 15, 20, 25, 30, SILENCE_NEVER
    };
    private static final String[] VALID_VOLUME_BUTTON_ACTIONS = {
            ACTION_SNOOZE, ACTION_DISMISS, ACTION_VOLUME, ACTION_NONE
    };

    public final int silenceAfterMinutes;
    public final String volumeButtonAction;

    public RingingPolicy(int silenceAfterMinutes, String volumeButtonAction) {
        this.silenceAfterMinutes = sanitizeSilenceAfterMinutes(silenceAfterMinutes);
        this.volumeButtonAction = sanitizeVolumeButtonAction(volumeButtonAction);
    }

    public static int[] silenceAfterOptions() {
        return VALID_SILENCE_AFTER_MINUTES.clone();
    }

    public static String[] volumeButtonActionOptions() {
        return VALID_VOLUME_BUTTON_ACTIONS.clone();
    }

    public static int sanitizeSilenceAfterMinutes(int minutes) {
        for (int valid : VALID_SILENCE_AFTER_MINUTES) {
            if (valid == minutes) {
                return minutes;
            }
        }
        return DEFAULT_SILENCE_AFTER_MINUTES;
    }

    public static String sanitizeVolumeButtonAction(String action) {
        if (action == null) {
            return DEFAULT_VOLUME_BUTTON_ACTION;
        }
        String normalized = action.trim().toUpperCase(Locale.ROOT);
        for (String valid : VALID_VOLUME_BUTTON_ACTIONS) {
            if (valid.equals(normalized)) {
                return valid;
            }
        }
        return DEFAULT_VOLUME_BUTTON_ACTION;
    }

    public boolean hasSilenceTimeout() {
        return silenceAfterMinutes != SILENCE_NEVER;
    }

    /** Returns timeout in milliseconds, or 0L when Silence after is Never. */
    public long silenceAfterMs() {
        return hasSilenceTimeout() ? silenceAfterMinutes * 60_000L : 0L;
    }
}
