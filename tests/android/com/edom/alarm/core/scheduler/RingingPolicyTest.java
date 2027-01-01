package com.edom.alarm.core.scheduler;

public final class RingingPolicyTest {
    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite("RingingPolicyTest", RingingPolicyTest::run));
    }

    private static void run() {
        // Default values
        RingingPolicy defaults = new RingingPolicy(
                RingingPolicy.DEFAULT_SILENCE_AFTER_MINUTES,
                RingingPolicy.DEFAULT_VOLUME_BUTTON_ACTION);
        AlarmDeliveryTestSupport.assertEquals(10L, defaults.silenceAfterMinutes,
                "default silence after is 10 minutes");
        AlarmDeliveryTestSupport.assertTrue(defaults.hasSilenceTimeout(),
                "default silence after has a finite timeout");
        AlarmDeliveryTestSupport.assertEquals(600_000L, defaults.silenceAfterMs(),
                "default silence after converts to 600,000 ms");
        AlarmDeliveryTestSupport.assertEquals(RingingPolicy.ACTION_SNOOZE,
                defaults.volumeButtonAction, "default volume button action is SNOOZE");

        // All valid finite timeout options
        int[] validMinutes = {1, 5, 10, 15, 20, 25, 30};
        for (int minutes : validMinutes) {
            RingingPolicy policy = new RingingPolicy(minutes, RingingPolicy.ACTION_SNOOZE);
            AlarmDeliveryTestSupport.assertEquals(minutes, policy.silenceAfterMinutes,
                    "valid silence timeout is preserved for " + minutes + " min");
            AlarmDeliveryTestSupport.assertTrue(policy.hasSilenceTimeout(),
                    "finite silence timeout reports hasSilenceTimeout=true");
            AlarmDeliveryTestSupport.assertEquals(minutes * 60_000L, policy.silenceAfterMs(),
                    "timeout milliseconds match for " + minutes + " min");
        }

        // Never sentinel handling
        RingingPolicy never = new RingingPolicy(
                RingingPolicy.SILENCE_NEVER, RingingPolicy.ACTION_SNOOZE);
        AlarmDeliveryTestSupport.assertEquals(-1L, never.silenceAfterMinutes,
                "Never sentinel (-1) is preserved");
        AlarmDeliveryTestSupport.assertFalse(never.hasSilenceTimeout(),
                "Never sentinel disables silence timeout");
        AlarmDeliveryTestSupport.assertEquals(0L, never.silenceAfterMs(),
                "Never sentinel returns 0 ms");

        // All valid volume-button actions (including case and whitespace normalization)
        String[] validActions = {
                RingingPolicy.ACTION_SNOOZE,
                RingingPolicy.ACTION_DISMISS,
                RingingPolicy.ACTION_VOLUME,
                RingingPolicy.ACTION_NONE
        };
        for (String action : validActions) {
            RingingPolicy policy = new RingingPolicy(10, action);
            AlarmDeliveryTestSupport.assertEquals(action, policy.volumeButtonAction,
                    "valid volume action is preserved: " + action);
        }
        AlarmDeliveryTestSupport.assertEquals(RingingPolicy.ACTION_DISMISS,
                new RingingPolicy(10, " dismiss ").volumeButtonAction,
                "volume action trims whitespace and normalizes case");
        AlarmDeliveryTestSupport.assertEquals(RingingPolicy.ACTION_VOLUME,
                new RingingPolicy(10, "volume").volumeButtonAction,
                "lowercase volume action is accepted");

        // Corrupt / out-of-range preference fallbacks
        int[] invalidMinutes = {0, -2, -100, 2, 7, 12, 45, 60, Integer.MIN_VALUE, Integer.MAX_VALUE};
        for (int invalid : invalidMinutes) {
            RingingPolicy policy = new RingingPolicy(invalid, RingingPolicy.ACTION_SNOOZE);
            AlarmDeliveryTestSupport.assertEquals(10L, policy.silenceAfterMinutes,
                    "corrupt silence timeout falls back to 10 min for " + invalid);
            AlarmDeliveryTestSupport.assertEquals(600_000L, policy.silenceAfterMs(),
                    "corrupt silence timeout ms falls back to 600,000 ms for " + invalid);
        }

        String[] invalidActions = {null, "", "   ", "SILENCE", "MUTE", "123"};
        for (String invalid : invalidActions) {
            RingingPolicy policy = new RingingPolicy(10, invalid);
            AlarmDeliveryTestSupport.assertEquals(RingingPolicy.ACTION_SNOOZE,
                    policy.volumeButtonAction,
                    "corrupt volume action falls back to SNOOZE for " + invalid);
        }

        // Defensive copy of options arrays
        int[] minutesCopy = RingingPolicy.silenceAfterOptions();
        AlarmDeliveryTestSupport.assertEquals(8L, minutesCopy.length,
                "silence after exposes 8 options (7 finite + Never)");
        minutesCopy[0] = 999;
        AlarmDeliveryTestSupport.assertEquals(1L, RingingPolicy.silenceAfterOptions()[0],
                "silenceAfterOptions returns a defensive copy");

        String[] actionsCopy = RingingPolicy.volumeButtonActionOptions();
        AlarmDeliveryTestSupport.assertEquals(4L, actionsCopy.length,
                "volume buttons exposes 4 options");
        actionsCopy[0] = "MUTATED";
        AlarmDeliveryTestSupport.assertEquals(RingingPolicy.ACTION_SNOOZE,
                RingingPolicy.volumeButtonActionOptions()[0],
                "volumeButtonActionOptions returns a defensive copy");
    }
}
