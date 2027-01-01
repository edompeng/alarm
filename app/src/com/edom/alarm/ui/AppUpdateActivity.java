package com.edom.alarm.ui;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.text.format.Formatter;
import android.view.View;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.R;
import com.edom.alarm.core.scheduler.AlarmAudioGate;
import java.text.DateFormat;
import java.util.Date;

public final class AppUpdateActivity extends Activity {
    private AppUpdates updates;
    private AlarmAudioGate audio;
    private long installedCode;
    private AppUpdates.Phase renderedPhase;
    private int lastAnnouncedProgressBucket = -1;
    private TextView status;
    private TextView detail;
    private TextView lastCheck;
    private ProgressBar progress;
    private Button action;
    private Button recheck;
    private final Runnable renderUpdates = this::render;
    private final Runnable renderAlarm = () -> findViewById(R.id.updates_alarm)
            .setVisibility(audio.isRinging() ? View.VISIBLE : View.GONE);

    static void open(Activity activity) {
        activity.startActivity(new Intent(activity, AppUpdateActivity.class));
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LocalizationManager.wrapContext(base));
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_app_update);
        updates = AlarmApplication.from(this).appUpdates();
        audio = AlarmApplication.from(this).audioGate();
        status = findViewById(R.id.updates_status);
        detail = findViewById(R.id.updates_detail);
        lastCheck = findViewById(R.id.updates_last_check);
        progress = findViewById(R.id.updates_progress);
        action = findViewById(R.id.updates_action);
        recheck = findViewById(R.id.updates_recheck);
        action.setOnClickListener(v -> performAction());
        recheck.setOnClickListener(v -> updates.check(installedCode));
        findViewById(R.id.updates_back).setOnClickListener(v -> finish());
        findViewById(R.id.updates_alarm).setOnClickListener(v -> RingingActivity.openCurrent(this));
        findViewById(R.id.updates_releases).setOnClickListener(v -> launch(
                new Intent(Intent.ACTION_VIEW, Uri.parse(UpdateRelease.RELEASES)), R.string.updates_no_browser));
        TextView version = findViewById(R.id.installed_version);
        TextView build = findViewById(R.id.installed_build);
        TextView date = findViewById(R.id.installed_date);
        version.setText(AppVersionUtils.getFormattedVersion(this));
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            installedCode = info.getLongVersionCode();
            build.setText(getString(R.string.updates_build, Long.toString(installedCode)));
            date.setText(getString(R.string.updates_installed, formatDate(info.lastUpdateTime)));
        } catch (PackageManager.NameNotFoundException e) {
            build.setText(R.string.updates_no_package);
            date.setVisibility(View.GONE);
            action.setEnabled(false);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updates.observe(renderUpdates);
        audio.observe(renderAlarm);
    }

    @Override
    protected void onPause() {
        updates.remove(renderUpdates);
        audio.remove(renderAlarm);
        super.onPause();
    }

    private String formatDate(long millis) {
        return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT,
                getResources().getConfiguration().getLocales().get(0)).format(new Date(millis));
    }

    private void performAction() {
        if (updates.canCancel()) {
            updates.cancel();
        } else if (updates.phase() == AppUpdates.Phase.SAVED) {
            launch(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS), R.string.updates_no_downloads);
        } else if (updates.available() != null) {
            updates.download();
        } else {
            updates.check(installedCode);
        }
    }

    private void launch(Intent intent, int fallback) {
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            AccessibilityFeedback.showInlineError(detail, fallback);
        }
    }

    private void render() {
        AppUpdates.Phase phase = updates.phase();
        UpdateRelease release = updates.available();
        boolean downloading = phase == AppUpdates.Phase.DOWNLOADING;
        int pct = updates.progress();
        if (downloading && phase == renderedPhase) {
            String progressText = downloadProgress(release);
            progress.setProgress(pct);
            AccessibilityFeedback.updateProgressState(progress, progressText);
            lastAnnouncedProgressBucket = AccessibilityFeedback.updateThrottledProgress(
                    detail, progressText, pct, lastAnnouncedProgressBucket,
                    AccessibilityFeedback.DEFAULT_PROGRESS_STEP);
            return;
        }
        renderedPhase = phase;
        progress.setVisibility(updates.busy() ? View.VISIBLE : View.GONE);
        progress.setIndeterminate(!downloading);
        progress.setProgress(pct);
        if (downloading) {
            AccessibilityFeedback.updateProgressState(progress, downloadProgress(release));
            lastAnnouncedProgressBucket = AccessibilityFeedback.progressMilestoneBucket(
                    pct, AccessibilityFeedback.DEFAULT_PROGRESS_STEP);
        } else {
            lastAnnouncedProgressBucket = -1;
            if (phase == AppUpdates.Phase.CHECKING) {
                AccessibilityFeedback.updateProgressState(progress, getString(R.string.updates_checking));
            } else if (phase == AppUpdates.Phase.VERIFYING) {
                AccessibilityFeedback.updateProgressState(progress, getString(R.string.updates_verifying));
            } else {
                AccessibilityFeedback.updateProgressState(progress, null);
            }
        }
        action.setVisibility(phase == AppUpdates.Phase.VERIFYING ? View.GONE : View.VISIBLE);
        recheck.setVisibility(release != null && !updates.busy() ? View.VISIBLE : View.GONE);
        long checked = updates.lastChecked();
        lastCheck.setVisibility(checked > 0 ? View.VISIBLE : View.GONE);
        if (checked > 0) lastCheck.setText(getString(R.string.updates_last_check, formatDate(checked)));

        switch (phase) {
            case CHECKING:
                show(R.string.updates_checking, getString(R.string.updates_checking_hint), R.string.cancel);
                break;
            case CURRENT:
                show(R.string.updates_current, getString(R.string.updates_current_hint), R.string.updates_recheck);
                break;
            case AVAILABLE:
                String file = getString(R.string.updates_file, release.versionName,
                        Formatter.formatShortFileSize(this, release.sizeBytes));
                show(R.string.updates_available, getString(R.string.updates_available_hint, file),
                        R.string.updates_download);
                break;
            case DOWNLOADING:
                show(R.string.updates_downloading, downloadProgress(release), R.string.cancel);
                break;
            case VERIFYING:
                show(R.string.updates_verifying, getString(R.string.updates_verifying_hint), R.string.cancel);
                break;
            case SAVED:
                show(R.string.updates_saved, getString(R.string.updates_saved_hint, updates.savedName()),
                        R.string.updates_open);
                break;
            case CHECK_FAILED:
            case MANIFEST_INVALID:
                show(R.string.updates_check_failed, getString(phase == AppUpdates.Phase.CHECK_FAILED
                        ? R.string.updates_network_hint : R.string.updates_manifest_hint), R.string.alarm_retry);
                break;
            case INCOMPATIBLE:
                show(R.string.updates_incompatible, getString(R.string.updates_incompatible_hint),
                        R.string.updates_recheck);
                break;
            case APK_INVALID:
                show(R.string.updates_invalid, getString(R.string.updates_invalid_hint), R.string.alarm_retry);
                break;
            case DOWNLOAD_FAILED:
                show(R.string.updates_download_failed, getString(R.string.updates_download_hint), R.string.alarm_retry);
                break;
            case SAVE_FAILED:
                show(R.string.updates_save_failed, getString(R.string.updates_save_hint), R.string.alarm_retry);
                break;
            default:
                show(R.string.updates_idle, getString(R.string.updates_idle_hint), R.string.updates_check);
        }
    }

    private String downloadProgress(UpdateRelease release) {
        return getString(R.string.updates_percent, updates.progress(),
                Formatter.formatShortFileSize(this, release.sizeBytes));
    }

    private void show(int title, String message, int button) {
        boolean error = button == R.string.alarm_retry || updates.phase() == AppUpdates.Phase.INCOMPATIBLE;
        if (error) {
            AccessibilityFeedback.showInlineError(status, title);
        } else {
            AccessibilityFeedback.showInlineStatus(status, getString(title), R.color.text_primary);
        }
        AccessibilityFeedback.showInlineStatus(detail, message);
        action.setText(button);
    }
}
