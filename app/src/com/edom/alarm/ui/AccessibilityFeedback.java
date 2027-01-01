package com.edom.alarm.ui;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.text.TextUtils;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;
import com.edom.alarm.R;

/**
 * Shared accessibility feedback helper using native Android SDK live regions,
 * state descriptions, and validation focus movement (API 30+).
 *
 * <p>Uses declarative {@code accessibilityLiveRegion} updates rather than
 * deprecated imperative {@code announceForAccessibility} calls.
 */
public final class AccessibilityFeedback {

    public static final int DEFAULT_PROGRESS_STEP = 25;

    private AccessibilityFeedback() {
    }

    /** Displays a polite status message in a reusable {@code view_status_banner} view. */
    public static void showBannerStatus(TextView banner, int messageRes) {
        if (banner == null) {
            return;
        }
        showBannerStatus(banner, banner.getContext().getString(messageRes));
    }

    /** Displays a polite status message in a reusable {@code view_status_banner} view. */
    public static void showBannerStatus(TextView banner, CharSequence message) {
        showBanner(banner, message, false);
    }

    /** Displays an assertive error message in a reusable {@code view_status_banner} view. */
    public static void showBannerError(TextView banner, int messageRes) {
        if (banner == null) {
            return;
        }
        showBannerError(banner, banner.getContext().getString(messageRes));
    }

    /** Displays an assertive error message in a reusable {@code view_status_banner} view. */
    public static void showBannerError(TextView banner, CharSequence message) {
        showBanner(banner, message, true);
    }

    /** Clears and hides a reusable {@code view_status_banner} view without announcing. */
    public static void clearBanner(TextView banner) {
        if (banner == null) {
            return;
        }
        banner.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_NONE);
        banner.setText("");
        banner.setVisibility(View.GONE);
    }

    /**
     * Routes a polite status message to the host activity's persistent status banner
     * when available, falling back to {@code fallbackBanner}. Useful for dialogs that
     * dismiss immediately after confirming an action.
     */
    public static void showStatusOnHost(
            Context context, TextView fallbackBanner, CharSequence message) {
        TextView hostBanner = findHostBanner(context);
        if (hostBanner != null) {
            showBannerStatus(hostBanner, message);
        } else {
            showBannerStatus(fallbackBanner, message);
        }
    }

    /** Routes an assertive error message to the host activity's status banner if present. */
    public static void showErrorOnHost(Context context, int messageRes) {
        if (context == null) {
            return;
        }
        TextView hostBanner = findHostBanner(context);
        if (hostBanner != null) {
            showBannerError(hostBanner, context.getString(messageRes));
        }
    }

    /** Updates an existing persistent status view with polite live-region semantics. */
    public static void showInlineStatus(TextView view, int messageRes) {
        if (view == null) {
            return;
        }
        showInlineStatus(view, view.getContext().getString(messageRes), R.color.text_secondary);
    }

    /** Updates an existing persistent status view with polite live-region semantics. */
    public static void showInlineStatus(TextView view, CharSequence message) {
        showInlineStatus(view, message, R.color.text_secondary);
    }

    /** Updates an existing persistent status view with polite live-region semantics and color. */
    public static void showInlineStatus(TextView view, CharSequence message, int textColorRes) {
        if (view == null) {
            return;
        }
        view.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        view.setTextColor(view.getContext().getColor(textColorRes));
        setLiveText(view, message);
    }

    /** Updates an existing persistent status view with assertive error semantics. */
    public static void showInlineError(TextView view, int messageRes) {
        if (view == null) {
            return;
        }
        showInlineError(view, view.getContext().getString(messageRes));
    }

    /** Updates an existing persistent status view with assertive error semantics. */
    public static void showInlineError(TextView view, CharSequence message) {
        if (view == null) {
            return;
        }
        view.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
        view.setTextColor(view.getContext().getColor(R.color.danger));
        setLiveText(view, message);
    }

    /** Exposes current determinate or indeterminate progress via native API 30+ stateDescription. */
    public static void updateProgressState(ProgressBar progressBar, CharSequence stateDescription) {
        if (progressBar == null) {
            return;
        }
        progressBar.setStateDescription(stateDescription);
    }

    /**
     * Maps a 0..100 progress percentage into its milestone bucket for the given step size
     * (e.g., step 25 yields buckets 0, 25, 50, 75, 100).
     */
    public static int progressMilestoneBucket(int progress, int step) {
        int clamped = Math.max(0, Math.min(100, progress));
        int safeStep = Math.max(1, step);
        if (clamped >= 100) {
            return 100;
        }
        return (clamped / safeStep) * safeStep;
    }

    /** Returns true when {@code progress} crosses into a new milestone bucket. */
    public static boolean shouldAnnounceProgress(int lastBucket, int progress, int step) {
        int bucket = progressMilestoneBucket(progress, step);
        return lastBucket < 0 || bucket > lastBucket;
    }

    /**
     * Updates {@code detailView} visually on every tick while throttling polite live-region
     * announcements to milestone boundaries so rapid download ticks do not flood TalkBack.
     *
     * @return the updated last-announced milestone bucket
     */
    public static int updateThrottledProgress(
            TextView detailView, CharSequence message, int progress, int lastBucket, int step) {
        if (detailView == null) {
            return lastBucket;
        }
        detailView.setTextColor(detailView.getContext().getColor(R.color.text_secondary));
        if (shouldAnnounceProgress(lastBucket, progress, step)) {
            detailView.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            setLiveText(detailView, message);
            return progressMilestoneBucket(progress, step);
        }
        detailView.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_NONE);
        detailView.setText(message);
        return lastBucket;
    }

    /** Moves both input focus and accessibility focus to an invalid control. */
    public static void focusForValidationError(View target) {
        if (target == null) {
            return;
        }
        target.requestFocus();
        target.post(() -> target.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_FOCUSED));
    }

    /** Sets an inline validation error on an {@link EditText} and moves input + accessibility focus. */
    public static void showFieldError(EditText field, CharSequence errorMessage) {
        if (field == null) {
            return;
        }
        field.setError(errorMessage);
        focusForValidationError(field);
    }

    private static void showBanner(TextView banner, CharSequence message, boolean isError) {
        if (banner == null) {
            return;
        }
        if (message == null || message.length() == 0) {
            clearBanner(banner);
            return;
        }
        banner.setBackgroundResource(
                isError ? R.drawable.bg_error_banner : R.drawable.bg_status_banner);
        banner.setTextColor(banner.getContext().getColor(
                isError ? R.color.error_banner_text : R.color.text_primary));
        banner.setAccessibilityLiveRegion(
                isError ? View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE
                        : View.ACCESSIBILITY_LIVE_REGION_POLITE);
        if (banner.getVisibility() != View.VISIBLE) {
            banner.setVisibility(View.VISIBLE);
        }
        setLiveText(banner, message);
    }

    private static void setLiveText(TextView view, CharSequence message) {
        CharSequence safe = message != null ? message : "";
        if (view.getVisibility() == View.VISIBLE && TextUtils.equals(view.getText(), safe)) {
            view.setText("");
        }
        view.setText(safe);
    }

    private static TextView findHostBanner(Context context) {
        Context current = context;
        while (current instanceof ContextWrapper) {
            if (current instanceof Activity) {
                View found = ((Activity) current).findViewById(R.id.tv_status_banner);
                return found instanceof TextView ? (TextView) found : null;
            }
            current = ((ContextWrapper) current).getBaseContext();
        }
        return null;
    }
}
