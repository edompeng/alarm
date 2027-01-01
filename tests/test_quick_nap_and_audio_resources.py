"""Verify Quick Nap click-edit button accessibility and alarm audio preview strings."""
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

APP = Path(__file__).resolve().parents[1] / "app"
RES = APP / "res"
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"


class QuickNapAndAudioResourceTest(unittest.TestCase):
    def test_dashboard_quick_nap_edit_button_and_strings(self):
        header_root = ET.parse(RES / "layout" / "dashboard_header.xml").getroot()

        for elem in header_root.iter("TextView"):
            self.assertNotEqual(
                elem.attrib.get(f"{ANDROID_NS}text"),
                "@string/nap_edit_hint",
                "dashboard_header.xml should replace passive nap_edit_hint TextView with a clickable Button",
            )

        edit_buttons = [
            elem for elem in header_root.iter("Button")
            if elem.attrib.get(f"{ANDROID_NS}id") == "@+id/btn_edit_nap_presets"
        ]
        self.assertEqual(len(edit_buttons), 1, "dashboard_header.xml must declare btn_edit_nap_presets Button")
        edit_btn = edit_buttons[0]
        self.assertEqual(edit_btn.attrib.get("style"), "@style/AlarmButton")
        self.assertEqual(edit_btn.attrib.get(f"{ANDROID_NS}text"), "@string/nap_edit_presets")
        min_height = edit_btn.attrib.get(f"{ANDROID_NS}minHeight", "")
        self.assertTrue(min_height.endswith("dp"), f"Expected dp minHeight, got {min_height!r}")
        self.assertGreaterEqual(int(min_height.removesuffix("dp")), 48)

        required_keys = (
            "nap_edit_presets",
            "nap_edit_action_label",
            "nap_slot_option",
            "nap_button_desc",
            "nap_duration_minutes_one",
            "nap_duration_minutes_other",
            "nap_duration_hours_one",
            "nap_duration_hours_other",
            "ringtone_preview_focus_denied",
        )
        for folder in ("values", "values-zh-rCN"):
            strings = {
                node.attrib["name"]: node.text or ""
                for node in ET.parse(RES / folder / "strings.xml").findall("string")
            }
            for key in required_keys:
                self.assertIn(key, strings, f"{folder}: missing {key}")
                self.assertTrue(strings[key].strip(), f"{folder}: {key} must not be empty")


if __name__ == "__main__":
    unittest.main()
