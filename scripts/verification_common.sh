#!/usr/bin/env bash
# Shared runner, safety guards, and delivery checks for Android verification matrices.
FORCED_IDLE=0
PREVIOUS_EXACT_MODE=''
TEST_INSTALL_ATTEMPTED=0
TEST_USER=''
TEST_DIGEST=''
TEST_VERSION=''
DELIVERY_PREREQ_CHECK="${DELIVERY_PREREQ_CHECK:-}"

init_verification_runner() {
    local target_kind="$1"
    local serial="$2"
    local baseline_title="$3"
    shift 3

    TARGET_KIND="${target_kind}"
    SERIAL="${serial}"
    if [ -n "${ADB:-}" ]; then
        ADB="${ADB}"
    elif command -v adb > /dev/null 2>&1; then
        ADB="$(command -v adb)"
    else
        ADB="/opt/homebrew/bin/adb"
    fi
    PACKAGE_NAME="com.edom.alarm"
    BASELINE_DIR="${REPO_ROOT}/build/verification/alarm-delivery/baseline-${target_kind}"
    SAFE_SERIAL="${SERIAL//[^A-Za-z0-9_.-]/_}"
    BASELINE_FILE="${BASELINE_DIR}/${SAFE_SERIAL}-$(date +%Y%m%dT%H%M%S).txt"
    DELIVERY_WAIT_SECONDS="${ALARM_DELIVERY_WAIT_SECONDS:-0}"
    BASELINE_ONLY="${ALARM_DELIVERY_BASELINE_ONLY:-0}"
    DELIVERY_PREREQ_CHECK=''
    BASELINE_ALLOWED_STEPS=()

    TOTAL_TESTS=0
    PASSED_TESTS=0
    FAILED_TESTS=0
    UNVERIFIED_TESTS=0
    BUILD_READY=0
    SDK_LEVEL=0
    umask 077

    mkdir -p "${BASELINE_DIR}"
    {
        echo "${baseline_title}"
        echo "serial=${SERIAL}"
        echo "started_at=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
        local line
        for line in "$@"; do
            echo "${line}"
        done
        echo "component_injection_rule=diagnostic only; never acceptance evidence"
    } > "${BASELINE_FILE}"
}

record_case() {
    local state="$1"
    local name="$2"
    local detail="$3"
    printf '%s | %s | %s\n' "${state}" "${name}" "${detail}" | tee -a "${BASELINE_FILE}"
}

run_step() {
    local name="$1"
    shift
    if [ "${BASELINE_ONLY:-0}" = "1" ]; then
        local allowed=0 step
        for step in "${BASELINE_ALLOWED_STEPS[@]+"${BASELINE_ALLOWED_STEPS[@]}"}"; do
            if [ "${name}" = "${step}" ]; then
                allowed=1
                break
            fi
        done
        if [ "${allowed}" -eq 0 ]; then
            record_case "SKIPPED" "${name}" "ALARM_DELIVERY_BASELINE_ONLY=1"
            return 0
        fi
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
            local detail="prerequisite, API, or controllable occurrence unavailable"
            if [ "${TARGET_KIND:-}" = "device" ]; then
                detail="prerequisite, OEM behavior, or controllable occurrence unavailable"
            fi
            echo "UNVERIFIED"
            UNVERIFIED_TESTS=$((UNVERIFIED_TESTS + 1))
            record_case "UNVERIFIED" "${name}" "${detail}"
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
    if [ "${BASELINE_ONLY:-0}" = "1" ]; then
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

require_online_target() {
    local matrix_label="$1"
    local target_label="${2:-${TARGET_KIND:-device}}"
    if [ "$("${ADB}" -s "${SERIAL}" get-state 2>/dev/null || true)" != "device" ]; then
        record_case "UNVERIFIED" "${matrix_label}" "serial is unavailable or unauthorized"
        echo "==> UNVERIFIED: ${target_label} ${SERIAL} is unavailable; baseline: ${BASELINE_FILE}"
        exit 2
    fi
}

finish_verification_run() {
    local title="$1"
    local upper_label="$2"
    echo "========================================================================"
    echo " ${title}"
    echo " Target Device: ${SERIAL}"
    echo " Total Tests:   ${TOTAL_TESTS}"
    echo " Passed Tests:  ${PASSED_TESTS}"
    echo " Failed Tests:  ${FAILED_TESTS}"
    echo " Unverified:    ${UNVERIFIED_TESTS}"
    echo " Baseline:      ${BASELINE_FILE}"
    echo "========================================================================"

    if [ "${FAILED_TESTS}" -eq 0 ] && [ "${UNVERIFIED_TESTS}" -eq 0 ]; then
        echo "==> ALL ${upper_label} TESTS PASSED SUCCESSFULLY!"
        exit 0
    elif [ "${FAILED_TESTS}" -eq 0 ]; then
        echo "==> ${upper_label} TESTS INCOMPLETE: UNVERIFIED CASES REMAIN."
        exit 2
    else
        echo "==> SOME ${upper_label} TESTS FAILED!"
        exit 1
    fi
}

verification_target_is_clean() {
    local kind="$1" kernel boot
    kernel=$("${ADB}" -s "${SERIAL}" shell getprop ro.kernel.qemu | tr -d '\r') || return 1
    boot=$("${ADB}" -s "${SERIAL}" shell getprop ro.boot.qemu | tr -d '\r') || return 1
    if [[ "${kernel}" == 1 || "${boot}" == 1 ]]; then
        [[ "${kind}" == emulator ]] || return 1
    else
        [[ "${kind}" == device ]] || return 1
    fi
    TEST_USER=$("${ADB}" -s "${SERIAL}" shell am get-current-user | tr -d '\r') || return 1
    [[ "${TEST_USER}" =~ ^[0-9]+$ ]] || return 1
    verification_app_absent
}

verification_app_absent() {
    local packages
    # Include uninstalled packages with retained data. An empty/error response
    # cannot establish that the device is clean, even if adb returned success.
    packages=$("${ADB}" -s "${SERIAL}" shell pm list packages -u --user all | tr -d '\r') || return 1
    grep -Fxq 'package:android' <<< "${packages}" || return 1
    if grep -Fxq "package:${PACKAGE_NAME}" <<< "${packages}"; then
        return 1
    fi
    ! grep -Evq '^package:[a-zA-Z0-9_.]+$' <<< "${packages}"
}

require_clean_target() {
    if ! verification_target_is_clean "$1"; then
        record_case "UNVERIFIED" "Safe test target" "wrong device type, unreadable package list, or existing app data"
        echo "Use a clean, dedicated $1. Existing installations and retained data are never replaced." >&2
        exit 2
    fi
}

require_step() {
    local before="${FAILED_TESTS}"
    run_step "$@"
    if [[ "${FAILED_TESTS}" != "${before}" ]]; then
        record_case "FAIL" "$1" "prerequisite failed; no further device operations"
        exit 1
    fi
}

test_build_apk() {
    # A developer shell can contain production signing variables. Tests use
    # only a fresh debug artifact and must never fall back to stale Bazel output.
    local build_id
    # Give this run a unique APK digest even when two builds start in one second.
    build_id=$(python3 -c 'import uuid; print(uuid.uuid4().hex)') || return 1
    TEST_VERSION=$(date +%s) || return 1
    APK_PATH="${BASELINE_DIR}/${SAFE_SERIAL}-${build_id}-debug.apk"
    ALARM_RELEASE_KEYSTORE='' bash "${SCRIPT_DIR}/build_apk.sh" --debug --version-code "${TEST_VERSION}" \
        --output "${APK_PATH}" --version-name "verification-${build_id}" > /dev/null || return 1
    [[ -s "${APK_PATH}" ]] || return 1
    TEST_DIGEST=$(shasum -a 256 "${APK_PATH}" | cut -d ' ' -f1) || return 1
    [[ "${TEST_DIGEST}" =~ ^[0-9a-f]{64}$ ]] || return 1
    BUILD_READY=1
}

test_install_apk() {
    [[ "${BUILD_READY}" == 1 ]] || return 1
    # -R lets PackageManager reject even a concurrent install after preflight.
    local result
    # ADB may lose its response after Android committed the installation.
    TEST_INSTALL_ATTEMPTED=1
    result=$("${ADB}" -s "${SERIAL}" install -R -t --user "${TEST_USER}" "${APK_PATH}") || return 1
    grep -Eq '^Success[[:space:]]*$' <<< "${result}"
}

remove_test_install() {
    [[ "${TEST_INSTALL_ATTEMPTED}" == 1 ]] || return 0
    if verification_app_absent; then return 0; fi
    # If the device was disconnected or the package was replaced, leave it
    # alone. Verify both the exact installed bytes and the version at removal.
    local location digest result
    location=$("${ADB}" -s "${SERIAL}" shell pm path --user "${TEST_USER}" "${PACKAGE_NAME}" | tr -d '\r') || return 1
    [[ "${location}" =~ ^package:/data/app/[a-zA-Z0-9_+=./~-]+/base\.apk$ ]] || return 1
    digest=$("${ADB}" -s "${SERIAL}" shell sha256sum "${location#package:}" | cut -d ' ' -f1) || return 1
    [[ "${digest}" == "${TEST_DIGEST}" ]] || return 1
    result=$("${ADB}" -s "${SERIAL}" shell pm uninstall --user "${TEST_USER}" \
        --versionCode "${TEST_VERSION}" "${PACKAGE_NAME}") || return 1
    grep -Eq '^Success[[:space:]]*$' <<< "${result}" || return 1
    verification_app_absent
}

test_grant_permissions() {
    if (( SDK_LEVEL >= 33 )); then
        "${ADB}" -s "${SERIAL}" shell pm grant --user "${TEST_USER}" "${PACKAGE_NAME}" \
            android.permission.POST_NOTIFICATIONS || return 1
    fi
}

# Collect only the relevant time range. Clearing logcat would discard unrelated
# diagnostics, including the evidence from earlier cases in the same test run.
verification_log_start() {
    local timestamp
    timestamp=$("${ADB}" -s "${SERIAL}" shell date '+%s.%3N' | tr -d '\r') || return 1
    [[ "${timestamp}" =~ ^[0-9]+\.[0-9]{3}$ ]] || return 1
    printf '%s\n' "${timestamp}"
}

capture_delivery_log() {
    "${ADB}" -s "${SERIAL}" logcat -d -T "$1" -v threadtime \
        | grep -E 'com\.edom\.alarm|SmartAlarm:|AlarmTriggerReceiver|AlarmRingingService' > "$2"
}

begin_idle_test() {
    local forced
    forced=$("${ADB}" -s "${SERIAL}" shell dumpsys deviceidle get force | tr -d '\r') || return 1
    [[ "${forced}" == false ]] || return 1
    FORCED_IDLE=1
    "${ADB}" -s "${SERIAL}" shell cmd deviceidle force-idle > /dev/null
}

end_idle_test() {
    [[ "${FORCED_IDLE}" == 1 ]] || return 0
    "${ADB}" -s "${SERIAL}" shell cmd deviceidle unforce > /dev/null || return 1
    FORCED_IDLE=0
}

begin_exact_revocation() {
    local output mode
    (( SDK_LEVEL >= 31 )) || return 1
    output=$("${ADB}" -s "${SERIAL}" shell cmd appops get "${PACKAGE_NAME}" SCHEDULE_EXACT_ALARM) || return 1
    mode=$(sed -nE 's/^(SCHEDULE_EXACT_ALARM|Default mode): ([a-z]+).*/\2/p' <<< "${output}")
    case "${mode}" in
        allow|default) PREVIOUS_EXACT_MODE="${mode}" ;;
        *) return 1 ;;
    esac
    "${ADB}" -s "${SERIAL}" shell cmd appops set "${PACKAGE_NAME}" SCHEDULE_EXACT_ALARM deny
}

end_exact_revocation() {
    [[ -n "${PREVIOUS_EXACT_MODE}" ]] || return 0
    "${ADB}" -s "${SERIAL}" shell cmd appops set "${PACKAGE_NAME}" \
        SCHEDULE_EXACT_ALARM "${PREVIOUS_EXACT_MODE}" || return 1
    PREVIOUS_EXACT_MODE=''
}

restore_verification_state() {
    local status=$?
    end_idle_test || { echo "Could not release test idle mode." >&2; status=1; }
    end_exact_revocation || { echo "Could not restore exact alarm access." >&2; status=1; }
    remove_test_install || { echo "Test install could not be safely removed. Check for remaining test alarms." >&2; status=1; }
    exit "${status}"
}

trap restore_verification_state EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# Resolve a new accessibility tree for each action so a layout change cannot
# redirect a stale coordinate to another app or a different alarm.
alarm_ui() {
    local action="$1" point x y attempt
    shift
    for attempt in 1 2 3; do
        if point=$("${ADB}" -s "${SERIAL}" exec-out uiautomator dump /dev/tty \
                | python3 "${SCRIPT_DIR}/verification_ui.py" "$@"); then
            read -r x y <<< "${point}"
            case "${action}" in
                has) return 0 ;;
                tap) "${ADB}" -s "${SERIAL}" shell input tap "${x}" "${y}" || return 1 ;;
                hold) "${ADB}" -s "${SERIAL}" shell input swipe "${x}" "${y}" "${x}" "${y}" 1200 || return 1 ;;
                *) return 1 ;;
            esac
            return 0
        fi
        sleep 0.3
    done
    echo "Could not locate alarm control: $*" >&2
    return 1
}

open_test_app() {
    "${ADB}" -s "${SERIAL}" shell am start -W -n "${PACKAGE_NAME}/.ui.MainActivity" \
        --activity-clear-top > /dev/null
}

create_daily_alarm() {
    open_test_app && alarm_ui tap btn_add_alarm && alarm_ui tap rb_repeat_custom \
        && alarm_ui tap btn_repeat_daily && alarm_ui tap btn_save_alarm \
        && alarm_ui has sw_alarm_enabled checked
}

open_test_calendar() {
    alarm_ui hold tv_alarm_time && alarm_ui tap 'text:(Vacation Mode|休假模式).*' \
        && alarm_ui has gv_calendar_days
}

# Shared delivery acceptance checks. A package/component injection is diagnostic
# only; PASS requires an existing AlarmManager operation and receiver-to-service
# evidence after the selected exit state.
check_delivery_prerequisite() {
    if [ -n "${DELIVERY_PREREQ_CHECK:-}" ]; then
        "${DELIVERY_PREREQ_CHECK}" || return 2
    fi
}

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
    check_delivery_prerequisite || return 2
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
    check_delivery_prerequisite || return 2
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
    check_delivery_prerequisite || return 2
    has_real_registered_alarm || return 2
    "${ADB}" -s "${SERIAL}" shell am force-stop --user current "${PACKAGE_NAME}"
    "${ADB}" -s "${SERIAL}" shell am start -W -n "${PACKAGE_NAME}/.ui.MainActivity" > /dev/null
    has_real_registered_alarm
}

test_capability_revoke_banner_and_restore() {
    [ "${ALLOW_CAPABILITY_REVOCATION:-0}" = "1" ] || return 2
    check_delivery_prerequisite || return 2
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
