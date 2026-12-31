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

