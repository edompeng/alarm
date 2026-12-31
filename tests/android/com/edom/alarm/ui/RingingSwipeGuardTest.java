package com.edom.alarm.ui;

import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertEquals;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertFalse;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertTrue;

import com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport;

public final class RingingSwipeGuardTest {

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite("RingingSwipeGuardTest", RingingSwipeGuardTest::run));
    }

    private static void run() {
        testPowerDismissDisabledByDefault();
        testSwipeThresholds();
        testClampsLeftDragWhenSnoozeDisabled();
        testSpringBackOnShortDrags();
        testResetAndLockBehavior();
        testZeroTrackWidthSafety();
    }

    private static void testPowerDismissDisabledByDefault() {
        assertFalse(RingingSwipeGuard.DEFAULT_POWER_DISMISS,
                "new installs must disable power-button dismissal by default");
    }

    private static void testSwipeThresholds() {
        float maxOffset = 200f;

        assertEquals(RingingSwipeGuard.Action.NONE,
                RingingSwipeGuard.evaluateRelease(158f, maxOffset, true),
                "79% right drag must not dismiss");
        assertEquals(RingingSwipeGuard.Action.DISMISS,
                RingingSwipeGuard.evaluateRelease(160f, maxOffset, true),
                "80% right drag triggers dismiss");
        assertEquals(RingingSwipeGuard.Action.DISMISS,
                RingingSwipeGuard.evaluateRelease(250f, maxOffset, true),
                "over-drag right clamps and triggers dismiss");

        assertEquals(RingingSwipeGuard.Action.NONE,
                RingingSwipeGuard.evaluateRelease(-158f, maxOffset, true),
                "79% left drag must not snooze");
        assertEquals(RingingSwipeGuard.Action.SNOOZE,
                RingingSwipeGuard.evaluateRelease(-160f, maxOffset, true),
                "80% left drag triggers snooze when snooze is enabled");
        assertEquals(RingingSwipeGuard.Action.SNOOZE,
                RingingSwipeGuard.evaluateRelease(-250f, maxOffset, true),
                "over-drag left clamps and triggers snooze");
    }

    private static void testClampsLeftDragWhenSnoozeDisabled() {
        float maxOffset = 200f;
        RingingSwipeGuard guard = new RingingSwipeGuard();
        guard.setSnoozeEnabled(false);

        guard.beginDrag();
        float clampedLeft = guard.updateDrag(-180f, maxOffset);
        assertEquals(0f, clampedLeft, "left drag clamps to center when canSnooze is false");
        assertEquals(RingingSwipeGuard.Action.NONE, guard.endDrag(maxOffset),
                "releasing after left drag never snoozes when canSnooze is false");
        assertFalse(guard.shouldSpringBack(), "thumb already at center needs no spring-back");

        assertEquals(RingingSwipeGuard.Action.NONE,
                RingingSwipeGuard.evaluateRelease(-200f, maxOffset, false),
                "static evaluation never triggers snooze when canSnooze is false");

        guard.beginDrag();
        float clampedRight = guard.updateDrag(170f, maxOffset);
        assertEquals(170f, clampedRight, "right drag remains allowed when canSnooze is false");
        assertEquals(RingingSwipeGuard.Action.DISMISS, guard.endDrag(maxOffset),
                "85% right drag still triggers dismiss when canSnooze is false");
    }

    private static void testSpringBackOnShortDrags() {
        float maxOffset = 200f;
        RingingSwipeGuard guard = new RingingSwipeGuard();

        guard.beginDrag();
        guard.updateDrag(100f, maxOffset);
        assertEquals(RingingSwipeGuard.Action.NONE, guard.endDrag(maxOffset),
                "50% right drag does not trigger dismiss");
        assertTrue(guard.shouldSpringBack(), "short right drag requests spring-back to center");

        guard.reset();
        assertFalse(guard.shouldSpringBack(), "reset clears offset to center");

        guard.beginDrag();
        guard.updateDrag(-120f, maxOffset);
        assertEquals(RingingSwipeGuard.Action.NONE, guard.endDrag(maxOffset),
                "60% left drag does not trigger snooze");
        assertTrue(guard.shouldSpringBack(), "short left drag requests spring-back to center");
    }

    private static void testResetAndLockBehavior() {
        float maxOffset = 200f;
        RingingSwipeGuard guard = new RingingSwipeGuard();

        guard.beginDrag();
        guard.updateDrag(-120f, maxOffset);
        guard.setSnoozeEnabled(false);
        assertEquals(0f, guard.getOffsetPx(),
                "disabling snooze mid-drag immediately resets negative offset to center");
        assertFalse(guard.isDragging(), "disabling snooze cancels active left drag");

        guard.setLocked(true);
        guard.beginDrag();
        guard.updateDrag(200f, maxOffset);
        assertEquals(0f, guard.getOffsetPx(), "locked swipe bar ignores drag updates");
        assertEquals(RingingSwipeGuard.Action.NONE, guard.endDrag(maxOffset),
                "locked swipe bar never triggers actions");

        guard.setLocked(false);
        guard.beginDrag();
        guard.updateDrag(150f, maxOffset);
        guard.reset();
        assertEquals(0f, guard.getOffsetPx(), "reset returns thumb offset to center");
        assertFalse(guard.isDragging(), "reset clears dragging state");
    }

    private static void testZeroTrackWidthSafety() {
        assertEquals(0f, RingingSwipeGuard.clampOffset(100f, 0f, true),
                "zero maxOffset clamps safely to 0");
        assertEquals(0f, RingingSwipeGuard.progress(100f, 0f),
                "zero maxOffset produces 0 progress without NaN");
        assertEquals(RingingSwipeGuard.Action.NONE,
                RingingSwipeGuard.evaluateRelease(100f, 0f, true),
                "zero maxOffset never triggers an action");
    }
}
