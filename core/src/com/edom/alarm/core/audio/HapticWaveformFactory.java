package com.edom.alarm.core.audio;

import java.util.Arrays;
import java.util.Locale;

/**
 * Native Java port of the four intensity-scaled haptic waveforms from
 * {@code core/src/audio/haptic_waveform_factory.cc}.
 */
public final class HapticWaveformFactory {
    public static final VibrationPattern DEFAULT_VIBRATION_PATTERN = VibrationPattern.CONTINUOUS;
    public static final int DEFAULT_VIBRATION_INTENSITY = 100;
    public static final int MIN_INTENSITY_PERCENT = 0;
    public static final int MAX_INTENSITY_PERCENT = 100;

    private HapticWaveformFactory() {}

    public enum VibrationPattern {
        HEARTBEAT,
        WAVE,
        STACCATO,
        CONTINUOUS
    }

    /** Immutable timing and amplitude arrays ready for {@code VibrationEffect.createWaveform}. */
    public static final class HapticWaveform {
        private final long[] timingsMs;
        private final int[] amplitudes;
        public final int repeatIndex;

        public HapticWaveform(long[] timingsMs, int[] amplitudes, int repeatIndex) {
            this.timingsMs = Arrays.copyOf(timingsMs, timingsMs.length);
            this.amplitudes = Arrays.copyOf(amplitudes, amplitudes.length);
            this.repeatIndex = repeatIndex;
        }

        public long[] timingsMs() {
            return Arrays.copyOf(timingsMs, timingsMs.length);
        }

        public int[] amplitudes() {
            return Arrays.copyOf(amplitudes, amplitudes.length);
        }
    }

    /** Parses a persisted pattern name, defaulting to {@link VibrationPattern#HEARTBEAT} for unknown values. */
    public static VibrationPattern parsePattern(String patternStr) {
        if (patternStr == null) {
            return VibrationPattern.HEARTBEAT;
        }
        String normalized = patternStr.trim().toUpperCase(Locale.ROOT);
        if ("WAVE".equals(normalized)) {
            return VibrationPattern.WAVE;
        }
        if ("STACCATO".equals(normalized)) {
            return VibrationPattern.STACCATO;
        }
        if ("CONTINUOUS".equals(normalized)) {
            return VibrationPattern.CONTINUOUS;
        }
        return VibrationPattern.HEARTBEAT;
    }

    /** Normalizes a stored pattern name, using {@link #DEFAULT_VIBRATION_PATTERN} when absent or blank. */
    public static String normalizePatternName(String patternStr) {
        if (patternStr == null || patternStr.trim().isEmpty()) {
            return DEFAULT_VIBRATION_PATTERN.name();
        }
        return parsePattern(patternStr).name();
    }

    public static int clampIntensityPercent(int intensityPercent) {
        return Math.max(MIN_INTENSITY_PERCENT, Math.min(MAX_INTENSITY_PERCENT, intensityPercent));
    }

    /** Creates an intensity-scaled waveform (0-100 mapped linearly to 0-255 amplitude). */
    public static HapticWaveform createWaveform(VibrationPattern type, int intensityPercent) {
        int clamped = clampIntensityPercent(intensityPercent);
        int maxAmp = (int) (255 * (clamped / 100.0f));
        int halfAmp = maxAmp / 2;
        VibrationPattern resolved = type == null ? VibrationPattern.HEARTBEAT : type;

        switch (resolved) {
            case HEARTBEAT:
                // Lub-dub rhythm: pause 0, pulse 120ms, pause 100ms, pulse 160ms, pause 700ms
                return new HapticWaveform(
                        new long[] {0L, 120L, 100L, 160L, 700L},
                        new int[] {0, halfAmp, 0, maxAmp, 0},
                        0);
            case WAVE:
                // Progressive swell and decline
                return new HapticWaveform(
                        new long[] {0L, 150L, 150L, 200L, 150L, 150L, 500L},
                        new int[] {0, halfAmp / 2, halfAmp, maxAmp, halfAmp, halfAmp / 2, 0},
                        0);
            case STACCATO:
                // Crisp short rhythmic taps
                return new HapticWaveform(
                        new long[] {0L, 80L, 80L, 80L, 80L, 80L, 500L},
                        new int[] {0, maxAmp, 0, maxAmp, 0, maxAmp, 0},
                        0);
            case CONTINUOUS:
            default:
                return new HapticWaveform(
                        new long[] {0L, 1000L, 500L},
                        new int[] {0, maxAmp, 0},
                        0);
        }
    }
}
