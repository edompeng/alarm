package com.edom.alarm.ui;

/**
 * Pure-Java guard logic for {@link RingingSwipeBar} and default power-button
 * dismiss policy. Kept free of Android framework dependencies so JVM policy
 * tests can verify thresholds, clamping, spring-back, and defaults directly.
 */
public final class RingingSwipeGuard {

    /**
     * New installs disable hardware power-button alarm dismissal by default so
     * a sleepy power-key press cannot silently stop an active alarm.
     */
    public static final boolean DEFAULT_POWER_DISMISS = false;

    /**
     * Minimum directional travel fraction (80% of half-track travel from center
     * to either edge) required to commit a snooze or dismiss action.
     */
    public static final float TRIGGER_THRESHOLD = 0.80f;

    public enum Action {
        NONE,
        SNOOZE,
        DISMISS
    }

    public enum HitZone {
        NONE,
        SNOOZE,
        THUMB,
        DISMISS
    }

    private boolean snoozeEnabled = true;
    private boolean locked;
    private boolean dragging;
    private boolean touchGestureCancelled;
    private float offsetPx;
    private HitZone pendingTapZone = HitZone.NONE;
    private Action armedAction = Action.NONE;

    public boolean isSnoozeEnabled() {
        return snoozeEnabled;
    }

    public void setSnoozeEnabled(boolean enabled) {
        this.snoozeEnabled = enabled;
        if (!enabled) {
            if (offsetPx < 0f) {
                offsetPx = 0f;
                dragging = false;
            }
            if (pendingTapZone == HitZone.SNOOZE) {
                pendingTapZone = HitZone.NONE;
            }
            if (armedAction == Action.SNOOZE) {
                armedAction = Action.NONE;
            }
        }
    }

    public boolean isLocked() {
        return locked;
    }

    public void setLocked(boolean locked) {
        this.locked = locked;
        if (locked) {
            dragging = false;
            touchGestureCancelled = false;
            pendingTapZone = HitZone.NONE;
            armedAction = Action.NONE;
        }
    }

    public boolean isDragging() {
        return dragging;
    }

    public boolean isTouchGestureCancelled() {
        return touchGestureCancelled;
    }

    /**
     * Marks the start of a fresh single-pointer touch gesture, clearing any
     * prior multi-touch cancellation latch.
     */
    public void beginSinglePointerTouch() {
        touchGestureCancelled = false;
    }

    /**
     * Cancels the current drag or tap gesture when multi-touch is detected and
     * latches cancellation until the next single-pointer {@code ACTION_DOWN}.
     */
    public void cancelTouchGesture() {
        touchGestureCancelled = true;
        dragging = false;
        pendingTapZone = HitZone.NONE;
    }

    public float getOffsetPx() {
        return offsetPx;
    }

    public HitZone getPendingTapZone() {
        return pendingTapZone;
    }

    public Action getArmedAction() {
        return armedAction;
    }

    public void beginDrag() {
        if (locked || touchGestureCancelled) {
            return;
        }
        pendingTapZone = HitZone.NONE;
        dragging = true;
    }

    /**
     * Starts tracking a single-pointer tap inside the left snooze or right
     * dismiss zone. Returns {@code true} if the zone is actionable.
     */
    public boolean beginTap(HitZone zone) {
        if (locked || touchGestureCancelled || zone == null || zone == HitZone.NONE || zone == HitZone.THUMB) {
            pendingTapZone = HitZone.NONE;
            return false;
        }
        if (zone == HitZone.SNOOZE && !snoozeEnabled) {
            pendingTapZone = HitZone.NONE;
            return false;
        }
        dragging = false;
        pendingTapZone = zone;
        return true;
    }

    /** Cancels any in-progress side-zone tap without triggering an action. */
    public void cancelTap() {
        pendingTapZone = HitZone.NONE;
    }

    /**
     * Evaluates a pointer release for an active side-zone tap. Triggers the
     * zone's action only when unlocked, released in the same zone, and pointer
     * movement remained within {@code touchSlopPx}.
     */
    public Action endTap(HitZone releaseZone, float deltaX, float deltaY, float touchSlopPx) {
        HitZone downZone = pendingTapZone;
        pendingTapZone = HitZone.NONE;
        if (locked || touchGestureCancelled || downZone == HitZone.NONE || releaseZone != downZone) {
            return Action.NONE;
        }
        if (touchSlopPx < 0f || Float.isNaN(touchSlopPx) || Float.isNaN(deltaX) || Float.isNaN(deltaY)) {
            return Action.NONE;
        }
        float distanceSq = deltaX * deltaX + deltaY * deltaY;
        if (distanceSq > touchSlopPx * touchSlopPx) {
            return Action.NONE;
        }
        if (downZone == HitZone.SNOOZE) {
            return snoozeEnabled ? Action.SNOOZE : Action.NONE;
        }
        if (downZone == HitZone.DISMISS) {
            return Action.DISMISS;
        }
        return Action.NONE;
    }

    /**
     * Arms an action for keyboard/D-pad confirmation. Returns {@code true} when
     * the requested action is valid and unlocked.
     */
    public boolean armAction(Action action) {
        if (locked || action == null || action == Action.NONE) {
            return false;
        }
        if (action == Action.SNOOZE && !snoozeEnabled) {
            return false;
        }
        armedAction = action;
        return true;
    }

    /** Clears any armed keyboard selection (e.g., on focus loss). */
    public void clearArmedAction() {
        armedAction = Action.NONE;
    }

    /**
     * Confirms the currently armed keyboard action. When snooze is disabled and
     * no action has been explicitly armed yet, confirming triggers
     * {@link Action#DISMISS} directly.
     */
    public Action confirmArmedAction() {
        if (locked) {
            return Action.NONE;
        }
        if (armedAction == Action.SNOOZE) {
            armedAction = Action.NONE;
            return snoozeEnabled ? Action.SNOOZE : Action.NONE;
        }
        if (armedAction == Action.DISMISS) {
            armedAction = Action.NONE;
            return Action.DISMISS;
        }
        return snoozeEnabled ? Action.NONE : Action.DISMISS;
    }

    /**
     * Updates the current thumb offset clamped to valid travel bounds for the
     * current {@code snoozeEnabled} state.
     */
    public float updateDrag(float rawOffsetPx, float maxOffsetPx) {
        if (locked || touchGestureCancelled || !dragging) {
            return offsetPx;
        }
        offsetPx = clampOffset(rawOffsetPx, maxOffsetPx, snoozeEnabled);
        return offsetPx;
    }

    /**
     * Evaluates a pointer release and returns the triggered action (if any).
     * When {@link Action#NONE} is returned, the caller should animate the thumb
     * back to center if {@link #shouldSpringBack()} is {@code true}.
     */
    public Action endDrag(float maxOffsetPx) {
        if (locked || touchGestureCancelled || !dragging) {
            dragging = false;
            return Action.NONE;
        }
        dragging = false;
        return evaluateRelease(offsetPx, maxOffsetPx, snoozeEnabled);
    }

    public boolean shouldSpringBack() {
        return Math.abs(offsetPx) > 0.0001f;
    }

    public void setOffsetPx(float offsetPx, float maxOffsetPx) {
        this.offsetPx = clampOffset(offsetPx, maxOffsetPx, snoozeEnabled);
    }

    /** Resets drag, tap, and keyboard armed state and returns the thumb offset to center. */
    public void reset() {
        dragging = false;
        touchGestureCancelled = false;
        offsetPx = 0f;
        pendingTapZone = HitZone.NONE;
        armedAction = Action.NONE;
    }

    /**
     * Resolves a horizontal pointer coordinate inside {@code [trackLeft, trackRight]}
     * into the centered thumb drag zone, left snooze tap zone (when enabled),
     * right dismiss tap zone, or {@link HitZone#NONE}.
     */
    public static HitZone resolveHitZone(
            float touchX,
            float trackLeft,
            float trackRight,
            float thumbCenterX,
            float thumbHitRadius,
            boolean snoozeEnabled) {
        if (trackRight <= trackLeft
                || thumbHitRadius < 0f
                || Float.isNaN(touchX)
                || Float.isNaN(trackLeft)
                || Float.isNaN(trackRight)
                || Float.isNaN(thumbCenterX)
                || Float.isNaN(thumbHitRadius)) {
            return HitZone.NONE;
        }
        if (touchX < trackLeft || touchX > trackRight) {
            return HitZone.NONE;
        }
        if (Math.abs(touchX - thumbCenterX) <= thumbHitRadius) {
            return HitZone.THUMB;
        }
        if (touchX < thumbCenterX) {
            return snoozeEnabled ? HitZone.SNOOZE : HitZone.NONE;
        }
        return HitZone.DISMISS;
    }

    /**
     * Clamps {@code rawOffsetPx} into {@code [-maxOffsetPx, +maxOffsetPx]} when
     * snooze is enabled, or {@code [0, +maxOffsetPx]} when snooze is disabled.
     */
    public static float clampOffset(float rawOffsetPx, float maxOffsetPx, boolean snoozeEnabled) {
        if (maxOffsetPx <= 0f || Float.isNaN(rawOffsetPx) || Float.isNaN(maxOffsetPx)) {
            return 0f;
        }
        float minOffset = snoozeEnabled ? -maxOffsetPx : 0f;
        if (rawOffsetPx < minOffset) {
            return minOffset;
        }
        if (rawOffsetPx > maxOffsetPx) {
            return maxOffsetPx;
        }
        return rawOffsetPx;
    }

    /**
     * Normalized directional progress in {@code [-1, +1]} (negative = left /
     * snooze, positive = right / dismiss).
     */
    public static float progress(float offsetPx, float maxOffsetPx) {
        if (maxOffsetPx <= 0f || Float.isNaN(offsetPx) || Float.isNaN(maxOffsetPx)) {
            return 0f;
        }
        float ratio = offsetPx / maxOffsetPx;
        if (ratio < -1f) {
            return -1f;
        }
        if (ratio > 1f) {
            return 1f;
        }
        return ratio;
    }

    /**
     * Determines whether releasing at {@code offsetPx} crosses the 80% trigger
     * threshold in either allowed direction.
     */
    public static Action evaluateRelease(float offsetPx, float maxOffsetPx, boolean snoozeEnabled) {
        float clamped = clampOffset(offsetPx, maxOffsetPx, snoozeEnabled);
        float ratio = progress(clamped, maxOffsetPx);
        if (ratio >= TRIGGER_THRESHOLD) {
            return Action.DISMISS;
        }
        if (snoozeEnabled && ratio <= -TRIGGER_THRESHOLD) {
            return Action.SNOOZE;
        }
        return Action.NONE;
    }
}
