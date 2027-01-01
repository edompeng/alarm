package com.edom.alarm.core.audio;

/**
 * Native Java port of linear alarm volume crescendo scaling from
 * {@code core/src/audio/audio_haptic_controller_impl.cc}.
 */
public final class AlarmAudioCrescendo {
    public static final int DEFAULT_CRESCENDO_SECONDS = 0;
    public static final int MIN_CRESCENDO_SECONDS = 0;
    public static final int MAX_CRESCENDO_SECONDS = 300;

    public static final int DEFAULT_TARGET_VOLUME_PERCENT = 100;
    public static final int MIN_VOLUME_PERCENT = 0;
    public static final int MAX_VOLUME_PERCENT = 100;

    /** Interval between {@code MediaPlayer.setVolume} ramp steps on the main looper. */
    public static final long RAMP_STEP_MS = 200L;

    private AlarmAudioCrescendo() {}

    /**
     * Computes the linear volume scalar in {@code [0.0f, 1.0f]} for the given elapsed time,
     * crescendo duration, and per-alarm target volume percentage.
     */
    public static float calculateCrescendoVolume(
            float elapsedSeconds, float totalCrescendoSeconds, int targetVolumePercent) {
        float maxScalar = clampFloat(targetVolumePercent / 100.0f, 0.0f, 1.0f);
        if (totalCrescendoSeconds <= 0.0f) {
            return maxScalar;
        }
        float progress = clampFloat(elapsedSeconds / totalCrescendoSeconds, 0.0f, 1.0f);
        return progress * maxScalar;
    }

    public static int clampCrescendoSeconds(int seconds) {
        return Math.max(MIN_CRESCENDO_SECONDS, Math.min(MAX_CRESCENDO_SECONDS, seconds));
    }

    public static int clampVolumePercent(int percent) {
        return Math.max(MIN_VOLUME_PERCENT, Math.min(MAX_VOLUME_PERCENT, percent));
    }

    private static float clampFloat(float value, float min, float max) {
        if (Float.isNaN(value) || value < min) {
            return min;
        }
        return Math.min(value, max);
    }
}
