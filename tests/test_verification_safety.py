"""Exercise the real device-script entry points with a disposable fake adb."""
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parents[1] / "scripts"
ADB = r"""#!/usr/bin/env bash
set -eu
[[ $1 == -s && $2 == test-target ]] || exit 9
shift 2
echo "$*" >> calls
case "$*" in
  get-state)
    if [[ "$STATE" == offline ]]; then echo offline; else echo device; fi ;;
  'shell getprop ro.kernel.qemu') echo "$QEMU" ;;
  'shell getprop ro.boot.qemu') echo 0 ;;
  'shell getprop ro.build.version.sdk') echo "$SDK" ;;
  'shell getprop ro.product.manufacturer')
    if [[ "$STATE" == baseline-unsupported-oem ]]; then echo google; else echo vivo; fi ;;
  'shell getprop '*) echo test-device ;;
  'shell am get-current-user') echo 0 ;;
  'shell pm list packages -u --user all')
    [[ "$STATE" == unreadable ]] && exit 0
    printf 'package:android\r\n'
    if [[ "$STATE" == retained || -e installed ]]; then echo package:com.edom.alarm; fi
    if [[ "$STATE" == partial ]]; then echo 'Error: restricted profile'; fi ;;
  'install -R -t --user 0 '*)
    if [[ "$STATE" == raced ]]; then echo Failure; exit 1; fi
    if [[ "$STATE" == refused ]]; then echo Failure; exit 0; fi
    shasum -a 256 "$6" > installed
    if [[ "$STATE" == disconnected ]]; then exit 1; fi
    if [[ "$STATE" == garbled ]]; then echo unknown; exit 0; fi
    if [[ "$STATE" == interrupt ]]; then kill -TERM "$PPID"; fi
    echo Success ;;
  'shell pm grant '*)
    if [[ "$STATE" == baseline-* ]]; then exit 0; else exit 1; fi ;;
  'shell run-as com.edom.alarm ls shared_prefs')
    echo smart_alarm_prefs.xml ;;
  'shell run-as com.edom.alarm cat shared_prefs/smart_alarm_prefs.xml')
    echo '<map><string name="alarms_list">[]</string></map>' ;;
  'shell dumpsys package com.edom.alarm')
    if [[ "$STATE" == baseline-missing-boot ]]; then
      echo 'AlarmTriggerReceiver AlarmRingingService'
    else
      echo 'AlarmTriggerReceiver BootCompletedReceiver AlarmRingingService'
    fi ;;
  'shell dumpsys alarm'|'shell dumpsys activity intents')
    echo 'com.edom.alarm com.edom.alarm.ACTION_ALARM_TRIGGER AlarmTriggerReceiver alarm://trigger/1' ;;
  'shell dumpsys notification')
    echo 'com.edom.alarm' ;;
  'shell am force-stop --user current com.edom.alarm'|'shell input keyevent 3') ;;
  'shell am start -W -n com.edom.alarm/.ui.MainActivity')
    echo 'Starting: Intent' ;;
  'shell pm path --user 0 com.edom.alarm')
    echo package:/data/app/~~ABC123==/com.edom.alarm-xyz_1/base.apk ;;
  'shell sha256sum '*)
    if [[ "$STATE" == changed ]]; then echo 'other base.apk'; else cat installed; fi ;;
  "shell pm uninstall --user 0 --versionCode "*)
    [[ "$*" == "shell pm uninstall --user 0 --versionCode $(cat version) com.edom.alarm" ]] || exit 4
    mv installed cleaned
    echo Success ;;
  'shell dumpsys deviceidle get force') echo false ;;
  'shell cmd appops get '*) echo 'SCHEDULE_EXACT_ALARM: allow; time=+1s' ;;
  'shell cmd deviceidle '*|'shell cmd appops set '*) ;;
  *) exit 8 ;;
esac
"""
BUILD = r"""#!/usr/bin/env bash
set -eu
[[ -z "$ALARM_RELEASE_KEYSTORE" && $1 == --debug && $2 == --version-code && $4 == --output ]]
[[ $6 == --version-name && $7 == verification-* ]]
echo "$3" > version
printf test > "$5"
[[ "$STATE" != build-failed ]]
"""


class VerificationSafetyTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name) / "scripts"
        self.root.mkdir()
        for name in ("verification_common.sh", "verify_device.sh", "verify_emulator.sh"):
            shutil.copy(SCRIPTS / name, self.root)
        (self.root / "adb").write_text(ADB)
        (self.root / "adb").chmod(0o700)
        (self.root / "build_apk.sh").write_text(BUILD)

    def verify(self, kind="emulator", state="clean", sdk=34, qemu=None, command=None, extra_env=None):
        args = ["bash", f"verify_{kind}.sh", "test-target"]
        if command:
            args = ["bash", "-c", command]
        env = {"PATH": os.environ["PATH"], "ADB": str(self.root / "adb"),
               "QEMU": str(int(kind == "emulator") if qemu is None else qemu),
               "STATE": state, "SDK": str(sdk), "ALARM_RELEASE_KEYSTORE": "unavailable"}
        if extra_env:
            env.update(extra_env)
        (self.root / "calls").write_text("")
        result = subprocess.run(args, cwd=self.root, env=env, capture_output=True,
                                check=False, text=True, timeout=10)
        return result.returncode, (self.root / "calls").read_text().splitlines()

    def test_wrong_device_or_unconfirmed_empty_state_never_writes(self):
        for kind in ("emulator", "device"):
            for state in ("retained", "unreadable", "partial", "wrong-kind"):
                with self.subTest(kind=kind, state=state):
                    qemu = int(kind == "device") if state == "wrong-kind" else None
                    code, calls = self.verify(kind, state, qemu=qemu)
                    self.assertEqual(2, code)
                    self.assertTrue(all(line.startswith(("get-state", "shell getprop ",
                        "shell am get-current-user", "shell pm list packages ")) for line in calls), calls)

    def test_unsupported_sdk_or_failed_build_prevents_install(self):
        for state, sdk in (("clean", 29), ("build-failed", 34)):
            code, calls = self.verify(state=state, sdk=sdk)
            self.assertEqual(1, code)
            self.assertFalse(any("install" in call for call in calls))

    def test_failed_install_cannot_launch_grant_or_uninstall(self):
        for kind in ("emulator", "device"):
            for failure in ("raced", "refused"):
                code, calls = self.verify(kind, failure)
                self.assertEqual(1, code)
                self.assertTrue(calls[-2].startswith("install -R -t --user 0 "), calls)
                self.assertEqual("shell pm list packages -u --user all", calls[-1])

    def test_lost_install_response_still_checks_ownership_and_cleans_up(self):
        for state in ("disconnected", "garbled", "interrupt"):
            with self.subTest(state=state):
                code, calls = self.verify(state=state)
                self.assertIn(code, (1, 143))
                self.assertTrue((self.root / "cleaned").exists(), calls)
                self.assertFalse((self.root / "installed").exists())
                self.assertFalse(any("pm grant" in line or "am start" in line for line in calls))

    def test_failed_permission_setup_cleans_up_only_our_apk(self):
        code, calls = self.verify()
        self.assertEqual(1, code)
        self.assertTrue((self.root / "cleaned").exists(), calls)
        self.assertFalse(any("am start" in line for line in calls))
        code, calls = self.verify(state="changed")
        self.assertEqual(1, code)
        self.assertTrue((self.root / "installed").exists())
        self.assertFalse(any("uninstall" in line for line in calls))

    def test_exit_and_interrupt_restore_owned_state_and_preserve_status(self):
        for final, expected in (("exit 0", 0), ("exit 7", 7), ("kill -INT $$", 130), ("kill -TERM $$", 143)):
            with self.subTest(final=final):
                code, calls = self.verify(command="""
                    set -euo pipefail
                    PACKAGE_NAME=com.edom.alarm SERIAL=test-target SDK_LEVEL=34
                    SCRIPT_DIR=$PWD BASELINE_DIR=$PWD SAFE_SERIAL=test-target
                    source ./verification_common.sh
                    verification_target_is_clean emulator
                    test_build_apk
                    test_install_apk
                    begin_idle_test
                    begin_exact_revocation
                """ + final)
                self.assertEqual(expected, code, calls)
                self.assertIn("shell cmd deviceidle unforce", calls)
                self.assertIn("shell cmd appops set com.edom.alarm SCHEDULE_EXACT_ALARM allow", calls)
                self.assertFalse((self.root / "installed").exists())

    def test_offline_target_exits_2_without_writes(self):
        for kind in ("emulator", "device"):
            with self.subTest(kind=kind):
                code, calls = self.verify(kind, state="offline")
                self.assertEqual(2, code)
                self.assertEqual(["get-state"], calls)

    def test_baseline_only_shared_checks_and_oem_gating(self):
        extra_env = {"ALARM_DELIVERY_BASELINE_ONLY": "1"}
        for kind in ("emulator", "device"):
            with self.subTest(kind=kind, case="canonical-checks"):
                code, calls = self.verify(kind, state="baseline-ok", extra_env=extra_env)
                self.assertEqual(2, code, calls)
                self.assertIn("shell run-as com.edom.alarm ls shared_prefs", calls)
                self.assertIn("shell dumpsys package com.edom.alarm", calls)
                self.assertIn("shell am force-stop --user current com.edom.alarm", calls)
                self.assertTrue((self.root / "cleaned").exists(), calls)
            with self.subTest(kind=kind, case="missing-boot-receiver"):
                code, calls = self.verify(kind, state="baseline-missing-boot", extra_env=extra_env)
                self.assertEqual(1, code, calls)
                self.assertIn("shell dumpsys package com.edom.alarm", calls)
            with self.subTest(kind=kind, case="unsupported-oem-gating"):
                code, calls = self.verify(kind, state="baseline-unsupported-oem", extra_env=extra_env)
                self.assertEqual(2, code, calls)
                force_stopped = "shell am force-stop --user current com.edom.alarm" in calls
                self.assertEqual(kind == "emulator", force_stopped, calls)

    def test_shared_runner_exit_codes_for_both_targets(self):
        scenarios = (
            ("pass", "run_step 'ok' true; run_delivery_case 'ok' true", 0),
            ("unverified", "run_step 'ok' true; run_delivery_case 'unv' bash -c 'exit 2'", 2),
            ("fail", "run_step 'bad' false; run_delivery_case 'unv' bash -c 'exit 2'", 1),
        )
        for kind in ("emulator", "device"):
            for label, body, expected in scenarios:
                with self.subTest(kind=kind, label=label):
                    code, _ = self.verify(kind=kind, command=f"""
                        set -euo pipefail
                        REPO_ROOT="$PWD"
                        source ./verification_common.sh
                        init_verification_runner "{kind}" "test-target" "Test baseline"
                        {body}
                        finish_verification_run "Test Summary" "TEST"
                    """)
                    self.assertEqual(expected, code)
