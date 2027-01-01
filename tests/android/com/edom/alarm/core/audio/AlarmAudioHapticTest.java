package com.edom.alarm.core.audio;

import com.edom.alarm.core.audio.HapticWaveformFactory.HapticWaveform;
import com.edom.alarm.core.audio.HapticWaveformFactory.VibrationPattern;
import com.edom.alarm.core.scheduler.AlarmBackupCodec;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupDocument;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupSettings;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport;
import com.edom.alarm.core.scheduler.CrescendoPolicy;
import java.util.Arrays;
import java.util.Collections;

public final class AlarmAudioHapticTest {
    private AlarmAudioHapticTest() {}

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "AlarmAudioHapticTest", AlarmAudioHapticTest::run));
    }

    private static void run() throws Exception {
        crescendoScalingMatchesLinearReferenceFormula();
        hapticWaveformsAndIntensityClamping();
        storedAlarmDefaultsAndImmutabilityAcrossTransitions();
        backupCodecLegacyDefaultsAndRoundTrip();
    }

    private static void crescendoScalingMatchesLinearReferenceFormula() {
        // 0% progress (elapsed 0s with 15s crescendo)
        assertApprox(0.0f, AlarmAudioCrescendo.calculateCrescendoVolume(0.0f, 15.0f, 100),
                "0s elapsed with 15s crescendo starts at 0.0");

        // Midpoint (50% progress) at 100% target
        assertApprox(0.5f, AlarmAudioCrescendo.calculateCrescendoVolume(7.5f, 15.0f, 100),
                "midpoint of 15s crescendo reaches 0.5 at 100% target");

        // Midpoint at 80% target -> 0.4
        assertApprox(0.4f, AlarmAudioCrescendo.calculateCrescendoVolume(15.0f, 30.0f, 80),
                "midpoint of 30s crescendo reaches 0.4 at 80% target");

        // 100% progress at 80% target
        assertApprox(0.8f, AlarmAudioCrescendo.calculateCrescendoVolume(15.0f, 15.0f, 80),
                "100% of 15s crescendo reaches 0.8 at 80% target");

        // Exceeded duration clamps at target
        assertApprox(0.8f, AlarmAudioCrescendo.calculateCrescendoVolume(45.0f, 15.0f, 80),
                "elapsed beyond crescendo duration clamps at target");

        // 0-second duration jumps immediately to target volume
        assertApprox(0.9f, AlarmAudioCrescendo.calculateCrescendoVolume(0.0f, 0.0f, 90),
                "0s crescendo starts immediately at target volume");
        assertApprox(0.75f, AlarmAudioCrescendo.calculateCrescendoVolume(0.0f, -5.0f, 75),
                "negative crescendo duration starts immediately at target volume");

        // Negative elapsed and out-of-range volume percent clamping
        assertApprox(0.0f, AlarmAudioCrescendo.calculateCrescendoVolume(-3.0f, 15.0f, 100),
                "negative elapsed time clamps to 0.0");
        assertApprox(1.0f, AlarmAudioCrescendo.calculateCrescendoVolume(15.0f, 15.0f, 150),
                "target volume > 100% clamps to 1.0");
        assertApprox(0.0f, AlarmAudioCrescendo.calculateCrescendoVolume(15.0f, 15.0f, -10),
                "target volume < 0% clamps to 0.0");

        // Clamping helpers
        AlarmDeliveryTestSupport.assertEquals(0L, AlarmAudioCrescendo.clampCrescendoSeconds(-10),
                "negative crescendo seconds clamps to 0");
        AlarmDeliveryTestSupport.assertEquals(300L, AlarmAudioCrescendo.clampCrescendoSeconds(999),
                "crescendo seconds clamps to max");
        AlarmDeliveryTestSupport.assertEquals(0L, AlarmAudioCrescendo.clampVolumePercent(-1),
                "negative volume percent clamps to 0");
        AlarmDeliveryTestSupport.assertEquals(100L, AlarmAudioCrescendo.clampVolumePercent(120),
                "volume percent > 100 clamps to 100");
    }

    private static void hapticWaveformsAndIntensityClamping() {
        // HEARTBEAT at 100%
        HapticWaveform hb = HapticWaveformFactory.createWaveform(VibrationPattern.HEARTBEAT, 100);
        assertLongArrayEquals(new long[] {0L, 120L, 100L, 160L, 700L}, hb.timingsMs(), "heartbeat timings");
        assertIntArrayEquals(new int[] {0, 127, 0, 255, 0}, hb.amplitudes(), "heartbeat 100% amplitudes");
        AlarmDeliveryTestSupport.assertEquals(0L, hb.repeatIndex, "heartbeat repeatIndex");

        // WAVE at 50%
        HapticWaveform wave = HapticWaveformFactory.createWaveform(VibrationPattern.WAVE, 50);
        int waveMax = (int) (255 * 0.5f);
        int waveHalf = waveMax / 2;
        assertLongArrayEquals(new long[] {0L, 150L, 150L, 200L, 150L, 150L, 500L}, wave.timingsMs(),
                "wave timings");
        assertIntArrayEquals(
                new int[] {0, waveHalf / 2, waveHalf, waveMax, waveHalf, waveHalf / 2, 0},
                wave.amplitudes(), "wave 50% amplitudes");
        AlarmDeliveryTestSupport.assertEquals(0L, wave.repeatIndex, "wave repeatIndex");

        // STACCATO at 80%
        HapticWaveform staccato = HapticWaveformFactory.createWaveform(VibrationPattern.STACCATO, 80);
        int staccatoMax = (int) (255 * 0.8f);
        assertLongArrayEquals(new long[] {0L, 80L, 80L, 80L, 80L, 80L, 500L}, staccato.timingsMs(),
                "staccato timings");
        assertIntArrayEquals(
                new int[] {0, staccatoMax, 0, staccatoMax, 0, staccatoMax, 0},
                staccato.amplitudes(), "staccato 80% amplitudes");

        // CONTINUOUS at 100%
        HapticWaveform continuous = HapticWaveformFactory.createWaveform(VibrationPattern.CONTINUOUS, 100);
        assertLongArrayEquals(new long[] {0L, 1000L, 500L}, continuous.timingsMs(), "continuous timings");
        assertIntArrayEquals(new int[] {0, 255, 0}, continuous.amplitudes(), "continuous 100% amplitudes");

        // Intensity clamping below 0 and above 100
        HapticWaveform low = HapticWaveformFactory.createWaveform(VibrationPattern.CONTINUOUS, -25);
        assertIntArrayEquals(new int[] {0, 0, 0}, low.amplitudes(), "negative intensity clamps to 0");
        HapticWaveform high = HapticWaveformFactory.createWaveform(VibrationPattern.CONTINUOUS, 200);
        assertIntArrayEquals(new int[] {0, 255, 0}, high.amplitudes(), "intensity > 100 clamps to 255");

        // Pattern parsing & normalization
        AlarmDeliveryTestSupport.assertEquals(VibrationPattern.WAVE,
                HapticWaveformFactory.parsePattern("WAVE"), "parse WAVE");
        AlarmDeliveryTestSupport.assertEquals(VibrationPattern.STACCATO,
                HapticWaveformFactory.parsePattern("staccato"), "parse case-insensitive staccato");
        AlarmDeliveryTestSupport.assertEquals(VibrationPattern.CONTINUOUS,
                HapticWaveformFactory.parsePattern("CONTINUOUS"), "parse CONTINUOUS");
        AlarmDeliveryTestSupport.assertEquals(VibrationPattern.HEARTBEAT,
                HapticWaveformFactory.parsePattern("UNKNOWN"), "unknown pattern defaults to HEARTBEAT");
        AlarmDeliveryTestSupport.assertEquals(VibrationPattern.HEARTBEAT,
                HapticWaveformFactory.parsePattern(null), "null pattern defaults to HEARTBEAT");
        AlarmDeliveryTestSupport.assertEquals(VibrationPattern.CONTINUOUS.name(),
                HapticWaveformFactory.normalizePatternName(""), "blank stored pattern normalizes to default");
    }

    private static void storedAlarmDefaultsAndImmutabilityAcrossTransitions() {
        StoredAlarm legacy = new StoredAlarm(
                1L, 7, 30, true, 0, 0, "Wake", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "");
        AlarmDeliveryTestSupport.assertEquals(
                CrescendoPolicy.USE_GLOBAL_DEFAULT, legacy.crescendoSeconds,
                "default crescendoSeconds inherits global default");
        AlarmDeliveryTestSupport.assertEquals(100L, legacy.targetVolumePercent, "default targetVolumePercent");
        AlarmDeliveryTestSupport.assertEquals("CONTINUOUS", legacy.vibrationPattern, "default vibrationPattern");
        AlarmDeliveryTestSupport.assertEquals(100L, legacy.vibrationIntensity, "default vibrationIntensity");

        StoredAlarm gentle = legacy.withAudioHaptics(30, 65, "HEARTBEAT", 45);
        StoredAlarm transitioned = gentle
                .withOccurrence(5_000L, 2L)
                .withClaimedOccurrence("1:2:5000")
                .withSnoozeCount(1)
                .withEnabled(false)
                .withMissedState(MissedState.MISSED_ONCE);

        AlarmDeliveryTestSupport.assertEquals(30L, transitioned.crescendoSeconds,
                "crescendoSeconds preserved across transitions");
        AlarmDeliveryTestSupport.assertEquals(65L, transitioned.targetVolumePercent,
                "targetVolumePercent preserved across transitions");
        AlarmDeliveryTestSupport.assertEquals("HEARTBEAT", transitioned.vibrationPattern,
                "vibrationPattern preserved across transitions");
        AlarmDeliveryTestSupport.assertEquals(45L, transitioned.vibrationIntensity,
                "vibrationIntensity preserved across transitions");
    }

    private static void backupCodecLegacyDefaultsAndRoundTrip() throws Exception {
        // Legacy JSON without the 4 new keys decodes with safe backward-compatible defaults
        String legacyJson = "{\n"
                + "  \"schemaVersion\": 1,\n"
                + "  \"app\": \"com.edom.alarm\",\n"
                + "  \"settings\": {},\n"
                + "  \"alarms\": [{\n"
                + "    \"id\": 42,\n"
                + "    \"hour\": 6,\n"
                + "    \"minute\": 45,\n"
                + "    \"isEnabled\": true,\n"
                + "    \"repeatMode\": 0,\n"
                + "    \"ringtoneUri\": \"content://alarm/1\",\n"
                + "    \"ringtoneTitle\": \"Chime\",\n"
                + "    \"vibrateEnabled\": true\n"
                + "  }]\n"
                + "}";
        BackupDocument legacyDoc = AlarmBackupCodec.decode(legacyJson);
        StoredAlarm decodedLegacy = legacyDoc.alarms.get(0);
        AlarmDeliveryTestSupport.assertEquals(
                CrescendoPolicy.USE_GLOBAL_DEFAULT, decodedLegacy.crescendoSeconds,
                "legacy JSON defaults crescendoSeconds to -1 (global default)");
        AlarmDeliveryTestSupport.assertEquals(100L, decodedLegacy.targetVolumePercent,
                "legacy JSON defaults targetVolumePercent to 100");
        AlarmDeliveryTestSupport.assertEquals("CONTINUOUS", decodedLegacy.vibrationPattern,
                "legacy JSON defaults vibrationPattern to CONTINUOUS");
        AlarmDeliveryTestSupport.assertEquals(100L, decodedLegacy.vibrationIntensity,
                "legacy JSON defaults vibrationIntensity to 100");
        AlarmDeliveryTestSupport.assertEquals("content://alarm/1", decodedLegacy.ringtoneUri,
                "legacy JSON preserves ringtoneUri");

        // Round-trip custom audio/haptic settings
        StoredAlarm custom = decodedLegacy.withAudioHaptics(30, 70, "WAVE", 60);
        BackupSettings settings = new BackupSettings(
                AlarmBackupCodec.LANG_EN, true, 30, 10, 3, true, true, "",
                AlarmBackupCodec.defaultNapPresets());
        String encoded = AlarmBackupCodec.encode(new BackupDocument(
                AlarmBackupCodec.SCHEMA_VERSION, 1_000L, settings, Collections.singletonList(custom)));
        BackupDocument roundTripped = AlarmBackupCodec.decode(encoded);
        StoredAlarm restored = roundTripped.alarms.get(0);
        AlarmDeliveryTestSupport.assertEquals(30L, restored.crescendoSeconds, "round-trip crescendoSeconds");
        AlarmDeliveryTestSupport.assertEquals(70L, restored.targetVolumePercent, "round-trip targetVolumePercent");
        AlarmDeliveryTestSupport.assertEquals("WAVE", restored.vibrationPattern, "round-trip vibrationPattern");
        AlarmDeliveryTestSupport.assertEquals(60L, restored.vibrationIntensity, "round-trip vibrationIntensity");
    }

    private static void assertApprox(float expected, float actual, String message) {
        if (Math.abs(expected - actual) > 0.001f) {
            throw new AssertionError(message + ": expected=" + expected + ", actual=" + actual);
        }
    }

    private static void assertLongArrayEquals(long[] expected, long[] actual, String message) {
        if (!Arrays.equals(expected, actual)) {
            throw new AssertionError(message + ": expected=" + Arrays.toString(expected)
                    + ", actual=" + Arrays.toString(actual));
        }
    }

    private static void assertIntArrayEquals(int[] expected, int[] actual, String message) {
        if (!Arrays.equals(expected, actual)) {
            throw new AssertionError(message + ": expected=" + Arrays.toString(expected)
                    + ", actual=" + Arrays.toString(actual));
        }
    }
}
