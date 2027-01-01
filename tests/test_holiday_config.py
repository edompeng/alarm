"""
Unit test verifying statutory holiday configuration generation, schema conformance,
file integrity of core/src/assets/holidays_2026.json, and alignment with HolidaySyncManager.
"""

import json
import os
import sys
import unittest

REPO_ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
sys.path.insert(0, REPO_ROOT)

from scripts.generate_holiday_config import (
    generate_baseline,
    generate_year_config,
    validate_config,
)


class TestHolidayConfig(unittest.TestCase):

    def test_generate_year_config_2026(self):
        config = generate_year_config(2026)
        self.assertIsNotNone(config)
        self.assertEqual(config["year"], 2026)
        self.assertIn("holidays", config)
        self.assertIn("workdays", config)
        self.assertGreater(len(config["holidays"]), 0)
        self.assertGreater(len(config["workdays"]), 0)
        # Ensure validation passes
        validate_config(config)

    def test_committed_assets_holidays_2026(self):
        asset_path = os.path.join(REPO_ROOT, "core", "src", "assets", "holidays_2026.json")
        self.assertTrue(os.path.exists(asset_path), f"Missing asset file: {asset_path}")

        with open(asset_path, "r", encoding="utf-8") as f:
            data = json.load(f)

        self.assertEqual(data.get("year"), 2026)
        validate_config(data)

        # Check National Day and New Year
        self.assertIn("2026-01-01", data["holidays"])
        self.assertIn("2026-10-01", data["holidays"])
        self.assertIn("2026-02-15", data["holidays"])
        self.assertNotIn("2026-04-26", data["workdays"])
        self.assertEqual(data["workdays"], [
            "2026-01-04", "2026-02-14", "2026-02-28", "2026-05-09",
            "2026-09-20", "2026-10-10"
        ])

    def test_all_published_years_match_offline_rules(self):
        baseline = generate_baseline()
        path = os.path.join(REPO_ROOT, "app", "res", "raw", "statutory_holidays_baseline.json")
        with open(path, encoding="utf-8") as source:
            self.assertEqual(json.load(source), baseline)
        for year in (2026, 2027):
            config = generate_year_config(year)
            path = os.path.join(REPO_ROOT, "core", "src", "assets", f"holidays_{year}.json")
            with open(path, encoding="utf-8") as source:
                self.assertEqual(json.load(source), config)
            for field, kind in (("holidays", 2), ("workdays", 3)):
                self.assertEqual(config[field], [
                    rule["date"] for rule in baseline["rules"]
                    if rule["type"] == kind and rule["date"].startswith(str(year))
                ])

    def test_2027_official_ranges_and_makeup_days(self):
        config = generate_year_config(2027)
        self.assertEqual(config["workdays"], [
            "2027-01-31", "2027-02-14", "2027-05-08", "2027-09-26", "2027-10-09"
        ])
        expected = [(1, 1, 3), (2, 5, 13), (4, 3, 5), (5, 1, 5),
                    (6, 9, 9), (9, 15, 15), (10, 1, 7)]
        self.assertEqual(config["holidays"], [
            f"2027-{month:02d}-{day:02d}" for month, first, last in expected
            for day in range(first, last + 1)
        ])

    def test_invalid_dates_are_rejected(self):
        for date in ("20270101", "2027-02-29", "2027-W01-1", "2026-01-01"):
            with self.subTest(date=date), self.assertRaises(ValueError):
                validate_config({"year": 2027, "holidays": [date], "workdays": []})

    def test_holiday_sync_manager_default_url(self):
        manager_path = os.path.join(
            REPO_ROOT, "app", "src", "com", "edom", "alarm", "ui", "HolidaySyncManager.java"
        )
        self.assertTrue(os.path.exists(manager_path))

        with open(manager_path, "r", encoding="utf-8") as f:
            content = f.read()

        expected_url = (
            "https://raw.githubusercontent.com/edompeng/alarm/master/app/res/raw/statutory_holidays_baseline.json"
        )
        self.assertIn(
            f'DEFAULT_SYNC_URL = "{expected_url}";',
            content,
            "HolidaySyncManager must point to official repo default URL",
        )

    def test_manual_sync_failure_log_excludes_raw_exception(self):
        manager_path = os.path.join(
            REPO_ROOT, "app", "src", "com", "edom", "alarm", "ui", "HolidaySyncManager.java"
        )
        with open(manager_path, "r", encoding="utf-8") as f:
            content = f.read()

        self.assertIn(
            'android.util.Log.w("SmartAlarm:Calendar", SyncError.formatLogSummary(e));',
            content,
            "Manual sync failure must log only sanitized SyncError summary",
        )
        self.assertNotIn(
            'android.util.Log.w("SmartAlarm:Calendar", "Manual holiday sync failed", e);',
            content,
            "Manual sync failure must not pass raw exception chain to Log.w",
        )

    def test_national_day_2026_arrangement_matches_both_sources(self):
        """2026-10-06 is a holiday and 2026-10-08 stays a workday for statutory alarms."""
        baseline_path = os.path.join(
            REPO_ROOT, "app", "res", "raw", "statutory_holidays_baseline.json"
        )
        with open(baseline_path, "r", encoding="utf-8") as f:
            baseline = json.load(f)
        rules = {rule["date"]: rule["type"] for rule in baseline["rules"]}
        self.assertEqual(2, rules.get("2026-10-06"), "2026-10-06 must be a statutory holiday")
        self.assertEqual(3, rules.get("2026-10-10"), "2026-10-10 must be a make-up workday")
        self.assertNotIn("2026-10-08", rules, "2026-10-08 must stay a regular workday")

        asset_path = os.path.join(REPO_ROOT, "core", "src", "assets", "holidays_2026.json")
        with open(asset_path, "r", encoding="utf-8") as f:
            asset = json.load(f)
        self.assertIn("2026-10-06", asset["holidays"])
        self.assertIn("2026-10-10", asset["workdays"])
        self.assertNotIn("2026-10-08", asset["holidays"])
        self.assertNotIn("2026-10-08", asset["workdays"])


if __name__ == "__main__":
    unittest.main()
