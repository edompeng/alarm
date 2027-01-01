"""Verify inline skip, editor skip controls, and vacation calendar resources."""
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

APP = Path(__file__).resolve().parents[1] / "app"
RES = APP / "res"
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"


class InlineSkipResourceTest(unittest.TestCase):
    def test_inline_skip_and_calendar_layouts_and_strings(self):
        # 1. English select_dates_to_skip explains how to restore a skipped date.
        en_strings = {
            node.attrib["name"]: node.text or ""
            for node in ET.parse(RES / "values" / "strings.xml").findall("string")
        }
        self.assertIn("restore", en_strings["select_dates_to_skip"].lower())
        self.assertIn("skip_today", en_strings)
        self.assertIn("skip_next", en_strings)
        self.assertIn("clear_skips_confirm", en_strings)

        # 2. VacationCalendarDialog layout places 3-state legend above the scrollable
        #    calendar table containing layout_calendar_header, and exposes tv_calendar_summary.
        cal_root = ET.parse(RES / "layout" / "dialog_vacation_calendar.xml").getroot()
        top_children = list(cal_root)
        top_ids = [el.attrib.get(f"{ANDROID_NS}id") for el in top_children]
        expected_legend_texts = {
            "@string/calendar_ring",
            "@string/calendar_skip",
            "@string/calendar_off",
        }
        legend_indices = [
            idx
            for idx, child in enumerate(top_children)
            if {
                el.attrib.get(f"{ANDROID_NS}text")
                for el in child.iter("TextView")
            } == expected_legend_texts
        ]
        self.assertEqual(len(legend_indices), 1, "Expected a single three-state legend container")

        calendar_container_indices = [
            idx
            for idx, child in enumerate(top_children)
            if any(
                el.attrib.get(f"{ANDROID_NS}id") == "@+id/layout_calendar_header"
                for el in child.iter()
            )
        ]
        self.assertEqual(
            len(calendar_container_indices),
            1,
            "Expected a single calendar container holding layout_calendar_header",
        )
        self.assertLess(
            legend_indices[0],
            calendar_container_indices[0],
            "Three-state legend must appear above the calendar table header",
        )
        self.assertIn("@+id/tv_calendar_summary", top_ids)

        # 3. AlarmEditDialog layout places inline skipped-dates section above tv_schedule_preview.
        edit_root = ET.parse(RES / "layout" / "dialog_alarm_edit.xml").getroot()
        edit_children = list(edit_root)
        edit_ids = [el.attrib.get(f"{ANDROID_NS}id") for el in edit_children]
        self.assertIn("@+id/layout_edit_skipped_dates", edit_ids)
        self.assertIn("@+id/tv_schedule_preview", edit_ids)
        self.assertLess(
            edit_ids.index("@+id/layout_edit_skipped_dates"),
            edit_ids.index("@+id/tv_schedule_preview"),
            "Inline skipped-dates controls must appear above tv_schedule_preview",
        )
        skip_section = edit_children[edit_ids.index("@+id/layout_edit_skipped_dates")]
        skip_ids = {el.attrib.get(f"{ANDROID_NS}id") for el in skip_section.iter()}
        self.assertIn("@+id/tv_edit_skipped_summary", skip_ids)
        self.assertIn("@+id/btn_edit_manage_skips", skip_ids)
        self.assertIn("@+id/btn_edit_clear_skips", skip_ids)

        # 4. Alarm card interactive skip/vacation controls preserve 48dp minimum touch targets.
        card_root = ET.parse(RES / "layout" / "item_alarm_card.xml").getroot()
        card_views = {
            el.attrib.get(f"{ANDROID_NS}id"): el
            for el in card_root.iter()
            if el.attrib.get(f"{ANDROID_NS}id")
        }
        self.assertEqual(card_views["@+id/btn_alarm_skip_next"].attrib.get("style"), "@style/AlarmButton")
        self.assertEqual(card_views["@+id/tv_alarm_vacation"].attrib.get(f"{ANDROID_NS}minHeight"), "48dp")
