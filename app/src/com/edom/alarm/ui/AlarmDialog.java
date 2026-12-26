package com.edom.alarm.ui;

import android.app.Dialog;
import android.content.Context;
import android.view.Window;
import android.view.WindowManager;
import com.edom.alarm.R;

/** Keep forms responsive on compact screens and constrain their width on tablets. */
abstract class AlarmDialog extends Dialog {
    AlarmDialog(Context context) {
        super(context);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
    }

    @Override
    protected void onStart() {
        super.onStart();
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
