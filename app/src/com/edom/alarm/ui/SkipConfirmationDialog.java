package com.edom.alarm.ui;

import android.content.Context;
import com.edom.alarm.R;
import java.util.List;
import java.util.Locale;

/**
 * Secondary confirmation dialog presenting the exact list of skipped dates
 * before persisting changes to the database.
 */
public class SkipConfirmationDialog {

    public interface OnConfirmListener {
        void onConfirmed();
    }

    public static AlarmConfirmDialog show(Context context, List<String> datesToSkip, OnConfirmListener listener) {
        Locale locale = LocalizationManager.getTargetLocale(context);
        StringBuilder msg = new StringBuilder();
        msg.append(context.getString(R.string.confirm_vacation_skip_msg_header));
        for (String date : datesToSkip) {
            msg.append("• ").append(AlarmUiFormatter.formatSkippedDate(date, locale)).append("\n");
        }
        msg.append(context.getString(R.string.confirm_vacation_skip_msg_footer));

        return new AlarmConfirmDialog.Builder(context)
                .setTitle(R.string.confirm_vacation_skip_title)
                .setMessage(msg.toString())
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.confirm, () -> {
                    if (listener != null) {
                        listener.onConfirmed();
                    }
                })
                .show();
    }
}
