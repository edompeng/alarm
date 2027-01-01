"""Cover the UI selectors that guard alarm mutations in the device scripts."""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from scripts.verification_ui import matching_nodes


def node(resource, children="", **attrs):
    props = {"package": "com.edom.alarm", "resource-id": f"com.edom.alarm:id/{resource}",
             "bounds": "[0,0][40,60]", **attrs}
    fields = " ".join(f'{k}="{v}"' for k, v in props.items())
    return f"<node {fields}>{children}</node>"


def locate(children, *args):
    xml = f"<hierarchy>{children}</hierarchy>UI hierchary dumped to: /dev/tty"
    return list(matching_nodes(xml, *args))


class VerificationUiTest(unittest.TestCase):
    def test_nap_control_belongs_to_card_and_never_to_a_heading(self):
        heading = node("title", text="Quick Nap")
        alarm = node("card_alarm_root", node("sw_alarm_enabled", checked="true"))
        self.assertEqual([], locate(heading + alarm, "nap_switch", "checked"))
        for text in ("Quick Nap (15m)", "快速小憩 (15分)"):
            nap = node("card_alarm_root", node("tv_alarm_label", text=text)
                       + node("sw_alarm_enabled", checked="true", bounds="[50,80][90,120]"))
            self.assertEqual([(70, 100)], locate(heading + alarm + nap, "nap_switch", "checked"))
            self.assertEqual([], locate(nap, "nap_switch", "unchecked"))

    def test_foreign_windows_and_inactive_controls_are_not_tapped(self):
        for attrs in ({"package": "outside.app"}, {"enabled": "false"}, {"bounds": "[0,0][0,0]"}):
            self.assertEqual([], locate(node("button1", **attrs), "button1"))
        self.assertEqual([(20, 30)], locate(node("day", text="15"), "text:15"))
        self.assertEqual([], locate(node("day", text="115"), "text:15"))
        self.assertEqual([], locate(node("alarms_title", text="Alarms · 11"), "alarms_title", "single"))

    def test_calendar_requires_seven_columns_starting_on_sunday(self):
        def header(days):
            return node("layout_calendar_header", "".join(node("weekday", text=d) for d in days))

        for labels in ("日一二三四五六", ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"]):
            self.assertTrue(locate(header(labels), "layout_calendar_header", "week"))
            self.assertFalse(locate(header(labels[1:]), "layout_calendar_header", "week"))
            self.assertFalse(locate(header(labels[::-1]), "layout_calendar_header", "week"))
