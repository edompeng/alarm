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
