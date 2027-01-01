package com.edom.alarm.ui;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.R;
import com.edom.alarm.core.scheduler.AlarmCapabilityEvaluator;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.CapabilitySnapshot;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import com.edom.alarm.core.scheduler.AlarmDeliveryPolicy;
import com.edom.alarm.core.scheduler.AutoBackupRestorePolicy;
import com.edom.alarm.core.scheduler.DirectBootStorage;

/** Unified alarm delivery readiness checklist and background keep-alive setup screen. */
public final class AlarmReliabilityActivity extends Activity {
    private static final String NOTIFICATIONS_REQUESTED =
            AutoBackupRestorePolicy.KEY_NOTIFICATIONS_REQUESTED;

    private AlarmApplication application;
    private AlarmCapabilityEvaluator evaluator;

    private View summaryCard;
    private ImageView summaryIcon;
    private TextView summaryTitle;
    private TextView summarySubtitle;

    private View exactAllowed;
    private View exactActionNeeded;
    private Button exactButton;

    private View notificationsAllowed;
    private View notificationsActionNeeded;
    private Button notificationsButton;

    private View fullScreenAllowed;
    private View fullScreenActionNeeded;
    private Button fullScreenButton;

    private View batteryAllowed;
    private View batteryActionNeeded;
    private Button batteryButton;
    private Button oemButton;
    private TextView statusBanner;

    static void open(Activity activity) {
        activity.startActivity(new Intent(activity, AlarmReliabilityActivity.class));
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LocalizationManager.wrapContext(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LocalizationManager.updateActivityLocale(this);
        setContentView(R.layout.activity_alarm_reliability);

        application = AlarmApplication.from(this);
        evaluator = application.capabilityEvaluator();

        findViewById(R.id.reliability_back).setOnClickListener(v -> finish());

        summaryCard = findViewById(R.id.reliability_summary_card);
        summaryIcon = findViewById(R.id.reliability_summary_icon);
        summaryTitle = findViewById(R.id.reliability_summary_title);
        summarySubtitle = findViewById(R.id.reliability_summary_subtitle);

        exactAllowed = findViewById(R.id.status_exact_allowed);
        exactActionNeeded = findViewById(R.id.status_exact_action);
        exactButton = findViewById(R.id.btn_reliability_exact);

        notificationsAllowed = findViewById(R.id.status_notifications_allowed);
        notificationsActionNeeded = findViewById(R.id.status_notifications_action);
        notificationsButton = findViewById(R.id.btn_reliability_notifications);

        fullScreenAllowed = findViewById(R.id.status_full_screen_allowed);
        fullScreenActionNeeded = findViewById(R.id.status_full_screen_action);
        fullScreenButton = findViewById(R.id.btn_reliability_full_screen);

        batteryAllowed = findViewById(R.id.status_battery_allowed);
        batteryActionNeeded = findViewById(R.id.status_battery_action);
        batteryButton = findViewById(R.id.btn_reliability_battery);
        oemButton = findViewById(R.id.btn_reliability_oem_settings);
        statusBanner = findViewById(R.id.tv_status_banner);

        exactButton.setOnClickListener(v -> launchSettingsSafely(evaluator.exactAlarmSettingsIntent()));
        notificationsButton.setOnClickListener(v -> handleNotificationsSetup());
        fullScreenButton.setOnClickListener(v -> launchSettingsSafely(evaluator.fullScreenSettingsIntent()));
        batteryButton.setOnClickListener(v -> OemPermissionHelper.requestIgnoreBatteryOptimizations(this));

        bindOemShortcut();
    }

    @Override
    protected void onResume() {
        super.onResume();
        application.reconciler().reconcile(ReconcileReason.APP_RESUME);
        renderChecklist();
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == AlarmProtectionPresenter.REQUEST_CODE_POST_NOTIFICATIONS) {
            application.reconciler().reconcile(ReconcileReason.APP_RESUME);
            renderChecklist();
        }
    }

    private void bindOemShortcut() {
        if (OemPermissionHelper.isVivoOrIqoo()) {
            oemButton.setVisibility(View.VISIBLE);
            oemButton.setText(R.string.oem_settings_btn);
            oemButton.setOnClickListener(v -> OemPermissionHelper.openOriginOsBackgroundSettings(this));
        } else if (OemPermissionHelper.isSamsung()) {
            oemButton.setVisibility(View.VISIBLE);
            oemButton.setText(R.string.oem_settings_samsung_btn);
            oemButton.setOnClickListener(v -> OemPermissionHelper.openSamsungBackgroundSettings(this));
        } else {
            oemButton.setVisibility(View.GONE);
        }
    }

    private void renderChecklist() {
        CapabilitySnapshot capabilities = evaluator.evaluate();
        boolean ringChannelLimited = evaluator.ringChannelLimited();
        boolean exactReady = capabilities.exactAlarmAvailable;
        boolean notificationsReady = capabilities.notificationsAvailable && !ringChannelLimited;
        boolean fullScreenReady = capabilities.fullScreenAvailable;
        boolean batteryReady = evaluator.isIgnoringBatteryOptimizations();

        bindRow(exactReady, exactAllowed, exactActionNeeded, exactButton);
        bindRow(notificationsReady, notificationsAllowed, notificationsActionNeeded, notificationsButton);
        bindRow(fullScreenReady, fullScreenAllowed, fullScreenActionNeeded, fullScreenButton);
        bindRow(batteryReady, batteryAllowed, batteryActionNeeded, batteryButton);

        int remaining = AlarmDeliveryPolicy.countRemainingSetupSteps(
                capabilities, ringChannelLimited, batteryReady);
        if (remaining == 0) {
            summaryCard.setBackgroundResource(R.drawable.bg_summary_ready);
            summaryIcon.setImageResource(R.drawable.ic_check_circle);
            summaryTitle.setTextColor(getColor(R.color.primary));
            summarySubtitle.setTextColor(getColor(R.color.text_secondary));
            summaryTitle.setText(R.string.alarm_reliability_summary_ready);
            summarySubtitle.setText(R.string.alarm_reliability_summary_ready_hint);
        } else {
            summaryCard.setBackgroundResource(R.drawable.bg_warning);
            summaryIcon.setImageResource(R.drawable.ic_warning);
            summaryTitle.setTextColor(getColor(R.color.warning_text));
            summarySubtitle.setTextColor(getColor(R.color.warning_text));
            summaryTitle.setText(remaining == 1
                    ? getString(R.string.alarm_reliability_summary_single)
                    : getString(R.string.alarm_reliability_summary_plural, remaining));
            summarySubtitle.setText(R.string.alarm_reliability_summary_hint);
        }
    }

    private void bindRow(boolean ready, View allowedBadge, View actionNeeded, Button actionButton) {
        allowedBadge.setVisibility(ready ? View.VISIBLE : View.GONE);
        actionNeeded.setVisibility(ready ? View.GONE : View.VISIBLE);
        actionButton.setVisibility(ready ? View.GONE : View.VISIBLE);
    }

    private void handleNotificationsSetup() {
        CapabilitySnapshot capabilities = evaluator.evaluate();
        if (Build.VERSION.SDK_INT >= 33
                && !capabilities.notificationsAvailable
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            SharedPreferences prefs = DirectBootStorage.alarmPreferences(this);
            // After a permanent denial Android suppresses requestPermissions().
            // An explicit tap must still open system notification settings.
            if (!prefs.getBoolean(NOTIFICATIONS_REQUESTED, false)
                    || shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
                prefs.edit().putBoolean(NOTIFICATIONS_REQUESTED, true).apply();
                requestPermissions(
                        new String[]{Manifest.permission.POST_NOTIFICATIONS},
                        AlarmProtectionPresenter.REQUEST_CODE_POST_NOTIFICATIONS);
                return;
            }
        }
        launchSettingsSafely(evaluator.notificationSettingsIntent(capabilities));
    }

    private void launchSettingsSafely(Intent intent) {
        try {
            if (intent != null && intent.resolveActivity(getPackageManager()) != null) {
                startActivity(intent);
                return;
            }
        } catch (Exception ignored) {
        }
        try {
            Intent fallback = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            fallback.setData(Uri.parse("package:" + getPackageName()));
            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (fallback.resolveActivity(getPackageManager()) != null) {
                startActivity(fallback);
                return;
            }
        } catch (Exception ignored) {
        }
        try {
            Intent systemSettings = new Intent(Settings.ACTION_SETTINGS);
            systemSettings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(systemSettings);
        } catch (Exception e) {
            AccessibilityFeedback.showBannerError(
                    statusBanner, R.string.alarm_protection_open_settings_failed);
        }
    }
}
