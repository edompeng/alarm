"""Check both language packs and runtime formatting contracts before packaging."""
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

APP = Path(__file__).resolve().parents[1] / "app"
RES = APP / "res"
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"


class AndroidResourceTest(unittest.TestCase):
    def test_localized_strings_match(self):
        def messages(folder):
            return {node.attrib["name"]: sorted(re.findall(r"%\d+\$[ds]", node.text or ""))
                    for node in ET.parse(RES / folder / "strings.xml").findall("string")}

        self.assertEqual(messages("values"), messages("values-zh-rCN"))

    def test_night_palette_is_complete(self):
        def colors(folder):
            return {node.attrib["name"] for node in ET.parse(RES / folder / "colors.xml").findall("color")}

        self.assertEqual(colors("values"), colors("values-night"))

    def test_auto_backup_manifest_and_rules(self):
        manifest = ET.parse(APP / "AndroidManifest.xml").getroot()
        permissions = {
            node.attrib.get(f"{ANDROID_NS}name")
            for node in manifest.findall("uses-permission")
        }
        self.assertNotIn("android.permission.READ_EXTERNAL_STORAGE", permissions)
        self.assertNotIn("android.permission.WRITE_EXTERNAL_STORAGE", permissions)

        application = manifest.find("application")
        self.assertIsNotNone(application)
        self.assertEqual(application.attrib.get(f"{ANDROID_NS}allowBackup"), "true")
        self.assertEqual(
            application.attrib.get(f"{ANDROID_NS}backupAgent"),
            ".core.scheduler.AlarmBackupAgent",
        )
        self.assertEqual(
            application.attrib.get(f"{ANDROID_NS}fullBackupContent"),
            "@xml/backup_rules",
        )
        self.assertEqual(
            application.attrib.get(f"{ANDROID_NS}dataExtractionRules"),
            "@xml/data_extraction_rules",
        )

        backup_rules = ET.parse(RES / "xml" / "backup_rules.xml").getroot()
        self.assertEqual(backup_rules.tag, "full-backup-content")
        includes = {(n.attrib.get("domain"), n.attrib.get("path")) for n in backup_rules.findall("include")}
        excludes = {(n.attrib.get("domain"), n.attrib.get("path")) for n in backup_rules.findall("exclude")}
        self.assertIn(("sharedpref", "smart_alarm_prefs.xml"), includes)
        self.assertIn(("sharedpref", "app_updates.xml"), excludes)
        self.assertIn(("root", "cache"), excludes)

        extraction_rules = ET.parse(RES / "xml" / "data_extraction_rules.xml").getroot()
        self.assertEqual(extraction_rules.tag, "data-extraction-rules")
        for section_name in ("cloud-backup", "device-transfer"):
            section = extraction_rules.find(section_name)
            self.assertIsNotNone(section, f"Missing {section_name} section")
            sec_includes = {(n.attrib.get("domain"), n.attrib.get("path")) for n in section.findall("include")}
            sec_excludes = {(n.attrib.get("domain"), n.attrib.get("path")) for n in section.findall("exclude")}
            self.assertIn(("sharedpref", "smart_alarm_prefs.xml"), sec_includes)
            self.assertIn(("sharedpref", "app_updates.xml"), sec_excludes)
            self.assertIn(("root", "cache"), sec_excludes)
