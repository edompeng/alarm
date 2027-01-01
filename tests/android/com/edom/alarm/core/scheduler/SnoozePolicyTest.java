package com.edom.alarm.core.scheduler;

public final class SnoozePolicyTest {
    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite("SnoozePolicyTest", SnoozePolicyTest::run));
    }

    private static void run() {
        SnoozePolicy last = new SnoozePolicy(5, 3, 2);
        AlarmDeliveryTestSupport.assertEquals(301_234L, last.nextTrigger(1_234L),
                "last allowed snooze preserves the exact duration");
        AlarmDeliveryTestSupport.assertFalse(new SnoozePolicy(5, 3, 3).available(),
                "no fourth snooze with the default limit");
        AlarmDeliveryTestSupport.assertEquals(0L, new SnoozePolicy(5, 0, 0).nextTrigger(1_234L),
                "disabled snoozing cannot be triggered by volume keys");
        AlarmDeliveryTestSupport.assertTrue(new SnoozePolicy(60, -1, 80).available(),
                "unlimited snoozes retain legacy semantics");
        AlarmDeliveryTestSupport.assertFalse(new SnoozePolicy(1, -1, Integer.MAX_VALUE).available(),
                "count cannot overflow");
        SnoozePolicy defaults = new SnoozePolicy(0, -2, -3);
        AlarmDeliveryTestSupport.assertEquals(600_000L, defaults.nextTrigger(0L),
                "invalid intervals use the ten-minute default");
        AlarmDeliveryTestSupport.assertEquals(3L, defaults.limit, "default limit stays three");

        // RingTimeoutPolicy bounds, presets, and clamping
        AlarmDeliveryTestSupport.assertEquals(10L, RingTimeoutPolicy.DEFAULT_MINUTES,
                "ring timeout defaults to ten minutes");
        AlarmDeliveryTestSupport.assertEquals(600_000L,
                RingTimeoutPolicy.timeoutMs(RingTimeoutPolicy.DEFAULT_MINUTES),
                "default ring timeout is 600000ms");
        AlarmDeliveryTestSupport.assertEquals(1L, RingTimeoutPolicy.clampMinutes(0),
                "zero ring timeout clamps to 1 minute");
        AlarmDeliveryTestSupport.assertEquals(1L, RingTimeoutPolicy.clampMinutes(-15),
                "negative ring timeout clamps to 1 minute");
        AlarmDeliveryTestSupport.assertEquals(60_000L, RingTimeoutPolicy.timeoutMs(-5),
                "sub-minimum ring timeout converts to 1 minute in ms");
        AlarmDeliveryTestSupport.assertEquals(1L, RingTimeoutPolicy.clampMinutes(1),
                "minimum 1-minute ring timeout is preserved");
        AlarmDeliveryTestSupport.assertEquals(60L, RingTimeoutPolicy.clampMinutes(60),
                "maximum 60-minute ring timeout is preserved");
        AlarmDeliveryTestSupport.assertEquals(60L, RingTimeoutPolicy.clampMinutes(61),
                "above-maximum ring timeout clamps to 60 minutes");
        AlarmDeliveryTestSupport.assertEquals(3_600_000L, RingTimeoutPolicy.timeoutMs(120),
                "above-maximum ring timeout converts to 60 minutes in ms");
        for (int preset : RingTimeoutPolicy.PRESET_MINUTES) {
            AlarmDeliveryTestSupport.assertEquals((long) preset, RingTimeoutPolicy.clampMinutes(preset),
                    "each ring timeout preset stays within valid bounds");
            AlarmDeliveryTestSupport.assertEquals(preset * 60_000L, RingTimeoutPolicy.timeoutMs(preset),
                    "preset converts accurately to milliseconds");
        }
        AlarmDeliveryTestSupport.assertEquals(10L, RingTimeoutPolicy.minutes(null),
                "null context falls back to default ring timeout minutes");
        AlarmDeliveryTestSupport.assertEquals(600_000L, RingTimeoutPolicy.timeoutMs(null),
                "null context falls back to default ring timeout ms");
    }
}
