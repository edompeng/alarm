package com.edom.alarm.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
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
import java.util.Collections;
import java.util.List;

/** Presents current delivery limitations and independently durable missed outcomes. */
public final class AlarmProtectionPresenter {
    public static final int REQUEST_CODE_POST_NOTIFICATIONS = 1001;

    private AlertDialog missedDialog;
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
        this.helpAction.setOnClickListener(view -> AlarmReliabilityActivity.open(activity));
    }

    public void present(ReconcileReport report) {
        present(report, store.loadAll());
    }

    public void present(ReconcileReport report, List<StoredAlarm> loadedAlarms) {
        CapabilitySnapshot capabilities = evaluator.evaluate();
        List<Long> enabledIds = new ArrayList<>();
        List<StoredAlarm> alarms = loadedAlarms == null ? Collections.emptyList() : loadedAlarms;
        for (StoredAlarm alarm : alarms) {
            if (alarm.enabled) {
                enabledIds.add(alarm.id);
            }
        }
        boolean ringChannelLimited = evaluator.ringChannelLimited();
        boolean setupWarning = AlarmDeliveryPolicy.shouldShowSetupWarning(
                capabilities, ringChannelLimited);
        ProtectionLevel level = AlarmDeliveryPolicy.deriveProtection(
                capabilities, report, enabledIds);
        boolean registrationFailed = !enabledIds.isEmpty() && level == ProtectionLevel.LIMITED;
        boolean showWarning = setupWarning || registrationFailed;
        warningContainer.setVisibility(showWarning ? View.VISIBLE : View.GONE);
        if (!showWarning) {
            correctiveAction.setOnClickListener(null);
            return;
        }

        if (setupWarning) {
            int remaining = AlarmDeliveryPolicy.countRemainingSetupSteps(
                    capabilities, ringChannelLimited, evaluator.isIgnoringBatteryOptimizations());
            warningText.setText(remaining == 1
                    ? activity.getString(R.string.alarm_reliability_banner_single)
                    : activity.getString(R.string.alarm_reliability_banner_plural, remaining));
            correctiveAction.setText(R.string.alarm_protection_fix);
            correctiveAction.setOnClickListener(view -> AlarmReliabilityActivity.open(activity));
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
            String label = AlarmUiFormatter.resolveDisplayLabel(
                    outcome.label, activity.getString(R.string.default_alarm_label));
            message.append(activity.getString(resource, label));
        }
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.missed_rings_title)
                .setMessage(message.toString())
                .setPositiveButton(R.string.confirm, (d, which) -> {
                    List<String> outcomeIds = new ArrayList<>(outcomes.size());
                    for (MissedAlarmOutcome outcome : outcomes) {
                        outcomeIds.add(outcome.outcomeId);
                    }
                    store.acknowledgeMissedOutcomes(outcomeIds);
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
}
