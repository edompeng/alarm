#!/usr/bin/env bash
# ==============================================================================
# verify_device.sh: Caller-supplied physical-device delivery verification matrix
# ==============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

if [ "$#" -ne 1 ]; then
    echo "Usage: $0 <authorized Samsung or iQOO/Vivo serial>" >&2
    exit 2
fi

# shellcheck source-path=SCRIPTDIR
# shellcheck source=verification_common.sh
source "${SCRIPT_DIR}/verification_common.sh"

init_verification_runner "device" "$1" \
    "Smart Alarm physical-device delivery baseline" \
    "required_hardware=Samsung One UI or iQOO/Vivo OriginOS"

BASELINE_ALLOWED_STEPS=(
    "Checking physical device connectivity and authorization"
    "Verifying device hardware and Android version >= 11"
    "Compiling and signing debug APK"
    "Installing debug APK on physical device"
    "Granting POST_NOTIFICATIONS runtime permission"
)

echo "========================================================================"
echo " Starting Smart Alarm Physical Device Verification Pipeline"
echo " Target Device: ${SERIAL}"
echo "========================================================================"

require_online_target "Physical-device delivery matrix" "device"
require_clean_target device

# Step 1: Physical Device Online & Authorized
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_device_online() {
    local state
    state=$("${ADB}" -s "${SERIAL}" get-state 2>/dev/null || echo "offline")
    echo -n "(State: ${state}) "
    [ "${state}" = "device" ]
}
require_step "Checking physical device connectivity and authorization" test_device_online

# Step 2: Query Device Hardware & OS Info
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_device_info() {
    local brand model release sdk
    brand=$("${ADB}" -s "${SERIAL}" shell getprop ro.product.manufacturer | tr -d '\r')
    model=$("${ADB}" -s "${SERIAL}" shell getprop ro.product.model | tr -d '\r')
    release=$("${ADB}" -s "${SERIAL}" shell getprop ro.build.version.release | tr -d '\r')
    sdk=$("${ADB}" -s "${SERIAL}" shell getprop ro.build.version.sdk | tr -d '\r')
    echo -n "(${brand} ${model}, Android ${release}, API ${sdk}) "
    [[ "${sdk}" =~ ^[0-9]+$ ]] && [[ "${sdk}" -ge 30 ]] || return 1
    SDK_LEVEL="${sdk}"
}
require_step "Verifying device hardware and Android version >= 11" test_device_info

# Steps 3-5 must succeed before exercising any alarm or changing its state.
require_step "Compiling and signing debug APK" test_build_apk
require_step "Installing debug APK on physical device" test_install_apk
require_step "Granting POST_NOTIFICATIONS runtime permission" test_grant_permissions

# Step 6: Cold Launch MainActivity
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_launch_main() {
    "${ADB}" -s "${SERIAL}" shell input keyevent 224 > /dev/null 2>&1 || true # Wake up screen
    local result
    result=$("${ADB}" -s "${SERIAL}" shell am start -n "${PACKAGE_NAME}/.ui.MainActivity" 2>&1)
    echo "${result}" | grep -q "Starting:" || return 1
    sleep 1
    "${ADB}" -s "${SERIAL}" shell dumpsys window 2>/dev/null | grep -F "${PACKAGE_NAME}/.ui.MainActivity" > /dev/null
}
require_step "Launching MainActivity and asserting top-level window focus" test_launch_main

# Step 7: OriginOS / Vivo Whitelist Intent Verification
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_oem_intent() {
    local resolve
    resolve=$("${ADB}" -s "${SERIAL}" shell pm resolve-activity -a android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS 2>/dev/null || echo "")
    echo "${resolve}" | grep -qiE "priority|match"
}
run_step "Verifying battery optimization & OEM whitelist intent resolution" test_oem_intent

# Step 8: Statutory Holiday Generator Script Output
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_holiday_generator() {
    python3 "${REPO_ROOT}/scripts/generate_holiday_config.py" --year 2026 --output /tmp/holiday_device_test.json > /dev/null
    python3 -c "
import json
data = json.load(open('/tmp/holiday_device_test.json'))
assert data['year'] == 2026
assert len(data['holidays']) > 10
assert len(data['workdays']) > 0
overlap = set(data['holidays']).intersection(set(data['workdays']))
assert len(overlap) == 0
"
}
run_step "Executing and validating scripts/generate_holiday_config.py" test_holiday_generator

# Step 9: Killed-Process Wakeup on OriginOS (FLAG_INCLUDE_STOPPED_PACKAGES)
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_killed_app_wakeup() {
    # 1. Force stop package completely (entering FLAG_STOPPED state)
    "${ADB}" -s "${SERIAL}" shell am force-stop --user current "${PACKAGE_NAME}"
    sleep 1

    # 2. Assert package is in stopped state
    local pkg_dump
    pkg_dump=$("${ADB}" -s "${SERIAL}" shell dumpsys package "${PACKAGE_NAME}")
    echo "${pkg_dump}" | grep -q "stopped=true"

    # 3. Simulate direct AlarmManager Activity trigger with FLAG_INCLUDE_STOPPED_PACKAGES (0x20)
    # This matches am.setAlarmClock() with PendingIntent.getActivity()
    "${ADB}" -s "${SERIAL}" shell am start \
        -a com.edom.alarm.ACTION_ALARM_TRIGGER \
        --el extra_alarm_id 1001 \
        -f 0x10000020 \
        -n "${PACKAGE_NAME}/.ui.RingingActivity" > /dev/null
    sleep 2

    # 4. Assert RingingActivity woke up over lockscreen and acquired focus
    local top_activity
    top_activity=$("${ADB}" -s "${SERIAL}" shell dumpsys window | grep -E "mCurrentFocus|mFocusedApp" | tr -d '\r')
    echo "${top_activity}" | grep -q "RingingActivity"

    # 5. Dismiss ringing activity
    "${ADB}" -s "${SERIAL}" shell input keyevent 4 # KEYCODE_BACK
    sleep 1
}
run_diagnostic "Force-stop plus injected RingingActivity sequence" test_killed_app_wakeup

# Step 10: Vacation Calendar & Clear Skips Verification
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_vacation_and_clear_skips() {
    # The clean-install guard guarantees there is no pre-existing test alarm.
    create_daily_alarm && open_test_calendar && alarm_ui has btn_clear_calendar || return 1
    "${ADB}" -s "${SERIAL}" shell input keyevent 4
}
run_step "Testing Vacation Calendar UI and 'Clear Skips' button on device" test_vacation_and_clear_skips

# Samsung One UI and iQOO/Vivo OriginOS acceptance matrix. A package/component
# injection is diagnostic only; PASS requires an existing AlarmManager operation
# and receiver-to-service evidence after the selected exit state.
# shellcheck disable=SC2317  # Invoked indirectly by verification_common.sh
test_supported_oem() {
    local manufacturer
    manufacturer=$("${ADB}" -s "${SERIAL}" shell getprop ro.product.manufacturer | tr -d '\r' | tr '[:upper:]' '[:lower:]')
    printf '%s\n' "${manufacturer}" > "${BASELINE_DIR}/${SAFE_SERIAL}-manufacturer.txt"
    case "${manufacturer}" in
        *samsung*|*vivo*|*iqoo*) return 0 ;;
        *) return 2 ;;
    esac
}

DELIVERY_PREREQ_CHECK="test_supported_oem"

run_delivery_case "Recognizing Samsung One UI or iQOO/Vivo OriginOS hardware" test_supported_oem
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

finish_verification_run "Physical Device E2E Verification Summary" "PHYSICAL DEVICE E2E"
