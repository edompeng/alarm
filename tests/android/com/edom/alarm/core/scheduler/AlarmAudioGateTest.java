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
        gate.begin(7L, "today", 42L);
        gate.begin(7L, "today", 42L);
        AlarmDeliveryTestSupport.assertEquals("ready stop ", events.toString(),
                "a live preview is stopped immediately and once");
        gate.remove(picker);
        gate.observe(picker);
        AlarmDeliveryTestSupport.assertEquals("ready stop stop ", events.toString(),
                "opening the picker during a ring blocks preview immediately");
        gate.end(7L, "yesterday");
        AlarmDeliveryTestSupport.assertEquals(42L, gate.currentRing().triggerAtMs,
                "a stale completion cannot hide the live controls");
        gate.end(7L, "today");
        gate.interruptPreviews();
        AlarmDeliveryTestSupport.assertFalse(gate.isRinging(),
                "a fallback notification stops previews without a persistent player");
        gate.remove(picker);
        gate.begin(7L, "today", 42L);
        AlarmDeliveryTestSupport.assertEquals("ready stop stop ready ready ", events.toString(),
                "the service releases priority and a paused picker receives no further updates");
        gate.begin(8L, "another", 50L);
        gate.end(7L, "today");
        AlarmDeliveryTestSupport.assertEquals(8L, gate.currentRing().alarmId,
                "the most recent live session owns the home screen controls");

        testAudioFailureState();
    }

    private static void testAudioFailureState() {
        AlarmAudioGate gate = new AlarmAudioGate();
        StringBuilder notifications = new StringBuilder();
        Runnable ringingUi = () -> notifications.append(
                gate.isRinging() ? (gate.isAudioFailed() ? "failed " : "audio ") : "idle ");
        gate.observe(ringingUi);
        gate.markAudioFailed(9L, "occ-1");
        AlarmDeliveryTestSupport.assertFalse(gate.isAudioFailed(),
                "audio failure is ignored when no alarm is ringing");
        AlarmDeliveryTestSupport.assertEquals("idle ", notifications.toString(),
                "no notification is emitted for audio failure while idle");

        gate.begin(9L, "occ-1", 100L);
        AlarmDeliveryTestSupport.assertFalse(gate.isAudioFailed(),
                "a newly started ring begins without audio failure");
        AlarmDeliveryTestSupport.assertFalse(gate.currentRing().audioFailed,
                "Ring.audioFailed starts false");

        gate.markAudioFailed(9L, "stale-occ");
        gate.markAudioFailed(10L, "occ-1");
        AlarmDeliveryTestSupport.assertFalse(gate.isAudioFailed(),
                "stale alarm or occurrence cannot flag the active ring as failed");
        AlarmDeliveryTestSupport.assertEquals("idle audio ", notifications.toString(),
                "stale audio failure calls do not notify observers");

        gate.markAudioFailed(9L, "occ-1");
        gate.markAudioFailed(9L, "occ-1");
        AlarmDeliveryTestSupport.assertTrue(gate.isAudioFailed(),
                "matching occurrence flags audio failure");
        AlarmDeliveryTestSupport.assertTrue(gate.isAudioFailed(9L, "occ-1"),
                "occurrence-scoped audio failure query matches active ring");
        AlarmDeliveryTestSupport.assertFalse(gate.isAudioFailed(9L, "stale-occ"),
                "occurrence-scoped audio failure query rejects non-matching occurrence");
        AlarmDeliveryTestSupport.assertTrue(gate.currentRing().audioFailed,
                "Ring.audioFailed reflects audio failure");
        AlarmDeliveryTestSupport.assertEquals("idle audio failed ", notifications.toString(),
                "observer is notified once when audio failure transitions");

        gate.end(9L, "occ-1");
        AlarmDeliveryTestSupport.assertFalse(gate.isAudioFailed(),
                "ending the ring resets audio failure state");
        AlarmDeliveryTestSupport.assertFalse(gate.isAudioFailed(9L, "occ-1"),
                "ended occurrence is no longer flagged as audio failed");
        AlarmDeliveryTestSupport.assertEquals("idle audio failed idle ", notifications.toString(),
                "observer is notified when failed ring ends");

        gate.begin(9L, "occ-2", 200L);
        AlarmDeliveryTestSupport.assertFalse(gate.isAudioFailed(),
                "a subsequent ring starts with clean audio state");
    }
}
