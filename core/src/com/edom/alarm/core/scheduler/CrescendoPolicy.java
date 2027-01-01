package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.audio.AlarmAudioCrescendo;

/** One source for gradual volume increase (crescendo) defaults, overrides, and perceptual ramping. */
public final class CrescendoPolicy {
    public static final int USE_GLOBAL_DEFAULT = -1;
    public static final int OFF_SECONDS = 0;
    public static final int DEFAULT_SECONDS = 15;
    public static final int MAX_SECONDS = AlarmAudioCrescendo.MAX_CRESCENDO_SECONDS;

    public static final int[] GLOBAL_PRESETS_SECONDS = {0, 5, 10, 15, 30, 60};
    public static final int[] ALARM_PRESETS_SECONDS = {-1, 0, 5, 10, 15, 30, 60};

    public static final String KEY_CRESCENDO_SECONDS = "crescendo_seconds";

    /** Interval between {@code MediaPlayer.setVolume} ramp updates on the main looper. */
    public static final long RAMP_INTERVAL_MS = 100L;

    /** Minimum audible volume scalar so alarms are heard immediately at ramp start. */
    public static final float AUDIBLE_FLOOR = 0.05f;

    public final int alarmOverrideSeconds;
    public final int globalDefaultSeconds;
    public final int effectiveSeconds;

    public CrescendoPolicy(int alarmOverrideSeconds, int globalDefaultSeconds) {
        this.alarmOverrideSeconds = normalizeAlarmOverride(alarmOverrideSeconds);
        this.globalDefaultSeconds = normalizeGlobalDefault(globalDefaultSeconds);
        this.effectiveSeconds = this.alarmOverrideSeconds == USE_GLOBAL_DEFAULT
                ? this.globalDefaultSeconds
                : this.alarmOverrideSeconds;
    }

    public boolean enabled() {
        return effectiveSeconds > OFF_SECONDS;
    }

    public long effectiveDurationMs() {
        return effectiveSeconds * 1000L;
    }

    /**
     * Computes the perceptual volume scalar in {@code [AUDIBLE_FLOOR, 1.0f]} (or {@code 1.0f}
     * immediately when disabled) for the given elapsed wall-clock milliseconds.
     */
    public float volumeAtElapsedMs(long elapsedMs) {
        return volumeAtElapsedMs(elapsedMs, AlarmAudioCrescendo.DEFAULT_TARGET_VOLUME_PERCENT);
    }

    /**
     * Computes the perceptual volume scalar scaled by {@code targetVolumePercent} in
     * {@code [0, 100]} for the given elapsed wall-clock milliseconds.
     */
    public float volumeAtElapsedMs(long elapsedMs, int targetVolumePercent) {
        float maxScalar = AlarmAudioCrescendo.clampVolumePercent(targetVolumePercent) / 100.0f;
        if (maxScalar <= 0.0f) {
            return 0.0f;
        }
        if (effectiveSeconds <= OFF_SECONDS) {
            return maxScalar;
        }
        long durationMs = effectiveDurationMs();
        if (elapsedMs <= 0L) {
            return AUDIBLE_FLOOR * maxScalar;
        }
        if (elapsedMs >= durationMs) {
            return maxScalar;
        }
        float progress = (float) elapsedMs / (float) durationMs;
        float curved = AUDIBLE_FLOOR + (1.0f - AUDIBLE_FLOOR) * progress * progress;
        return Math.min(maxScalar, curved * maxScalar);
    }

    public static int resolveDurationSeconds(int alarmOverrideSeconds, int globalDefaultSeconds) {
        return new CrescendoPolicy(alarmOverrideSeconds, globalDefaultSeconds).effectiveSeconds;
    }

    public static int normalizeAlarmOverride(int seconds) {
        if (seconds < OFF_SECONDS) {
            return USE_GLOBAL_DEFAULT;
        }
        return Math.min(MAX_SECONDS, seconds);
    }

    public static int normalizeGlobalDefault(int seconds) {
        if (seconds < OFF_SECONDS) {
            return DEFAULT_SECONDS;
        }
        return Math.min(MAX_SECONDS, seconds);
    }
}
