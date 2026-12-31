package com.edom.alarm.ui;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;
import com.edom.alarm.R;
import com.edom.alarm.core.scheduler.AlarmCapabilityEvaluator;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.CapabilitySnapshot;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedAlarmOutcome;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ProtectionLevel;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReport;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import com.edom.alarm.core.scheduler.AlarmDeliveryPolicy;
import com.edom.alarm.core.scheduler.AlarmScheduleStore;
import java.util.ArrayList;
import java.util.List;

/** Presents current delivery limitations and independently durable missed outcomes. */
public final class AlarmProtectionPresenter {
    public static final int REQUEST_CODE_POST_NOTIFICATIONS = 1001;

    private static final String NOTIFICATIONS_REQUESTED = "notification_permission_requested";
    private AlertDialog missedDialog;
    private AlertDialog forceStopDialog;
    private final Activity activity;
    private final View warningContainer;
    private final TextView warningText;
    private final Button correctiveAction;
    private final View helpAction;
    private final AlarmScheduleStore store;
    private final AlarmCapabilityEvaluator evaluator;
    private final Runnable retryAction;

    public AlarmProtectionPresenter(
            Activity activity,
            View warningContainer,
            TextView warningText,
            Button correctiveAction,
            View helpAction,
            AlarmScheduleStore store,
            AlarmCapabilityEvaluator evaluator,
            Runnable retryAction) {
        this.activity = activity;
        this.warningContainer = warningContainer;
        this.warningText = warningText;
        this.correctiveAction = correctiveAction;
        this.helpAction = helpAction;
        this.store = store;
        this.evaluator = evaluator;
        this.retryAction = retryAction;
        this.helpAction.setOnClickListener(view -> showForceStopGuidance());
    }

    public void present(ReconcileReport report) {
        CapabilitySnapshot capabilities = evaluator.evaluate();
        List<Long> enabledIds = new ArrayList<>();
        List<StoredAlarm> alarms = store.loadAll();
        for (StoredAlarm alarm : alarms) {
            if (alarm.enabled) {
                enabledIds.add(alarm.id);
            }
        }
        ProtectionLevel level = AlarmDeliveryPolicy.deriveProtection(
                capabilities, report, enabledIds);
        boolean channelLimited = !enabledIds.isEmpty() && evaluator.ringChannelLimited();
        boolean ready = enabledIds.isEmpty() || (level == ProtectionLevel.FULL && !channelLimited);
        warningContainer.setVisibility(ready ? View.GONE : View.VISIBLE);
        if (ready) {
            correctiveAction.setOnClickListener(null);
            return;
        }

        correctiveAction.setText(R.string.alarm_protection_fix);
        if (!capabilities.exactAlarmAvailable) {
            warningText.setText(R.string.alarm_protection_exact_limited);
            openSettingsOnClick(capabilities);
        } else if (!capabilities.notificationsAvailable) {
            warningText.setText(R.string.alarm_protection_notification_limited);
            openSettingsOnClick(capabilities);
        } else if (channelLimited) {
            warningText.setText(R.string.alarm_channel_limited);
            openSettingsOnClick(capabilities);
        } else if (!capabilities.fullScreenAvailable) {
            warningText.setText(R.string.alarm_protection_full_screen_limited);
            openSettingsOnClick(capabilities);
        } else {
            List<String> failed = new ArrayList<>();
            for (StoredAlarm alarm : alarms) {
                if (report != null && report.failedAlarmIds.contains(alarm.id)) {
                    failed.add(alarm.nextTriggerAtMs > 0
                            ? RingCountdownFormatter.time(activity, alarm.nextTriggerAtMs)
                            : String.format(java.util.Locale.ROOT, "%02d:%02d", alarm.hour, alarm.minute));
                }
            }
            String warning = activity.getString(R.string.alarm_protection_registration_failed);
            warningText.setText(failed.isEmpty() ? warning : warning + "\n" + String.join(" · ", failed));
            correctiveAction.setText(R.string.alarm_retry);
            correctiveAction.setOnClickListener(view -> retryAction.run());
        }
    }

    public void presentPendingMissedOutcomes() {
        if (activity.isFinishing() || activity.isDestroyed()
                || (missedDialog != null && missedDialog.isShowing())) return;
        List<MissedAlarmOutcome> outcomes = store.loadPendingMissedOutcomes();
        if (outcomes.isEmpty()) {
            return;
        }
        StringBuilder message = new StringBuilder();
        for (MissedAlarmOutcome outcome : outcomes) {
            if (message.length() > 0) {
                message.append('\n');
            }
            int resource = outcome.missedState == MissedState.MISSED_QUICK_NAP
                    ? R.string.missed_alarm_quick_nap
                    : outcome.missedState == MissedState.MISSED_RECURRING
                            ? R.string.missed_alarm_recurring : R.string.missed_alarm_once;
            String label = outcome.label.trim().isEmpty()
                    ? activity.getString(R.string.default_alarm_label) : outcome.label;
            message.append(activity.getString(resource, label));
        }
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.missed_rings_title)
                .setMessage(message.toString())
                .setPositiveButton(R.string.confirm, (d, which) -> {
                    for (MissedAlarmOutcome outcome : outcomes) {
                        store.acknowledgeMissedOutcome(outcome.outcomeId);
                    }
                })
                .setCancelable(false)
                .show();
        missedDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (missedDialog == d) {
                missedDialog = null;
            }
        });
    }

    void dispose() {
        if (missedDialog != null) {
            AlertDialog dialog = missedDialog;
            missedDialog = null;
            dialog.dismiss();
        }
        if (forceStopDialog != null) {
            AlertDialog dialog = forceStopDialog;
            forceStopDialog = null;
            dialog.dismiss();
        }
    }

    private void openSettingsOnClick(CapabilitySnapshot capabilities) {
        correctiveAction.setOnClickListener(view -> {
            if (Build.VERSION.SDK_INT >= 33 && capabilities.exactAlarmAvailable
                    && !capabilities.notificationsAvailable
                    && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                            != PackageManager.PERMISSION_GRANTED) {
                SharedPreferences prefs = activity.getSharedPreferences(
                        SettingsDialog.PREFS_NAME, Activity.MODE_PRIVATE);
                // After a permanent denial Android suppresses requestPermissions().
                // An explicit tap must still offer a way into notification settings.
                if (!prefs.getBoolean(NOTIFICATIONS_REQUESTED, false)
                        || activity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
                    prefs.edit().putBoolean(NOTIFICATIONS_REQUESTED, true).apply();
                    activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                            REQUEST_CODE_POST_NOTIFICATIONS);
                    return;
                }
            }

            safeLaunchSettings(capabilities);
        });
    }

    public void safeLaunchSettings(CapabilitySnapshot capabilities) {
        try {
            Intent intent = evaluator.highestImpactSettingsIntent(capabilities);
            activity.startActivity(intent);
        } catch (Exception e) {
            try {
                Intent fallback = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                fallback.setData(Uri.parse("package:" + activity.getPackageName()));
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(fallback);
            } catch (Exception fallbackEx) {
                try {
                    Intent systemSettings = new Intent(Settings.ACTION_SETTINGS);
                    systemSettings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    activity.startActivity(systemSettings);
                } catch (Exception ex) {
                    Toast.makeText(activity, R.string.alarm_protection_open_settings_failed, Toast.LENGTH_SHORT).show();
                }
            }
        }
    }

    void showForceStopGuidance() {
        if (activity.isFinishing() || activity.isDestroyed()
                || (forceStopDialog != null && forceStopDialog.isShowing())) {
            return;
        }
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.alarm_protection_help)
                .setMessage(activity.getString(
                        R.string.alarm_force_stop_guidance) + "\n\nAndroid API " + Build.VERSION.SDK_INT)
                .setPositiveButton(android.R.string.ok, null)
                .show();
        forceStopDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (forceStopDialog == d) {
                forceStopDialog = null;
            }
        });
    }

    boolean isForceStopGuidanceShowing() {
        return forceStopDialog != null && forceStopDialog.isShowing();
    }
}
