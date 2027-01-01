package com.edom.alarm.ui;

import android.content.Context;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import com.edom.alarm.R;

/**
 * Reusable confirmation and alert dialog inheriting the rounded 24dp {@link AlarmDialog} shell.
 */
public final class AlarmConfirmDialog extends AlarmDialog {

    private final CharSequence mTitle;
    private final CharSequence mMessage;
    private final CharSequence mPositiveText;
    private final Runnable mOnPositive;
    private final CharSequence mNegativeText;
    private final Runnable mOnNegative;
    private final boolean mDestructive;
    private final boolean mCancelable;

    private AlarmConfirmDialog(
            Context context,
            CharSequence title,
            CharSequence message,
            CharSequence positiveText,
            Runnable onPositive,
            CharSequence negativeText,
            Runnable onNegative,
            boolean destructive,
            boolean cancelable) {
        super(context);
        mTitle = title;
        mMessage = message;
        mPositiveText = positiveText;
        mOnPositive = onPositive;
        mNegativeText = negativeText;
        mOnNegative = onNegative;
        mDestructive = destructive;
        mCancelable = cancelable;
        setCancelable(cancelable);
        setCanceledOnTouchOutside(cancelable);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.dialog_confirm);

        TextView tvTitle = findViewById(R.id.tv_confirm_title);
        TextView tvMessage = findViewById(R.id.tv_confirm_message);
        Button btnNegative = findViewById(android.R.id.button2);
        Button btnPositive = findViewById(android.R.id.button1);

        if (TextUtils.isEmpty(mTitle)) {
            tvTitle.setVisibility(View.GONE);
        } else {
            tvTitle.setText(mTitle);
            applyDialogTitle(mTitle, tvTitle);
        }

        if (TextUtils.isEmpty(mMessage)) {
            tvMessage.setVisibility(View.GONE);
        } else {
            tvMessage.setText(mMessage);
        }

        if (TextUtils.isEmpty(mNegativeText)) {
            btnNegative.setVisibility(View.GONE);
        } else {
            btnNegative.setVisibility(View.VISIBLE);
            btnNegative.setText(mNegativeText);
            btnNegative.setOnClickListener(v -> {
                dismiss();
                if (mOnNegative != null) {
                    mOnNegative.run();
                }
            });
        }

        if (mDestructive) {
            btnPositive.setBackgroundResource(R.drawable.bg_soft);
            btnPositive.setForeground(getContext().getDrawable(R.drawable.fg_focus_soft));
            btnPositive.setTextColor(getContext().getColor(R.color.danger));
        }

        btnPositive.setText(TextUtils.isEmpty(mPositiveText)
                ? getContext().getString(R.string.confirm) : mPositiveText);
        btnPositive.setOnClickListener(v -> {
            dismiss();
            if (mOnPositive != null) {
                mOnPositive.run();
            }
        });
    }

    public static final class Builder {
        private final Context mContext;
        private CharSequence mTitle;
        private CharSequence mMessage;
        private CharSequence mPositiveText;
        private Runnable mOnPositive;
        private CharSequence mNegativeText;
        private Runnable mOnNegative;
        private boolean mDestructive;
        private boolean mCancelable = true;

        public Builder(Context context) {
            mContext = context;
        }

        public Builder setTitle(int titleRes) {
            mTitle = mContext.getString(titleRes);
            return this;
        }

        public Builder setTitle(CharSequence title) {
            mTitle = title;
            return this;
        }

        public Builder setMessage(int messageRes) {
            mMessage = mContext.getString(messageRes);
            return this;
        }

        public Builder setMessage(CharSequence message) {
            mMessage = message;
            return this;
        }

        public Builder setPositiveButton(int textRes, Runnable onPositive) {
            mPositiveText = mContext.getString(textRes);
            mOnPositive = onPositive;
            return this;
        }

        public Builder setPositiveButton(CharSequence text, Runnable onPositive) {
            mPositiveText = text;
            mOnPositive = onPositive;
            return this;
        }

        public Builder setNegativeButton(int textRes, Runnable onNegative) {
            mNegativeText = mContext.getString(textRes);
            mOnNegative = onNegative;
            return this;
        }

        public Builder setNegativeButton(CharSequence text, Runnable onNegative) {
            mNegativeText = text;
            mOnNegative = onNegative;
            return this;
        }

        public Builder setDestructive(boolean destructive) {
            mDestructive = destructive;
            return this;
        }

        public Builder setCancelable(boolean cancelable) {
            mCancelable = cancelable;
            return this;
        }

        public AlarmConfirmDialog create() {
            return new AlarmConfirmDialog(
                    mContext,
                    mTitle,
                    mMessage,
                    mPositiveText,
                    mOnPositive,
                    mNegativeText,
                    mOnNegative,
                    mDestructive,
                    mCancelable);
        }

        public AlarmConfirmDialog show() {
            AlarmConfirmDialog dialog = create();
            dialog.show();
            return dialog;
        }
    }
}
