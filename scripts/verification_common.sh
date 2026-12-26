#!/usr/bin/env bash
# Shared setup for the two destructive Android test matrices. Source after run_step.
FORCED_IDLE=0
PREVIOUS_EXACT_MODE=''
TEST_INSTALL_ATTEMPTED=0
TEST_USER=''
TEST_DIGEST=''
TEST_VERSION=''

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
