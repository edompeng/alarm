"""Regression guard: swiping a fallback notification must not bypass math challenge."""
import re
import unittest
from pathlib import Path

SCHEDULER_DIR = (
    Path(__file__).resolve().parents[1]
    / "core"
    / "src"
    / "com"
    / "edom"
    / "alarm"
    / "core"
    / "scheduler"
)


class FallbackNotificationChallengeGuardTest(unittest.TestCase):
    def test_trigger_receiver_gates_fallback_delete_intent_and_keeps_safety_timeout(self):
        source = (SCHEDULER_DIR / "AlarmTriggerReceiver.java").read_text(encoding="utf-8")

        # Independent safety timeout must remain scheduled unconditionally on claim.
        self.assertIn("scheduleClaimTimeout(application, alarmId, occurrenceId);", source)

        # postFallbackNotification must gate passing claimTimeout on RingingKeyPolicy.
        fallback_match = re.search(
            r"static void postFallbackNotification\(.*?\n    \}",
            source,
            re.DOTALL,
        )
        self.assertIsNotNone(fallback_match, "postFallbackNotification method not found")
        fallback_body = fallback_match.group(0)
        self.assertIn("RingingKeyPolicy.shouldBindFallbackDeleteToTimeout(", fallback_body)
        self.assertIn("AlarmRingingService.isMathChallengeEnabled(context)", fallback_body)
        self.assertIn("claimTimeout(context, alarm.id, occurrence,", fallback_body)
        self.assertIn(": null;", fallback_body)

    def test_ringing_service_gates_set_delete_intent_and_preserves_challenge_action(self):
        source = (SCHEDULER_DIR / "AlarmRingingService.java").read_text(encoding="utf-8")

        build_match = re.search(
            r"static Notification buildNotification\(Context context, String channelId,\s*"
            r"StoredAlarm alarm, String occurrence, long trigger, PendingIntent onFallbackDismiss,\s*"
            r"boolean audioFailed\) \{.*?\n    \}",
            source,
            re.DOTALL,
        )
        self.assertIsNotNone(build_match, "buildNotification overload not found")
        build_body = build_match.group(0)

        # Delete intent must only be attached when onFallbackDismiss != null AND policy allows it.
        self.assertRegex(
            build_body,
            r"if\s*\(\s*onFallbackDismiss\s*!=\s*null\s*&&\s*"
            r"RingingKeyPolicy\.shouldBindFallbackDeleteToTimeout\(mathChallengeEnabled\)\s*\)\s*\{[^}]*"
            r"builder\.setDeleteIntent\(onFallbackDismiss\);",
        )
        # Otherwise notification falls back to timeoutAfter matching RingTimeoutPolicy.
        self.assertIn("builder.setTimeoutAfter(RingTimeoutPolicy.timeoutMs(context));", build_body)
        # Notification dismiss action must still route to the math challenge when enabled.
        self.assertIn("RingingKeyPolicy.resolveNotificationDismiss(mathChallengeEnabled)", build_body)
        self.assertIn("RingingKeyPolicy.ActionOutcome.OPEN_CHALLENGE", build_body)


if __name__ == "__main__":
    unittest.main()
