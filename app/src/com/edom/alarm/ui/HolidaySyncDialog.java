package com.edom.alarm.ui;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.R;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import com.edom.alarm.core.scheduler.DirectBootStorage;
import com.edom.alarm.ui.HolidaySyncCoordinator.FailurePhase;
import com.edom.alarm.ui.HolidaySyncCoordinator.SyncSnapshot;

/**
 * Isolated sub-dialog for viewing statutory holiday rule coverage and sync status,
 * retrying or cancelling manual syncs, and editing the custom subscription URL.
 */
final class HolidaySyncDialog extends AlarmDialog {

    private static final String STATE_HOLIDAY_SYNC_URL = "holiday_sync_url";
    private static final String STATE_CUSTOM_URL_EXPANDED = "custom_url_expanded";
    private static final String STATE_INLINE_SYNC_ERROR = "inline_sync_error";

    private final Activity mActivity;
    private final HolidaySyncState mSyncState;
    private final Runnable mSyncObserver = this::renderSyncState;

    private TextView mTvHolidaySyncCoverage;
    private TextView mTvHolidayLastSync;
    private View mLayoutHolidaySyncError;
    private TextView mTvHolidaySyncError;
    private Button mBtnRetryHolidaySync;
    private ProgressBar mPbHolidaySync;
    private Button mBtnSyncHolidaysNow;
    private Button mBtnCancelActiveSync;
    private Button mBtnToggleCustomSyncUrl;
    private View mLayoutCustomSyncUrl;
    private EditText mEtHolidaySyncUrl;
    private TextView mStatusBanner;
    private boolean mCustomUrlExpanded;
    private String mInlineManualErrorMessage;
    private boolean mWasSyncing;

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

        mTvHolidaySyncCoverage = findViewById(R.id.tv_holiday_sync_coverage);
        mTvHolidayLastSync = findViewById(R.id.tv_holiday_last_sync);
        mLayoutHolidaySyncError = findViewById(R.id.layout_holiday_sync_error);
        mTvHolidaySyncError = findViewById(R.id.tv_holiday_sync_error);
        mBtnRetryHolidaySync = findViewById(R.id.btn_retry_holiday_sync);
        mPbHolidaySync = findViewById(R.id.pb_holiday_sync);
        mBtnSyncHolidaysNow = findViewById(R.id.btn_sync_holidays_now);
        mBtnCancelActiveSync = findViewById(R.id.btn_cancel_active_holiday_sync);
        mBtnToggleCustomSyncUrl = findViewById(R.id.btn_toggle_custom_sync_url);
        mLayoutCustomSyncUrl = findViewById(R.id.layout_custom_sync_url);
        mEtHolidaySyncUrl = findViewById(R.id.et_holiday_sync_url);
        Button btnResetSyncUrl = findViewById(R.id.btn_reset_sync_url);
        mStatusBanner = findViewById(R.id.tv_status_banner);
        Button btnCancel = findViewById(R.id.btn_cancel_holiday_sync);
        Button btnSave = findViewById(R.id.btn_save_holiday_sync);

        mEtHolidaySyncUrl.setText(HolidaySyncManager.getSyncUrl(prefs));
        mCustomUrlExpanded = false;
        updateCustomUrlDrawer();

        btnResetSyncUrl.setOnClickListener(v -> {
            mEtHolidaySyncUrl.setText(HolidaySyncManager.DEFAULT_SYNC_URL);
            mEtHolidaySyncUrl.setError(null);
            AccessibilityFeedback.clearBanner(mStatusBanner);
        });

        mBtnToggleCustomSyncUrl.setOnClickListener(v -> {
            mCustomUrlExpanded = !mCustomUrlExpanded;
            updateCustomUrlDrawer();
        });

        View.OnClickListener startSyncListener = v -> triggerManualHolidaySync();
        mBtnSyncHolidaysNow.setOnClickListener(startSyncListener);
        mBtnRetryHolidaySync.setOnClickListener(startSyncListener);
        mBtnCancelActiveSync.setOnClickListener(v -> mSyncState.cancelSync());

        btnCancel.setOnClickListener(v -> dismiss());

        btnSave.setOnClickListener(v -> {
            String syncUrlToSave = mEtHolidaySyncUrl.getText().toString().trim();
            if (syncUrlToSave.isEmpty()) {
                syncUrlToSave = HolidaySyncManager.DEFAULT_SYNC_URL;
            }
            if (!HolidayRules.validSubscription(syncUrlToSave)) {
                mCustomUrlExpanded = true;
                updateCustomUrlDrawer();
                String httpsError = mActivity.getString(R.string.sync_https_required);
                AccessibilityFeedback.showFieldError(mEtHolidaySyncUrl, httpsError);
                AccessibilityFeedback.showBannerError(mStatusBanner, httpsError);
                return;
            }
            mEtHolidaySyncUrl.setError(null);
            AccessibilityFeedback.clearBanner(mStatusBanner);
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

        renderSyncState();
    }

    @Override
    protected void onStart() {
        super.onStart();
        mSyncState.observe(mSyncObserver);
    }

    @Override
    protected void onStop() {
        mSyncState.remove(mSyncObserver);
        super.onStop();
    }

    @Override
    public Bundle onSaveInstanceState() {
        Bundle state = super.onSaveInstanceState();
        if (mEtHolidaySyncUrl != null) {
            state.putString(STATE_HOLIDAY_SYNC_URL, mEtHolidaySyncUrl.getText().toString());
        }
        state.putBoolean(STATE_CUSTOM_URL_EXPANDED, mCustomUrlExpanded);
        if (mInlineManualErrorMessage != null) {
            state.putString(STATE_INLINE_SYNC_ERROR, mInlineManualErrorMessage);
        }
        return state;
    }

    @Override
    public void onRestoreInstanceState(Bundle state) {
        super.onRestoreInstanceState(state);
        if (mEtHolidaySyncUrl != null && state.containsKey(STATE_HOLIDAY_SYNC_URL)) {
            mEtHolidaySyncUrl.setText(state.getString(STATE_HOLIDAY_SYNC_URL, ""));
        }
        if (state.containsKey(STATE_CUSTOM_URL_EXPANDED)) {
            mCustomUrlExpanded = state.getBoolean(STATE_CUSTOM_URL_EXPANDED, false);
            updateCustomUrlDrawer();
        }
        if (state.containsKey(STATE_INLINE_SYNC_ERROR)) {
            mInlineManualErrorMessage = state.getString(STATE_INLINE_SYNC_ERROR, null);
        }
        renderSyncState();
    }

    private void triggerManualHolidaySync() {
        if (mEtHolidaySyncUrl == null) {
            return;
        }
        String url = mEtHolidaySyncUrl.getText().toString().trim();
        if (url.isEmpty()) {
            mCustomUrlExpanded = true;
            updateCustomUrlDrawer();
            String emptyError = mActivity.getString(R.string.toast_sync_url_empty);
            AccessibilityFeedback.showFieldError(mEtHolidaySyncUrl, emptyError);
            AccessibilityFeedback.showBannerError(mStatusBanner, emptyError);
            return;
        }
        if (!HolidayRules.validSubscription(url)) {
            mCustomUrlExpanded = true;
            updateCustomUrlDrawer();
            String httpsError = mActivity.getString(R.string.sync_https_required);
            AccessibilityFeedback.showFieldError(mEtHolidaySyncUrl, httpsError);
            AccessibilityFeedback.showBannerError(mStatusBanner, httpsError);
            return;
        }
        mEtHolidaySyncUrl.setError(null);
        mInlineManualErrorMessage = null;
        AccessibilityFeedback.showBannerStatus(mStatusBanner, R.string.sync_in_progress);
        mSyncState.startSync(url);
    }

    private void updateCustomUrlDrawer() {
        if (mLayoutCustomSyncUrl != null) {
            mLayoutCustomSyncUrl.setVisibility(mCustomUrlExpanded ? View.VISIBLE : View.GONE);
        }
        if (mBtnToggleCustomSyncUrl != null) {
            String baseLabel = mActivity.getString(R.string.holiday_sync_advanced_url);
            mBtnToggleCustomSyncUrl.setText(baseLabel + (mCustomUrlExpanded ? "  ▴" : "  ▾"));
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
        if (mPbHolidaySync != null) {
            mPbHolidaySync.setVisibility(syncing ? View.VISIBLE : View.GONE);
            AccessibilityFeedback.updateProgressState(
                    mPbHolidaySync,
                    syncing ? mActivity.getString(R.string.sync_in_progress) : null);
        }
        if (mBtnCancelActiveSync != null) {
            mBtnCancelActiveSync.setVisibility(syncing ? View.VISIBLE : View.GONE);
        }

        if (syncing) {
            if (!mWasSyncing) {
                AccessibilityFeedback.showBannerStatus(mStatusBanner, R.string.sync_in_progress);
            }
            mWasSyncing = true;
        } else {
            boolean finishedSync = mWasSyncing;
            mWasSyncing = false;
            if (isShowing() && !mActivity.isFinishing() && !mActivity.isDestroyed()) {
                HolidaySyncState.Outcome outcome = mSyncState.consumeOutcome();
                if (outcome != null) {
                    if (outcome.success) {
                        mInlineManualErrorMessage = null;
                        AlarmApplication.from(mActivity)
                                .reconciler()
                                .reconcile(ReconcileReason.HOLIDAY_RULES_CHANGED);
                        String successMsg = mActivity.getString(
                                R.string.sync_success,
                                outcome.holidayCount,
                                outcome.workdayCount);
                        AccessibilityFeedback.showBannerStatus(mStatusBanner, successMsg);
                    } else {
                        mInlineManualErrorMessage =
                                (outcome.errorMessage != null && !outcome.errorMessage.isEmpty())
                                        ? outcome.errorMessage
                                        : (outcome.failurePhase != FailurePhase.NONE
                                                ? HolidaySyncManager.localizedFailureMessage(
                                                        mActivity, outcome.failurePhase, false)
                                                : mActivity.getString(R.string.sync_error_network));
                        AccessibilityFeedback.showBannerError(mStatusBanner, mInlineManualErrorMessage);
                    }
                } else if (finishedSync) {
                    AccessibilityFeedback.clearBanner(mStatusBanner);
                }
            }
        }

        SyncSnapshot snapshot = HolidaySyncManager.getSyncSnapshot(mActivity);
        renderSyncSnapshot(snapshot, syncing);
    }

    private void renderSyncSnapshot(SyncSnapshot snapshot, boolean syncing) {
        if (mTvHolidaySyncCoverage != null) {
            String yearRange = snapshot.yearRangeText();
            if (yearRange.isEmpty()) {
                mTvHolidaySyncCoverage.setText(R.string.holiday_sync_coverage_empty);
            } else {
                mTvHolidaySyncCoverage.setText(mActivity.getString(
                        R.string.holiday_sync_coverage_counts,
                        yearRange,
                        snapshot.holidayCount,
                        snapshot.workdayCount));
            }
        }

        if (mTvHolidayLastSync != null) {
            if (snapshot.hasSynced()) {
                mTvHolidayLastSync.setText(mActivity.getString(
                        R.string.holiday_sync_last_synced,
                        SettingsActivity.formatSyncTimestamp(mActivity, snapshot.lastSyncTimeMs)));
            } else {
                mTvHolidayLastSync.setText(R.string.holiday_sync_never_synced);
            }
        }

        if (mLayoutHolidaySyncError != null && mTvHolidaySyncError != null) {
            String errorText = null;
            if (!syncing) {
                if (mInlineManualErrorMessage != null && !mInlineManualErrorMessage.isEmpty()) {
                    errorText = mInlineManualErrorMessage;
                } else if (snapshot.hasFailure()) {
                    errorText = HolidaySyncManager.localizedFailureMessage(
                            mActivity, snapshot.lastFailurePhase, true);
                }
            }
            if (errorText != null) {
                mTvHolidaySyncError.setText(errorText);
                mLayoutHolidaySyncError.setVisibility(View.VISIBLE);
            } else {
                mLayoutHolidaySyncError.setVisibility(View.GONE);
            }
        }
    }
}
