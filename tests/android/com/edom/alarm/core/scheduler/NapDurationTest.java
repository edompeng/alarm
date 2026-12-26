package com.edom.alarm.core.scheduler;

public final class NapDurationTest {
    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite("NapDurationTest", NapDurationTest::run));
    }

    private static void run() {
        for (String bad : new String[]{null, "", " ", "0", "-1", "1.2", "wrong",
                "2147483648", "99999999999999999999999"}) {
            AlarmDeliveryTestSupport.assertEquals(0L, NapDuration.parse(bad, false),
                    "invalid preset must be rejected");
        }
        AlarmDeliveryTestSupport.assertEquals(1L, NapDuration.parse(" 1 ", true),
                "accept one hour");
        AlarmDeliveryTestSupport.assertEquals(168L, NapDuration.parse("168", true), "hour bound");
        AlarmDeliveryTestSupport.assertEquals(0L, NapDuration.parse("169", true), "too many hours");
        AlarmDeliveryTestSupport.assertEquals(10080L, NapDuration.parse("10080", false), "minute bound");
        AlarmDeliveryTestSupport.assertEquals(0L, NapDuration.parse("10081", false), "too many minutes");
        AlarmDeliveryTestSupport.assertEquals(61_234L, NapDuration.triggerAt(1_234L, 1, false),
                "one minute preserves seconds");
        AlarmDeliveryTestSupport.assertEquals(604_801_234L, NapDuration.triggerAt(1_234L, 168, true),
                "seven days preserve elapsed time across midnight");
        try {
            NapDuration.triggerAt(0L, Integer.MAX_VALUE, true);
            throw new AssertionError("corrupt presets cannot overflow into the past");
        } catch (IllegalArgumentException expected) {
            // Invalid legacy presets must be corrected before scheduling.
        }
    }
}
