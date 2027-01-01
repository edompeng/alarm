package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupDocument;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupSettings;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.util.Arrays;
import java.util.Collections;

public final class CrescendoPolicyTest {
    private CrescendoPolicyTest() {}

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "CrescendoPolicyTest", CrescendoPolicyTest::run));
    }

    private static void run() throws Exception {
        policyResolutionAndNormalization();
        perceptualVolumeCurveBoundsAndMonotonicity();
        backupJsonRoundTripAndLegacyDefaults();
    }

    private static void policyResolutionAndNormalization() {
        // -1 inherits global setting
        CrescendoPolicy inherited = new CrescendoPolicy(CrescendoPolicy.USE_GLOBAL_DEFAULT, 15);
        AlarmDeliveryTestSupport.assertTrue(inherited.usesGlobalDefault(),
                "-1 override uses global default");
        AlarmDeliveryTestSupport.assertTrue(inherited.enabled(),
                "inherited 15s crescendo is enabled");
        AlarmDeliveryTestSupport.assertEquals(15L, inherited.effectiveSeconds,
                "-1 inherits global 15s");

        // -1 inherits global Off (0)
        CrescendoPolicy inheritedOff = new CrescendoPolicy(CrescendoPolicy.USE_GLOBAL_DEFAULT, 0);
        AlarmDeliveryTestSupport.assertTrue(inheritedOff.usesGlobalDefault(),
                "-1 with global 0 still uses global default");
        AlarmDeliveryTestSupport.assertTrue(!inheritedOff.enabled(),
                "inherited 0s crescendo is disabled");
        AlarmDeliveryTestSupport.assertEquals(0L, inheritedOff.effectiveSeconds,
                "-1 inherits global 0s");

        // Explicit 0 overrides non-zero global to Off
        CrescendoPolicy explicitOff = new CrescendoPolicy(0, 30);
        AlarmDeliveryTestSupport.assertTrue(!explicitOff.usesGlobalDefault(),
                "0 override does not use global default");
        AlarmDeliveryTestSupport.assertTrue(!explicitOff.enabled(),
                "0 override disables crescendo even when global is 30s");
        AlarmDeliveryTestSupport.assertEquals(0L, explicitOff.effectiveSeconds,
                "0 override resolves to 0s");

        // Explicit positive duration overrides global
        CrescendoPolicy explicitCustom = new CrescendoPolicy(60, 0);
        AlarmDeliveryTestSupport.assertTrue(!explicitCustom.usesGlobalDefault(),
                "60s override does not use global default");
        AlarmDeliveryTestSupport.assertTrue(explicitCustom.enabled(),
                "60s override enables crescendo when global is Off");
        AlarmDeliveryTestSupport.assertEquals(60L, explicitCustom.effectiveSeconds,
                "60s override resolves to 60s");

        // Normalization & clamping
        AlarmDeliveryTestSupport.assertEquals(CrescendoPolicy.DEFAULT_SECONDS,
                CrescendoPolicy.normalizeGlobalSeconds(-5),
                "negative global seconds falls back to default 15s");
        AlarmDeliveryTestSupport.assertEquals(CrescendoPolicy.MAX_SECONDS,
                CrescendoPolicy.normalizeGlobalSeconds(999),
                "global seconds above max clamps to 300s");
        AlarmDeliveryTestSupport.assertEquals(CrescendoPolicy.USE_GLOBAL_DEFAULT,
                CrescendoPolicy.normalizeAlarmOverrideSeconds(-99),
                "negative alarm override normalizes to -1");
        AlarmDeliveryTestSupport.assertEquals(CrescendoPolicy.MAX_SECONDS,
                CrescendoPolicy.normalizeAlarmOverrideSeconds(999),
                "alarm override above max clamps to 300s");
        AlarmDeliveryTestSupport.assertEquals(CrescendoPolicy.DEFAULT_SECONDS,
                CrescendoPolicy.resolveEffectiveSeconds(-1, -1),
                "resolveEffectiveSeconds with negative global falls back to default 15s");
    }

    private static void perceptualVolumeCurveBoundsAndMonotonicity() {
        // 0ms elapsed with 30s duration starts at audible floor 0.05f
        assertApprox(CrescendoPolicy.MIN_AUDIBLE_FLOOR,
                CrescendoPolicy.calculatePerceptualVolume(0L, 30),
                "0ms elapsed with 30s duration starts at 0.05f floor");

        // Negative elapsed clamps to audible floor
        assertApprox(CrescendoPolicy.MIN_AUDIBLE_FLOOR,
                CrescendoPolicy.calculatePerceptualVolume(-500L, 30),
                "negative elapsed clamps to 0.05f floor");

        // Strictly monotonically increasing across 100ms ticks from 0ms to 30_000ms
        float prev = CrescendoPolicy.calculatePerceptualVolume(0L, 30);
        for (long elapsed = CrescendoPolicy.RAMP_STEP_MS; elapsed <= 30_000L;
                elapsed += CrescendoPolicy.RAMP_STEP_MS) {
            float current = CrescendoPolicy.calculatePerceptualVolume(elapsed, 30);
            AlarmDeliveryTestSupport.assertTrue(current > prev,
                    "perceptual volume strictly increases at elapsed=" + elapsed);
            prev = current;
        }

        // Exponential perceptual curve is lower than linear at midpoint (softer early climb)
        float midpoint = CrescendoPolicy.calculatePerceptualVolume(15_000L, 30);
        AlarmDeliveryTestSupport.assertTrue(midpoint > 0.2f && midpoint < 0.25f,
                "midpoint of exponential curve from 0.05 to 1.0 is sqrt(0.05) ~= 0.2236");

        // Full duration and beyond clamp at 1.0f
        assertApprox(1.0f, CrescendoPolicy.calculatePerceptualVolume(30_000L, 30),
                "30_000ms of 30s reaches 1.0f");
        assertApprox(1.0f, CrescendoPolicy.calculatePerceptualVolume(45_000L, 30),
                "45_000ms of 30s clamps at 1.0f");

        // 0s duration immediately returns full target volume
        assertApprox(1.0f, CrescendoPolicy.calculatePerceptualVolume(0L, 0),
                "0s duration immediately returns 1.0f");
        assertApprox(0.8f, CrescendoPolicy.calculatePerceptualVolume(0L, 0, 80),
                "0s duration with 80% target immediately returns 0.8f");

        // Respects targetVolumePercent cap and 0% mute
        assertApprox(0.05f, CrescendoPolicy.calculatePerceptualVolume(0L, 30, 80),
                "0ms with 80% target starts at 0.05f floor");
        assertApprox(0.8f, CrescendoPolicy.calculatePerceptualVolume(30_000L, 30, 80),
                "30_000ms with 80% target reaches 0.8f");
        assertApprox(0.03f, CrescendoPolicy.calculatePerceptualVolume(0L, 30, 3),
                "target below floor caps start at target scalar");
        assertApprox(0.0f, CrescendoPolicy.calculatePerceptualVolume(15_000L, 30, 0),
                "0% target volume always returns 0.0f");
    }

    private static void backupJsonRoundTripAndLegacyDefaults() throws Exception {
        // Legacy JSON missing crescendoSeconds in both settings and alarms
        String legacyJson = "{\n"
                + "  \"schemaVersion\": 1,\n"
                + "  \"app\": \"com.edom.alarm\",\n"
                + "  \"settings\": {},\n"
                + "  \"alarms\": [{\n"
                + "    \"id\": 101,\n"
                + "    \"hour\": 7,\n"
                + "    \"minute\": 0,\n"
                + "    \"isEnabled\": true,\n"
                + "    \"repeatMode\": 0,\n"
                + "    \"vibrateEnabled\": true\n"
                + "  }]\n"
                + "}";
        BackupDocument legacyDoc = AlarmBackupCodec.decode(legacyJson);
        AlarmDeliveryTestSupport.assertEquals(CrescendoPolicy.DEFAULT_SECONDS,
                legacyDoc.settings.crescendoSeconds,
                "legacy settings default crescendoSeconds to 15s");
        AlarmDeliveryTestSupport.assertEquals(CrescendoPolicy.USE_GLOBAL_DEFAULT,
                legacyDoc.alarms.get(0).crescendoSeconds,
                "legacy alarm defaults crescendoSeconds to -1 (use global)");

        // Round-trip global crescendoSeconds + per-alarm -1 / 0 / 30 overrides
        StoredAlarm inheritAlarm = new StoredAlarm(
                1L, 7, 0, true, 0, 0, "Inherit", false, null, "Default", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "");
        StoredAlarm customAlarm = new StoredAlarm(
                2L, 8, 0, true, 0, 0, "Custom", false, null, "Default", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "")
                .withAudioHaptics(30, 85, "HEARTBEAT", 70);
        StoredAlarm offWithId = new StoredAlarm(
                3L, 9, 0, true, 0, 0, "Off", false, null, "Default", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "")
                .withAudioHaptics(0, 100, "CONTINUOUS", 100);

        BackupSettings settings = new BackupSettings(
                AlarmBackupCodec.LANG_EN, true, 30, 10, 3,
                RingTimeoutPolicy.DEFAULT_MINUTES, 60, true, true, "",
                AlarmBackupCodec.defaultNapPresets(),
                Collections.emptySet(), Collections.emptySet());
        String encoded = AlarmBackupCodec.encode(new BackupDocument(
                AlarmBackupCodec.SCHEMA_VERSION, 12345L, settings,
                Arrays.asList(inheritAlarm, customAlarm, offWithId)));
        BackupDocument decoded = AlarmBackupCodec.decode(encoded);

        AlarmDeliveryTestSupport.assertEquals(60L, decoded.settings.crescendoSeconds,
                "global crescendoSeconds round-trips");
        AlarmDeliveryTestSupport.assertEquals(-1L, decoded.alarms.get(0).crescendoSeconds,
                "per-alarm -1 (use global) round-trips");
        AlarmDeliveryTestSupport.assertEquals(30L, decoded.alarms.get(1).crescendoSeconds,
                "per-alarm 30s round-trips");
        AlarmDeliveryTestSupport.assertEquals(0L, decoded.alarms.get(2).crescendoSeconds,
                "per-alarm 0s (off) round-trips");
    }

    private static void assertApprox(float expected, float actual, String message) {
        if (Math.abs(expected - actual) > 0.001f) {
            throw new AssertionError(message + ": expected=" + expected + ", actual=" + actual);
        }
    }
}
