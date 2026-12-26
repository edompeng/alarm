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
    }
}
