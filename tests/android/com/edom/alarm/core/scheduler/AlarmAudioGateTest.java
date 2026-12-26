package com.edom.alarm.core.scheduler;

public final class AlarmAudioGateTest {
    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite("AlarmAudioGateTest", AlarmAudioGateTest::run));
    }

    private static void run() {
        AlarmAudioGate gate = new AlarmAudioGate();
        StringBuilder events = new StringBuilder();
        Runnable picker = () -> events.append(gate.isRinging() ? "stop " : "ready ");
        gate.observe(picker);
        gate.setRinging(true);
        gate.setRinging(true);
        AlarmDeliveryTestSupport.assertEquals("ready stop ", events.toString(),
                "a live preview is stopped immediately and once");
        gate.remove(picker);
        gate.observe(picker);
        AlarmDeliveryTestSupport.assertEquals("ready stop stop ", events.toString(),
                "opening the picker during a ring blocks preview immediately");
        gate.setRinging(false);
        gate.interruptPreviews();
        AlarmDeliveryTestSupport.assertFalse(gate.isRinging(),
                "a fallback notification stops previews without a persistent player");
        gate.remove(picker);
        gate.setRinging(true);
        AlarmDeliveryTestSupport.assertEquals("ready stop stop ready ready ", events.toString(),
                "the service releases priority and a paused picker receives no further updates");
    }
}
