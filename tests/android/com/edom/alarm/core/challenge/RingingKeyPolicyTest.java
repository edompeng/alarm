package com.edom.alarm.core.challenge;

import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertEquals;

import com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport;

public final class RingingKeyPolicyTest {

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite("RingingKeyPolicyTest", RingingKeyPolicyTest::run));
    }

    private static void run() {
        testVolumePreferenceParsing();
        testVolumeKeyRouting();
        testPowerKeyAndNotificationRouting();
    }

    private static void testVolumePreferenceParsing() {
        assertEquals(RingingKeyPolicy.VOLUME_ACTION_SNOOZE, RingingKeyPolicy.DEFAULT_VOLUME_ACTION,
                "default volume key preference must be snooze");
        assertEquals(RingingKeyPolicy.VolumeAction.SNOOZE,
                RingingKeyPolicy.VolumeAction.fromPreference(null),
                "null preference falls back to SNOOZE");
        assertEquals(RingingKeyPolicy.VolumeAction.SNOOZE,
                RingingKeyPolicy.VolumeAction.fromPreference("unknown"),
                "unknown preference falls back to SNOOZE");
        assertEquals(RingingKeyPolicy.VolumeAction.SNOOZE,
                RingingKeyPolicy.VolumeAction.fromPreference("snooze"),
                "snooze preference parses to SNOOZE");
        assertEquals(RingingKeyPolicy.VolumeAction.DISMISS,
                RingingKeyPolicy.VolumeAction.fromPreference("dismiss"),
                "dismiss preference parses to DISMISS");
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
                "volume dismiss opens math challenge when enabled");

        assertEquals(RingingKeyPolicy.ActionOutcome.NO_OP,
                RingingKeyPolicy.resolveVolumeKey(RingingKeyPolicy.VolumeAction.NONE, true, false),
                "volume none does nothing when challenge is off");
        assertEquals(RingingKeyPolicy.ActionOutcome.NO_OP,
                RingingKeyPolicy.resolveVolumeKey(RingingKeyPolicy.VolumeAction.NONE, true, true),
                "volume none does nothing when challenge is on");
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
}
