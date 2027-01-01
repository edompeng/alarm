package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.audio.AlarmAudioCrescendo;

/** One source for gradual volume (crescendo) resolution, presets, and perceptual volume curve. */
public final class CrescendoPolicy {
    public static final int USE_GLOBAL_DEFAULT = -1;
    public static final int OFF_SECONDS = 0;
    public static final int DEFAULT_SECONDS = 15;
    public static final int MAX_SECONDS = AlarmAudioCrescendo.MAX_CRESCENDO_SECONDS;
    public static final String KEY_SECONDS = "crescendo_seconds";

    /** Supported global preset durations in seconds (0 = Off). */
    public static final int[] GLOBAL_PRESETS_SECONDS = {0, 5, 10, 15, 30, 60};

    /** Supported per-alarm preset durations in seconds (-1 = Use global default, 0 = Off). */
    public static final int[] ALARM_PRESETS_SECONDS = {USE_GLOBAL_DEFAULT, 0, 5, 10, 15, 30, 60};

    /** Interval between {@code MediaPlayer.setVolume} ramp ticks on the main looper. */
    public static final long RAMP_STEP_MS = 100L;

    /** Minimum audible volume scalar so ramping alarms are heard immediately on start. */
    public static final float MIN_AUDIBLE_FLOOR = 0.05f;

    public final int alarmOverrideSeconds;
    public final int globalSeconds;
    public final int effectiveSeconds;

    public CrescendoPolicy(int alarmOverrideSeconds, int globalSeconds) {
        this.alarmOverrideSeconds = normalizeAlarmOverrideSeconds(alarmOverrideSeconds);
        this.globalSeconds = normalizeGlobalSeconds(globalSeconds);
        this.effectiveSeconds = this.alarmOverrideSeconds == USE_GLOBAL_DEFAULT
                ? this.globalSeconds
                : this.alarmOverrideSeconds;
    }

    public boolean enabled() {
        return effectiveSeconds > 0;
    }

    public boolean usesGlobalDefault() {
        return alarmOverrideSeconds == USE_GLOBAL_DEFAULT;
    }

    public static int normalizeGlobalSeconds(int seconds) {
        if (seconds < OFF_SECONDS) {
            return DEFAULT_SECONDS;
        }
        return Math.min(seconds, MAX_SECONDS);
    }

    public static int normalizeAlarmOverrideSeconds(int seconds) {
        if (seconds < OFF_SECONDS) {
            return USE_GLOBAL_DEFAULT;
        }
        return Math.min(seconds, MAX_SECONDS);
    }

    public static int resolveEffectiveSeconds(int alarmOverrideSeconds, int globalSeconds) {
        return new CrescendoPolicy(alarmOverrideSeconds, globalSeconds).effectiveSeconds;
    }

    /**
     * Computes a perceptual (logarithmic-dB / exponential amplitude) volume scalar from
     * {@link #MIN_AUDIBLE_FLOOR} up to {@code 1.0f} for the given elapsed milliseconds and
     * crescendo duration.
     */
    public static float calculatePerceptualVolume(long elapsedMs, int durationSeconds) {
        return calculatePerceptualVolume(
                elapsedMs, durationSeconds, AlarmAudioCrescendo.DEFAULT_TARGET_VOLUME_PERCENT);
    }

    /**
     * Computes a perceptual volume scalar from {@code min(MIN_AUDIBLE_FLOOR, maxScalar)} up to
     * {@code maxScalar} for the given elapsed milliseconds, crescendo duration, and target volume
     * percentage.
     */
    public static float calculatePerceptualVolume(
            long elapsedMs, int durationSeconds, int targetVolumePercent) {
        float maxScalar = AlarmAudioCrescendo.clampVolumePercent(targetVolumePercent) / 100.0f;
        if (maxScalar <= 0.0f) {
            return 0.0f;
        }
        if (durationSeconds <= 0) {
            return maxScalar;
        }
        long totalMs = durationSeconds * 1000L;
        if (elapsedMs <= 0L) {
            return Math.min(MIN_AUDIBLE_FLOOR, maxScalar);
        }
        if (elapsedMs >= totalMs) {
            return maxScalar;
        }
        float floor = Math.min(MIN_AUDIBLE_FLOOR, maxScalar);
        double progress = (double) elapsedMs / (double) totalMs;
        float volume = (float) (floor * Math.pow(maxScalar / floor, progress));
        if (Float.isNaN(volume) || volume < floor) {
            return floor;
        }
        return Math.min(volume, maxScalar);
    }
}
