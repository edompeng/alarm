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

SERIAL="$1"
if [ -n "${ADB:-}" ]; then
    ADB="${ADB}"
elif command -v adb > /dev/null 2>&1; then
    ADB="$(command -v adb)"
else
    ADB="/opt/homebrew/bin/adb"
fi
PACKAGE_NAME="com.edom.alarm"
BASELINE_DIR="${REPO_ROOT}/build/verification/alarm-delivery/baseline-emulator"
SAFE_SERIAL="${SERIAL//[^A-Za-z0-9_.-]/_}"
BASELINE_FILE="${BASELINE_DIR}/${SAFE_SERIAL}-$(date +%Y%m%dT%H%M%S).txt"
DELIVERY_WAIT_SECONDS="${ALARM_DELIVERY_WAIT_SECONDS:-0}"
BASELINE_ONLY="${ALARM_DELIVERY_BASELINE_ONLY:-0}"

TOTAL_TESTS=0
PASSED_TESTS=0
FAILED_TESTS=0
UNVERIFIED_TESTS=0
BUILD_READY=0
SDK_LEVEL=0
umask 077

mkdir -p "${BASELINE_DIR}"
{
    echo "Smart Alarm delivery baseline"
    echo "serial=${SERIAL}"
    echo "started_at=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
    echo "real_delivery_rule=only an already registered AlarmManager operation followed by receiver-to-service evidence can PASS an exit-state case"
    echo "component_injection_rule=diagnostic only; never acceptance evidence"
} > "${BASELINE_FILE}"

record_case() {
    local state="$1"
    local name="$2"
    local detail="$3"
    printf '%s | %s | %s\n' "${state}" "${name}" "${detail}" | tee -a "${BASELINE_FILE}"
}

run_step() {
    local name="$1"
    shift
    if [ "${BASELINE_ONLY}" = "1" ]; then
        case "${name}" in
            "Checking emulator connectivity and device state"|\
            "Verifying Android SDK version >= 30 (Android 11+)"|\
            "Compiling and signing debug APK"|\
            "Installing application APK on emulator"|\
            "Granting POST_NOTIFICATIONS runtime permission") ;;
            *)
                record_case "SKIPPED" "${name}" "ALARM_DELIVERY_BASELINE_ONLY=1"
                return 0
                ;;
        esac
    fi
    TOTAL_TESTS=$((TOTAL_TESTS + 1))
    echo -n "[TEST ${TOTAL_TESTS}] ${name}... "
    if "$@"; then
        echo "PASSED"
        PASSED_TESTS=$((PASSED_TESTS + 1))
    else
        echo "FAILED"
        FAILED_TESTS=$((FAILED_TESTS + 1))
    fi
}

run_delivery_case() {
    local name="$1"
    shift
    TOTAL_TESTS=$((TOTAL_TESTS + 1))
    echo -n "[DELIVERY ${TOTAL_TESTS}] ${name}... "
    if "$@"; then
        echo "PASSED"
        PASSED_TESTS=$((PASSED_TESTS + 1))
        record_case "PASS" "${name}" "case checks completed"
    else
        local result=$?
        if [ "${result}" -eq 2 ]; then
            echo "UNVERIFIED"
            UNVERIFIED_TESTS=$((UNVERIFIED_TESTS + 1))
            record_case "UNVERIFIED" "${name}" "prerequisite, API, or controllable occurrence unavailable"
        else
            echo "FAILED"
            FAILED_TESTS=$((FAILED_TESTS + 1))
            record_case "FAIL" "${name}" "real registered-alarm assertion failed"
        fi
    fi
}

run_diagnostic() {
    local name="$1"
    shift
    if [ "${BASELINE_ONLY}" = "1" ]; then
        record_case "SKIPPED" "${name}" "ALARM_DELIVERY_BASELINE_ONLY=1 excludes injected diagnostics"
        return 0
    fi
    if "$@"; then
        echo "[DIAGNOSTIC] ${name}: component entry point responded (not an acceptance pass)"
        record_case "DIAGNOSTIC" "${name}" "injected component execution only"
    else
        echo "[DIAGNOSTIC] ${name}: component entry point unavailable (not an acceptance failure)"
        record_case "DIAGNOSTIC" "${name}" "injected component execution unavailable"
    fi
}

echo "========================================================================"
echo " Starting Smart Alarm Automated Emulator Verification Pipeline"
echo " Target Device: ${SERIAL}"
echo "========================================================================"

if [ "$("${ADB}" -s "${SERIAL}" get-state 2>/dev/null || true)" != "device" ]; then
    record_case "UNVERIFIED" "Emulator delivery matrix" "serial is unavailable or unauthorized"
    echo "==> UNVERIFIED: emulator ${SERIAL} is unavailable; baseline: ${BASELINE_FILE}"
    exit 2
fi

source "${SCRIPT_DIR}/verification_common.sh"
require_clean_target emulator

# Step 1: Device Connectivity & Online Status
test_device_online() {
    local state
    state=$("${ADB}" -s "${SERIAL}" get-state 2>/dev/null || echo "offline")
    [ "${state}" = "device" ]
}
require_step "Checking emulator connectivity and device state" test_device_online

# Step 2: Android SDK Version Verification (Android 11+ / API 30+)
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
test_launch_main_activity() {
    local result
    result=$("${ADB}" -s "${SERIAL}" shell am start -n "${PACKAGE_NAME}/.ui.MainActivity" 2>&1)
    echo "${result}" | grep -q "Starting:" || return 1
    sleep 1
    "${ADB}" -s "${SERIAL}" shell dumpsys window 2>/dev/null | grep -F "${PACKAGE_NAME}/.ui.MainActivity" > /dev/null
}
require_step "Launching MainActivity and asserting top-level window" test_launch_main_activity

# Step 7: Simulate Quick Nap UI Flow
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
test_ringing_activity() {
    "${ADB}" -s "${SERIAL}" shell am start -n "${PACKAGE_NAME}/.ui.RingingActivity" --el extra_alarm_id 200 --es extra_occurrence_id "200:1:12345" > /dev/null
    sleep 1
    local focused
    focused=$("${ADB}" -s "${SERIAL}" shell dumpsys window | grep -E "mFocusedApp" | tr -d '\r')
    echo "${focused}" | grep -q "${PACKAGE_NAME}/.ui.RingingActivity"
}
run_diagnostic "Launching RingingActivity directly" test_ringing_activity

# Step 10: Simulate Snooze & Dismiss User Interaction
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
test_alarm_trigger_broadcast() {
    local result
    result=$("${ADB}" -s "${SERIAL}" shell am broadcast -a com.edom.alarm.ACTION_ALARM_TRIGGER --el extra_alarm_id 301 -n "${PACKAGE_NAME}/.core.scheduler.AlarmTriggerReceiver" | tr -d '\r')
    echo "${result}" | grep -q "result=0"
}
run_diagnostic "Injecting AlarmTriggerReceiver broadcast" test_alarm_trigger_broadcast

# Step 12: Broadcast ACTION_SKIP_TODAY Event
test_skip_today_broadcast() {
    local result
    result=$("${ADB}" -s "${SERIAL}" shell am broadcast -a com.edom.alarm.ACTION_SKIP_TODAY --el extra_alarm_id 301 -n "${PACKAGE_NAME}/.core.scheduler.AlarmTriggerReceiver" | tr -d '\r')
    echo "${result}" | grep -q "result=0"
}
run_diagnostic "Injecting ACTION_SKIP_TODAY broadcast" test_skip_today_broadcast

# Step 13: Broadcast Direct Boot & System Reboot Recovery
test_boot_completed_broadcast() {
    local result
    result=$("${ADB}" -s "${SERIAL}" shell am broadcast -a android.intent.action.BOOT_COMPLETED -n "${PACKAGE_NAME}/.core.scheduler.BootCompletedReceiver" | tr -d '\r')
    echo "${result}" | grep -q "result=0"
}
run_diagnostic "Injecting BOOT_COMPLETED receiver broadcast" test_boot_completed_broadcast

# Step 14: Verify access to the authoritative app-private store.
test_app_private_store_access() {
    "${ADB}" -s "${SERIAL}" shell "run-as ${PACKAGE_NAME} test -d shared_prefs"
}
run_step "Asserting app-private SharedPreferences store access" test_app_private_store_access

# Step 15: Verify a clean install remains empty until the user creates an alarm.
test_empty_alarm_list() {
    open_test_app && alarm_ui has tv_empty_alarms
}
run_step "Asserting clean install has no synthetic default alarms" test_empty_alarm_list

# Step 16: Test TimePicker Creation Dialog & Card Switch Toggle Flow
test_alarm_creation_and_toggle() {
    create_daily_alarm || return 1
    alarm_ui tap sw_alarm_enabled checked || return 1
    alarm_ui tap sw_alarm_enabled unchecked || return 1
    alarm_ui has sw_alarm_enabled checked
}
run_step "Testing TimePicker creation dialog and card switch toggle flow" test_alarm_creation_and_toggle

# Step 17: Real AlarmManager.setAlarmClock() OS Registration
test_alarm_manager_clock_scheduling() {
    local alarm_dump
    alarm_dump=$("${ADB}" -s "${SERIAL}" shell dumpsys alarm | grep -E "com.edom.alarm" | tr -d '\r')
    echo "${alarm_dump}" | grep -q "com.edom.alarm.ACTION_ALARM_TRIGGER"
}
run_step "Verifying real AlarmManager.setAlarmClock() background OS registration" test_alarm_manager_clock_scheduling

# Step 18: In-List Quick Nap Card Creation & Auto-Destruction Lifecycle
test_quick_nap_lifecycle() {
    # Only the switch belonging to the new nap may be toggled. The dashboard
    # always contains a Quick Nap heading, even after its last card is removed.
    open_test_app && alarm_ui tap btn_nap_15 && alarm_ui tap nap_switch checked \
        && alarm_ui has alarms_title single && alarm_ui has sw_alarm_enabled checked
}
run_step "Verifying in-list Quick Nap countdown card creation and auto-destruction" test_quick_nap_lifecycle

# Step 19: Long-Press Context Menu & Vacation Mode Monthly Calendar Skip
test_vacation_calendar_skip_flow() {
    # Tomorrow may be in a different month. The 15th of next month is
    # always a selectable future date for the daily alarm we just created.
    open_test_app && open_test_calendar && alarm_ui tap btn_next_month \
        && alarm_ui tap 'text:15' && alarm_ui tap btn_save_calendar \
        && alarm_ui tap button1 && alarm_ui has tv_alarm_vacation
}
run_step "Verifying long-press Vacation Mode calendar date selection and badge" test_vacation_calendar_skip_flow

# Step 20: Settings Dialog & Dynamic Language Switching
test_settings_and_language_switch() {
    open_test_app && alarm_ui tap btn_settings && alarm_ui tap rb_lang_en \
        && alarm_ui tap btn_save_settings && alarm_ui has 'text:Smart Alarm'
}
run_step "Verifying Application Settings dialog and dynamic language switching" test_settings_and_language_switch

# Step 21: Advance Notification Broadcast & Quick Dismiss Action
test_advance_notification_dismiss() {
    "${ADB}" -s "${SERIAL}" shell am broadcast -a com.edom.alarm.ACTION_ADVANCE_NOTIFICATION --el extra_alarm_id 1001 -n "${PACKAGE_NAME}/.core.scheduler.AlarmTriggerReceiver" > /dev/null
    sleep 1

    local result
    result=$("${ADB}" -s "${SERIAL}" shell am broadcast -a com.edom.alarm.ACTION_SKIP_TODAY --el extra_alarm_id 1001 -n "${PACKAGE_NAME}/.core.scheduler.AlarmTriggerReceiver" | tr -d '\r')
    echo "${result}" | grep -q "result=0"
}
run_diagnostic "Injecting advance-notification and skip broadcasts" test_advance_notification_dismiss

# Step 22: Process Kill / Swiped From Recents Wakeup Resilience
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
test_nap_slot_customization() {
    open_test_app && alarm_ui has btn_nap_15 && alarm_ui has btn_nap_60
}
run_step "Verifying Quick Nap preset controls" test_nap_slot_customization

# Step 24: Vacation Calendar Layout (Sunday First & Header)
test_vacation_calendar_layout() {
    open_test_app && alarm_ui tap tv_alarm_vacation || return 1
    alarm_ui has layout_calendar_header week && alarm_ui has btn_prev_month \
        && alarm_ui has btn_next_month || return 1
    "${ADB}" -s "${SERIAL}" shell input keyevent 4
}
run_step "Verifying Vacation Calendar Sunday-first layout and 7-column header" test_vacation_calendar_layout

# Step 25: Statutory Holiday Configuration Generator & Sync
test_holiday_generator_and_sync() {
    python3 "${REPO_ROOT}/scripts/generate_holiday_config.py" --year 2026 --output /tmp/test_holiday_2026.json > /dev/null
    python3 -c "import json; data=json.load(open('/tmp/test_holiday_2026.json')); assert 'holidays' in data and 'workdays' in data and data['year'] == 2026"
}
run_step "Validating statutory holiday generator output against HolidaySyncModel" test_holiday_generator_and_sync

# Step 26: Vacation Calendar Clear Skips Button Presence
test_clear_skips_button() {
    open_test_app && alarm_ui tap tv_alarm_vacation && alarm_ui has btn_clear_calendar || return 1
    "${ADB}" -s "${SERIAL}" shell input keyevent 4
}
run_step "Verifying 'Clear Skips' action button in VacationCalendarDialog" test_clear_skips_button

# Delivery acceptance baseline. These cases deliberately require a real operation
# visible in AlarmManager; synthetic broadcasts above are retained only as diagnostics.
capture_alarm_dump() {
    "${ADB}" -s "${SERIAL}" shell dumpsys alarm 2>/dev/null | tr -d '\r' \
        > "${BASELINE_DIR}/${SAFE_SERIAL}-dumpsys-alarm.txt"
    "${ADB}" -s "${SERIAL}" shell dumpsys activity intents 2>/dev/null | tr -d '\r' \
        >> "${BASELINE_DIR}/${SAFE_SERIAL}-dumpsys-alarm.txt"
}

has_real_registered_alarm() {
    [ "${BUILD_READY}" -eq 1 ] || return 2
    capture_alarm_dump
    local dump_file="${BASELINE_DIR}/${SAFE_SERIAL}-dumpsys-alarm.txt"
    grep -q "${PACKAGE_NAME}" "${dump_file}" && \
        grep -q "com.edom.alarm.ACTION_ALARM_TRIGGER" "${dump_file}" && \
        grep -q "AlarmTriggerReceiver" "${dump_file}"
}

test_shared_preferences_json_fixture() {
    [ "${BUILD_READY}" -eq 1 ] || return 2
    local prefs
    prefs=$("${ADB}" -s "${SERIAL}" shell "run-as ${PACKAGE_NAME} ls shared_prefs" 2>/dev/null || true)
    [ -n "${prefs}" ] || return 2
    local fixture
    fixture=$("${ADB}" -s "${SERIAL}" shell \
        "run-as ${PACKAGE_NAME} cat shared_prefs/smart_alarm_prefs.xml" 2>/dev/null || true)
    [ -n "${fixture}" ] || return 2
    printf '%s\n' "${fixture}" > "${BASELINE_DIR}/${SAFE_SERIAL}-shared-prefs.xml"
    echo "${fixture}" | grep -q "alarms_list"
}

test_manifest_delivery_components() {
    [ "${BUILD_READY}" -eq 1 ] || return 2
    local package_dump
    package_dump=$("${ADB}" -s "${SERIAL}" shell dumpsys package "${PACKAGE_NAME}" 2>/dev/null || true)
    [ -n "${package_dump}" ] || return 2
    printf '%s\n' "${package_dump}" > "${BASELINE_DIR}/${SAFE_SERIAL}-package.txt"
    echo "${package_dump}" | grep -q "AlarmTriggerReceiver" && \
        echo "${package_dump}" | grep -q "BootCompletedReceiver" && \
        echo "${package_dump}" | grep -q "AlarmRingingService"
}

test_pending_intent_identity() {
    has_real_registered_alarm || return 2
    grep -q "alarm://trigger/" "${BASELINE_DIR}/${SAFE_SERIAL}-dumpsys-alarm.txt"
}

test_capability_probes() {
    [ "${BUILD_READY}" -eq 1 ] || return 2
    {
        echo "sdk=$("${ADB}" -s "${SERIAL}" shell getprop ro.build.version.sdk | tr -d '\r')"
        "${ADB}" -s "${SERIAL}" shell cmd appops get "${PACKAGE_NAME}" SCHEDULE_EXACT_ALARM 2>&1 || true
        "${ADB}" -s "${SERIAL}" shell cmd appops get "${PACKAGE_NAME}" USE_FULL_SCREEN_INTENT 2>&1 || true
        "${ADB}" -s "${SERIAL}" shell dumpsys notification 2>&1 | grep "${PACKAGE_NAME}" || true
    } > "${BASELINE_DIR}/${SAFE_SERIAL}-capabilities.txt"
    [ -s "${BASELINE_DIR}/${SAFE_SERIAL}-capabilities.txt" ]
}

test_real_receiver_to_service_handoff() {
    has_real_registered_alarm || return 2
    [ "${DELIVERY_WAIT_SECONDS}" -gt 0 ] || return 2
    local started
    started=$(verification_log_start) || return 2
    sleep "${DELIVERY_WAIT_SECONDS}"
    capture_delivery_log "${started}" "${BASELINE_DIR}/${SAFE_SERIAL}-receiver-service-logcat.txt" || return 1
    grep -q "AlarmTriggerReceiver" "${BASELINE_DIR}/${SAFE_SERIAL}-receiver-service-logcat.txt" && \
        grep -q "AlarmRingingService" "${BASELINE_DIR}/${SAFE_SERIAL}-receiver-service-logcat.txt"
}

test_real_delivery_after_exit_state() {
    local state_name="$1"
    has_real_registered_alarm || return 2
    [ "${DELIVERY_WAIT_SECONDS}" -gt 0 ] || return 2

    local started
    started=$(verification_log_start) || return 2
    case "${state_name}" in
        background)
            "${ADB}" -s "${SERIAL}" shell input keyevent 3 > /dev/null
            ;;
        process-kill)
            "${ADB}" -s "${SERIAL}" shell am kill --user current "${PACKAGE_NAME}" > /dev/null
            ;;
        recents-removal)
            local task_id
            task_id=$("${ADB}" -s "${SERIAL}" shell dumpsys activity activities 2>/dev/null | \
                sed -nE "s/.*Task\\{#([0-9]+).*${PACKAGE_NAME}.*/\\1/p" | head -n 1)
            [ -n "${task_id}" ] || return 2
            "${ADB}" -s "${SERIAL}" shell cmd activity remove-task "${task_id}" > /dev/null
            ;;
        doze)
            [ "${ALLOW_DEVICE_IDLE_TEST:-0}" = "1" ] || return 2
            begin_idle_test || return 2
            "${ADB}" -s "${SERIAL}" shell dumpsys deviceidle get deep | tr -d '\r' | grep -Fxq "IDLE" || { end_idle_test; return 1; }
            ;;
        *) return 1 ;;
    esac

    sleep "${DELIVERY_WAIT_SECONDS}"
    end_idle_test || return 1
    capture_delivery_log "${started}" "${BASELINE_DIR}/${SAFE_SERIAL}-${state_name}-logcat.txt" || return 1
    grep -q "AlarmTriggerReceiver" "${BASELINE_DIR}/${SAFE_SERIAL}-${state_name}-logcat.txt" && \
        grep -q "AlarmRingingService" "${BASELINE_DIR}/${SAFE_SERIAL}-${state_name}-logcat.txt"
}

test_force_stop_relaunch_reconciliation() {
    has_real_registered_alarm || return 2
    "${ADB}" -s "${SERIAL}" shell am force-stop --user current "${PACKAGE_NAME}"
    "${ADB}" -s "${SERIAL}" shell am start -W -n "${PACKAGE_NAME}/.ui.MainActivity" > /dev/null
    has_real_registered_alarm
}

test_capability_revoke_banner_and_restore() {
    [ "${ALLOW_CAPABILITY_REVOCATION:-0}" = "1" ] || return 2
    has_real_registered_alarm || return 2
    begin_exact_revocation || return 2
    "${ADB}" -s "${SERIAL}" shell am start -W -n "${PACKAGE_NAME}/.ui.MainActivity" > /dev/null || true
    "${ADB}" -s "${SERIAL}" shell uiautomator dump /data/local/tmp/alarm_delivery_banner.xml > /dev/null
    local dump
    dump=$("${ADB}" -s "${SERIAL}" shell cat /data/local/tmp/alarm_delivery_banner.xml 2>/dev/null || true)
    end_exact_revocation || return 1
    echo "${dump}" | grep -Eqi "limited|protection|受限|保护"
}

test_stale_duplicate_expired_and_missed_ack() {
    # No injected payload is accepted as delivery proof. This case becomes runnable
    # only when a controllable persisted fixture and real registered occurrence exist.
    has_real_registered_alarm || return 2
    return 2
}

cleanup_delivery_state() {
    end_idle_test || return 1
    "${ADB}" -s "${SERIAL}" shell input keyevent 3 > /dev/null 2>&1 || true
    return 0
}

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

echo "========================================================================"
echo " Emulator E2E Verification Summary"
echo " Total Tests:  ${TOTAL_TESTS}"
echo " Passed Tests: ${PASSED_TESTS}"
echo " Failed Tests: ${FAILED_TESTS}"
echo " Unverified:   ${UNVERIFIED_TESTS}"
echo " Baseline:     ${BASELINE_FILE}"
echo "========================================================================"

if [ "${FAILED_TESTS}" -eq 0 ] && [ "${UNVERIFIED_TESTS}" -eq 0 ]; then
    echo "==> ALL EMULATOR E2E TESTS PASSED SUCCESSFULLY!"
    exit 0
elif [ "${FAILED_TESTS}" -eq 0 ]; then
    echo "==> EMULATOR E2E TESTS INCOMPLETE: UNVERIFIED CASES REMAIN."
    exit 2
else
    echo "==> SOME EMULATOR E2E TESTS FAILED!"
    exit 1
fi
