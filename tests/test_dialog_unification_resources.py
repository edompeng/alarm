"""Verify unified dialog shells, shared control styles, and scroll-safe layouts."""
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

APP = Path(__file__).resolve().parents[1] / "app"
RES = APP / "res"
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"


class DialogUnificationResourceTest(unittest.TestCase):
    def test_shared_dialog_styles_and_touch_targets(self):
        styles_root = ET.parse(RES / "values" / "styles.xml").getroot()
        style_items = {
            style.attrib["name"]: {item.attrib["name"]: item.text for item in style.findall("item")}
            for style in styles_root.findall("style")
        }
        for name in (
            "DialogRadioButton",
            "FormInput",
            "FormSpinner",
            "FormLabel",
            "AlarmButton.DialogAction",
            "AlarmButton.DialogPrimary",
            "AlarmButton.DialogDanger",
        ):
            self.assertIn(name, style_items, f"Missing shared style {name}")

        for min_height_style in ("DialogRadioButton", "FormInput", "FormSpinner"):
            self.assertEqual(
                style_items[min_height_style].get("android:minHeight"),
                "48dp",
                f"Style {min_height_style} must declare android:minHeight='48dp'",
            )

        min_height_by_style = {
            "@style/DialogRadioButton": 48,
            "@style/FormInput": 48,
            "@style/FormSpinner": 48,
        }

        def parse_dp(value):
            if value and value.endswith("dp"):
                return int(value[:-2])
            return 0

        dialog_layouts = ["dialog_alarm_edit.xml", "dialog_nap_edit.xml"]
        if (RES / "layout" / "dialog_settings.xml").exists():
            dialog_layouts.append("dialog_settings.xml")

        for filename in dialog_layouts:
            root = ET.parse(RES / "layout" / filename).getroot()
            self.assertEqual(
                root.attrib.get(f"{ANDROID_NS}padding"),
                "20dp",
                f"{filename} should use 20dp dialog padding",
            )
            for elem in root.iter():
                if elem.tag in ("RadioButton", "EditText", "Spinner"):
                    style_ref = elem.attrib.get("style")
                    min_height = max(
                        parse_dp(elem.attrib.get(f"{ANDROID_NS}minHeight")),
                        min_height_by_style.get(style_ref, 0),
                    )
                    self.assertGreaterEqual(
                        min_height,
                        48,
                        f"{filename}: {elem.tag} '{elem.attrib.get(f'{ANDROID_NS}id')}' must have minHeight >= 48dp",
                    )

        for filename in ("activity_settings.xml", "dialog_holiday_sync.xml"):
            settings_root = ET.parse(RES / "layout" / filename).getroot()
            for elem in settings_root.iter():
                if elem.tag in ("RadioButton", "EditText", "Spinner", "Switch"):
                    style_ref = elem.attrib.get("style")
                    min_height = max(
                        parse_dp(elem.attrib.get(f"{ANDROID_NS}minHeight")),
                        min_height_by_style.get(style_ref, 0),
                    )
                    self.assertGreaterEqual(
                        min_height,
                        48,
                        f"{filename}: {elem.tag} '{elem.attrib.get(f'{ANDROID_NS}id')}' must have minHeight >= 48dp",
                    )

    def test_vacation_calendar_layout_is_scroll_safe(self):
        root = ET.parse(RES / "layout" / "dialog_vacation_calendar.xml").getroot()
        self.assertEqual(root.attrib.get(f"{ANDROID_NS}padding"), "20dp")
        scroll_views = list(root.findall("ScrollView"))
        self.assertEqual(len(scroll_views), 1)
        scroll_view = scroll_views[0]
        self.assertEqual(scroll_view.attrib.get(f"{ANDROID_NS}layout_height"), "0dp")
        self.assertEqual(scroll_view.attrib.get(f"{ANDROID_NS}layout_weight"), "1")

        grids = [
            el for el in scroll_view.iter()
            if el.attrib.get(f"{ANDROID_NS}id") == "@+id/gv_calendar_days"
        ]
        self.assertEqual(len(grids), 1)
        self.assertNotEqual(grids[0].tag, "GridView", "gv_calendar_days must not use a fixed-height GridView")
        self.assertEqual(grids[0].attrib.get(f"{ANDROID_NS}layout_height"), "wrap_content")

        scroll_ids = {el.attrib.get(f"{ANDROID_NS}id") for el in scroll_view.iter()}
        for pinned_id in ("@+id/btn_clear_calendar", "@+id/btn_cancel_calendar", "@+id/btn_save_calendar"):
            self.assertNotIn(pinned_id, scroll_ids, f"{pinned_id} must stay pinned outside ScrollView")

    def test_settings_reminder_window_container_and_ringtone_picker_chrome(self):
        settings_layout = next(
            (
                path
                for path in (
                    RES / "layout" / "dialog_settings.xml",
                    RES / "layout" / "activity_settings.xml",
                )
                if path.exists()
            ),
            None,
        )
        if settings_layout is not None:
            settings_root = ET.parse(settings_layout).getroot()
            containers = [
                el for el in settings_root.iter("LinearLayout")
                if el.attrib.get(f"{ANDROID_NS}id") == "@+id/layout_advance_window"
            ]
            if containers:
                self.assertEqual(len(containers), 1)
                child_ids = {el.attrib.get(f"{ANDROID_NS}id") for el in containers[0].iter()}
                child_texts = {
                    el.attrib.get(f"{ANDROID_NS}text")
                    for el in containers[0].iter("TextView")
                }
                self.assertIn("@string/advance_lead_time", child_texts)
                self.assertIn("@+id/rg_advance_time", child_ids)

        ringtone_root = ET.parse(RES / "layout" / "activity_ringtone_picker.xml").getroot()
        all_ids = {el.attrib.get(f"{ANDROID_NS}id") for el in ringtone_root.iter()}
        self.assertIn("@+id/btn_ringtone_back", all_ids)
        self.assertIn("@+id/ringtone_loading_progress", all_ids)
        for btn in ringtone_root.iter("Button"):
            self.assertNotEqual(
                btn.attrib.get("style"),
                "@style/AlarmButton.Nap",
                "RingtonePickerActivity should use semantic dialog action styles instead of AlarmButton.Nap",
            )

        confirm_root = ET.parse(RES / "layout" / "dialog_confirm.xml").getroot()
        confirm_ids = {el.attrib.get(f"{ANDROID_NS}id") for el in confirm_root.iter()}
        self.assertIn("@android:id/button1", confirm_ids)
        self.assertIn("@android:id/button2", confirm_ids)
        title_nodes = [
            el for el in confirm_root.iter("TextView")
            if el.attrib.get(f"{ANDROID_NS}id") in ("@+id/tv_confirm_title", "@id/tv_confirm_title")
        ]
        self.assertEqual(len(title_nodes), 1)
        self.assertTrue(
            title_nodes[0].attrib.get(f"{ANDROID_NS}accessibilityHeading") == "true"
            or title_nodes[0].attrib.get("style") == "@style/SectionHeading",
            "dialog_confirm.xml: 'tv_confirm_title' must be marked as an accessibility heading",
        )
