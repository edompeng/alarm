package com.edom.alarm.core.challenge;

import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertEquals;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertFalse;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertTrue;

import com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport;

public final class RingingKeyPolicyTest {

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "RingingKeyPolicyTest", RingingKeyPolicyTest::run));
    }

    private static void run() {
        testVolumePreferenceParsing();
        testVolumeKeyRouting();
        testVolumeKeyPassThroughCompatibility();
        testPowerKeyAndNotificationRouting();
        testFallbackNotificationDeleteRouting();
    }

    private static void testVolumePreferenceParsing() {
        assertEquals(RingingKeyPolicy.VOLUME_ACTION_SNOOZE, RingingKeyPolicy.DEFAULT_VOLUME_ACTION,
                "default volume key preference must be snooze");
        assertEquals(RingingKeyPolicy.VolumeAction.SNOOZE,
                RingingKeyPolicy.VolumeAction.fromPreference(null),
                "null preference falls back to SNOOZE");
        assertEquals(RingingKeyPolicy.VolumeAction.SNOOZE,
                RingingKeyPolicy.VolumeAction.fromPreference(""),
                "empty preference falls back to SNOOZE");
        assertEquals(RingingKeyPolicy.VolumeAction.SNOOZE,
                RingingKeyPolicy.VolumeAction.fromPreference("unknown"),
                "unknown preference falls back to SNOOZE");
        assertEquals(RingingKeyPolicy.VolumeAction.SNOOZE,
                RingingKeyPolicy.VolumeAction.fromPreference("snooze"),
                "snooze preference parses to SNOOZE");
        assertEquals(RingingKeyPolicy.VolumeAction.DISMISS,
                RingingKeyPolicy.VolumeAction.fromPreference("dismiss"),
                "dismiss preference parses to DISMISS");
        assertEquals(RingingKeyPolicy.VolumeAction.VOLUME,
                RingingKeyPolicy.VolumeAction.fromPreference("volume"),
                "volume preference parses to VOLUME");
        assertEquals(RingingKeyPolicy.VolumeAction.VOLUME,
                RingingKeyPolicy.VolumeAction.fromPreference("  VOLUME  "),
                "volume preference trims and normalizes case");
        assertEquals(RingingKeyPolicy.VolumeAction.NONE,
                RingingKeyPolicy.VolumeAction.fromPreference("none"),
                "none preference parses to NONE");
    }

    private static void testVolumeKeyRouting() {
        assertEquals(RingingKeyPolicy.ActionOutcome.SNOOZE,
                RingingKeyPolicy.resolveVolumeKey(RingingKeyPolicy.VolumeAction.SNOOZE, true, false),
                "volume snooze triggers SNOOZE when snooze is available");
        assertEquals(RingingKeyPolicy.ActionOutcome.SNOOZE,
                RingingKeyPolicy.resolveVolumeKey(RingingKeyPolicy.VolumeAction.SNOOZE, true, true),
                "volume snooze remains available even when math challenge is enabled");
        assertEquals(RingingKeyPolicy.ActionOutcome.NO_OP,
                RingingKeyPolicy.resolveVolumeKey(RingingKeyPolicy.VolumeAction.SNOOZE, false, false),
                "volume snooze is NO_OP when snooze is exhausted");

        assertEquals(RingingKeyPolicy.ActionOutcome.DISMISS_DIRECT,
                RingingKeyPolicy.resolveVolumeKey(RingingKeyPolicy.VolumeAction.DISMISS, true, false),
                "volume dismiss stops directly when math challenge is off");
        assertEquals(RingingKeyPolicy.ActionOutcome.OPEN_CHALLENGE,
                RingingKeyPolicy.resolveVolumeKey(RingingKeyPolicy.VolumeAction.DISMISS, true, true),
                "volume dismiss opens math challenge instead of bypassing it");

        assertEquals(RingingKeyPolicy.ActionOutcome.ADJUST_VOLUME,
                RingingKeyPolicy.resolveVolumeKey(RingingKeyPolicy.VolumeAction.VOLUME, true, false),
                "volume control adjusts alarm volume when challenge is off");
        assertEquals(RingingKeyPolicy.ActionOutcome.ADJUST_VOLUME,
                RingingKeyPolicy.resolveVolumeKey(RingingKeyPolicy.VolumeAction.VOLUME, true, true),
                "volume control only adjusts volume and never bypasses math challenge");
        assertEquals(RingingKeyPolicy.ActionOutcome.ADJUST_VOLUME,
                RingingKeyPolicy.resolveVolumeKey(RingingKeyPolicy.VolumeAction.VOLUME, false, true),
                "volume control still adjusts volume when snooze is exhausted and challenge is on");

        assertEquals(RingingKeyPolicy.ActionOutcome.NO_OP,
                RingingKeyPolicy.resolveVolumeKey(RingingKeyPolicy.VolumeAction.NONE, true, false),
                "volume none does nothing when challenge is off");
        assertEquals(RingingKeyPolicy.ActionOutcome.NO_OP,
                RingingKeyPolicy.resolveVolumeKey(RingingKeyPolicy.VolumeAction.NONE, true, true),
                "volume none does nothing when challenge is on");
    }

    private static void testVolumeKeyPassThroughCompatibility() {
        assertTrue(RingingKeyPolicy.shouldConsumeVolumeKey(RingingKeyPolicy.ActionOutcome.SNOOZE),
                "SNOOZE outcome consumes volume key");
        assertTrue(RingingKeyPolicy.shouldConsumeVolumeKey(RingingKeyPolicy.ActionOutcome.DISMISS_DIRECT),
                "DISMISS_DIRECT outcome consumes volume key");
        assertTrue(RingingKeyPolicy.shouldConsumeVolumeKey(RingingKeyPolicy.ActionOutcome.OPEN_CHALLENGE),
                "OPEN_CHALLENGE outcome consumes volume key");
        assertFalse(RingingKeyPolicy.shouldConsumeVolumeKey(RingingKeyPolicy.ActionOutcome.ADJUST_VOLUME),
                "ADJUST_VOLUME outcome passes volume key through to system alarm volume control");
        assertFalse(RingingKeyPolicy.shouldConsumeVolumeKey(RingingKeyPolicy.ActionOutcome.NO_OP),
                "NO_OP outcome passes volume key through to system alarm volume control");
        assertFalse(RingingKeyPolicy.shouldConsumeVolumeKey(null),
                "null outcome passes volume key through to system alarm volume control");

        // PR #51 compatibility: when snooze is disabled/exhausted, volume keys must pass through
        // so users can adjust STREAM_ALARM volume (WCAG 2.2 SC 1.4.2).
        RingingKeyPolicy.ActionOutcome snoozeExhausted =
                RingingKeyPolicy.resolveVolumeKey(RingingKeyPolicy.VolumeAction.SNOOZE, false, false);
        assertFalse(RingingKeyPolicy.shouldConsumeVolumeKey(snoozeExhausted),
                "exhausted snooze passes volume key through to system alarm volume");

        RingingKeyPolicy.ActionOutcome volumeControl =
                RingingKeyPolicy.resolveVolumeKey(RingingKeyPolicy.VolumeAction.VOLUME, true, true);
        assertFalse(RingingKeyPolicy.shouldConsumeVolumeKey(volumeControl),
                "VOLUME action passes volume key through without bypassing challenge");

        RingingKeyPolicy.ActionOutcome noneAction =
                RingingKeyPolicy.resolveVolumeKey(RingingKeyPolicy.VolumeAction.NONE, true, true);
        assertFalse(RingingKeyPolicy.shouldConsumeVolumeKey(noneAction),
                "NONE volume action passes volume key through to system alarm volume");
    }

    private static void testPowerKeyAndNotificationRouting() {
        assertEquals(RingingKeyPolicy.ActionOutcome.NO_OP,
                RingingKeyPolicy.resolvePowerKey(false, false),
                "disabled power dismiss is NO_OP");
        assertEquals(RingingKeyPolicy.ActionOutcome.NO_OP,
                RingingKeyPolicy.resolvePowerKey(false, true),
                "disabled power dismiss is NO_OP even with challenge");
        assertEquals(RingingKeyPolicy.ActionOutcome.DISMISS_DIRECT,
                RingingKeyPolicy.resolvePowerKey(true, false),
                "enabled power dismiss stops directly when challenge is off");
        assertEquals(RingingKeyPolicy.ActionOutcome.OPEN_CHALLENGE,
                RingingKeyPolicy.resolvePowerKey(true, true),
                "enabled power dismiss opens challenge instead of bypassing it");

        assertEquals(RingingKeyPolicy.ActionOutcome.DISMISS_DIRECT,
                RingingKeyPolicy.resolveNotificationDismiss(false),
                "notification dismiss stops directly when challenge is off");
        assertEquals(RingingKeyPolicy.ActionOutcome.OPEN_CHALLENGE,
                RingingKeyPolicy.resolveNotificationDismiss(true),
                "notification dismiss opens challenge when enabled");
    }

    private static void testFallbackNotificationDeleteRouting() {
        assertTrue(RingingKeyPolicy.shouldBindFallbackDeleteToTimeout(false),
                "fallback notification keeps delete-to-timeout binding when challenge is off");
        assertFalse(RingingKeyPolicy.shouldBindFallbackDeleteToTimeout(true),
                "fallback notification must not bind swipe delete to timeout completion when challenge is enabled");
    }
}
