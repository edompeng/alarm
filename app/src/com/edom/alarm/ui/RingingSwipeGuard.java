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

    private boolean snoozeEnabled = true;
    private boolean locked;
    private boolean dragging;
    private float offsetPx;

    public boolean isSnoozeEnabled() {
        return snoozeEnabled;
    }

    public void setSnoozeEnabled(boolean enabled) {
        this.snoozeEnabled = enabled;
        if (!enabled && offsetPx < 0f) {
            offsetPx = 0f;
            dragging = false;
        }
    }

    public boolean isLocked() {
        return locked;
    }

    public void setLocked(boolean locked) {
        this.locked = locked;
        if (locked) {
            dragging = false;
        }
    }

    public boolean isDragging() {
        return dragging;
    }

    public float getOffsetPx() {
        return offsetPx;
    }

    public void beginDrag() {
        if (locked) {
            return;
        }
        dragging = true;
    }

    /**
     * Updates the current thumb offset clamped to valid travel bounds for the
     * current {@code snoozeEnabled} state.
     */
    public float updateDrag(float rawOffsetPx, float maxOffsetPx) {
        if (locked || !dragging) {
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
        if (locked || !dragging) {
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

    /** Resets drag state and returns the thumb offset to center. */
    public void reset() {
        dragging = false;
        offsetPx = 0f;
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
