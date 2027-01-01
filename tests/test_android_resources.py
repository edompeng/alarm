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

    def test_primary_update_strings_avoid_developer_jargon(self):
        jargon_terms = ("Version code", "版本代码", "APK", "signing certificate", "应用签名", "GitHub")
        for folder in ("values", "values-zh-rCN"):
            for node in ET.parse(RES / folder / "strings.xml").findall("string"):
                name = node.attrib["name"]
                if not name.startswith("updates_") or name == "updates_releases":
                    continue
                text = node.text or ""
                for term in jargon_terms:
                    self.assertNotIn(
                        term,
                        text,
                        f"{folder}/strings.xml:{name} should not expose developer jargon '{term}'",
                    )

    def test_ringing_swipe_strings_describe_tap_and_a11y_actions(self):
        locale_rules = {
            "values": ("tap", "swipe"),
            "values-zh-rCN": ("点按", "滑动"),
        }
        for folder, (tap_token, swipe_token) in locale_rules.items():
            strings = {
                node.attrib["name"]: node.text or ""
                for node in ET.parse(RES / folder / "strings.xml").findall("string")
            }
            for hint_key in ("ring_swipe_hint_both", "ring_swipe_hint_dismiss_only"):
                self.assertIn(
                    tap_token,
                    strings[hint_key].lower(),
                    f"{folder}: {hint_key} should mention tap operability",
                )
            for a11y_key in ("ring_swipe_a11y_both", "ring_swipe_a11y_dismiss_only"):
                self.assertNotIn(
                    swipe_token,
                    strings[a11y_key].lower(),
                    f"{folder}: {a11y_key} must not instruct TalkBack users to swipe",
                )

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

    def test_palette_and_control_contrast_meets_wcag_aa(self):
        def parse_colors(folder):
            return {
                node.attrib["name"]: node.text.strip()
                for node in ET.parse(RES / folder / "colors.xml").findall("color")
            }

        def parse_rgba(hex_color):
            value = hex_color.lstrip("#")
            if len(value) == 6:
                return (int(value[0:2], 16), int(value[2:4], 16), int(value[4:6], 16), 255)
            return (int(value[2:4], 16), int(value[4:6], 16), int(value[6:8], 16), int(value[0:2], 16))

        def composite(fg_hex, bg_hex):
            fr, fg, fb, fa = parse_rgba(fg_hex)
            br, bg, bb, _ = parse_rgba(bg_hex)
            alpha = fa / 255.0
            r = round(fr * alpha + br * (1.0 - alpha))
            g = round(fg * alpha + bg * (1.0 - alpha))
            b = round(fb * alpha + bb * (1.0 - alpha))
            return f"#{r:02X}{g:02X}{b:02X}"

        def linearize(channel):
            c = channel / 255.0
            return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4

        def luminance(hex_color):
            r, g, b, _ = parse_rgba(hex_color)
            return 0.2126 * linearize(r) + 0.7152 * linearize(g) + 0.0722 * linearize(b)

        def contrast(c1, c2):
            l1, l2 = luminance(c1), luminance(c2)
            lighter, darker = max(l1, l2), min(l1, l2)
            return (lighter + 0.05) / (darker + 0.05)

        for folder in ("values", "values-night"):
            p = parse_colors(folder)
            # SC 1.4.3 normal text contrast (>= 4.5:1)
            self.assertGreaterEqual(contrast(p["text_primary"], p["background"]), 4.5)
            self.assertGreaterEqual(contrast(p["text_primary"], p["card_background"]), 4.5)
            self.assertGreaterEqual(contrast(p["text_secondary"], p["background"]), 4.5)
            self.assertGreaterEqual(contrast(p["text_secondary"], p["card_background"]), 4.5)
            self.assertGreaterEqual(contrast(p["primary"], p["background"]), 4.5)
            self.assertGreaterEqual(contrast(p["primary"], p["card_background"]), 4.5)
            self.assertGreaterEqual(contrast(p["primary"], p["surface_tint"]), 4.5)
            self.assertGreaterEqual(contrast(p["danger"], p["surface_tint"]), 4.5)
            self.assertGreaterEqual(contrast(p["warning_text"], p["warning"]), 4.5)
            self.assertGreaterEqual(contrast("#FFFFFF", p["primary_button"]), 4.5)

            # Pressed (ripple-composited) button text contrast (>= 4.5:1)
            pressed_soft = composite(p["ripple"], p["surface_tint"])
            self.assertGreaterEqual(contrast(p["primary"], pressed_soft), 4.5)
            self.assertGreaterEqual(contrast(p["danger"], pressed_soft), 4.5)
            pressed_primary = composite(p["ripple_on_primary"], p["primary_button"])
            self.assertGreaterEqual(contrast("#FFFFFF", pressed_primary), 4.5)

            # SC 1.4.11 non-text contrast (>= 3.0:1) for buttons, borders, and focus rings
            self.assertGreaterEqual(contrast(p["primary_button"], p["background"]), 3.0)
            self.assertGreaterEqual(contrast(p["primary_button"], p["card_background"]), 3.0)
            for surface in (p["background"], p["card_background"], p["surface_tint"]):
                self.assertGreaterEqual(contrast(p["outline"], surface), 3.0)
                self.assertGreaterEqual(contrast(p["focus_ring"], surface), 3.0)
            self.assertGreaterEqual(contrast(p["warning_border"], p["background"]), 3.0)
            self.assertGreaterEqual(contrast(p["warning_border"], p["warning"]), 3.0)

        # Horizon gradient and scrim contrast over sun artwork (>= 4.5:1)
        horizon_grad = ET.parse(RES / "drawable" / "bg_horizon.xml").find("gradient")
        self.assertIsNotNone(horizon_grad)
        end_color = horizon_grad.attrib[f"{ANDROID_NS}endColor"]
        scrim_solid = ET.parse(RES / "drawable" / "bg_horizon_scrim.xml").find("solid")
        self.assertIsNotNone(scrim_solid)
        scrim_color = scrim_solid.attrib[f"{ANDROID_NS}color"]
        sun_composited = composite(scrim_color, "#FFE29B")
        for text_color in ("#FFFFFF", "#C4F3E9", "#E3FAF7"):
            self.assertGreaterEqual(contrast(text_color, end_color), 4.5)
            self.assertGreaterEqual(contrast(text_color, sun_composited), 4.5)

        # RingingSwipeBar track border contrast against #0A2025 ringing background and #112B2E track
        swipe_src = (APP / "src" / "com" / "edom" / "alarm" / "ui" / "RingingSwipeBar.java").read_text()
        bg_match = re.search(r"COLOR_TRACK_BG\s*=\s*0x([0-9A-Fa-f]{8})", swipe_src)
        border_match = re.search(r"COLOR_TRACK_BORDER\s*=\s*0x([0-9A-Fa-f]{8})", swipe_src)
        self.assertIsNotNone(bg_match)
        self.assertIsNotNone(border_match)
        track_bg = f"#{bg_match.group(1)}"
        track_border = composite(f"#{border_match.group(1)}", "#0A2025")
        self.assertGreaterEqual(contrast(track_border, "#0A2025"), 3.0)
        self.assertGreaterEqual(contrast(track_border, track_bg), 3.0)

    def test_shared_drawables_and_horizon_scrim_structure(self):
        # bg_soft has 1dp @color/outline resting stroke and 2dp @color/focus_ring focused stroke
        soft_root = ET.parse(RES / "drawable" / "bg_soft.xml").getroot()
        soft_strokes = {
            (s.attrib.get(f"{ANDROID_NS}width"), s.attrib.get(f"{ANDROID_NS}color"))
            for s in soft_root.iter("stroke")
        }
        self.assertIn(("1dp", "@color/outline"), soft_strokes)
        self.assertIn(("2dp", "@color/focus_ring"), soft_strokes)

        # bg_warning has 1dp @color/warning_border stroke
        warning_root = ET.parse(RES / "drawable" / "bg_warning.xml").getroot()
        warning_strokes = {
            (s.attrib.get(f"{ANDROID_NS}width"), s.attrib.get(f"{ANDROID_NS}color"))
            for s in warning_root.iter("stroke")
        }
        self.assertIn(("1dp", "@color/warning_border"), warning_strokes)

        # bg_card has 1dp @color/outline resting stroke and 2dp @color/focus_ring focused stroke
        card_root = ET.parse(RES / "drawable" / "bg_card.xml").getroot()
        card_strokes = {
            (s.attrib.get(f"{ANDROID_NS}width"), s.attrib.get(f"{ANDROID_NS}color"))
            for s in card_root.iter("stroke")
        }
        self.assertIn(("1dp", "@color/outline"), card_strokes)
        self.assertIn(("2dp", "@color/focus_ring"), card_strokes)

        # bg_action uses @color/ripple_on_primary and dual-ring focused strokes
        action_root = ET.parse(RES / "drawable" / "bg_action.xml").getroot()
        ripples = list(action_root.iter("ripple"))
        self.assertEqual(len(ripples), 1)
        self.assertEqual(ripples[0].attrib.get(f"{ANDROID_NS}color"), "@color/ripple_on_primary")
        action_strokes = {
            (s.attrib.get(f"{ANDROID_NS}width"), s.attrib.get(f"{ANDROID_NS}color"))
            for s in action_root.iter("stroke")
        }
        self.assertIn(("2dp", "@color/text_primary"), action_strokes)
        self.assertIn(("2dp", "@color/focus_ring_inner"), action_strokes)

        # dashboard_header.xml and activity_app_update.xml place bg_horizon_scrim between art and text
        for layout_name in ("dashboard_header.xml", "activity_app_update.xml"):
            root = ET.parse(RES / "layout" / layout_name).getroot()
            horizon_frames = [
                el for el in root.iter("FrameLayout")
                if el.attrib.get(f"{ANDROID_NS}background") == "@drawable/bg_horizon"
            ]
            self.assertEqual(len(horizon_frames), 1, f"{layout_name} should have one bg_horizon FrameLayout")
            children = list(horizon_frames[0])
            tags = [child.tag for child in children]
            self.assertEqual(tags, ["ImageView", "View", "LinearLayout"], f"{layout_name} scrim layer order mismatch")
            self.assertEqual(
                children[1].attrib.get(f"{ANDROID_NS}background"),
                "@drawable/bg_horizon_scrim",
            )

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
            "activity_settings.xml",
            "dialog_holiday_sync.xml",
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

    def test_settings_activity_manifest_and_layout_structure(self):
        manifest = ET.parse(APP / "AndroidManifest.xml").getroot()
        application = manifest.find("application")
        self.assertIsNotNone(application)
        settings_activities = [
            node for node in application.findall("activity")
            if node.attrib.get(f"{ANDROID_NS}name") == ".ui.SettingsActivity"
        ]
        self.assertEqual(len(settings_activities), 1)
        self.assertEqual(settings_activities[0].attrib.get(f"{ANDROID_NS}exported"), "false")
        self.assertEqual(
            settings_activities[0].attrib.get(f"{ANDROID_NS}parentActivityName"),
            ".ui.MainActivity",
        )

        settings_root = ET.parse(RES / "layout" / "activity_settings.xml").getroot()
        scroll_views = list(settings_root.iter("ScrollView"))
        self.assertEqual(len(scroll_views), 1)
        self.assertEqual(scroll_views[0].attrib.get(f"{ANDROID_NS}scrollbars"), "vertical")

        settings_ids = {
            elem.attrib.get(f"{ANDROID_NS}id").split("/", 1)[1]
            for elem in settings_root.iter()
            if elem.attrib.get(f"{ANDROID_NS}id") and "/" in elem.attrib.get(f"{ANDROID_NS}id")
        }
        for required_id in (
            "settings_back",
            "settings_active_alarm",
            "sw_advance_notification",
            "layout_advance_window",
            "rg_advance_time",
            "sp_snooze_minutes",
            "sp_snooze_limit",
            "sp_crescendo_default",
            "sp_ring_timeout_minutes",
            "sw_power_button_dismiss",
            "sp_volume_key_action",
            "sw_math_challenge",
            "layout_math_difficulty",
            "rg_math_difficulty",
            "rb_math_easy",
            "rb_math_medium",
            "sw_delete_expired_alarms",
            "rg_language",
            "row_version_updates",
            "tv_settings_version",
            "row_holiday_sync",
            "tv_holiday_sync_summary",
            "layout_oem_settings",
        ):
            self.assertIn(required_id, settings_ids)
        for removed_id in (
            "btn_updates",
            "et_nap_slot_1_val",
            "et_nap_slot_2_val",
            "et_nap_slot_3_val",
            "et_nap_slot_4_val",
            "et_holiday_sync_url",
        ):
            self.assertNotIn(removed_id, settings_ids)

        advance_containers = [
            elem for elem in settings_root.iter()
            if elem.attrib.get(f"{ANDROID_NS}id") == "@+id/layout_advance_window"
        ]
        self.assertEqual(len(advance_containers), 1)
        advance_child_ids = {
            elem.attrib.get(f"{ANDROID_NS}id")
            for elem in advance_containers[0].iter()
            if elem.attrib.get(f"{ANDROID_NS}id")
        }
        advance_child_texts = {
            elem.attrib.get(f"{ANDROID_NS}text")
            for elem in advance_containers[0].iter()
            if elem.attrib.get(f"{ANDROID_NS}text")
        }
        self.assertIn("@string/advance_lead_time", advance_child_texts)
        self.assertIn("@+id/rg_advance_time", advance_child_ids)

        oem_containers = [
            elem for elem in settings_root.iter()
            if elem.attrib.get(f"{ANDROID_NS}id") == "@+id/layout_oem_settings"
        ]
        self.assertEqual(len(oem_containers), 1)
        self.assertEqual(oem_containers[0].attrib.get(f"{ANDROID_NS}visibility"), "gone")

        main_root = ET.parse(RES / "layout" / "activity_main.xml").getroot()
        version_parents = [
            parent for parent in main_root.iter()
            if any(
                child.attrib.get(f"{ANDROID_NS}id") == "@+id/tv_app_version"
                for child in parent
            )
        ]
        self.assertEqual(len(version_parents), 1)
        self.assertNotEqual(version_parents[0].attrib.get(f"{ANDROID_NS}focusable"), "true")
        self.assertNotEqual(version_parents[0].attrib.get(f"{ANDROID_NS}clickable"), "true")

        holiday_root = ET.parse(RES / "layout" / "dialog_holiday_sync.xml").getroot()
        holiday_ids = {
            elem.attrib.get(f"{ANDROID_NS}id").split("/", 1)[1]
            for elem in holiday_root.iter()
            if elem.attrib.get(f"{ANDROID_NS}id") and "/" in elem.attrib.get(f"{ANDROID_NS}id")
        }
        for required_id in (
            "tv_holiday_sync_coverage",
            "tv_holiday_last_sync",
            "layout_holiday_sync_error",
            "tv_holiday_sync_error",
            "btn_retry_holiday_sync",
            "pb_holiday_sync",
            "btn_sync_holidays_now",
            "btn_cancel_active_holiday_sync",
            "btn_toggle_custom_sync_url",
            "layout_custom_sync_url",
            "et_holiday_sync_url",
            "btn_reset_sync_url",
            "btn_save_holiday_sync",
        ):
            self.assertIn(required_id, holiday_ids)

    def test_theme_styles_and_layouts_enforce_48dp_targets_and_text_scaling(self):
        styles_root = ET.parse(RES / "values" / "styles.xml").getroot()
        styles = {}
        for style in styles_root.findall("style"):
            styles[style.attrib["name"]] = {
                "parent": style.attrib.get("parent"),
                "items": {item.attrib["name"]: (item.text or "").strip() for item in style.findall("item")},
            }

        def resolve_style(style_name):
            if not style_name:
                return {}
            name = style_name.replace("@style/", "")
            if name not in styles:
                return {}
            entry = styles[name]
            resolved = {}
            parent = entry["parent"]
            if not parent and "." in name:
                parent = name.rsplit(".", 1)[0]
            if parent:
                resolved.update(resolve_style(parent))
            resolved.update(entry["items"])
            return resolved

        def parse_dp(value):
            if not value:
                return None
            match = re.fullmatch(r"(\d+(?:\.\d+)?)dp", value.strip())
            return float(match.group(1)) if match else None

        theme = resolve_style("Theme.AlarmApp")
        widget_style_attrs = {
            "Button": "android:buttonStyle",
            "RadioButton": "android:radioButtonStyle",
            "EditText": "android:editTextStyle",
            "Spinner": "android:spinnerStyle",
        }
        theme_widget_map = {}
        for widget, attr in widget_style_attrs.items():
            ref = theme.get(attr)
            self.assertIsNotNone(ref, f"Theme.AlarmApp must define {attr}")
            resolved = resolve_style(ref)
            self.assertGreaterEqual(
                parse_dp(resolved.get("android:minHeight")) or 0, 48,
                f"{attr} ({ref}) must enforce android:minHeight >= 48dp",
            )
            self.assertGreaterEqual(
                parse_dp(resolved.get("android:minWidth")) or 0, 48,
                f"{attr} ({ref}) must enforce android:minWidth >= 48dp",
            )
            theme_widget_map[widget] = ref

        alarm_button = resolve_style("AlarmButton")
        self.assertGreaterEqual(parse_dp(alarm_button.get("android:minHeight")) or 0, 48)
        self.assertGreaterEqual(parse_dp(alarm_button.get("android:minWidth")) or 0, 48)

        weekday_toggle = resolve_style("WeekdayToggle")
        self.assertEqual(weekday_toggle.get("android:layout_height"), "wrap_content")
        self.assertGreaterEqual(parse_dp(weekday_toggle.get("android:minHeight")) or 0, 48)
        self.assertGreaterEqual(parse_dp(weekday_toggle.get("android:minWidth")) or 0, 48)
        self.assertNotEqual(weekday_toggle.get("android:autoSizeTextType"), "uniform")

        interactive_tags = {
            "Button", "ImageButton", "ToggleButton", "RadioButton",
            "CheckBox", "Switch", "EditText", "Spinner", "SeekBar",
        }
        text_scaling_tags = {
            "TextView", "Button", "ToggleButton", "RadioButton",
            "CheckBox", "EditText", "GridView",
        }

        for layout_path in sorted((RES / "layout").glob("*.xml")):
            root = ET.parse(layout_path).getroot()
            for elem in root.iter():
                tag = elem.tag
                vid = elem.attrib.get(f"{ANDROID_NS}id", "")
                eff = {}
                if tag in theme_widget_map:
                    eff.update(resolve_style(theme_widget_map[tag]))
                if elem.attrib.get("style"):
                    eff.update(resolve_style(elem.attrib["style"]))
                for k, v in elem.attrib.items():
                    if k.startswith(ANDROID_NS):
                        eff["android:" + k[len(ANDROID_NS):]] = v

                clickable = eff.get("android:clickable") == "true" or eff.get("android:focusable") == "true"
                is_interactive = tag in interactive_tags or (tag in ("TextView", "LinearLayout") and clickable and vid)
                if is_interactive:
                    height_dp = parse_dp(eff.get("android:layout_height"))
                    min_height_dp = parse_dp(eff.get("android:minHeight"))
                    effective_height = height_dp if height_dp is not None else min_height_dp
                    self.assertIsNotNone(
                        effective_height,
                        f"{layout_path.name}: {tag} {vid} is missing a >= 48dp height/minHeight",
                    )
                    self.assertGreaterEqual(
                        effective_height, 48,
                        f"{layout_path.name}: {tag} {vid} height/minHeight is {effective_height}dp (< 48dp)",
                    )
                    min_width_dp = parse_dp(eff.get("android:minWidth"))
                    if min_width_dp is not None:
                        self.assertGreaterEqual(
                            min_width_dp, 48,
                            f"{layout_path.name}: {tag} {vid} sets minWidth={min_width_dp}dp (< 48dp)",
                        )

                if tag in text_scaling_tags:
                    height_dp = parse_dp(eff.get("android:layout_height"))
                    width_dp = parse_dp(eff.get("android:layout_width"))
                    self.assertFalse(
                        height_dp is not None and height_dp > 0,
                        f"{layout_path.name}: {tag} {vid} uses fixed layout_height={eff.get('android:layout_height')}",
                    )
                    self.assertFalse(
                        width_dp is not None and width_dp > 0,
                        f"{layout_path.name}: {tag} {vid} uses fixed layout_width={eff.get('android:layout_width')}",
                    )
                    self.assertNotEqual(
                        eff.get("android:singleLine"), "true",
                        f"{layout_path.name}: {tag} {vid} must not set android:singleLine='true'",
                    )

        # Verify two-row weekday layout (4 + 3) in dialog_alarm_edit.xml
        alarm_edit = ET.parse(RES / "layout" / "dialog_alarm_edit.xml").getroot()
        toggle_rows = [
            row for row in alarm_edit.iter("LinearLayout")
            if any(child.tag == "ToggleButton" for child in row)
        ]
        self.assertEqual(
            [sum(1 for c in row if c.tag == "ToggleButton") for row in toggle_rows],
            [4, 3],
        )

        # Verify scrollable TableLayout preserving gv_calendar_days and layout_calendar_header
        cal_root = ET.parse(RES / "layout" / "dialog_vacation_calendar.xml").getroot()
        tables = [
            el for el in cal_root.iter("TableLayout")
            if el.attrib.get(f"{ANDROID_NS}id") == "@+id/gv_calendar_days"
        ]
        self.assertEqual(len(tables), 1)
        headers = [
            el for el in tables[0].iter("TableRow")
            if el.attrib.get(f"{ANDROID_NS}id") == "@+id/layout_calendar_header"
        ]
        self.assertEqual(len(headers), 1)
        self.assertEqual(sum(1 for c in headers[0] if c.tag == "TextView"), 7)

    def test_custom_dialog_titles_are_headings(self):
        dialog_titles = {
            "dialog_alarm_edit.xml": "tv_dialog_title",
            "dialog_holiday_sync.xml": "tv_holiday_sync_title",
            "dialog_nap_edit.xml": "tv_nap_edit_title",
            "dialog_vacation_calendar.xml": "tv_month_title",
        }
        for filename, title_id in dialog_titles.items():
            root = ET.parse(RES / "layout" / filename).getroot()
            matches = [
                elem for elem in root.iter("TextView")
                if elem.attrib.get(f"{ANDROID_NS}id") in (f"@+id/{title_id}", f"@id/{title_id}")
            ]
            self.assertEqual(len(matches), 1, f"{filename}: expected single title TextView '{title_id}'")
            title_elem = matches[0]
            has_heading = (
                title_elem.attrib.get(f"{ANDROID_NS}accessibilityHeading") == "true"
                or title_elem.attrib.get("style") == "@style/SectionHeading"
            )
            self.assertTrue(has_heading, f"{filename}: '{title_id}' must be marked as an accessibility heading")

    def test_alarm_card_focus_hierarchy_is_flat(self):
        card_root = ET.parse(RES / "layout" / "item_alarm_card.xml").getroot()
        self.assertNotEqual(card_root.attrib.get(f"{ANDROID_NS}focusable"), "true")
        self.assertNotEqual(card_root.attrib.get(f"{ANDROID_NS}clickable"), "true")

        interactive_tags = {"Button", "ImageButton", "Switch", "CheckBox", "ToggleButton"}

        def is_interactive(elem):
            return (
                elem.tag in interactive_tags
                or elem.attrib.get(f"{ANDROID_NS}focusable") == "true"
                or elem.attrib.get(f"{ANDROID_NS}clickable") == "true"
            )

        def assert_no_nested_interactive(elem, ancestor_interactive=False):
            current_interactive = is_interactive(elem)
            if ancestor_interactive and current_interactive:
                elem_id = elem.attrib.get(f"{ANDROID_NS}id", elem.tag)
                self.fail(f"item_alarm_card.xml nests interactive view '{elem_id}' inside another interactive container")
            for child in elem:
                assert_no_nested_interactive(child, ancestor_interactive or current_interactive)

        assert_no_nested_interactive(card_root)

        summary_nodes = [
            elem for elem in card_root.iter("LinearLayout")
            if elem.attrib.get(f"{ANDROID_NS}id") == "@+id/alarm_summary_container"
        ]
        self.assertEqual(len(summary_nodes), 1, "item_alarm_card.xml must define alarm_summary_container")
        summary = summary_nodes[0]
        self.assertEqual(summary.attrib.get(f"{ANDROID_NS}clickable"), "true")
        self.assertEqual(summary.attrib.get(f"{ANDROID_NS}focusable"), "true")
        summary_child_ids = {
            child.attrib.get(f"{ANDROID_NS}id")
            for child in summary.iter()
            if child.attrib.get(f"{ANDROID_NS}id")
        }
        for expected_id in (
            "@+id/tv_alarm_time",
            "@+id/tv_alarm_label",
            "@+id/tv_alarm_repeat",
            "@+id/tv_alarm_countdown",
        ):
            self.assertIn(expected_id, summary_child_ids)

    def test_weekday_toggle_has_non_color_state_cues(self):
        checked_root = ET.parse(RES / "drawable" / "bg_weekday_checked.xml").getroot()
        self.assertEqual(checked_root.tag, "layer-list")
        self.assertGreaterEqual(len(checked_root.findall("item")), 2, "checked weekday drawable needs layered cue")
        self.assertTrue(
            len(list(checked_root.iter("stroke"))) > 0,
            "checked weekday drawable should include a border stroke",
        )

        unchecked_root = ET.parse(RES / "drawable" / "bg_weekday_unchecked.xml").getroot()
        self.assertTrue(
            len(list(unchecked_root.iter("stroke"))) > 0,
            "unchecked weekday drawable should include a border stroke",
        )

        selector_root = ET.parse(RES / "drawable" / "bg_weekday.xml").getroot()
        drawables = {
            elem.attrib.get(f"{ANDROID_NS}drawable")
            for elem in selector_root.iter("item")
            if elem.attrib.get(f"{ANDROID_NS}drawable")
        }
        self.assertIn("@drawable/bg_weekday_checked", drawables)
        self.assertIn("@drawable/bg_weekday_unchecked", drawables)
        selector_strokes = {
            (s.attrib.get(f"{ANDROID_NS}width"), s.attrib.get(f"{ANDROID_NS}color"))
            for s in selector_root.iter("stroke")
        }
        self.assertIn(("2dp", "@color/focus_ring"), selector_strokes)

    def test_no_unused_strings_or_layout_ids(self):
        repo_root = APP.parent
        declared_strings = set()
        for folder in ("values", "values-zh-rCN"):
            for node in ET.parse(RES / folder / "strings.xml").findall("string"):
                declared_strings.add(node.attrib["name"])

        declared_layout_ids = {}
        for layout_path in sorted((RES / "layout").glob("*.xml")):
            for elem in ET.parse(layout_path).getroot().iter():
                view_id = elem.attrib.get(f"{ANDROID_NS}id", "")
                if view_id.startswith("@+id/"):
                    declared_layout_ids.setdefault(
                        view_id.removeprefix("@+id/"), []
                    ).append(layout_path.name)

        referenced_strings = set()
        referenced_ids = set()

        java_roots = (APP / "src", repo_root / "core" / "src")
        for root_dir in java_roots:
            for java_file in root_dir.rglob("*.java"):
                text = java_file.read_text(encoding="utf-8")
                referenced_strings.update(re.findall(r"\bR\.string\.([A-Za-z0-9_]+)\b", text))
                referenced_ids.update(re.findall(r"\bR\.id\.([A-Za-z0-9_]+)\b", text))

        xml_files = list(RES.rglob("*.xml")) + [APP / "AndroidManifest.xml"]
        for xml_file in xml_files:
            for elem in ET.parse(xml_file).getroot().iter():
                for attr_name, attr_val in elem.attrib.items():
                    referenced_strings.update(re.findall(r"@string/([A-Za-z0-9_]+)\b", attr_val))
                    if attr_name != f"{ANDROID_NS}id":
                        referenced_ids.update(re.findall(r"@\+?id/([A-Za-z0-9_]+)\b", attr_val))
                if elem.text:
                    referenced_strings.update(re.findall(r"@string/([A-Za-z0-9_]+)\b", elem.text))
                    referenced_ids.update(re.findall(r"@id/([A-Za-z0-9_]+)\b", elem.text))

        # Layout IDs used as UI hierarchy selectors by the emulator verification harness.
        for script_path in (
            repo_root / "scripts" / "verification_ui.py",
            repo_root / "scripts" / "verify_emulator.sh",
        ):
            if script_path.is_file():
                script_text = script_path.read_text(encoding="utf-8")
                referenced_ids.update(re.findall(r"\b[A-Za-z_][A-Za-z0-9_]*\b", script_text))

        unused_strings = sorted(declared_strings - referenced_strings)
        unused_layout_ids = {
            view_id: files
            for view_id, files in sorted(declared_layout_ids.items())
            if view_id not in referenced_ids
        }

        self.assertEqual(
            unused_strings,
            [],
            f"Unreferenced string keys found: {unused_strings}",
        )
        self.assertEqual(
            unused_layout_ids,
            {},
            f"Unreferenced layout @+id/ declarations found: {unused_layout_ids}",
        )
