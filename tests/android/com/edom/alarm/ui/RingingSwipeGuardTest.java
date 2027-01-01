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
        testTapZoneRouting();
        testTapConfirmationAndSlop();
        testKeyboardArmAndConfirm();
        testMultiTouchCancelsGestureUntilNextSinglePointerDown();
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
        assertEquals(RingingSwipeGuard.HitZone.NONE,
                RingingSwipeGuard.resolveHitZone(50f, 100f, 100f, 100f, 20f, true),
                "zero track width resolves safely to NONE");
    }

    private static void testTapZoneRouting() {
        float trackLeft = 0f;
        float trackRight = 600f;
        float thumbCenterX = 300f;
        float thumbHitRadius = 60f;

        assertEquals(RingingSwipeGuard.HitZone.SNOOZE,
                RingingSwipeGuard.resolveHitZone(100f, trackLeft, trackRight, thumbCenterX, thumbHitRadius, true),
                "left zone resolves to SNOOZE when snooze is enabled");
        assertEquals(RingingSwipeGuard.HitZone.NONE,
                RingingSwipeGuard.resolveHitZone(100f, trackLeft, trackRight, thumbCenterX, thumbHitRadius, false),
                "left zone resolves to NONE when snooze is disabled");
        assertEquals(RingingSwipeGuard.HitZone.THUMB,
                RingingSwipeGuard.resolveHitZone(300f, trackLeft, trackRight, thumbCenterX, thumbHitRadius, true),
                "center touch resolves to THUMB");
        assertEquals(RingingSwipeGuard.HitZone.THUMB,
                RingingSwipeGuard.resolveHitZone(240f, trackLeft, trackRight, thumbCenterX, thumbHitRadius, true),
                "touch on thumb hit boundary resolves to THUMB");
        assertEquals(RingingSwipeGuard.HitZone.DISMISS,
                RingingSwipeGuard.resolveHitZone(500f, trackLeft, trackRight, thumbCenterX, thumbHitRadius, true),
                "right zone resolves to DISMISS");
        assertEquals(RingingSwipeGuard.HitZone.DISMISS,
                RingingSwipeGuard.resolveHitZone(500f, trackLeft, trackRight, thumbCenterX, thumbHitRadius, false),
                "right zone still resolves to DISMISS when snooze is disabled");
        assertEquals(RingingSwipeGuard.HitZone.NONE,
                RingingSwipeGuard.resolveHitZone(-1f, trackLeft, trackRight, thumbCenterX, thumbHitRadius, true),
                "touch outside left track bound resolves to NONE");
        assertEquals(RingingSwipeGuard.HitZone.NONE,
                RingingSwipeGuard.resolveHitZone(601f, trackLeft, trackRight, thumbCenterX, thumbHitRadius, true),
                "touch outside right track bound resolves to NONE");
    }

    private static void testTapConfirmationAndSlop() {
        float touchSlop = 24f;
        RingingSwipeGuard guard = new RingingSwipeGuard();

        assertTrue(guard.beginTap(RingingSwipeGuard.HitZone.SNOOZE),
                "snooze zone tap starts when enabled");
        assertEquals(RingingSwipeGuard.HitZone.SNOOZE, guard.getPendingTapZone(),
                "pending tap zone tracks active snooze tap");
        assertEquals(RingingSwipeGuard.Action.SNOOZE,
                guard.endTap(RingingSwipeGuard.HitZone.SNOOZE, 10f, -8f, touchSlop),
                "releasing in snooze zone within touch slop triggers SNOOZE");
        assertEquals(RingingSwipeGuard.HitZone.NONE, guard.getPendingTapZone(),
                "ending tap clears pending tap zone");

        assertTrue(guard.beginTap(RingingSwipeGuard.HitZone.DISMISS),
                "dismiss zone tap starts");
        assertEquals(RingingSwipeGuard.Action.DISMISS,
                guard.endTap(RingingSwipeGuard.HitZone.DISMISS, 24f, 0f, touchSlop),
                "releasing in dismiss zone at touch slop boundary triggers DISMISS");

        assertTrue(guard.beginTap(RingingSwipeGuard.HitZone.DISMISS),
                "dismiss zone tap starts before slop overflow");
        assertEquals(RingingSwipeGuard.Action.NONE,
                guard.endTap(RingingSwipeGuard.HitZone.DISMISS, 25f, 0f, touchSlop),
                "exceeding touch slop cancels tap");

        assertTrue(guard.beginTap(RingingSwipeGuard.HitZone.DISMISS),
                "dismiss zone tap starts before zone drift");
        assertEquals(RingingSwipeGuard.Action.NONE,
                guard.endTap(RingingSwipeGuard.HitZone.THUMB, 5f, 0f, touchSlop),
                "releasing in a different zone cancels tap");

        guard.setSnoozeEnabled(false);
        assertFalse(guard.beginTap(RingingSwipeGuard.HitZone.SNOOZE),
                "left-zone tap is blocked when snooze is disabled");
        assertEquals(RingingSwipeGuard.Action.NONE,
                guard.endTap(RingingSwipeGuard.HitZone.SNOOZE, 0f, 0f, touchSlop),
                "disabled snooze never triggers snooze tap");

        guard.setSnoozeEnabled(true);
        guard.setLocked(true);
        assertFalse(guard.beginTap(RingingSwipeGuard.HitZone.DISMISS),
                "locked guard rejects side-zone taps");
        assertEquals(RingingSwipeGuard.Action.NONE,
                guard.endTap(RingingSwipeGuard.HitZone.DISMISS, 0f, 0f, touchSlop),
                "locked guard never triggers tap action");
    }

    private static void testKeyboardArmAndConfirm() {
        RingingSwipeGuard guard = new RingingSwipeGuard();

        assertEquals(RingingSwipeGuard.Action.NONE, guard.getArmedAction(),
                "armed keyboard action starts as NONE");
        assertEquals(RingingSwipeGuard.Action.NONE, guard.confirmArmedAction(),
                "confirming without an armed selection does nothing when snooze is enabled");

        assertTrue(guard.armAction(RingingSwipeGuard.Action.SNOOZE),
                "DPAD_LEFT arms SNOOZE when snooze is enabled");
        assertEquals(RingingSwipeGuard.Action.SNOOZE, guard.getArmedAction(),
                "armed action reflects SNOOZE");
        assertEquals(RingingSwipeGuard.Action.SNOOZE, guard.confirmArmedAction(),
                "confirm triggers armed SNOOZE");
        assertEquals(RingingSwipeGuard.Action.NONE, guard.getArmedAction(),
                "confirm clears armed state");

        assertTrue(guard.armAction(RingingSwipeGuard.Action.SNOOZE),
                "arm SNOOZE before switching");
        assertTrue(guard.armAction(RingingSwipeGuard.Action.DISMISS),
                "DPAD_RIGHT switches armed selection to DISMISS");
        assertEquals(RingingSwipeGuard.Action.DISMISS, guard.confirmArmedAction(),
                "confirm triggers switched DISMISS selection");

        assertTrue(guard.armAction(RingingSwipeGuard.Action.DISMISS),
                "arm DISMISS before focus loss");
        guard.clearArmedAction();
        assertEquals(RingingSwipeGuard.Action.NONE, guard.getArmedAction(),
                "focus loss clears armed selection");

        assertTrue(guard.armAction(RingingSwipeGuard.Action.SNOOZE),
                "arm SNOOZE before disabling snooze");
        guard.setSnoozeEnabled(false);
        assertEquals(RingingSwipeGuard.Action.NONE, guard.getArmedAction(),
                "disabling snooze clears armed SNOOZE");
        assertFalse(guard.armAction(RingingSwipeGuard.Action.SNOOZE),
                "DPAD_LEFT cannot arm SNOOZE when snooze is disabled");
        assertEquals(RingingSwipeGuard.Action.DISMISS, guard.confirmArmedAction(),
                "confirm triggers DISMISS directly when snooze is disabled");

        guard.setSnoozeEnabled(true);
        assertTrue(guard.armAction(RingingSwipeGuard.Action.DISMISS),
                "arm DISMISS before reset");
        guard.reset();
        assertEquals(RingingSwipeGuard.Action.NONE, guard.getArmedAction(),
                "reset clears armed keyboard selection");

        assertTrue(guard.armAction(RingingSwipeGuard.Action.DISMISS),
                "arm DISMISS before lock");
        guard.setLocked(true);
        assertEquals(RingingSwipeGuard.Action.NONE, guard.getArmedAction(),
                "locking clears armed keyboard selection");
        assertFalse(guard.armAction(RingingSwipeGuard.Action.DISMISS),
                "locked guard ignores keyboard arming");
        assertEquals(RingingSwipeGuard.Action.NONE, guard.confirmArmedAction(),
                "locked guard ignores keyboard confirmation");
    }

    private static void testMultiTouchCancelsGestureUntilNextSinglePointerDown() {
        float maxOffset = 200f;
        float touchSlop = 24f;
        RingingSwipeGuard guard = new RingingSwipeGuard();

        // Simulate center thumb press followed by second finger pressing on the right
        // and first finger lifting (pointer handoff).
        guard.beginSinglePointerTouch();
        guard.beginDrag();
        guard.updateDrag(80f, maxOffset);
        assertTrue(guard.isDragging(), "single-pointer center press starts drag");

        // Second finger lands (ACTION_POINTER_DOWN): cancels active gesture.
        guard.cancelTouchGesture();
        assertTrue(guard.isTouchGestureCancelled(), "multi-touch latches gesture cancellation");
        assertFalse(guard.isDragging(), "multi-touch cancels active thumb drag");
        assertTrue(guard.shouldSpringBack(), "cancelled mid-drag thumb still requests spring-back");

        // First finger lifts (ACTION_POINTER_UP) and second finger moves/releases on right.
        assertEquals(80f, guard.updateDrag(200f, maxOffset),
                "pointer handoff move must not jump thumb offset after multi-touch cancel");
        assertEquals(RingingSwipeGuard.Action.NONE, guard.endDrag(maxOffset),
                "pointer handoff release must not dismiss alarm");

        // Subsequent drag/tap attempts remain blocked until the next single-pointer DOWN.
        guard.beginDrag();
        assertFalse(guard.isDragging(), "cannot start drag while multi-touch cancel latch is active");
        assertFalse(guard.beginTap(RingingSwipeGuard.HitZone.DISMISS),
                "cannot start right-zone tap while multi-touch cancel latch is active");
        assertEquals(RingingSwipeGuard.Action.NONE,
                guard.endTap(RingingSwipeGuard.HitZone.DISMISS, 0f, 0f, touchSlop),
                "blocked tap never triggers dismiss");

        // Keyboard controls remain unaffected even while touch gesture is cancelled.
        assertTrue(guard.armAction(RingingSwipeGuard.Action.SNOOZE),
                "keyboard arming remains available during touch cancellation");
        assertEquals(RingingSwipeGuard.Action.SNOOZE, guard.confirmArmedAction(),
                "keyboard confirmation remains available during touch cancellation");

        // Next single-pointer DOWN clears the multi-touch cancel latch and restores single-finger drag.
        guard.setOffsetPx(0f, maxOffset);
        guard.beginSinglePointerTouch();
        assertFalse(guard.isTouchGestureCancelled(),
                "next single-pointer DOWN clears multi-touch cancel latch");
        guard.beginDrag();
        assertTrue(guard.isDragging(), "single-pointer drag resumes on next DOWN");
        guard.updateDrag(180f, maxOffset);
        assertEquals(RingingSwipeGuard.Action.DISMISS, guard.endDrag(maxOffset),
                "subsequent single-pointer drag still dismisses normally");

        // Side-zone tap interrupted by a second finger must also cancel without firing.
        guard.reset();
        guard.beginSinglePointerTouch();
        assertTrue(guard.beginTap(RingingSwipeGuard.HitZone.DISMISS),
                "single-pointer dismiss tap starts");
        guard.cancelTouchGesture();
        assertEquals(RingingSwipeGuard.HitZone.NONE, guard.getPendingTapZone(),
                "multi-touch clears pending side-zone tap");
        assertEquals(RingingSwipeGuard.Action.NONE,
                guard.endTap(RingingSwipeGuard.HitZone.DISMISS, 0f, 0f, touchSlop),
                "multi-touch interrupted tap must not dismiss");

        guard.beginSinglePointerTouch();
        assertTrue(guard.beginTap(RingingSwipeGuard.HitZone.SNOOZE),
                "next single-pointer DOWN allows fresh tap");
        assertEquals(RingingSwipeGuard.Action.SNOOZE,
                guard.endTap(RingingSwipeGuard.HitZone.SNOOZE, 4f, -4f, touchSlop),
                "fresh single-pointer snooze tap triggers normally");
    }
}
