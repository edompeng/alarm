"""Read-only check for a visible advance reminder on a dedicated Android 14 emulator."""
import re
import subprocess
import sys


def verify(records, events):
    for record in records.split("NotificationRecord(")[1:]:
        header = record.splitlines()[0]
        if "pkg=com.edom.alarm " not in header or "channel=channel_smart_alarm_advance " not in header:
            continue
        key = re.search(r" key=([^ ]+): Notification", header)
        if not key or "actions=1 " not in header:
            sys.exit("Missing notification key or skip action")
        user, package, notification_id, _, uid = key.group(1).split("|")
        enqueue = (rf"notification_enqueue: \[{uid},\d+,{re.escape(package)},{notification_id},"
                   rf"NULL,{user},Notification\(channel=channel_smart_alarm_advance ")
        if not re.search(enqueue, events):
            sys.exit("Missing enqueue event. Repeat with a newly delivered reminder.")
        if f"notification_alert: [{key.group(1)}," in events:
            sys.exit("Android signaled an alert for the advance reminder")
        if "groupAlertBehavior=1" not in record or "importance=2 " not in header:
            sys.exit("Expected a low-importance reminder with summary-only alerts")
        print("PASS: advance reminder visible with skip action and no Android alert event")
        return
    sys.exit("No active advance reminder. Wait for delivery before checking.")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("Usage: python3 tests/android/verify_silent_advance.py <emulator-serial>")
    adb = ["adb", "-s", sys.argv[1], "shell"]
    verify(subprocess.check_output(adb + ["dumpsys", "notification"], text=True),
           subprocess.check_output(adb + ["logcat", "-b", "events", "-d", "-s",
                                          "notification_enqueue:I", "notification_alert:I"], text=True))
