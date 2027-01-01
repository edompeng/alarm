package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupDocument;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupSettings;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class CrescendoPolicyTest {
    private CrescendoPolicyTest() {}

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "CrescendoPolicyTest", CrescendoPolicyTest::run));
    }

    private static void run() throws Exception {
        policyResolutionAndPresets();
        perceptualVolumeCurveBoundsAndMonotonicity();
        jsonRoundTripAndLegacyCompatibility();
    }

    private static void policyResolutionAndPresets() {
        AlarmDeliveryTestSupport.assertEquals(15L, CrescendoPolicy.DEFAULT_SECONDS,
                "default global crescendo is 15 seconds");
        AlarmDeliveryTestSupport.assertEquals(100L, CrescendoPolicy.RAMP_INTERVAL_MS,
                "ramp interval is 100ms");
        if (!Arrays.equals(new int[] {0, 5, 10, 15, 30, 60}, CrescendoPolicy.GLOBAL_PRESETS_SECONDS)) {
            throw new AssertionError("Global presets mismatch");
        }
        if (!Arrays.equals(new int[] {-1, 0, 5, 10, 15, 30, 60}, CrescendoPolicy.ALARM_PRESETS_SECONDS)) {
            throw new AssertionError("Alarm presets mismatch");
        }

        // Inherit global default
        CrescendoPolicy inherited = new CrescendoPolicy(CrescendoPolicy.USE_GLOBAL_DEFAULT, 30);
        AlarmDeliveryTestSupport.assertEquals(-1L, inherited.alarmOverrideSeconds,
                "override stays -1 when inheriting global default");
        AlarmDeliveryTestSupport.assertEquals(30L, inherited.globalDefaultSeconds,
                "global default preserved");
        AlarmDeliveryTestSupport.assertEquals(30L, inherited.effectiveSeconds,
                "effective duration resolves to global default 30s");
        AlarmDeliveryTestSupport.assertTrue(inherited.enabled(),
                "30s crescendo is enabled");

        // Per-alarm Off overrides non-zero global default
        CrescendoPolicy offOverride = new CrescendoPolicy(CrescendoPolicy.OFF_SECONDS, 30);
        AlarmDeliveryTestSupport.assertEquals(0L, offOverride.effectiveSeconds,
                "per-alarm Off overrides 30s global default");
        AlarmDeliveryTestSupport.assertFalse(offOverride.enabled(),
                "Off override disables crescendo");

        // Per-alarm custom duration overrides Off global default
        CrescendoPolicy customOverride = new CrescendoPolicy(10, CrescendoPolicy.OFF_SECONDS);
        AlarmDeliveryTestSupport.assertEquals(10L, customOverride.effectiveSeconds,
                "per-alarm 10s overrides Off global default");
        AlarmDeliveryTestSupport.assertTrue(customOverride.enabled(),
                "10s override enables crescendo");

        // Invalid negative values normalize cleanly
        CrescendoPolicy invalidInputs = new CrescendoPolicy(-5, -2);
        AlarmDeliveryTestSupport.assertEquals(-1L, invalidInputs.alarmOverrideSeconds,
                "negative override < -1 normalizes to USE_GLOBAL_DEFAULT");
        AlarmDeliveryTestSupport.assertEquals(15L, invalidInputs.globalDefaultSeconds,
                "negative global default normalizes to 15s");
        AlarmDeliveryTestSupport.assertEquals(15L, invalidInputs.effectiveSeconds,
                "invalid override + invalid global resolves to 15s");

        // Upper-bound clamping
        AlarmDeliveryTestSupport.assertEquals(
                CrescendoPolicy.MAX_SECONDS,
                CrescendoPolicy.resolveDurationSeconds(999, 15),
                "excessive per-alarm override clamps to MAX_SECONDS");
        AlarmDeliveryTestSupport.assertEquals(
                CrescendoPolicy.MAX_SECONDS,
                CrescendoPolicy.resolveDurationSeconds(-1, 999),
                "excessive global default clamps to MAX_SECONDS");
    }

    private static void perceptualVolumeCurveBoundsAndMonotonicity() {
        // 30-second ramp: starts at 0.05 audible floor, climbs smoothly to 1.0 at 30s
        CrescendoPolicy ramp30 = new CrescendoPolicy(30, 15);
        assertApprox(0.05f, ramp30.volumeAtElapsedMs(0L),
                "30s crescendo starts at 0.05 audible floor");
        assertApprox(0.05f, ramp30.volumeAtElapsedMs(-500L),
                "negative elapsed time clamps to 0.05 audible floor");

        // Perceptual curve at midpoint (15s) is gentler than linear (0.2875 < 0.5)
        float midpoint = ramp30.volumeAtElapsedMs(15_000L);
        assertApprox(0.2875f, midpoint,
                "midpoint of quadratic perceptual curve is 0.2875");

        // Strictly monotonic across 100ms ticks from 0ms to 30000ms
        float prev = ramp30.volumeAtElapsedMs(0L);
        for (long t = 100L; t <= 30_000L; t += CrescendoPolicy.RAMP_INTERVAL_MS) {
            float current = ramp30.volumeAtElapsedMs(t);
            if (current <= prev) {
                throw new AssertionError("Expected strictly increasing volume at t=" + t
                        + "ms: prev=" + prev + ", current=" + current);
            }
            if (current < CrescendoPolicy.AUDIBLE_FLOOR || current > 1.0f) {
                throw new AssertionError("Volume out of bounds at t=" + t + "ms: " + current);
            }
            prev = current;
        }
        assertApprox(1.0f, ramp30.volumeAtElapsedMs(30_000L),
                "30s crescendo reaches 1.0 at 30000ms");
        assertApprox(1.0f, ramp30.volumeAtElapsedMs(45_000L),
                "elapsed past 30s clamps at 1.0");

        // Off override starts at 1.0 immediately even when global default is 30s
        CrescendoPolicy off = new CrescendoPolicy(CrescendoPolicy.OFF_SECONDS, 30);
        assertApprox(1.0f, off.volumeAtElapsedMs(0L),
                "Off override starts at 1.0 immediately");

        // Target volume percentage scaling
        assertApprox(0.04f, ramp30.volumeAtElapsedMs(0L, 80),
                "0.05 floor scales proportionally with 80% target volume");
        assertApprox(0.8f, ramp30.volumeAtElapsedMs(30_000L, 80),
                "end of ramp reaches 0.8 at 80% target volume");
        assertApprox(0.8f, off.volumeAtElapsedMs(0L, 80),
                "Off override reaches 0.8 immediately at 80% target volume");
        assertApprox(0.0f, ramp30.volumeAtElapsedMs(15_000L, 0),
                "0% target volume stays silent");
    }

    private static void jsonRoundTripAndLegacyCompatibility() throws Exception {
        // Legacy JSON missing crescendoSeconds in both settings and alarm
        String legacyJson = "{\n"
                + "  \"schemaVersion\": 1,\n"
                + "  \"app\": \"com.edom.alarm\",\n"
                + "  \"settings\": {},\n"
                + "  \"alarms\": [{\n"
                + "    \"id\": 101,\n"
                + "    \"hour\": 7,\n"
                + "    \"minute\": 30,\n"
                + "    \"isEnabled\": true,\n"
                + "    \"repeatMode\": 0\n"
                + "  }]\n"
                + "}";
        BackupDocument legacy = AlarmBackupCodec.decode(legacyJson);
        AlarmDeliveryTestSupport.assertEquals(15L, legacy.settings.crescendoSeconds,
                "legacy backup settings default global crescendoSeconds to 15");
        AlarmDeliveryTestSupport.assertEquals(-1L, legacy.alarms.get(0).crescendoSeconds,
                "legacy backup alarm defaults crescendoSeconds to -1 (Use global default)");

        // Round-trip global default (30s) plus per-alarm -1 (global), 0 (Off), and 5s override
        StoredAlarm base = new StoredAlarm(
                201L, 6, 30, true, 0, 0, "Morning", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "");
        AlarmDeliveryTestSupport.assertEquals(-1L, base.crescendoSeconds,
                "new StoredAlarm defaults to USE_GLOBAL_DEFAULT (-1)");

        StoredAlarm inheritAlarm = base;
        StoredAlarm offAlarm = new StoredAlarm(
                202L, 7, 30, true, 0, 0, "Backup", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "")
                .withAudioHaptics(0, 100, "CONTINUOUS", 100);
        StoredAlarm fiveSecAlarm = new StoredAlarm(
                203L, 8, 0, true, 0, 0, "Gentle", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "")
                .withAudioHaptics(5, 100, "CONTINUOUS", 100);

        BackupSettings settings = new BackupSettings(
                AlarmBackupCodec.LANG_EN, true, 30, 10, 3, true, true, "",
                AlarmBackupCodec.defaultNapPresets(), 30);
        String encoded = AlarmBackupCodec.encode(new BackupDocument(
                AlarmBackupCodec.SCHEMA_VERSION,
                10_000L,
                settings,
                Arrays.asList(inheritAlarm, offAlarm, fiveSecAlarm)));
        BackupDocument decoded = AlarmBackupCodec.decode(encoded);
        AlarmDeliveryTestSupport.assertEquals(30L, decoded.settings.crescendoSeconds,
                "global crescendoSeconds 30 survives JSON round-trip");
        List<StoredAlarm> restored = decoded.alarms;
        AlarmDeliveryTestSupport.assertEquals(-1L, restored.get(0).crescendoSeconds,
                "-1 (global default) survives JSON round-trip");
        AlarmDeliveryTestSupport.assertEquals(0L, restored.get(1).crescendoSeconds,
                "0 (Off) survives JSON round-trip");
        AlarmDeliveryTestSupport.assertEquals(5L, restored.get(2).crescendoSeconds,
                "5s override survives JSON round-trip");

        // Effective resolution after round-trip
        AlarmDeliveryTestSupport.assertEquals(30L,
                CrescendoPolicy.resolveDurationSeconds(
                        restored.get(0).crescendoSeconds, decoded.settings.crescendoSeconds),
                "inherited alarm resolves to 30s global default");
        AlarmDeliveryTestSupport.assertEquals(0L,
                CrescendoPolicy.resolveDurationSeconds(
                        restored.get(1).crescendoSeconds, decoded.settings.crescendoSeconds),
                "Off alarm resolves to 0s despite 30s global default");
        AlarmDeliveryTestSupport.assertEquals(5L,
                CrescendoPolicy.resolveDurationSeconds(
                        restored.get(2).crescendoSeconds, decoded.settings.crescendoSeconds),
                "5s override resolves to 5s despite 30s global default");
    }

    private static void assertApprox(float expected, float actual, String message) {
        if (Math.abs(expected - actual) > 0.001f) {
            throw new AssertionError(message + ": expected=" + expected + ", actual=" + actual);
        }
    }
}
