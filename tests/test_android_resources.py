"""Check both language packs and runtime formatting contracts before packaging."""
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

RES = Path(__file__).resolve().parents[1] / "app" / "res"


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

    def test_form_label_style_exists(self):
        styles = {
            node.attrib["name"]
            for node in ET.parse(RES / "values" / "styles.xml").findall("style")
        }
        self.assertIn("FormLabel", styles)

    def test_dialog_form_controls_accessibility(self):
        ns = "{http://schemas.android.com/apk/res/android}"

        def bare_id(value):
            if not value:
                return None
            return value.split("/", 1)[1] if "/" in value else value

        dialog_files = [
            "dialog_settings.xml",
            "dialog_nap_edit.xml",
            "dialog_alarm_edit.xml",
        ]

        for filename in dialog_files:
            root = ET.parse(RES / "layout" / filename).getroot()
            all_ids = {
                bare_id(elem.attrib.get(f"{ns}id"))
                for elem in root.iter()
                if elem.attrib.get(f"{ns}id")
            }
            labeled_ids = set()
            for elem in root.iter():
                target = bare_id(elem.attrib.get(f"{ns}labelFor"))
                if target:
                    self.assertIn(target, all_ids, f"{filename}: labelFor target '{target}' not found")
                    labeled_ids.add(target)

            for elem in root.iter():
                view_id = bare_id(elem.attrib.get(f"{ns}id"))
                content_desc = elem.attrib.get(f"{ns}contentDescription")

                if elem.tag == "EditText":
                    self.assertIn(
                        view_id, labeled_ids,
                        f"{filename}: EditText '{view_id}' must have an android:labelFor label",
                    )
                    self.assertIsNone(
                        content_desc,
                        f"{filename}: EditText '{view_id}' must not combine labelFor with contentDescription",
                    )
                elif elem.tag == "Spinner":
                    self.assertTrue(
                        view_id in labeled_ids or bool(content_desc),
                        f"{filename}: Spinner '{view_id}' must have labelFor or contentDescription",
                    )
                elif elem.tag == "Switch":
                    self.assertIn(
                        view_id, labeled_ids,
                        f"{filename}: Switch '{view_id}' must be labeled via android:labelFor",
                    )
                    self.assertIsNone(
                        content_desc,
                        f"{filename}: Switch '{view_id}' must not duplicate title with contentDescription",
                    )
                elif elem.tag == "ToggleButton":
                    self.assertTrue(
                        bool(content_desc) and content_desc.startswith("@string/day_") and content_desc.endswith("_full"),
                        f"{filename}: ToggleButton '{view_id}' must bind full weekday contentDescription",
                    )

        for folder, min_len in [("values", 6), ("values-zh-rCN", 3)]:
            strings = {
                node.attrib["name"]: node.text or ""
                for node in ET.parse(RES / folder / "strings.xml").findall("string")
            }
            for day in ("mon", "tue", "wed", "thu", "fri", "sat", "sun"):
                key = f"day_{day}_full"
                self.assertIn(key, strings, f"{folder}: missing {key}")
                self.assertGreaterEqual(
                    len(strings[key]), min_len,
                    f"{folder}: {key}='{strings[key]}' should be a full weekday name",
                )
