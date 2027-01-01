package com.edom.alarm.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Bundle;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.DecelerateInterpolator;
import com.edom.alarm.R;

/**
 * Pill-shaped bidirectional swipe control for {@link RingingActivity}.
 *
 * <p>Users drag the centered mint-teal thumb past 80% of the directional travel
 * distance to snooze (left) or dismiss (right). Early releases animate back to
 * center. Assistive technology users can trigger either action directly through
 * custom TalkBack accessibility actions.
 */
public final class RingingSwipeBar extends View {

    public interface OnSwipeActionListener {
        void onSnooze();

        void onDismiss();
    }

    private static final int COLOR_TRACK_BG = 0xFF112B2E;
    private static final int COLOR_TRACK_BORDER = 0xFF52818A;
    private static final int COLOR_THUMB_BG = 0xFF6FF7D0;
    private static final int COLOR_THUMB_ICON = 0xFF031618;
    private static final int COLOR_SNOOZE_TEXT = 0xFF6FF7D0;
    private static final int COLOR_DISMISS_TEXT = 0xFFF2F7F6;
    private static final int COLOR_SNOOZE_FILL = 0x266FF7D0;
    private static final int COLOR_DISMISS_FILL = 0x26F2F7F6;

    private static final long SPRING_BACK_DURATION_MS = 220L;

    private final RingingSwipeGuard guard = new RingingSwipeGuard();

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trackBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activeFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chevronPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint snoozeTextPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint dismissTextPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);

    private final RectF trackRect = new RectF();
    private final RectF fillRect = new RectF();
    private final Path chevronPath = new Path();

    private final float density;
    private final float trackBorderWidthPx;
    private final float thumbInsetPx;
    private final float zonePaddingPx;
    private final float chevronSizePx;
    private final float chevronGapPx;
    private final float thumbHitSlopPx;

    private String snoozeLabel = "";
    private String dismissLabel = "";
    private OnSwipeActionListener listener;

    private float dragStartX;
    private float dragStartOffset;
    private ValueAnimator springAnimator;

    public RingingSwipeBar(Context context) {
        this(context, null);
    }

    public RingingSwipeBar(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public RingingSwipeBar(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = getResources().getDisplayMetrics().density;

        trackBorderWidthPx = dp(1f);
        thumbInsetPx = dp(6f);
        zonePaddingPx = dp(16f);
        chevronSizePx = dp(6.5f);
        chevronGapPx = dp(5.5f);
        thumbHitSlopPx = dp(16f);

        trackPaint.setStyle(Paint.Style.FILL);
        trackPaint.setColor(COLOR_TRACK_BG);

        trackBorderPaint.setStyle(Paint.Style.STROKE);
        trackBorderPaint.setStrokeWidth(trackBorderWidthPx);
        trackBorderPaint.setColor(COLOR_TRACK_BORDER);

        activeFillPaint.setStyle(Paint.Style.FILL);

        thumbPaint.setStyle(Paint.Style.FILL);
        thumbPaint.setColor(COLOR_THUMB_BG);

        iconPaint.setStyle(Paint.Style.STROKE);
        iconPaint.setStrokeWidth(dp(2.2f));
        iconPaint.setStrokeCap(Paint.Cap.ROUND);
        iconPaint.setStrokeJoin(Paint.Join.ROUND);
        iconPaint.setColor(COLOR_THUMB_ICON);

        chevronPaint.setStyle(Paint.Style.STROKE);
        chevronPaint.setStrokeWidth(dp(1.8f));
        chevronPaint.setStrokeCap(Paint.Cap.ROUND);
        chevronPaint.setStrokeJoin(Paint.Join.ROUND);

        float textSizePx = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, 13f, getResources().getDisplayMetrics());
        snoozeTextPaint.setColor(COLOR_SNOOZE_TEXT);
        snoozeTextPaint.setTextSize(textSizePx);
        snoozeTextPaint.setFakeBoldText(true);

        dismissTextPaint.setColor(COLOR_DISMISS_TEXT);
        dismissTextPaint.setTextSize(textSizePx);
        dismissTextPaint.setFakeBoldText(true);

        setFocusable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        dismissLabel = context.getString(R.string.dismiss_alarm);
        updateContentDescription();
    }

    public void setOnSwipeActionListener(OnSwipeActionListener listener) {
        this.listener = listener;
    }

    public void setSnoozeEnabled(boolean enabled) {
        if (guard.isSnoozeEnabled() == enabled) {
            return;
        }
        cancelAnimation();
        guard.setSnoozeEnabled(enabled);
        updateContentDescription();
        invalidate();
    }

    public void setSnoozeLabel(CharSequence label) {
        String value = label == null ? "" : label.toString();
        if (!value.equals(snoozeLabel)) {
            snoozeLabel = value;
            updateContentDescription();
            invalidate();
        }
    }

    public void setDismissLabel(CharSequence label) {
        String value = label == null ? "" : label.toString();
        if (!value.equals(dismissLabel)) {
            dismissLabel = value;
            updateContentDescription();
            invalidate();
        }
    }

    public void setLocked(boolean locked) {
        guard.setLocked(locked);
        setEnabled(!locked);
        if (locked) {
            cancelAnimation();
        }
        setAlpha(locked ? 0.65f : 1f);
        invalidate();
    }

    /** Immediately returns the thumb to center and cancels any active drag/animation. */
    public void resetPosition() {
        cancelAnimation();
        guard.reset();
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int desiredHeight = Math.round(dp(68f)) + getPaddingTop() + getPaddingBottom();
        int width = resolveSize(Math.round(dp(300f)), widthMeasureSpec);
        int height = resolveSize(desiredHeight, heightMeasureSpec);
        setMeasuredDimension(width, height);
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelAnimation();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float left = getPaddingLeft();
        float top = getPaddingTop();
        float right = getWidth() - getPaddingRight();
        float bottom = getHeight() - getPaddingBottom();
        float trackWidth = right - left;
        float trackHeight = bottom - top;
        if (trackWidth <= 0f || trackHeight <= 0f) {
            return;
        }

        float radius = trackHeight / 2f;
        float halfBorder = trackBorderWidthPx / 2f;
        trackRect.set(left + halfBorder, top + halfBorder, right - halfBorder, bottom - halfBorder);
        canvas.drawRoundRect(trackRect, radius, radius, trackPaint);

        float thumbRadius = Math.max(dp(18f), (trackHeight - 2f * thumbInsetPx) / 2f);
        float centerX = left + trackWidth / 2f;
        float centerY = top + trackHeight / 2f;
        float maxOffset = computeMaxOffset(trackWidth, thumbRadius);
        float offset = RingingSwipeGuard.clampOffset(guard.getOffsetPx(), maxOffset, guard.isSnoozeEnabled());
        float progress = RingingSwipeGuard.progress(offset, maxOffset);
        float thumbCenterX = centerX + offset;

        // Subtle directional progress highlight inside the track.
        if (Math.abs(progress) > 0.02f) {
            if (progress < 0f && guard.isSnoozeEnabled()) {
                activeFillPaint.setColor(COLOR_SNOOZE_FILL);
                fillRect.set(
                        Math.max(left, thumbCenterX - thumbRadius - thumbInsetPx),
                        top,
                        centerX + thumbRadius + thumbInsetPx,
                        bottom);
                canvas.drawRoundRect(fillRect, radius, radius, activeFillPaint);
            } else if (progress > 0f) {
                activeFillPaint.setColor(COLOR_DISMISS_FILL);
                fillRect.set(
                        centerX - thumbRadius - thumbInsetPx,
                        top,
                        Math.min(right, thumbCenterX + thumbRadius + thumbInsetPx),
                        bottom);
                canvas.drawRoundRect(fillRect, radius, radius, activeFillPaint);
            }
        }

        canvas.drawRoundRect(trackRect, radius, radius, trackBorderPaint);

        // Draw left snooze zone when snooze is available.
        float sideEdgeGap = dp(10f);
        if (guard.isSnoozeEnabled()) {
            float snoozeAlpha = progress > 0f ? Math.max(0.25f, 1f - progress * 0.9f) : 1f;
            float leftZoneStart = left + zonePaddingPx;
            float leftZoneEnd = centerX - thumbRadius - sideEdgeGap;
            if (leftZoneEnd > leftZoneStart + chevronSizePx * 2f) {
                drawDoubleChevron(canvas, leftZoneStart, centerY, true, COLOR_SNOOZE_TEXT,
                        Math.round(180 * snoozeAlpha));
                float textStart = leftZoneStart + chevronSizePx * 1.4f + chevronGapPx + dp(6f);
                float availableWidth = Math.max(0f, leftZoneEnd - textStart);
                if (availableWidth > 0f && !snoozeLabel.isEmpty()) {
                    snoozeTextPaint.setAlpha(Math.round(255 * snoozeAlpha));
                    CharSequence ellipsized = TextUtils.ellipsize(
                            snoozeLabel, snoozeTextPaint, availableWidth, TextUtils.TruncateAt.END);
                    float baseline = centerY - (snoozeTextPaint.descent() + snoozeTextPaint.ascent()) / 2f;
                    canvas.drawText(ellipsized, 0, ellipsized.length(), textStart, baseline, snoozeTextPaint);
                }
            }
        }

        // Draw right dismiss zone.
        float dismissAlpha = progress < 0f ? Math.max(0.25f, 1f + progress * 0.9f) : 1f;
        float rightZoneStart = centerX + thumbRadius + sideEdgeGap;
        float rightZoneEnd = right - zonePaddingPx;
        if (rightZoneEnd > rightZoneStart + chevronSizePx * 2f) {
            float chevronRightX = rightZoneEnd;
            drawDoubleChevron(canvas, chevronRightX, centerY, false, COLOR_DISMISS_TEXT,
                    Math.round(180 * dismissAlpha));
            float textEnd = chevronRightX - chevronSizePx * 1.4f - chevronGapPx - dp(6f);
            float availableWidth = Math.max(0f, textEnd - rightZoneStart);
            if (availableWidth > 0f && !dismissLabel.isEmpty()) {
                dismissTextPaint.setAlpha(Math.round(255 * dismissAlpha));
                CharSequence ellipsized = TextUtils.ellipsize(
                        dismissLabel, dismissTextPaint, availableWidth, TextUtils.TruncateAt.END);
                float measured = dismissTextPaint.measureText(ellipsized, 0, ellipsized.length());
                float textStart = Math.max(rightZoneStart, textEnd - measured);
                float baseline = centerY - (dismissTextPaint.descent() + dismissTextPaint.ascent()) / 2f;
                canvas.drawText(ellipsized, 0, ellipsized.length(), textStart, baseline, dismissTextPaint);
            }
        }

        // Draw draggable circular thumb.
        float thumbDrawRadius = guard.isDragging() ? thumbRadius * 0.96f : thumbRadius;
        canvas.drawCircle(thumbCenterX, centerY, thumbDrawRadius, thumbPaint);
        drawThumbChevrons(canvas, thumbCenterX, centerY, guard.isSnoozeEnabled());
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled() || guard.isLocked()) {
            return false;
        }
        float maxOffset = computeMaxOffset(
                getWidth() - getPaddingLeft() - getPaddingRight(),
                computeThumbRadius());
        if (maxOffset <= 0f) {
            return false;
        }

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                float centerX = getPaddingLeft() + (getWidth() - getPaddingLeft() - getPaddingRight()) / 2f;
                float thumbCenterX = centerX + guard.getOffsetPx();
                float hitRadius = computeThumbRadius() + thumbHitSlopPx;
                if (Math.abs(event.getX() - thumbCenterX) > hitRadius) {
                    return false;
                }
                cancelAnimation();
                guard.beginDrag();
                dragStartX = event.getX();
                dragStartOffset = guard.getOffsetPx();
                requestParentDisallowIntercept(true);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (!guard.isDragging()) {
                    return false;
                }
                float rawOffset = dragStartOffset + (event.getX() - dragStartX);
                guard.updateDrag(rawOffset, maxOffset);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP: {
                requestParentDisallowIntercept(false);
                if (!guard.isDragging()) {
                    return false;
                }
                RingingSwipeGuard.Action action = guard.endDrag(maxOffset);
                if (action == RingingSwipeGuard.Action.SNOOZE) {
                    guard.setOffsetPx(-maxOffset, maxOffset);
                    invalidate();
                    if (listener != null) {
                        listener.onSnooze();
                    }
                } else if (action == RingingSwipeGuard.Action.DISMISS) {
                    guard.setOffsetPx(maxOffset, maxOffset);
                    invalidate();
                    if (listener != null) {
                        listener.onDismiss();
                    }
                } else {
                    if (Math.abs(event.getX() - dragStartX) < dp(4f)) {
                        performClick();
                    }
                    if (guard.shouldSpringBack()) {
                        animateBackToCenter(maxOffset);
                    } else {
                        invalidate();
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                requestParentDisallowIntercept(false);
                resetPosition();
                return true;
            }
            default:
                return super.onTouchEvent(event);
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName(RingingSwipeBar.class.getName());
        boolean active = isEnabled() && !guard.isLocked();
        info.setEnabled(active);
        info.setContentDescription(buildContentDescription());
        if (active) {
            if (guard.isSnoozeEnabled() && !snoozeLabel.isEmpty()) {
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                        R.id.action_ringing_snooze, snoozeLabel));
            }
            if (!dismissLabel.isEmpty()) {
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                        R.id.action_ringing_dismiss, dismissLabel));
            }
        }
    }

    @Override
    public boolean performAccessibilityAction(int action, Bundle arguments) {
        if (!isEnabled() || guard.isLocked()) {
            return super.performAccessibilityAction(action, arguments);
        }
        if (action == R.id.action_ringing_snooze) {
            if (guard.isSnoozeEnabled() && listener != null) {
                listener.onSnooze();
                return true;
            }
            return false;
        }
        if (action == R.id.action_ringing_dismiss) {
            if (listener != null) {
                listener.onDismiss();
                return true;
            }
            return false;
        }
        return super.performAccessibilityAction(action, arguments);
    }

    private void animateBackToCenter(float maxOffset) {
        cancelAnimation();
        float startOffset = guard.getOffsetPx();
        springAnimator = ValueAnimator.ofFloat(startOffset, 0f);
        springAnimator.setDuration(SPRING_BACK_DURATION_MS);
        springAnimator.setInterpolator(new DecelerateInterpolator());
        springAnimator.addUpdateListener(animator -> {
            float value = (Float) animator.getAnimatedValue();
            guard.setOffsetPx(value, maxOffset);
            invalidate();
        });
        springAnimator.start();
    }

    private void cancelAnimation() {
        if (springAnimator != null) {
            springAnimator.cancel();
            springAnimator = null;
        }
    }

    private void requestParentDisallowIntercept(boolean disallow) {
        ViewParent parent = getParent();
        if (parent != null) {
            parent.requestDisallowInterceptTouchEvent(disallow);
        }
    }

    private float computeThumbRadius() {
        float trackHeight = getHeight() - getPaddingTop() - getPaddingBottom();
        return Math.max(dp(18f), (trackHeight - 2f * thumbInsetPx) / 2f);
    }

    private float computeMaxOffset(float trackWidth, float thumbRadius) {
        return Math.max(0f, (trackWidth / 2f) - thumbRadius - thumbInsetPx);
    }

    private void drawThumbChevrons(Canvas canvas, float cx, float cy, boolean bidirectional) {
        float size = dp(4.5f);
        float spread = dp(5.5f);
        chevronPath.reset();
        if (bidirectional) {
            // Left chevron "<"
            float lx = cx - spread;
            chevronPath.moveTo(lx + size * 0.6f, cy - size);
            chevronPath.lineTo(lx - size * 0.4f, cy);
            chevronPath.lineTo(lx + size * 0.6f, cy + size);

            // Right chevron ">"
            float rx = cx + spread;
            chevronPath.moveTo(rx - size * 0.6f, cy - size);
            chevronPath.lineTo(rx + size * 0.4f, cy);
            chevronPath.lineTo(rx - size * 0.6f, cy + size);
        } else {
            // Single centered right chevron ">" when only dismiss is available.
            chevronPath.moveTo(cx - size * 0.4f, cy - size);
            chevronPath.lineTo(cx + size * 0.6f, cy);
            chevronPath.lineTo(cx - size * 0.4f, cy + size);
        }
        canvas.drawPath(chevronPath, iconPaint);
    }

    private void drawDoubleChevron(Canvas canvas, float anchorX, float cy,
            boolean pointLeft, int color, int alpha) {
        chevronPaint.setColor(color);
        chevronPaint.setAlpha(alpha);
        float h = chevronSizePx * 0.72f;
        float w = chevronSizePx * 0.65f;
        chevronPath.reset();
        if (pointLeft) {
            // First "<" at anchorX, second "<" shifted right by chevronGapPx.
            chevronPath.moveTo(anchorX + w, cy - h);
            chevronPath.lineTo(anchorX, cy);
            chevronPath.lineTo(anchorX + w, cy + h);

            float x2 = anchorX + chevronGapPx;
            chevronPath.moveTo(x2 + w, cy - h);
            chevronPath.lineTo(x2, cy);
            chevronPath.lineTo(x2 + w, cy + h);
        } else {
            // Outer ">" ends at anchorX, inner ">" shifted left by chevronGapPx.
            chevronPath.moveTo(anchorX - w, cy - h);
            chevronPath.lineTo(anchorX, cy);
            chevronPath.lineTo(anchorX - w, cy + h);

            float x2 = anchorX - chevronGapPx;
            chevronPath.moveTo(x2 - w, cy - h);
            chevronPath.lineTo(x2, cy);
            chevronPath.lineTo(x2 - w, cy + h);
        }
        canvas.drawPath(chevronPath, chevronPaint);
    }

    private void updateContentDescription() {
        setContentDescription(buildContentDescription());
    }

    private CharSequence buildContentDescription() {
        Context context = getContext();
        if (guard.isSnoozeEnabled() && !snoozeLabel.isEmpty()) {
            return context.getString(R.string.ring_swipe_a11y_both, snoozeLabel, dismissLabel);
        }
        return context.getString(R.string.ring_swipe_a11y_dismiss_only, dismissLabel);
    }

    private float dp(float value) {
        return value * density;
    }
}
