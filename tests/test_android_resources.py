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

    def test_focus_ring_contrast_meets_wcag_aa(self):
        def parse_colors(folder):
            return {
                node.attrib["name"]: node.text.strip()
                for node in ET.parse(RES / folder / "colors.xml").findall("color")
            }

        def linearize(channel):
            c = channel / 255.0
            return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4

        def luminance(hex_color):
            value = hex_color.lstrip("#")
            if len(value) == 8:
                value = value[2:]
            r, g, b = (int(value[i:i + 2], 16) for i in (0, 2, 4))
            return 0.2126 * linearize(r) + 0.7152 * linearize(g) + 0.0722 * linearize(b)

        def contrast(c1, c2):
            l1, l2 = luminance(c1), luminance(c2)
            lighter, darker = max(l1, l2), min(l1, l2)
            return (lighter + 0.05) / (darker + 0.05)

        light = parse_colors("values")
        dark = parse_colors("values-night")

        # Light theme focus ring non-text contrast (>= 3.0:1)
        self.assertGreaterEqual(contrast(light["focus_ring_outer"], light["focus_ring_inner"]), 3.0)
        for surface in (light["background"], light["card_background"], light["surface_tint"]):
            self.assertGreaterEqual(contrast(light["focus_ring_outer"], surface), 3.0)
        self.assertGreaterEqual(contrast(light["focus_ring_inner"], light["primary_button"]), 3.0)

        # Dark theme focus ring non-text contrast (>= 3.0:1)
        self.assertGreaterEqual(contrast(dark["focus_ring_outer"], dark["focus_ring_inner"]), 3.0)
        for surface in (
            dark["background"],
            dark["card_background"],
            "#0A2025",
            dark["surface_tint"],
            dark["primary_button"],
        ):
            self.assertGreaterEqual(contrast(dark["focus_ring_outer"], surface), 3.0)
        self.assertGreaterEqual(contrast(dark["focus_ring_inner"], "#86E4D2"), 3.0)

        # Focused button text contrast (>= 4.5:1)
        for palette in (light, dark):
            self.assertGreaterEqual(contrast(palette["primary"], palette["surface_tint"]), 4.5)
            self.assertGreaterEqual(contrast("#FFFFFF", palette["primary_button"]), 4.5)

    def test_interactive_and_focus_drawables_declare_state_focused(self):
        android_ns = "{http://schemas.android.com/apk/res/android}"
        required_drawables = (
            "bg_action.xml",
            "bg_soft.xml",
            "bg_card.xml",
            "bg_weekday.xml",
            "fg_focus_action.xml",
            "fg_focus_soft.xml",
            "fg_focus_card.xml",
            "fg_focus_calendar.xml",
        )
        for name in required_drawables:
            root = ET.parse(RES / "drawable" / name).getroot()
            has_focused = any(
                elem.attrib.get(f"{android_ns}state_focused") == "true"
                for elem in root.iter("item")
            )
            self.assertTrue(has_focused, f"{name} is missing android:state_focused='true'")

    def test_base_styles_and_alarm_list_attach_foreground_focus_rings(self):
        styles_root = ET.parse(RES / "values" / "styles.xml").getroot()
        style_items = {
            style.attrib["name"]: {item.attrib["name"]: item.text for item in style.findall("item")}
            for style in styles_root.findall("style")
        }
        expected_foregrounds = {
            "IconAction": "@drawable/fg_focus_soft",
            "AlarmButton": "@drawable/fg_focus_soft",
            "AlarmButton.Primary": "@drawable/fg_focus_action",
            "WeekdayToggle": "@drawable/fg_focus_soft",
        }
        for style_name, expected in expected_foregrounds.items():
            self.assertEqual(
                style_items[style_name].get("android:foreground"),
                expected,
                f"Style {style_name} should set android:foreground={expected}",
            )

        android_ns = "{http://schemas.android.com/apk/res/android}"
        card_root = ET.parse(RES / "layout" / "item_alarm_card.xml").getroot()
        self.assertEqual(card_root.attrib.get(f"{android_ns}foreground"), "@drawable/fg_focus_card")

        main_root = ET.parse(RES / "layout" / "activity_main.xml").getroot()
        list_views = [
            el for el in main_root.iter("ListView")
            if el.attrib.get(f"{android_ns}id") == "@+id/lv_alarms"
        ]
        self.assertEqual(len(list_views), 1)
        self.assertEqual(
            list_views[0].attrib.get(f"{android_ns}listSelector"),
            "@drawable/fg_focus_card",
        )

    def test_form_label_style_exists(self):
        styles = {
            node.attrib["name"]
            for node in ET.parse(RES / "values" / "styles.xml").findall("style")
        }
        self.assertIn("FormLabel", styles)

    def test_dialog_form_controls_accessibility(self):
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
                bare_id(elem.attrib.get(f"{ANDROID_NS}id"))
                for elem in root.iter()
                if elem.attrib.get(f"{ANDROID_NS}id")
            }
            labeled_ids = set()
            for elem in root.iter():
                target = bare_id(elem.attrib.get(f"{ANDROID_NS}labelFor"))
                if target:
                    self.assertIn(target, all_ids, f"{filename}: labelFor target '{target}' not found")
                    labeled_ids.add(target)

            for elem in root.iter():
                view_id = bare_id(elem.attrib.get(f"{ANDROID_NS}id"))
                content_desc = elem.attrib.get(f"{ANDROID_NS}contentDescription")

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

    def test_alarm_reliability_headings_and_button_descriptions(self):
        styles_root = ET.parse(RES / "values" / "styles.xml").getroot()
        style_defs = {}
        for style in styles_root.findall("style"):
            name = style.attrib["name"]
            parent = style.attrib.get("parent")
            if not parent and "." in name:
                parent = name.rsplit(".", 1)[0]
            items = {item.attrib["name"]: item.text for item in style.findall("item")}
            style_defs[name] = (parent, items)

        def resolve_style_attr(style_name, attr_name):
            seen = set()
            current = style_name
            while current and current not in seen and current in style_defs:
                seen.add(current)
                parent, items = style_defs[current]
                if attr_name in items:
                    return items[attr_name]
                current = parent.removeprefix("@style/") if parent else None
            return None

        self.assertIn("SectionHeading.Card", style_defs)
        self.assertEqual(resolve_style_attr("SectionHeading.Card", "android:accessibilityHeading"), "true")
        self.assertEqual(resolve_style_attr("SectionHeading.Card", "android:textSize"), "16sp")

        layout_root = ET.parse(RES / "layout" / "activity_alarm_reliability.xml").getroot()

        def is_heading(elem):
            direct = elem.attrib.get(f"{ANDROID_NS}accessibilityHeading")
            if direct is not None:
                return direct == "true"
            style_attr = elem.attrib.get("style", "")
            if style_attr.startswith("@style/"):
                return resolve_style_attr(style_attr.removeprefix("@style/"), "android:accessibilityHeading") == "true"
            return False

        expected_card_titles = {
            "@string/alarm_reliability_exact_title",
            "@string/alarm_reliability_notifications_title",
            "@string/alarm_reliability_full_screen_title",
            "@string/alarm_reliability_battery_title",
            "@string/alarm_reliability_force_stop_title",
        }
        found_card_titles = set()
        summary_title_found = False
        action_buttons = {}
        expected_button_ids = {
            "@+id/btn_reliability_exact",
            "@+id/btn_reliability_notifications",
            "@+id/btn_reliability_full_screen",
            "@+id/btn_reliability_battery",
        }

        for elem in layout_root.iter():
            view_id = elem.attrib.get(f"{ANDROID_NS}id")
            text_attr = elem.attrib.get(f"{ANDROID_NS}text")
            if elem.tag == "TextView" and text_attr in expected_card_titles:
                found_card_titles.add(text_attr)
                self.assertTrue(
                    is_heading(elem),
                    f"Checklist card title {text_attr} must expose android:accessibilityHeading='true'",
                )
            elif view_id == "@+id/reliability_summary_title":
                summary_title_found = True
                self.assertFalse(
                    is_heading(elem),
                    "reliability_summary_title should remain a status banner rather than a heading",
                )
                self.assertEqual(elem.attrib.get(f"{ANDROID_NS}accessibilityLiveRegion"), "polite")
            elif elem.tag == "Button" and view_id in expected_button_ids:
                action_buttons[view_id] = (
                    text_attr,
                    elem.attrib.get(f"{ANDROID_NS}contentDescription"),
                )

        self.assertEqual(found_card_titles, expected_card_titles)
        self.assertTrue(summary_title_found)
        self.assertEqual(set(action_buttons.keys()), expected_button_ids)

        desc_refs = []
        for view_id, (text_ref, desc_ref) in action_buttons.items():
            self.assertTrue(
                bool(text_ref) and text_ref.startswith("@string/"),
                f"{view_id} must reference a @string/... visible text",
            )
            self.assertTrue(
                bool(desc_ref) and desc_ref.startswith("@string/"),
                f"{view_id} must declare a @string/... android:contentDescription",
            )
            desc_refs.append(desc_ref)
        self.assertEqual(len(desc_refs), len(set(desc_refs)), "Action buttons must use unique contentDescription keys")

        for folder in ("values", "values-zh-rCN"):
            strings = {
                node.attrib["name"]: node.text or ""
                for node in ET.parse(RES / folder / "strings.xml").findall("string")
            }
            resolved_descs = []
            for view_id, (text_ref, desc_ref) in action_buttons.items():
                text_key = text_ref.removeprefix("@string/")
                desc_key = desc_ref.removeprefix("@string/")
                self.assertIn(text_key, strings, f"{folder}: missing {text_key}")
                self.assertIn(desc_key, strings, f"{folder}: missing {desc_key}")
                visible_text = strings[text_key]
                desc_text = strings[desc_key]
                self.assertTrue(
                    desc_text.startswith(visible_text),
                    f"{folder}: {view_id} contentDescription '{desc_text}' must start with visible text '{visible_text}'",
                )
                self.assertGreater(
                    len(desc_text), len(visible_text),
                    f"{folder}: {view_id} contentDescription '{desc_text}' must add context beyond '{visible_text}'",
                )
                resolved_descs.append(desc_text)
            self.assertEqual(
                len(resolved_descs), len(set(resolved_descs)),
                f"{folder}: action button contentDescriptions must be unique",
            )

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
        self.assertIn(("device_sharedpref", "smart_alarm_prefs.xml"), includes)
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
            self.assertIn(("device_sharedpref", "smart_alarm_prefs.xml"), sec_includes)
            self.assertIn(("sharedpref", "smart_alarm_prefs.xml"), sec_includes)
            self.assertIn(("sharedpref", "app_updates.xml"), sec_excludes)
            self.assertIn(("root", "cache"), sec_excludes)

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

        for filename in ("dialog_settings.xml", "dialog_alarm_edit.xml", "dialog_nap_edit.xml"):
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
        self.assertEqual(grids[0].tag, "com.edom.alarm.ui.ExpandableCalendarGridView")
        self.assertEqual(grids[0].attrib.get(f"{ANDROID_NS}layout_height"), "wrap_content")

        scroll_ids = {el.attrib.get(f"{ANDROID_NS}id") for el in scroll_view.iter()}
        for pinned_id in ("@+id/btn_clear_calendar", "@+id/btn_cancel_calendar", "@+id/btn_save_calendar"):
            self.assertNotIn(pinned_id, scroll_ids, f"{pinned_id} must stay pinned outside ScrollView")

    def test_settings_reminder_window_container_and_ringtone_picker_chrome(self):
        settings_root = ET.parse(RES / "layout" / "dialog_settings.xml").getroot()
        containers = [
            el for el in settings_root.iter("LinearLayout")
            if el.attrib.get(f"{ANDROID_NS}id") == "@+id/layout_advance_window"
        ]
        self.assertEqual(len(containers), 1)
        child_ids = {el.attrib.get(f"{ANDROID_NS}id") for el in containers[0].iter()}
        self.assertIn("@+id/tv_advance_lead_time", child_ids)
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

