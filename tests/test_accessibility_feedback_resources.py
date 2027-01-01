"""Check accessibility feedback banners, live regions, contrast, and UI usage."""
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

APP = Path(__file__).resolve().parents[1] / "app"
RES = APP / "res"
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"


class AccessibilityFeedbackResourceTest(unittest.TestCase):
    def test_status_banner_layout_and_contrast(self):
        banner_root = ET.parse(RES / "layout" / "view_status_banner.xml").getroot()
        self.assertEqual(banner_root.tag, "TextView")
        self.assertEqual(banner_root.attrib.get(f"{ANDROID_NS}id"), "@+id/tv_status_banner")
        self.assertEqual(banner_root.attrib.get(f"{ANDROID_NS}accessibilityLiveRegion"), "polite")
        self.assertEqual(banner_root.attrib.get(f"{ANDROID_NS}visibility"), "gone")

        layouts_with_banner = (
            "activity_main.xml",
            "activity_ringing.xml",
            "activity_settings.xml",
            "dialog_holiday_sync.xml",
            "dialog_alarm_edit.xml",
            "activity_alarm_reliability.xml",
        )
        for filename in layouts_with_banner:
            root = ET.parse(RES / "layout" / filename).getroot()
            includes = [
                elem.attrib.get("layout")
                for elem in root.iter("include")
            ]
            self.assertIn(
                "@layout/view_status_banner",
                includes,
                f"{filename} must include @layout/view_status_banner",
            )

        app_update_root = ET.parse(RES / "layout" / "activity_app_update.xml").getroot()
        update_live_regions = {
            elem.attrib.get(f"{ANDROID_NS}id"): elem.attrib.get(f"{ANDROID_NS}accessibilityLiveRegion")
            for elem in app_update_root.iter("TextView")
            if elem.attrib.get(f"{ANDROID_NS}id")
        }
        self.assertEqual(update_live_regions.get("@+id/updates_status"), "polite")
        self.assertEqual(update_live_regions.get("@+id/updates_detail"), "polite")

        ringtone_root = ET.parse(RES / "layout" / "activity_ringtone_picker.xml").getroot()
        ringtone_status = [
            elem for elem in ringtone_root.iter("TextView")
            if elem.attrib.get(f"{ANDROID_NS}id") == "@+id/ringtone_status"
        ]
        self.assertEqual(len(ringtone_status), 1)
        self.assertEqual(ringtone_status[0].attrib.get(f"{ANDROID_NS}accessibilityLiveRegion"), "polite")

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

        for folder in ("values", "values-night"):
            palette = parse_colors(folder)
            self.assertGreaterEqual(
                contrast(palette["text_primary"], palette["surface_tint"]),
                4.5,
                f"{folder}: neutral status banner text contrast must meet WCAG AA",
            )
            self.assertGreaterEqual(
                contrast(palette["error_banner_text"], palette["error_banner_bg"]),
                4.5,
                f"{folder}: error status banner text contrast must meet WCAG AA",
            )

    def test_ui_uses_live_regions_instead_of_toasts_or_announce(self):
        ui_dir = APP / "src" / "com" / "edom" / "alarm" / "ui"
        for java_file in sorted(ui_dir.glob("*.java")):
            source = java_file.read_text(encoding="utf-8")
            self.assertNotIn(
                "Toast.makeText",
                source,
                f"{java_file.name} should not use Toast.makeText for status/error feedback",
            )
            self.assertNotIn(
                "announceForAccessibility(",
                source,
                f"{java_file.name} should use declarative accessibilityLiveRegion instead of announceForAccessibility",
            )


if __name__ == "__main__":
    unittest.main()
