package com.edom.alarm.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.R;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import com.edom.alarm.core.scheduler.DirectBootStorage;

/**
 * Isolated sub-dialog for editing the Statutory Holiday & Workday Sync
 * subscription URL, resetting to default, and triggering a manual sync.
 */
final class HolidaySyncDialog extends AlarmDialog {

    private static final String STATE_HOLIDAY_SYNC_URL = "holiday_sync_url";
    private static final String STATE_SYNC_ERROR_MESSAGE = "sync_error_message";

    private final Activity mActivity;
    private final HolidaySyncState mSyncState;
    private final Runnable mSyncObserver = this::renderSyncState;

    private EditText mEtHolidaySyncUrl;
    private Button mBtnSyncHolidaysNow;
    private TextView mStatusBanner;
    private boolean mWasSyncing;
    private AlertDialog mSyncErrorDialog;
    private String mSyncErrorMessage;

    HolidaySyncDialog(Activity activity) {
        super(activity);
        mActivity = activity;
        mSyncState = AlarmApplication.from(activity).holidaySync();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.dialog_holiday_sync);
        applyDialogTitle(
                mActivity.getString(R.string.holiday_sync_title),
                findViewById(R.id.tv_holiday_sync_title));

        SharedPreferences prefs = DirectBootStorage.alarmPreferences(mActivity);

        mEtHolidaySyncUrl = findViewById(R.id.et_holiday_sync_url);
        Button btnResetSyncUrl = findViewById(R.id.btn_reset_sync_url);
        mBtnSyncHolidaysNow = findViewById(R.id.btn_sync_holidays_now);
        mStatusBanner = findViewById(R.id.tv_status_banner);
        Button btnCancel = findViewById(R.id.btn_cancel_holiday_sync);
        Button btnSave = findViewById(R.id.btn_save_holiday_sync);

        mEtHolidaySyncUrl.setText(HolidaySyncManager.getSyncUrl(prefs));

        btnResetSyncUrl.setOnClickListener(v -> {
            mEtHolidaySyncUrl.setText(HolidaySyncManager.DEFAULT_SYNC_URL);
            mEtHolidaySyncUrl.setError(null);
            AccessibilityFeedback.clearBanner(mStatusBanner);
        });

        mBtnSyncHolidaysNow.setOnClickListener(v -> {
            String url = mEtHolidaySyncUrl.getText().toString().trim();
            if (url.isEmpty()) {
                String emptyError = mActivity.getString(R.string.toast_sync_url_empty);
                AccessibilityFeedback.showFieldError(mEtHolidaySyncUrl, emptyError);
                AccessibilityFeedback.showBannerError(mStatusBanner, emptyError);
                return;
            }
            if (!HolidayRules.validSubscription(url)) {
                String httpsError = mActivity.getString(R.string.sync_https_required);
                AccessibilityFeedback.showFieldError(mEtHolidaySyncUrl, httpsError);
                AccessibilityFeedback.showBannerError(mStatusBanner, httpsError);
                return;
            }
            mEtHolidaySyncUrl.setError(null);
            AccessibilityFeedback.showBannerStatus(mStatusBanner, R.string.sync_in_progress);
            mSyncState.startSync(url);
        });

        btnCancel.setOnClickListener(v -> dismiss());

        btnSave.setOnClickListener(v -> {
            String syncUrlToSave = mEtHolidaySyncUrl.getText().toString().trim();
            if (syncUrlToSave.isEmpty()) {
                syncUrlToSave = HolidaySyncManager.DEFAULT_SYNC_URL;
            }
            if (!HolidayRules.validSubscription(syncUrlToSave)) {
                String httpsError = mActivity.getString(R.string.sync_https_required);
                AccessibilityFeedback.showFieldError(mEtHolidaySyncUrl, httpsError);
                AccessibilityFeedback.showBannerError(mStatusBanner, httpsError);
                return;
            }
            mEtHolidaySyncUrl.setError(null);
            if (HolidaySyncManager.saveSubscription(prefs, syncUrlToSave)) {
                HolidaySyncManager.checkAndSyncAuto(
                        mActivity,
                        () -> AlarmApplication.from(mActivity)
                                .reconciler()
                                .reconcile(ReconcileReason.HOLIDAY_RULES_CHANGED));
            }
            AccessibilityFeedback.showStatusOnHost(
                    mActivity, mStatusBanner, mActivity.getString(R.string.holiday_sync_saved));
            dismiss();
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        mSyncState.observe(mSyncObserver);
    }

    @Override
    protected void onStop() {
        mSyncState.remove(mSyncObserver);
        dismissSyncErrorDialog();
        super.onStop();
    }

    @Override
    public void dismiss() {
        dismissSyncErrorDialog();
        super.dismiss();
    }

    @Override
    public Bundle onSaveInstanceState() {
        Bundle state = super.onSaveInstanceState();
        if (mEtHolidaySyncUrl != null) {
            state.putString(STATE_HOLIDAY_SYNC_URL, mEtHolidaySyncUrl.getText().toString());
        }
        if (mSyncErrorDialog != null && mSyncErrorDialog.isShowing() && mSyncErrorMessage != null) {
            state.putString(STATE_SYNC_ERROR_MESSAGE, mSyncErrorMessage);
        }
        return state;
    }

    @Override
    public void onRestoreInstanceState(Bundle state) {
        super.onRestoreInstanceState(state);
        if (mEtHolidaySyncUrl != null && state.containsKey(STATE_HOLIDAY_SYNC_URL)) {
            mEtHolidaySyncUrl.setText(state.getString(STATE_HOLIDAY_SYNC_URL, ""));
        }
        if (state.containsKey(STATE_SYNC_ERROR_MESSAGE)) {
            showSyncErrorDialog(state.getString(STATE_SYNC_ERROR_MESSAGE, ""));
        }
    }

    private void renderSyncState() {
        if (mBtnSyncHolidaysNow == null) {
            return;
        }
        boolean syncing = mSyncState.isSyncing();
        mBtnSyncHolidaysNow.setEnabled(!syncing);
        mBtnSyncHolidaysNow.setText(mActivity.getString(
                syncing ? R.string.sync_in_progress : R.string.sync_now));
        if (syncing) {
            if (!mWasSyncing) {
                AccessibilityFeedback.showBannerStatus(mStatusBanner, R.string.sync_in_progress);
            }
            mWasSyncing = true;
            return;
        }
        boolean finishedSync = mWasSyncing;
        mWasSyncing = false;
        if (!isShowing() || mActivity.isFinishing() || mActivity.isDestroyed()) {
            return;
        }
        HolidaySyncState.Outcome outcome = mSyncState.consumeOutcome();
        if (outcome == null) {
            if (finishedSync) {
                AccessibilityFeedback.clearBanner(mStatusBanner);
            }
            return;
        }
        if (outcome.success) {
            String successMsg = mActivity.getString(
                    R.string.sync_success,
                    outcome.holidayCount,
                    outcome.workdayCount);
            AccessibilityFeedback.showBannerStatus(mStatusBanner, successMsg);
        } else {
            AccessibilityFeedback.showBannerError(mStatusBanner, R.string.sync_failed_title);
            showSyncErrorDialog(outcome.errorMessage);
        }
    }

    private void showSyncErrorDialog(String errorMessage) {
        if (mActivity.isFinishing() || mActivity.isDestroyed()
                || (mSyncErrorDialog != null && mSyncErrorDialog.isShowing())) {
            return;
        }
        String safeMessage = errorMessage != null ? errorMessage : "";
        String errorBody = mActivity.getString(R.string.sync_failed_msg, safeMessage);
        AlertDialog dialog = new AlertDialog.Builder(mActivity)
                .setTitle(mActivity.getString(R.string.sync_failed_title))
                .setMessage(errorBody)
                .setPositiveButton(mActivity.getString(R.string.confirm), null)
                .show();
        mSyncErrorDialog = dialog;
        mSyncErrorMessage = safeMessage;
        dialog.setOnDismissListener(d -> {
            if (mSyncErrorDialog == d) {
                mSyncErrorDialog = null;
                mSyncErrorMessage = null;
            }
        });
    }

    private void dismissSyncErrorDialog() {
        if (mSyncErrorDialog != null) {
            AlertDialog dialog = mSyncErrorDialog;
            mSyncErrorDialog = null;
            mSyncErrorMessage = null;
            if (dialog.isShowing()) {
                dialog.dismiss();
            }
        }
    }
}
