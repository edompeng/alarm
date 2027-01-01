"""Exercise release distribution in a disposable tree without production keys or a device."""
import hashlib
import json
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parents[1] / "scripts"

# The real compiler and signature are checked in CI. For packaging failures use
# a controlled ZIP so these tests never need access to credentials.
BUILD_STUB = """#!/usr/bin/env bash
set -eu
while [[ $# -gt 0 ]]; do
  if [[ $1 == --output ]]; then apk=$2; shift; fi
  shift
done
python3 - "$apk" <<'PYZIP'
import os, sys, zipfile
with zipfile.ZipFile(sys.argv[1], 'w') as apk:
    apk.writestr('AndroidManifest.xml', 'manifest')
    if not os.getenv('INCOMPLETE'):
        apk.writestr('classes.dex', 'bytecode')
    if os.getenv('NATIVE'):
        apk.writestr('lib/arm64-v8a/libexample.so', 'test')
PYZIP
if [[ -n ${BUILD_FAILED:-} ]]; then exit 1; fi
"""


class ReleasePackagingTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.scripts = self.root / "scripts"
        self.scripts.mkdir()
        self.dist = self.root / "dist"
        self.dist.mkdir()
        shutil.copy(SCRIPTS / "package_releases.sh", self.scripts)
        (self.scripts / "build_apk.sh").write_text(BUILD_STUB)
        self.base = self.dist / "SmartAlarm-v1.0.0-123-android-universal.apk"

    def package(self, *options, **flags):
        return subprocess.run(
            ["bash", str(self.scripts / "package_releases.sh"), "--version-name",
             "v1.0.0-123", "--version-code", "123", *options],
            env={"PATH": os.environ["PATH"], **flags},
            capture_output=True, text=True, check=False)

    def test_aliases_and_checksums_only_include_this_release(self):
        old = self.dist / "SmartAlarm-v0.8-android-universal.apk"
        sidecar = self.dist / "another.idsig"
        old.write_bytes(b"keep")
        sidecar.write_bytes(b"preserve")
        result = self.package()
        self.assertEqual(0, result.returncode, result.stderr)
        digest = hashlib.sha256(self.base.read_bytes()).hexdigest()
        names = {f"SmartAlarm-v1.0.0-123-android-{abi}.apk"
                 for abi in ("universal", "arm64-v8a", "armeabi-v7a", "x86_64")}
        recorded = (self.dist / "SHA256SUMS.txt").read_text().splitlines()
        manifest = (self.dist / "update.json").read_bytes()
        self.assertEqual({
            "packageName": "com.edom.alarm",
            "versionName": "1.0.0-123",
            "versionCode": 123,
            "sizeBytes": self.base.stat().st_size,
            "sha256": digest,
        }, json.loads(manifest))
        expected = [f"{digest}  {name}" for name in names]
        expected.append(f"{hashlib.sha256(manifest).hexdigest()}  update.json")
        self.assertCountEqual(expected, recorded)
        for name in names:
            self.assertEqual(self.base.read_bytes(), (self.dist / name).read_bytes())
        self.assertEqual(b"keep", old.read_bytes())
        self.assertEqual(b"preserve", sidecar.read_bytes())

    def test_rejected_build_keeps_existing_artifacts(self):
        self.base.write_bytes(b"previous version")
        for flag in ("NATIVE", "INCOMPLETE", "BUILD_FAILED"):
            with self.subTest(flag=flag):
                result = self.package(**{flag: "1"})
                self.assertNotEqual(0, result.returncode)
                self.assertEqual(b"previous version", self.base.read_bytes())
                self.assertEqual([self.base], list(self.dist.iterdir()))

    def test_skip_checksums(self):
        result = self.package("--skip-checksums")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(5, len(list(self.dist.iterdir())))
        self.assertTrue((self.dist / "update.json").exists())
        self.assertFalse((self.dist / "SHA256SUMS.txt").exists())

    def test_invalid_version_inputs_do_not_publish(self):
        for option, invalid in (("--version-name", "../other"), ("--version-name", "v1/2"),
                                ("--version-name", "a" * 101),
                                ("--version-code", "0"), ("--version-code", "2147483648")):
            with self.subTest(option=option, invalid=invalid):
                self.assertEqual(2, self.package(option, invalid).returncode)
        self.assertFalse(list(self.dist.iterdir()))

    def test_version_generator_preserves_release_base_and_rejects_paths(self):
        def generate(tag):
            return subprocess.run(["bash", str(SCRIPTS / "generate_version.sh"), tag, "--base"],
                                  env={"PATH": os.environ["PATH"]}, capture_output=True,
                                  text=True, check=False)

        self.assertEqual("1.2.3-rc.2", generate("v1.2.3-rc.2-20261226000000").stdout.strip())
        self.assertEqual(2, generate("v1/invalid").returncode)


class BuildApkSdkFallbackTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.repo = self.root / "repo"
        (self.repo / "app" / "res").mkdir(parents=True)
        (self.repo / "app" / "src").mkdir(parents=True)
        (self.repo / "core" / "src").mkdir(parents=True)
        (self.repo / "app" / "AndroidManifest.xml").write_text("<manifest/>")
        (self.repo / "app" / "src" / "Main.java").write_text("class Main {}\n")

        self.sdk = self.root / "android-sdk"
        (self.sdk / "build-tools").mkdir(parents=True)
        (self.sdk / "platforms").mkdir(parents=True)

        self.real_store = self.root / "real-sdk-targets"
        self.real_store.mkdir()

        self.log_file = self.root / "tool_invocations.log"
        self.java_home = self.root / "fake-jdk"
        java_bin = self.java_home / "bin"
        java_bin.mkdir(parents=True)
        self._write_exec(
            java_bin / "javac",
            f"""#!/usr/bin/env bash
set -euo pipefail
printf 'javac %s\\n' "$*" >> {self.log_file}
dest=""
while [ "$#" -gt 0 ]; do
  if [ "$1" = "-d" ]; then dest="$2"; shift 2; continue; fi
  shift
done
mkdir -p "${{dest}}"
printf 'class' > "${{dest}}/Main.class"
""",
        )
        self._write_exec(
            java_bin / "keytool",
            "#!/usr/bin/env bash\nexit 0\n",
        )

        self.keystore = self.root / "test.keystore"
        self.keystore.write_bytes(b"dummy-keystore")
        self.output_apk = self.root / "out" / "test.apk"

    def _write_exec(self, path: Path, content: str) -> None:
        path.write_text(content)
        path.chmod(0o755)

    def _create_build_tools_dir(self, target_dir: Path) -> None:
        target_dir.mkdir(parents=True, exist_ok=True)
        self._write_exec(
            target_dir / "aapt2",
            f"""#!/usr/bin/env bash
set -euo pipefail
printf 'aapt2 %s\\n' "$*" >> {self.log_file}
cmd="$1"
shift
out=""
java_dir=""
while [ "$#" -gt 0 ]; do
  case "$1" in
    -o) out="$2"; shift 2 ;;
    --java) java_dir="$2"; shift 2 ;;
    *) shift ;;
  esac
done
if [ "${{cmd}}" = "compile" ]; then
  printf 'res' > "${{out}}"
else
  mkdir -p "${{java_dir}}/com/edom/alarm"
  printf 'package com.edom.alarm; public final class R {{}}\\n' > "${{java_dir}}/com/edom/alarm/R.java"
  python3 -c 'import sys, zipfile; zipfile.ZipFile(sys.argv[1], "w").writestr("AndroidManifest.xml", "m")' "${{out}}"
fi
""",
        )
        self._write_exec(
            target_dir / "d8",
            f"""#!/usr/bin/env bash
set -euo pipefail
printf 'd8 %s\\n' "$*" >> {self.log_file}
out=""
while [ "$#" -gt 0 ]; do
  if [ "$1" = "--output" ]; then out="$2"; shift 2; continue; fi
  shift
done
printf 'dex' > "${{out}}/classes.dex"
""",
        )
        self._write_exec(
            target_dir / "zipalign",
            """#!/usr/bin/env bash
set -euo pipefail
cp "${@: -2:1}" "${@: -1}"
""",
        )
        self._write_exec(
            target_dir / "apksigner",
            f"""#!/usr/bin/env bash
set -euo pipefail
printf 'apksigner %s\\n' "$*" >> {self.log_file}
if [ "$1" = "sign" ]; then
  out=""
  while [ "$#" -gt 0 ]; do
    if [ "$1" = "--out" ]; then out="$2"; shift 2; continue; fi
    last="$1"
    shift
  done
  cp "${{last}}" "${{out}}"
fi
""",
        )

    def _run_build(self):
        env = {
            "PATH": os.environ["PATH"],
            "HOME": str(self.root),
            "ANDROID_HOME": str(self.sdk),
            "JAVA_HOME": str(self.java_home),
            "ALARM_RELEASE_KEYSTORE": str(self.keystore),
            "ALARM_RELEASE_KEY_ALIAS": "testalias",
            "ALARM_RELEASE_KEYSTORE_PASSWORD": "secret",
            "ALARM_RELEASE_KEY_PASSWORD": "secret",
        }
        return subprocess.run(
            [
                "bash",
                str(SCRIPTS / "build_apk.sh"),
                "--repo-root",
                str(self.repo),
                "--output",
                str(self.output_apk),
                "--version-name",
                "1.0.0-test",
                "--version-code",
                "42",
            ],
            env=env,
            capture_output=True,
            text=True,
            check=False,
        )

    def test_fallback_resolves_symlinked_build_tools_and_android_jar_file(self):
        # Default 34.0.0 and android-34 are absent; lower regular dirs exist alongside higher symlinks.
        self._create_build_tools_dir(self.sdk / "build-tools" / "33.0.0")
        real_bt = self.real_store / "bt-35.0.0"
        self._create_build_tools_dir(real_bt)
        (self.sdk / "build-tools" / "35.0.0").symlink_to(real_bt)
        # Broken symlink at a higher version should be ignored rather than failing.
        (self.sdk / "build-tools" / "36.0.0").symlink_to(self.real_store / "missing-bt")

        (self.sdk / "platforms" / "android-33").mkdir()
        (self.sdk / "platforms" / "android-33" / "android.jar").write_bytes(b"jar33")
        real_jar = self.real_store / "android-35.jar"
        real_jar.write_bytes(b"jar35")
        (self.sdk / "platforms" / "android-35").mkdir()
        (self.sdk / "platforms" / "android-35" / "android.jar").symlink_to(real_jar)
        (self.sdk / "platforms" / "android-36").mkdir()
        (self.sdk / "platforms" / "android-36" / "android.jar").symlink_to(
            self.real_store / "missing.jar"
        )

        result = self._run_build()
        self.assertEqual(0, result.returncode, result.stderr + result.stdout)
        self.assertTrue(self.output_apk.exists())
        self.assertIn(f"BUILD_TOOLS:  {self.sdk / 'build-tools' / '35.0.0'}", result.stdout)
        log_text = self.log_file.read_text()
        expected_jar = str(self.sdk / "platforms" / "android-35" / "android.jar")
        self.assertIn(f"aapt2 link -I {expected_jar}", log_text)
        self.assertIn(f"-cp {expected_jar}", log_text)
        self.assertIn(f"--lib {expected_jar}", log_text)

    def test_fallback_resolves_symlinked_platform_directory(self):
        real_bt = self.real_store / "bt-35.0.1"
        self._create_build_tools_dir(real_bt)
        (self.sdk / "build-tools" / "35.0.1").symlink_to(real_bt)

        real_platform = self.real_store / "platform-35"
        real_platform.mkdir()
        (real_platform / "android.jar").write_bytes(b"jar35")
        (self.sdk / "platforms" / "android-35").symlink_to(real_platform)

        result = self._run_build()
        self.assertEqual(0, result.returncode, result.stderr + result.stdout)
        self.assertTrue(self.output_apk.exists())
        log_text = self.log_file.read_text()
        expected_jar = str(self.sdk / "platforms" / "android-35" / "android.jar")
        self.assertIn(f"aapt2 link -I {expected_jar}", log_text)

    def test_fallback_errors_when_only_broken_symlinks_exist(self):
        (self.sdk / "build-tools" / "35.0.0").symlink_to(self.real_store / "missing-bt")
        (self.sdk / "platforms" / "android-35").mkdir()
        (self.sdk / "platforms" / "android-35" / "android.jar").symlink_to(
            self.real_store / "missing.jar"
        )

        result = self._run_build()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("Android build-tools not found", result.stderr)

