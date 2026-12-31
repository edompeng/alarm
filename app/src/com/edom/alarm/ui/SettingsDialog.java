package com.edom.alarm.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import com.edom.alarm.R;
import com.edom.alarm.core.scheduler.SnoozePolicy;

/**
 * Dialog for application settings:
 * 1. Interface language selection (Follow System, Simplified Chinese, English)
 * 2. Advance notification toggle and window duration (15m, 30m, 45m, 60m)
 * 3. 4 customizable Quick Nap preset slots (duration + unit: minutes/hours)
 */
public class SettingsDialog extends AlarmDialog {

    public interface OnSettingsSavedListener {
        void onSettingsSaved(boolean languageChanged);
    }

    public interface OnBackupActionListener {
        void onExportBackup();
        void onImportBackup();
    }

    public static final String PREFS_NAME = "smart_alarm_prefs";
    public static final String KEY_ADVANCE_ENABLED = "advance_notif_enabled";
    public static final String KEY_ADVANCE_MINUTES = "advance_notif_minutes";
    public static final String KEY_POWER_DISMISS = "power_button_dismiss_enabled";
    public static final boolean DEFAULT_POWER_DISMISS = RingingSwipeGuard.DEFAULT_POWER_DISMISS;
    public static final String KEY_DELETE_EXPIRED_ALARMS = "delete_expired_alarms_enabled";
    public static final boolean DEFAULT_DELETE_EXPIRED_ALARMS = true;

    public static final String KEY_NAP_SLOT_1_VAL = "nap_slot_1_val";
    public static final String KEY_NAP_SLOT_1_UNIT = "nap_slot_1_unit";
    public static final String KEY_NAP_SLOT_2_VAL = "nap_slot_2_val";
    public static final String KEY_NAP_SLOT_2_UNIT = "nap_slot_2_unit";
    public static final String KEY_NAP_SLOT_3_VAL = "nap_slot_3_val";
    public static final String KEY_NAP_SLOT_3_UNIT = "nap_slot_3_unit";
    public static final String KEY_NAP_SLOT_4_VAL = "nap_slot_4_val";
    public static final String KEY_NAP_SLOT_4_UNIT = "nap_slot_4_unit";

    public static final String UNIT_MINUTES = "MINUTES";
    public static final String UNIT_HOURS = "HOURS";

    private final Activity mActivity;
    private final OnSettingsSavedListener mListener;
    private final HolidaySyncManager.OnHolidayRulesUpdatedListener mRulesUpdatedListener;
    private final OnBackupActionListener mBackupActionListener;

    public SettingsDialog(Activity activity, OnSettingsSavedListener listener) {
        this(activity, listener, null, null);
    }

    /**
     * Creates the settings dialog with an optional composition-root callback
     * for reconciling alarms after a successful manual holiday sync.
     */
    public SettingsDialog(
            Activity activity,
            OnSettingsSavedListener listener,
            HolidaySyncManager.OnHolidayRulesUpdatedListener rulesUpdatedListener) {
        this(activity, listener, rulesUpdatedListener, null);
    }

    public SettingsDialog(
            Activity activity,
            OnSettingsSavedListener listener,
            HolidaySyncManager.OnHolidayRulesUpdatedListener rulesUpdatedListener,
            OnBackupActionListener backupActionListener) {
        super(activity);
        mActivity = activity;
        mListener = listener;
        mRulesUpdatedListener = rulesUpdatedListener;
        mBackupActionListener = backupActionListener;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.dialog_settings);

        SharedPreferences prefs = mActivity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);

        // 1. Language
        RadioGroup rgLanguage = findViewById(R.id.rg_language);
        RadioButton rbLangSystem = findViewById(R.id.rb_lang_system);
        RadioButton rbLangZh = findViewById(R.id.rb_lang_zh);
        RadioButton rbLangEn = findViewById(R.id.rb_lang_en);

        String currentLang = LocalizationManager.getLanguage(mActivity);
        if (LocalizationManager.LANG_ZH.equals(currentLang)) {
            rbLangZh.setChecked(true);
        } else if (LocalizationManager.LANG_EN.equals(currentLang)) {
            rbLangEn.setChecked(true);
        } else {
            rbLangSystem.setChecked(true);
        }

        // 2. Advance Notification
        Switch swAdvance = findViewById(R.id.sw_advance_notification);
        boolean advEnabled = prefs.getBoolean(KEY_ADVANCE_ENABLED, true);
        swAdvance.setChecked(advEnabled);

        // Ringing behaviour: allow the power button to stop the current ring
        Switch swPowerDismiss = findViewById(R.id.sw_power_button_dismiss);
        swPowerDismiss.setChecked(prefs.getBoolean(KEY_POWER_DISMISS, DEFAULT_POWER_DISMISS));

        // Alarm lifecycle: delete alarms that can never ring again
        Switch swDeleteExpired = findViewById(R.id.sw_delete_expired_alarms);
        swDeleteExpired.setChecked(
                prefs.getBoolean(KEY_DELETE_EXPIRED_ALARMS, DEFAULT_DELETE_EXPIRED_ALARMS));

        RadioGroup rgAdvanceTime = findViewById(R.id.rg_advance_time);
        int advMinutes = prefs.getInt(KEY_ADVANCE_MINUTES, 30);
        if (advMinutes == 15) {
            ((RadioButton) findViewById(R.id.rb_adv_15)).setChecked(true);
        } else if (advMinutes == 45) {
            ((RadioButton) findViewById(R.id.rb_adv_45)).setChecked(true);
        } else if (advMinutes == 60) {
            ((RadioButton) findViewById(R.id.rb_adv_60)).setChecked(true);
        } else {
            ((RadioButton) findViewById(R.id.rb_adv_30)).setChecked(true);
        }

        int[] intervals = {1, 5, 10, 15, 20, 30, 60};
        int[] limits = {0, 1, 2, 3, 5, -1};
        Spinner snoozeMinutes = findViewById(R.id.sp_snooze_minutes);
        Spinner snoozeLimit = findViewById(R.id.sp_snooze_limit);
        populateSnooze(snoozeMinutes, intervals, true,
                prefs.getInt(SnoozePolicy.KEY_MINUTES, SnoozePolicy.DEFAULT_MINUTES));
        populateSnooze(snoozeLimit, limits, false,
                prefs.getInt(SnoozePolicy.KEY_LIMIT, SnoozePolicy.DEFAULT_LIMIT));
        swAdvance.setOnCheckedChangeListener((view, checked) ->
                rgAdvanceTime.setVisibility(checked ? View.VISIBLE : View.GONE));
        rgAdvanceTime.setVisibility(advEnabled ? View.VISIBLE : View.GONE);

        // 3. Quick Nap Preset Slots
        EditText etSlot1Val = findViewById(R.id.et_nap_slot_1_val);
        Spinner spSlot1Unit = findViewById(R.id.sp_nap_slot_1_unit);
        EditText etSlot2Val = findViewById(R.id.et_nap_slot_2_val);
        Spinner spSlot2Unit = findViewById(R.id.sp_nap_slot_2_unit);
        EditText etSlot3Val = findViewById(R.id.et_nap_slot_3_val);
        Spinner spSlot3Unit = findViewById(R.id.sp_nap_slot_3_unit);
        EditText etSlot4Val = findViewById(R.id.et_nap_slot_4_val);
        Spinner spSlot4Unit = findViewById(R.id.sp_nap_slot_4_unit);

        String[] unitOptions = new String[]{
                mActivity.getString(R.string.unit_minutes),
                mActivity.getString(R.string.unit_hours)
        };
        ArrayAdapter<String> unitAdapter = new ArrayAdapter<>(mActivity, android.R.layout.simple_spinner_dropdown_item, unitOptions);

        spSlot1Unit.setAdapter(unitAdapter);
        spSlot2Unit.setAdapter(unitAdapter);
        spSlot3Unit.setAdapter(unitAdapter);
        spSlot4Unit.setAdapter(unitAdapter);

        etSlot1Val.setText(String.valueOf(prefs.getInt(KEY_NAP_SLOT_1_VAL, 15)));
        spSlot1Unit.setSelection(UNIT_HOURS.equals(prefs.getString(KEY_NAP_SLOT_1_UNIT, UNIT_MINUTES)) ? 1 : 0);

        etSlot2Val.setText(String.valueOf(prefs.getInt(KEY_NAP_SLOT_2_VAL, 30)));
        spSlot2Unit.setSelection(UNIT_HOURS.equals(prefs.getString(KEY_NAP_SLOT_2_UNIT, UNIT_MINUTES)) ? 1 : 0);

        etSlot3Val.setText(String.valueOf(prefs.getInt(KEY_NAP_SLOT_3_VAL, 45)));
        spSlot3Unit.setSelection(UNIT_HOURS.equals(prefs.getString(KEY_NAP_SLOT_3_UNIT, UNIT_MINUTES)) ? 1 : 0);

        etSlot4Val.setText(String.valueOf(prefs.getInt(KEY_NAP_SLOT_4_VAL, 60)));
        spSlot4Unit.setSelection(UNIT_HOURS.equals(prefs.getString(KEY_NAP_SLOT_4_UNIT, UNIT_MINUTES)) ? 1 : 0);

        // 4. Statutory Holiday Remote Sync
        EditText etHolidaySyncUrl = findViewById(R.id.et_holiday_sync_url);
        Button btnResetSyncUrl = findViewById(R.id.btn_reset_sync_url);
        Button btnSyncHolidaysNow = findViewById(R.id.btn_sync_holidays_now);

        etHolidaySyncUrl.setText(HolidaySyncManager.getSyncUrl(prefs));

        btnResetSyncUrl.setOnClickListener(v -> etHolidaySyncUrl.setText(HolidaySyncManager.DEFAULT_SYNC_URL));

        btnSyncHolidaysNow.setOnClickListener(v -> {
            String url = etHolidaySyncUrl.getText().toString().trim();
            if (url.isEmpty()) {
                Toast.makeText(mActivity, R.string.toast_sync_url_empty, Toast.LENGTH_SHORT).show();
                return;
            }

            if (!HolidayRules.validSubscription(url)) {
                etHolidaySyncUrl.setError(mActivity.getString(R.string.sync_https_required));
                return;
            }
            btnSyncHolidaysNow.setEnabled(false);
            btnSyncHolidaysNow.setText(mActivity.getString(R.string.sync_in_progress));

            HolidaySyncManager.syncManual(mActivity, url, new HolidaySyncManager.OnSyncCallback() {
                @Override
                public void onSuccess(int year, int holidayCount, int workdayCount) {
                    if (!isShowing() || mActivity.isFinishing() || mActivity.isDestroyed()) return;
                    btnSyncHolidaysNow.setEnabled(true);
                    btnSyncHolidaysNow.setText(mActivity.getString(R.string.sync_now));
                    String successMsg = String.format(mActivity.getString(R.string.sync_success), holidayCount, workdayCount);
                    Toast.makeText(mActivity, successMsg, Toast.LENGTH_LONG).show();
                }

                @Override
                public void onError(String errorMessage) {
                    if (!isShowing() || mActivity.isFinishing() || mActivity.isDestroyed()) return;
                    btnSyncHolidaysNow.setEnabled(true);
                    btnSyncHolidaysNow.setText(mActivity.getString(R.string.sync_now));

                    String errorBody = String.format(mActivity.getString(R.string.sync_failed_msg), errorMessage);
                    new AlertDialog.Builder(mActivity)
                            .setTitle(mActivity.getString(R.string.sync_failed_title))
                            .setMessage(errorBody)
                            .setPositiveButton(mActivity.getString(R.string.confirm), null)
                            .show();
                }
            }, mRulesUpdatedListener);
        });

        // 5. Backup & restore
        Button btnExportJson = findViewById(R.id.btn_export_json);
        Button btnImportJson = findViewById(R.id.btn_import_json);
        btnExportJson.setOnClickListener(v -> {
            dismiss();
            if (mBackupActionListener != null) {
                mBackupActionListener.onExportBackup();
            }
        });
        btnImportJson.setOnClickListener(v -> {
            dismiss();
            if (mBackupActionListener != null) {
                mBackupActionListener.onImportBackup();
            }
        });

        // 6. OEM Background Settings Guide (Vivo/iQOO OriginOS or Samsung One UI)
        View layoutOem = findViewById(R.id.layout_oem_settings);
        Button btnOemGuide = findViewById(R.id.btn_oem_whitelist_guide);
        TextView tvOemTitle = findViewById(R.id.tv_oem_settings_title);
        if (OemPermissionHelper.isVivoOrIqoo()) {
            layoutOem.setVisibility(View.VISIBLE);
            if (tvOemTitle != null) {
                tvOemTitle.setText(R.string.oem_settings_title);
            }
            btnOemGuide.setText(R.string.oem_settings_btn);
            btnOemGuide.setOnClickListener(v -> OemPermissionHelper.openOriginOsBackgroundSettings(mActivity));
        } else if (OemPermissionHelper.isSamsung()) {
            layoutOem.setVisibility(View.VISIBLE);
            if (tvOemTitle != null) {
                tvOemTitle.setText(R.string.oem_settings_samsung_title);
            }
            btnOemGuide.setText(R.string.oem_settings_samsung_btn);
            btnOemGuide.setOnClickListener(v -> OemPermissionHelper.openSamsungBackgroundSettings(mActivity));
        } else {
            layoutOem.setVisibility(View.GONE);
        }

        View.OnClickListener openUpdates = v -> AppUpdateActivity.open(mActivity);
        findViewById(R.id.btn_updates).setOnClickListener(openUpdates);
        TextView tvSettingsVersion = findViewById(R.id.tv_settings_version);
        tvSettingsVersion.setText(AppVersionUtils.getFormattedVersion(mActivity));
        tvSettingsVersion.setOnClickListener(openUpdates);

        // Buttons
        findViewById(R.id.btn_cancel_settings).setOnClickListener(v -> dismiss());

        findViewById(R.id.btn_save_settings).setOnClickListener(v -> {
            String selectedLang = LocalizationManager.LANG_SYSTEM;
            if (rbLangZh.isChecked()) {
                selectedLang = LocalizationManager.LANG_ZH;
            } else if (rbLangEn.isChecked()) {
                selectedLang = LocalizationManager.LANG_EN;
            }

            int selectedAdvMinutes = 30;
            int advCheckId = rgAdvanceTime.getCheckedRadioButtonId();
            if (advCheckId == R.id.rb_adv_15) selectedAdvMinutes = 15;
            else if (advCheckId == R.id.rb_adv_45) selectedAdvMinutes = 45;
            else if (advCheckId == R.id.rb_adv_60) selectedAdvMinutes = 60;

            int s1 = NapEditDialog.readDuration(etSlot1Val, spSlot1Unit);
            if (s1 == 0) return;
            int s2 = NapEditDialog.readDuration(etSlot2Val, spSlot2Unit);
            if (s2 == 0) return;
            int s3 = NapEditDialog.readDuration(etSlot3Val, spSlot3Unit);
            if (s3 == 0) return;
            int s4 = NapEditDialog.readDuration(etSlot4Val, spSlot4Unit);
            if (s4 == 0) return;

            String u1 = spSlot1Unit.getSelectedItemPosition() == 1 ? UNIT_HOURS : UNIT_MINUTES;
            String u2 = spSlot2Unit.getSelectedItemPosition() == 1 ? UNIT_HOURS : UNIT_MINUTES;
            String u3 = spSlot3Unit.getSelectedItemPosition() == 1 ? UNIT_HOURS : UNIT_MINUTES;
            String u4 = spSlot4Unit.getSelectedItemPosition() == 1 ? UNIT_HOURS : UNIT_MINUTES;

            String syncUrlToSave = etHolidaySyncUrl.getText().toString().trim();
            if (syncUrlToSave.isEmpty()) {
                syncUrlToSave = HolidaySyncManager.DEFAULT_SYNC_URL;
            }

            if (!HolidayRules.validSubscription(syncUrlToSave)) {
                etHolidaySyncUrl.setError(mActivity.getString(R.string.sync_https_required));
                etHolidaySyncUrl.requestFocus();
                return;
            }
            boolean langChanged = !selectedLang.equals(currentLang);

            prefs.edit()
                    .putBoolean(KEY_ADVANCE_ENABLED, swAdvance.isChecked())
                    .putInt(KEY_ADVANCE_MINUTES, selectedAdvMinutes)
                    .putInt(SnoozePolicy.KEY_MINUTES, intervals[snoozeMinutes.getSelectedItemPosition()])
                    .putInt(SnoozePolicy.KEY_LIMIT, limits[snoozeLimit.getSelectedItemPosition()])
                    .putBoolean(KEY_POWER_DISMISS, swPowerDismiss.isChecked())
                    .putBoolean(KEY_DELETE_EXPIRED_ALARMS, swDeleteExpired.isChecked())
                    .putInt(KEY_NAP_SLOT_1_VAL, s1)
                    .putString(KEY_NAP_SLOT_1_UNIT, u1)
                    .putInt(KEY_NAP_SLOT_2_VAL, s2)
                    .putString(KEY_NAP_SLOT_2_UNIT, u2)
                    .putInt(KEY_NAP_SLOT_3_VAL, s3)
                    .putString(KEY_NAP_SLOT_3_UNIT, u3)
                    .putInt(KEY_NAP_SLOT_4_VAL, s4)
                    .putString(KEY_NAP_SLOT_4_UNIT, u4)
                    .apply();
            if (HolidaySyncManager.saveSubscription(prefs, syncUrlToSave)) {
                HolidaySyncManager.checkAndSyncAuto(mActivity, mRulesUpdatedListener);
            }

            if (langChanged) {
                LocalizationManager.setLanguage(mActivity, selectedLang);
            }

            Toast.makeText(mActivity, R.string.toast_save_success, Toast.LENGTH_SHORT).show();
            dismiss();

            if (mListener != null) {
                mListener.onSettingsSaved(langChanged);
            }
        });
    }

    private void populateSnooze(Spinner spinner, int[] values, boolean minutes, int selected) {
        String[] labels = new String[values.length];
        int index = 0;
        boolean found = false;
        int fallback = minutes ? SnoozePolicy.DEFAULT_MINUTES : SnoozePolicy.DEFAULT_LIMIT;
        for (int i = 0; i < values.length; i++) {
            int value = values[i];
            if (value == selected || (!found && value == fallback)) {
                index = i;
                found = value == selected;
            }
            if (minutes) {
                labels[i] = mActivity.getString(R.string.snooze_mins, value);
            } else if (value <= 1) {
                labels[i] = mActivity.getString(value < 0 ? R.string.snooze_unlimited
                        : value == 0 ? R.string.snooze_off : R.string.snooze_once);
            } else {
                labels[i] = mActivity.getString(R.string.snooze_times, value);
            }
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                mActivity, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(index);
    }
}
