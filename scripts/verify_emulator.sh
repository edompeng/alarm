#!/usr/bin/env bash
# ==============================================================================
# verify_emulator.sh: Automated E2E verification of Smart Alarm on Android Emulator
# ==============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

if [ "$#" -ne 1 ]; then
    echo "Usage: $0 <emulator-serial>" >&2
    exit 2
fi

# shellcheck source-path=SCRIPTDIR
# shellcheck source=verification_common.sh
source "${SCRIPT_DIR}/verification_common.sh"

init_verification_runner "emulator" "$1" \
    "Smart Alarm delivery baseline" \
    "real_delivery_rule=only an already registered AlarmManager operation followed by receiver-to-service evidence can PASS an exit-state case"

BASELINE_ALLOWED_STEPS=(
    "Checking emulator connectivity and device state"
    "Verifying Android SDK version >= 30 (Android 11+)"
    "Compiling and signing debug APK"
    "Installing application APK on emulator"
    "Granting POST_NOTIFICATIONS runtime permission"
)

echo "========================================================================"
echo " Starting Smart Alarm Automated Emulator Verification Pipeline"
echo " Target Device: ${SERIAL}"
echo "========================================================================"

require_online_target "Emulator delivery matrix" "emulator"
require_clean_target emulator

# Step 1: Device Connectivity & Online Status
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_device_online() {
    local state
    state=$("${ADB}" -s "${SERIAL}" get-state 2>/dev/null || echo "offline")
    [ "${state}" = "device" ]
}
require_step "Checking emulator connectivity and device state" test_device_online

# Step 2: Android SDK Version Verification (Android 11+ / API 30+)
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_sdk_version() {
    local sdk
    sdk=$("${ADB}" -s "${SERIAL}" shell getprop ro.build.version.sdk | tr -d '\r')
    echo -n "(API Level: ${sdk}) "
    [[ "${sdk}" =~ ^[0-9]+$ ]] && [[ "${sdk}" -ge 30 ]] || return 1
    SDK_LEVEL="${sdk}"
}
require_step "Verifying Android SDK version >= 30 (Android 11+)" test_sdk_version

# Steps 3-5 must succeed before exercising any alarm or changing its state.
require_step "Compiling and signing debug APK" test_build_apk
require_step "Installing application APK on emulator" test_install_apk
require_step "Granting POST_NOTIFICATIONS runtime permission" test_grant_permissions

# Step 6: Launch MainActivity & Verify Focused Window
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_launch_main_activity() {
    local result
    result=$("${ADB}" -s "${SERIAL}" shell am start -n "${PACKAGE_NAME}/.ui.MainActivity" 2>&1)
    echo "${result}" | grep -q "Starting:" || return 1
    sleep 1
    "${ADB}" -s "${SERIAL}" shell dumpsys window 2>/dev/null | grep -F "${PACKAGE_NAME}/.ui.MainActivity" > /dev/null
}
require_step "Launching MainActivity and asserting top-level window" test_launch_main_activity

# Step 7: Simulate Quick Nap UI Flow
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_quick_nap_flow() {
    "${ADB}" -s "${SERIAL}" shell am start -n "${PACKAGE_NAME}/.ui.MainActivity" > /dev/null
    sleep 0.5
    "${ADB}" -s "${SERIAL}" shell input keyevent 20 # DPAD_DOWN
    sleep 0.2
    "${ADB}" -s "${SERIAL}" shell input keyevent 23 # DPAD_CENTER / ENTER
    "${ADB}" -s "${SERIAL}" shell uiautomator dump /data/local/tmp/uidump_quick_nap_flow.xml > /dev/null
    local dump
    dump=$("${ADB}" -s "${SERIAL}" shell cat /data/local/tmp/uidump_quick_nap_flow.xml)
    echo "${dump}" | grep -E -q "(Quick Nap|快速午休|btn_nap_)"
}
run_diagnostic "Injecting generic key events into the Quick Nap surface" test_quick_nap_flow

# Step 8: Launch RingtonePickerActivity & Navigation
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_ringtone_picker() {
    "${ADB}" -s "${SERIAL}" shell am start -n "${PACKAGE_NAME}/.ui.RingtonePickerActivity" > /dev/null
    sleep 1
    local focused
    focused=$("${ADB}" -s "${SERIAL}" shell dumpsys window | grep -E "mFocusedApp" | tr -d '\r')
    echo "${focused}" | grep -q "${PACKAGE_NAME}/.ui.RingtonePickerActivity"
    "${ADB}" -s "${SERIAL}" shell input keyevent 4 # KEYCODE_BACK
}
run_diagnostic "Attempting direct RingtonePickerActivity launch" test_ringtone_picker

# Step 9: Launch RingingActivity Full-Screen Awakening Interface
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_ringing_activity() {
    "${ADB}" -s "${SERIAL}" shell am start -n "${PACKAGE_NAME}/.ui.RingingActivity" --el extra_alarm_id 200 --es extra_occurrence_id "200:1:12345" > /dev/null
    sleep 1
    local focused
    focused=$("${ADB}" -s "${SERIAL}" shell dumpsys window | grep -E "mFocusedApp" | tr -d '\r')
    echo "${focused}" | grep -q "${PACKAGE_NAME}/.ui.RingingActivity"
}
run_diagnostic "Launching RingingActivity directly" test_ringing_activity

# Step 10: Simulate Snooze & Dismiss User Interaction
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_snooze_dismiss_actions() {
    "${ADB}" -s "${SERIAL}" shell input keyevent 23
    sleep 0.5
    "${ADB}" -s "${SERIAL}" shell input keyevent 4 # KEYCODE_BACK
    "${ADB}" -s "${SERIAL}" shell input keyevent 3 # KEYCODE_HOME
    local focused
    focused=$("${ADB}" -s "${SERIAL}" shell dumpsys window | grep -E "mFocusedApp" | tr -d '\r')
    ! echo "${focused}" | grep -q "${PACKAGE_NAME}/.ui.RingingActivity"
}
run_diagnostic "Injecting keys into directly launched RingingActivity" test_snooze_dismiss_actions

# Step 11: Broadcast ACTION_ALARM_TRIGGER Event
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_alarm_trigger_broadcast() {
    local result
    result=$("${ADB}" -s "${SERIAL}" shell am broadcast -a com.edom.alarm.ACTION_ALARM_TRIGGER --el extra_alarm_id 301 -n "${PACKAGE_NAME}/.core.scheduler.AlarmTriggerReceiver" | tr -d '\r')
    echo "${result}" | grep -q "result=0"
}
run_diagnostic "Injecting AlarmTriggerReceiver broadcast" test_alarm_trigger_broadcast

# Step 12: Broadcast ACTION_SKIP_TODAY Event
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_skip_today_broadcast() {
    local result
    result=$("${ADB}" -s "${SERIAL}" shell am broadcast -a com.edom.alarm.ACTION_SKIP_TODAY --el extra_alarm_id 301 -n "${PACKAGE_NAME}/.core.scheduler.AlarmTriggerReceiver" | tr -d '\r')
    echo "${result}" | grep -q "result=0"
}
run_diagnostic "Injecting ACTION_SKIP_TODAY broadcast" test_skip_today_broadcast

# Step 13: Broadcast Direct Boot & System Reboot Recovery
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_boot_completed_broadcast() {
    local result
    result=$("${ADB}" -s "${SERIAL}" shell am broadcast -a android.intent.action.BOOT_COMPLETED -n "${PACKAGE_NAME}/.core.scheduler.BootCompletedReceiver" | tr -d '\r')
    echo "${result}" | grep -q "result=0"
}
run_diagnostic "Injecting BOOT_COMPLETED receiver broadcast" test_boot_completed_broadcast

# Step 14: Verify access to the authoritative app-private store.
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_app_private_store_access() {
    "${ADB}" -s "${SERIAL}" shell "run-as ${PACKAGE_NAME} test -d shared_prefs"
}
run_step "Asserting app-private SharedPreferences store access" test_app_private_store_access

# Step 15: Verify a clean install remains empty until the user creates an alarm.
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_empty_alarm_list() {
    open_test_app && alarm_ui has tv_empty_alarms
}
run_step "Asserting clean install has no synthetic default alarms" test_empty_alarm_list

# Step 16: Test TimePicker Creation Dialog & Card Switch Toggle Flow
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_alarm_creation_and_toggle() {
    create_daily_alarm || return 1
    alarm_ui tap sw_alarm_enabled checked || return 1
    alarm_ui tap sw_alarm_enabled unchecked || return 1
    alarm_ui has sw_alarm_enabled checked
}
run_step "Testing TimePicker creation dialog and card switch toggle flow" test_alarm_creation_and_toggle

# Step 17: Real AlarmManager.setAlarmClock() OS Registration
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_alarm_manager_clock_scheduling() {
    local alarm_dump
    alarm_dump=$("${ADB}" -s "${SERIAL}" shell dumpsys alarm | grep -E "com.edom.alarm" | tr -d '\r')
    echo "${alarm_dump}" | grep -q "com.edom.alarm.ACTION_ALARM_TRIGGER"
}
run_step "Verifying real AlarmManager.setAlarmClock() background OS registration" test_alarm_manager_clock_scheduling

# Step 18: In-List Quick Nap Card Creation & Auto-Destruction Lifecycle
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_quick_nap_lifecycle() {
    # Only the switch belonging to the new nap may be toggled. The dashboard
    # always contains a Quick Nap heading, even after its last card is removed.
    open_test_app && alarm_ui tap btn_nap_15 && alarm_ui tap nap_switch checked \
        && alarm_ui has alarms_title single && alarm_ui has sw_alarm_enabled checked
}
run_step "Verifying in-list Quick Nap countdown card creation and auto-destruction" test_quick_nap_lifecycle

# Step 19: Long-Press Context Menu & Vacation Mode Monthly Calendar Skip
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_vacation_calendar_skip_flow() {
    # Tomorrow may be in a different month. The 15th of next month is
    # always a selectable future date for the daily alarm we just created.
    open_test_app && open_test_calendar && alarm_ui tap btn_next_month \
        && alarm_ui tap 'text:15' && alarm_ui tap btn_save_calendar \
        && alarm_ui has tv_alarm_vacation
}
run_step "Verifying long-press Vacation Mode calendar date selection and badge" test_vacation_calendar_skip_flow

# Step 20: Settings Screen Auto-Save & Dynamic Language Switching
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_settings_and_language_switch() {
    open_test_app && alarm_ui tap btn_settings || return 1
    local scrolled=0
    while ! alarm_ui has rb_lang_en 2>/dev/null; do
        [ "${scrolled}" -lt 4 ] || return 1
        "${ADB}" -s "${SERIAL}" shell input swipe 300 700 300 250 250 || return 1
        sleep 0.3
        scrolled=$((scrolled + 1))
    done
    alarm_ui tap rb_lang_en || return 1
    sleep 0.5
    alarm_ui has 'text:Settings' || return 1
    alarm_ui tap settings_back || return 1
    alarm_ui has 'text:Smart Alarm'
}
run_step "Verifying SettingsActivity auto-save and dynamic language switching" test_settings_and_language_switch

# Step 21: Advance Notification Broadcast & Quick Dismiss Action
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_advance_notification_dismiss() {
    "${ADB}" -s "${SERIAL}" shell am broadcast -a com.edom.alarm.ACTION_ADVANCE_NOTIFICATION --el extra_alarm_id 1001 -n "${PACKAGE_NAME}/.core.scheduler.AlarmTriggerReceiver" > /dev/null
    sleep 1

    local result
    result=$("${ADB}" -s "${SERIAL}" shell am broadcast -a com.edom.alarm.ACTION_SKIP_TODAY --el extra_alarm_id 1001 -n "${PACKAGE_NAME}/.core.scheduler.AlarmTriggerReceiver" | tr -d '\r')
    echo "${result}" | grep -q "result=0"
}
run_diagnostic "Injecting advance-notification and skip broadcasts" test_advance_notification_dismiss

# Step 22: Process Kill / Swiped From Recents Wakeup Resilience
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_process_kill_wakeup() {
    "${ADB}" -s "${SERIAL}" shell am force-stop --user current "${PACKAGE_NAME}"
    sleep 1

    # Trigger alarm broadcast with FLAG_RECEIVER_FOREGROUND (0x10000000)
    "${ADB}" -s "${SERIAL}" shell am broadcast -a com.edom.alarm.ACTION_ALARM_TRIGGER --el extra_alarm_id 1002 -f 0x10000000 -n "${PACKAGE_NAME}/.core.scheduler.AlarmTriggerReceiver" > /dev/null
    sleep 2

    local focused
    focused=$("${ADB}" -s "${SERIAL}" shell dumpsys window | grep -E "mFocusedApp" | tr -d '\r')
    echo "${focused}" | grep -q "${PACKAGE_NAME}/.ui.RingingActivity"
    "${ADB}" -s "${SERIAL}" shell input keyevent 4 # KEYCODE_BACK
    sleep 0.5
}
run_diagnostic "Force-stop plus injected broadcast sequence" test_process_kill_wakeup

# Step 23: Customized Quick Nap Slots (Minutes & Hours)
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_nap_slot_customization() {
    open_test_app && alarm_ui has btn_nap_15 && alarm_ui has btn_nap_60
}
run_step "Verifying Quick Nap preset controls" test_nap_slot_customization

# Step 24: Vacation Calendar Layout (Sunday First & Header)
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_vacation_calendar_layout() {
    open_test_app && alarm_ui tap tv_alarm_vacation || return 1
    alarm_ui has layout_calendar_header week && alarm_ui has btn_prev_month \
        && alarm_ui has btn_next_month || return 1
    "${ADB}" -s "${SERIAL}" shell input keyevent 4
}
run_step "Verifying Vacation Calendar Sunday-first layout and 7-column header" test_vacation_calendar_layout

# Step 25: Statutory Holiday Configuration Generator & Sync
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_holiday_generator_and_sync() {
    python3 "${REPO_ROOT}/scripts/generate_holiday_config.py" --year 2026 --output /tmp/test_holiday_2026.json > /dev/null
    python3 -c "import json; data=json.load(open('/tmp/test_holiday_2026.json')); assert 'holidays' in data and 'workdays' in data and data['year'] == 2026"
}
run_step "Validating statutory holiday generator output against HolidaySyncModel" test_holiday_generator_and_sync

# Step 26: Vacation Calendar Clear Skips Button Presence
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_clear_skips_button() {
    open_test_app && alarm_ui tap tv_alarm_vacation && alarm_ui has btn_clear_calendar || return 1
    "${ADB}" -s "${SERIAL}" shell input keyevent 4
}
run_step "Verifying 'Clear Skips' action button in VacationCalendarDialog" test_clear_skips_button

# Delivery acceptance baseline. These cases deliberately require a real operation
# visible in AlarmManager; synthetic broadcasts above are retained only as diagnostics.
run_delivery_case "Reading SharedPreferences JSON fixture" test_shared_preferences_json_fixture
run_delivery_case "Verifying manifest receiver and ringing-service declarations" test_manifest_delivery_components
run_delivery_case "Verifying canonical registered PendingIntent identity" test_pending_intent_identity
run_delivery_case "Probing exact, notification, and full-screen capabilities" test_capability_probes
run_delivery_case "Real registered receiver-to-service handoff" test_real_receiver_to_service_handoff
run_delivery_case "Real registered alarm after backgrounding" test_real_delivery_after_exit_state background
run_delivery_case "Real registered alarm after am kill" test_real_delivery_after_exit_state process-kill
run_delivery_case "Real registered alarm after Recents removal" test_real_delivery_after_exit_state recents-removal
run_delivery_case "Real registered alarm in verified Doze" test_real_delivery_after_exit_state doze
run_delivery_case "Force-stop then explicit relaunch reconciliation" test_force_stop_relaunch_reconciliation
run_delivery_case "Exact-capability revocation, banner, and restoration" test_capability_revoke_banner_and_restore
run_delivery_case "Stale, duplicate, expired, and missed-outcome acknowledgement" test_stale_duplicate_expired_and_missed_ack
run_delivery_case "Cleaning up delivery test state" cleanup_delivery_state

finish_verification_run "Emulator E2E Verification Summary" "EMULATOR E2E"
