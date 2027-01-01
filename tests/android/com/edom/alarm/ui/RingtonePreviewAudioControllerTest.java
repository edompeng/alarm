package com.edom.alarm.ui;

import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertEquals;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertFalse;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertTrue;

import com.edom.alarm.core.scheduler.AlarmAudioGate;
import com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

public final class RingtonePreviewAudioControllerTest {

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "RingtonePreviewAudioControllerTest",
                RingtonePreviewAudioControllerTest::run));
    }

    private static void run() {
        testFocusDeniedStopsAndPromptsWithoutCreatingPlayer();
        testFocusRequestExceptionStopsAndPromptsWithoutCreatingPlayer();
        testDoesNotPreemptRingingAlarm();
        testRingingAlarmInterruptsActivePreview();
        testCancelOrStopReleasesPlayerAndAbandonsFocusOnce();
        testAudioFocusLossStopsPreview();
        testStaleFocusLossDoesNotStopNewerSession();
        testPlayerSetupFailureAbandonsFocusAndPromptsError();
    }

    private static final class RecordingUi implements RingtonePreviewAudioController.UiCallbacks {
        int startedCount;
        int stoppedCount;
        int focusDeniedCount;
        int previewErrorCount;

        @Override
        public void onPreviewStarted() {
            startedCount++;
        }

        @Override
        public void onPreviewStopped() {
            stoppedCount++;
        }

        @Override
        public void onFocusDenied() {
            focusDeniedCount++;
        }

        @Override
        public void onPreviewError() {
            previewErrorCount++;
        }
    }

    private static final class FakeFocusGateway implements RingtonePreviewAudioController.FocusGateway {
        boolean grantFocus = true;
        boolean throwOnRequest = false;
        int requestCount;
        int abandonCount;
        final List<RingtonePreviewAudioController.FocusChangeListener> listeners = new ArrayList<>();

        @Override
        public RingtonePreviewAudioController.FocusSession requestFocus(
                RingtonePreviewAudioController.FocusChangeListener listener) {
            requestCount++;
            listeners.add(listener);
            if (throwOnRequest) {
                throw new IllegalStateException("AudioManager unavailable");
            }
            if (!grantFocus) {
                return null;
            }
            return () -> abandonCount++;
        }
    }

    private static void setGateRinging(AlarmAudioGate gate, long alarmId, String occurrenceId) {
        try {
            Method begin = AlarmAudioGate.class.getDeclaredMethod(
                    "begin", long.class, String.class, long.class);
            begin.setAccessible(true);
            begin.invoke(gate, alarmId, occurrenceId, 1_000L);
        } catch (Exception e) {
            throw new AssertionError("Failed to invoke AlarmAudioGate.begin", e);
        }
    }

    private static void clearGateRinging(AlarmAudioGate gate, long alarmId, String occurrenceId) {
        try {
            Method end = AlarmAudioGate.class.getDeclaredMethod(
                    "end", long.class, String.class);
            end.setAccessible(true);
            end.invoke(gate, alarmId, occurrenceId);
        } catch (Exception e) {
            throw new AssertionError("Failed to invoke AlarmAudioGate.end", e);
        }
    }

    private static void testFocusDeniedStopsAndPromptsWithoutCreatingPlayer() {
        AlarmAudioGate gate = new AlarmAudioGate();
        FakeFocusGateway focus = new FakeFocusGateway();
        focus.grantFocus = false;
        RecordingUi ui = new RecordingUi();
        RingtonePreviewAudioController controller =
                new RingtonePreviewAudioController(gate, focus, ui);

        int[] playerCreated = {0};
        RingtonePreviewAudioController.StartOutcome outcome = controller.start(sessionId -> {
            playerCreated[0]++;
            return () -> {};
        });

        assertEquals(RingtonePreviewAudioController.StartOutcome.FOCUS_DENIED, outcome,
                "denied audio focus must report FOCUS_DENIED");
        assertEquals(1, focus.requestCount, "audio focus must be requested once");
        assertEquals(0, playerCreated[0], "player must never be created when audio focus is denied");
        assertEquals(0, focus.abandonCount, "denied focus must not be abandoned");
        assertEquals(0, ui.startedCount, "UI must not enter playing state when focus is denied");
        assertTrue(ui.stoppedCount >= 1, "UI must be reset to stopped state when focus is denied");
        assertEquals(1, ui.focusDeniedCount, "UI must prompt the user when focus is denied");
        assertEquals(0, ui.previewErrorCount, "focus denial must not trigger generic preview error");
        assertFalse(controller.isActive(), "controller must remain inactive when focus is denied");
    }

    private static void testFocusRequestExceptionStopsAndPromptsWithoutCreatingPlayer() {
        AlarmAudioGate gate = new AlarmAudioGate();
        FakeFocusGateway focus = new FakeFocusGateway();
        focus.throwOnRequest = true;
        RecordingUi ui = new RecordingUi();
        RingtonePreviewAudioController controller =
                new RingtonePreviewAudioController(gate, focus, ui);

        int[] playerCreated = {0};
        RingtonePreviewAudioController.StartOutcome outcome = controller.start(sessionId -> {
            playerCreated[0]++;
            return () -> {};
        });

        assertEquals(RingtonePreviewAudioController.StartOutcome.FOCUS_DENIED, outcome,
                "exception from requestAudioFocus must report FOCUS_DENIED");
        assertEquals(0, playerCreated[0], "player must not be created if requestAudioFocus throws");
        assertEquals(1, ui.focusDeniedCount, "UI must prompt the user if requestAudioFocus throws");
        assertFalse(controller.isActive(), "controller must remain inactive after focus exception");
    }

    private static void testDoesNotPreemptRingingAlarm() {
        AlarmAudioGate gate = new AlarmAudioGate();
        setGateRinging(gate, 42L, "occ-ringing");
        FakeFocusGateway focus = new FakeFocusGateway();
        RecordingUi ui = new RecordingUi();
        RingtonePreviewAudioController controller =
                new RingtonePreviewAudioController(gate, focus, ui);

        int[] playerCreated = {0};
        RingtonePreviewAudioController.StartOutcome outcome = controller.start(sessionId -> {
            playerCreated[0]++;
            return () -> {};
        });

        assertEquals(RingtonePreviewAudioController.StartOutcome.BLOCKED_BY_RINGING_ALARM, outcome,
                "preview must be blocked while an alarm is ringing");
        assertEquals(0, focus.requestCount,
                "preview must NOT request audio focus while an alarm is ringing");
        assertEquals(0, playerCreated[0],
                "preview must NOT create a player while an alarm is ringing");
        assertEquals(0, ui.focusDeniedCount,
                "ringing alarm block must not show focus-denied toast");
        assertEquals(0, ui.previewErrorCount,
                "ringing alarm block must not show preview error toast");
        assertFalse(controller.isActive(), "controller must remain inactive during ringing alarm");

        clearGateRinging(gate, 42L, "occ-ringing");
    }

    private static void testRingingAlarmInterruptsActivePreview() {
        AlarmAudioGate gate = new AlarmAudioGate();
        FakeFocusGateway focus = new FakeFocusGateway();
        RecordingUi ui = new RecordingUi();
        RingtonePreviewAudioController controller =
                new RingtonePreviewAudioController(gate, focus, ui);

        int[] playerReleased = {0};
        long[] capturedSession = {0};
        RingtonePreviewAudioController.StartOutcome outcome = controller.start(sessionId -> {
            capturedSession[0] = sessionId;
            return () -> playerReleased[0]++;
        });

        assertEquals(RingtonePreviewAudioController.StartOutcome.STARTED, outcome,
                "preview starts when idle and focus is granted");
        assertTrue(controller.canStartPrepared(capturedSession[0]),
                "prepared callback may start while active and not ringing");

        gate.observe(() -> {
            if (gate.isRinging()) {
                controller.stop();
            }
        });

        setGateRinging(gate, 99L, "occ-live");
        assertFalse(controller.canStartPrepared(capturedSession[0]),
                "prepared callback must not start once an alarm begins ringing");
        assertFalse(controller.isActive(), "ringing alarm must stop active preview");
        assertEquals(1, playerReleased[0], "ringing alarm must release active preview player");
        assertEquals(1, focus.abandonCount, "ringing alarm must abandon preview audio focus");
    }

    private static void testCancelOrStopReleasesPlayerAndAbandonsFocusOnce() {
        AlarmAudioGate gate = new AlarmAudioGate();
        FakeFocusGateway focus = new FakeFocusGateway();
        RecordingUi ui = new RecordingUi();
        RingtonePreviewAudioController controller =
                new RingtonePreviewAudioController(gate, focus, ui);

        int[] playerReleased = {0};
        long[] capturedSession = {0};
        RingtonePreviewAudioController.StartOutcome outcome = controller.start(sessionId -> {
            capturedSession[0] = sessionId;
            return () -> playerReleased[0]++;
        });

        assertEquals(RingtonePreviewAudioController.StartOutcome.STARTED, outcome,
                "preview should start when focus is granted");
        assertTrue(controller.isActive(), "controller should be active after start");
        assertEquals(1, ui.startedCount, "UI should reflect started state");

        // User cancels / stops preview (e.g. Stop button, Cancel button, onPause, timeout).
        controller.stop();
        assertFalse(controller.isActive(), "controller must be inactive after cancel/stop");
        assertFalse(controller.canStartPrepared(capturedSession[0]),
                "in-flight prepareAsync must not start after cancellation");
        assertEquals(1, playerReleased[0], "player must be released on cancel/stop");
        assertEquals(1, focus.abandonCount, "audio focus must be abandoned on cancel/stop");

        // Repeated stop (e.g. Cancel followed by onPause) must be idempotent.
        controller.stop();
        assertEquals(1, playerReleased[0], "repeated stop must not double-release player");
        assertEquals(1, focus.abandonCount, "repeated stop must not double-abandon audio focus");
    }

    private static void testAudioFocusLossStopsPreview() {
        AlarmAudioGate gate = new AlarmAudioGate();
        FakeFocusGateway focus = new FakeFocusGateway();
        RecordingUi ui = new RecordingUi();
        RingtonePreviewAudioController controller =
                new RingtonePreviewAudioController(gate, focus, ui);

        int[] playerReleased = {0};
        controller.start(sessionId -> () -> playerReleased[0]++);

        // Ducking / gain must not stop preview.
        focus.listeners.get(0).onFocusChange(
                RingtonePreviewAudioController.FocusChange.LOSS_TRANSIENT_CAN_DUCK);
        focus.listeners.get(0).onFocusChange(
                RingtonePreviewAudioController.FocusChange.GAIN);
        assertTrue(controller.isActive(), "GAIN and CAN_DUCK must not stop preview");
        assertEquals(0, playerReleased[0], "player must stay alive on GAIN/CAN_DUCK");

        // Transient focus loss must stop preview and abandon focus.
        focus.listeners.get(0).onFocusChange(
                RingtonePreviewAudioController.FocusChange.LOSS_TRANSIENT);
        assertFalse(controller.isActive(), "AUDIOFOCUS_LOSS_TRANSIENT must stop preview");
        assertEquals(1, playerReleased[0], "AUDIOFOCUS_LOSS_TRANSIENT must release player");
        assertEquals(1, focus.abandonCount, "AUDIOFOCUS_LOSS_TRANSIENT must abandon focus");

        // Permanent focus loss on a new session must also stop preview.
        controller.start(sessionId -> () -> playerReleased[0]++);
        assertTrue(controller.isActive(), "second preview session should start cleanly");
        focus.listeners.get(1).onFocusChange(
                RingtonePreviewAudioController.FocusChange.LOSS);
        assertFalse(controller.isActive(), "AUDIOFOCUS_LOSS must stop preview");
        assertEquals(2, playerReleased[0], "AUDIOFOCUS_LOSS must release player");
        assertEquals(2, focus.abandonCount, "AUDIOFOCUS_LOSS must abandon focus");
    }

    private static void testStaleFocusLossDoesNotStopNewerSession() {
        AlarmAudioGate gate = new AlarmAudioGate();
        FakeFocusGateway focus = new FakeFocusGateway();
        RecordingUi ui = new RecordingUi();
        RingtonePreviewAudioController controller =
                new RingtonePreviewAudioController(gate, focus, ui);

        int[] firstReleased = {0};
        int[] secondReleased = {0};
        controller.start(sessionId -> () -> firstReleased[0]++);
        controller.stop();
        controller.start(sessionId -> () -> secondReleased[0]++);

        // Stale focus loss from session 1 arrives after session 2 started.
        focus.listeners.get(0).onFocusChange(RingtonePreviewAudioController.FocusChange.LOSS);

        assertTrue(controller.isActive(), "stale focus loss must not stop newer preview session");
        assertEquals(1, firstReleased[0], "first player released once");
        assertEquals(0, secondReleased[0], "second player must remain active");
        assertEquals(1, focus.abandonCount, "only first focus session abandoned so far");
    }

    private static void testPlayerSetupFailureAbandonsFocusAndPromptsError() {
        AlarmAudioGate gate = new AlarmAudioGate();
        FakeFocusGateway focus = new FakeFocusGateway();
        RecordingUi ui = new RecordingUi();
        RingtonePreviewAudioController controller =
                new RingtonePreviewAudioController(gate, focus, ui);

        RingtonePreviewAudioController.StartOutcome outcome = controller.start(sessionId -> {
            throw new IOException("corrupt audio");
        });

        assertEquals(RingtonePreviewAudioController.StartOutcome.PLAYER_FAILED, outcome,
                "MediaPlayer setup failure must report PLAYER_FAILED");
        assertEquals(1, focus.requestCount, "focus was requested before player setup");
        assertEquals(1, focus.abandonCount, "granted focus must be abandoned on player failure");
        assertEquals(1, ui.previewErrorCount, "UI must prompt preview error on player failure");
        assertEquals(0, ui.focusDeniedCount, "player failure must not prompt focus denied");
        assertFalse(controller.isActive(), "controller must be inactive after player failure");
    }
}
