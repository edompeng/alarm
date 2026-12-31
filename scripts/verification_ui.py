"""Resolve test actions only within the alarm app's current UI hierarchy."""
import re
import sys
import xml.etree.ElementTree as ET

PACKAGE = "com.edom.alarm"


def widget_id(node):
    return node.get("resource-id", "").split("/")[-1]


def matching_nodes(xml, target, condition=""):
    # uiautomator appends a human-readable success message to /dev/tty.
    body, end, _ = xml.partition("</hierarchy>")
    root = ET.fromstring(body + end)
    nodes = [node for node in root.iter("node") if node.get("package") == PACKAGE]
    if target == "nap_switch":
        nodes = [child for card in nodes if widget_id(card) == "card_alarm_root"
                 and any(widget_id(label) == "tv_alarm_label"
                         and label.get("text", "").startswith(("Quick Nap", "快速小憩"))
                         for label in card.iter("node"))
                 for child in card.iter("node") if child.get("package") == PACKAGE]
        target = "sw_alarm_enabled"
    for node in nodes:
        if target.startswith("text:"):
            if not re.fullmatch(target[5:], node.get("text", ""), re.IGNORECASE):
                continue
        elif widget_id(node) != target:
            continue
        if condition in ("checked", "unchecked") and node.get("checked") != (
            "true" if condition == "checked" else "false"
        ):
            continue
        if condition == "week":
            days = [child.get("text") for child in node if child.get("text")]
            if days not in (list("日一二三四五六"), ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"]):
                continue
        if condition == "single" and not re.search(r"\b1$", node.get("text", "")):
            continue
        if node.get("enabled") == "false":
            continue
        bounds = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
        if bounds:
            left, top, right, bottom = map(int, bounds.groups())
            if right > left and bottom > top:
                yield (left + right) // 2, (top + bottom) // 2


if __name__ == "__main__":
    try:
        point = next(matching_nodes(sys.stdin.read(), *sys.argv[1:]))
    except (StopIteration, ET.ParseError):
        sys.exit(1)
    print(*point)
