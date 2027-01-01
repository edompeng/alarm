package com.edom.alarm.ui;

import android.app.Dialog;
import android.content.Context;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.TextView;
import com.edom.alarm.R;

/** Keep forms responsive on compact screens and constrain their width on tablets. */
abstract class AlarmDialog extends Dialog {
    private CharSequence mDialogTitle;

    AlarmDialog(Context context) {
        super(context);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
    }

    /**
     * Sets the window title, decor view accessibility pane title, and marks the visible
     * dialog title view as an accessibility heading.
     */
    protected final void applyDialogTitle(CharSequence title, TextView titleView) {
        mDialogTitle = title;
        setTitle(title);
        if (titleView != null) {
            titleView.setAccessibilityHeading(true);
        }
        applyPaneTitle();
    }

    protected final void applyDialogTitle(int titleResId, TextView titleView) {
        applyDialogTitle(getContext().getString(titleResId), titleView);
    }

    private void applyPaneTitle() {
        Window window = getWindow();
        if (window == null || mDialogTitle == null) {
            return;
        }
        View decorView = window.peekDecorView();
        if (decorView == null) {
            decorView = window.getDecorView();
        }
        if (decorView != null) {
            decorView.setAccessibilityPaneTitle(mDialogTitle);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        applyPaneTitle();
        Window window = getWindow();
        if (window == null) {
            return;
        }
        float density = getContext().getResources().getDisplayMetrics().density;
        int available = window.getWindowManager().getCurrentWindowMetrics().getBounds().width();
        int width = Math.min(Math.round(540 * density), available - Math.round(24 * density));
        window.setBackgroundDrawableResource(R.drawable.bg_dialog);
        window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
    }
}
