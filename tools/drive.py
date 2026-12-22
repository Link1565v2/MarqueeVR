"""Taps through the app on a connected device: drive.py "tap:Play" "wait:3" "shot:C:/out.png" ...

tap finds a button by its visible text or description. Start with ~ to match part of it.
"""
import html
import os
import re
import subprocess
import sys
import time

ADB = os.path.join(os.environ["LOCALAPPDATA"], "Android/Sdk/platform-tools/adb.exe")


def adb(*args):
    return subprocess.run([ADB, *args], capture_output=True).stdout


def find(text):
    part = text.startswith("~")
    text = text.lstrip("~")
    for _ in range(6):
        adb("shell", "uiautomator", "dump", "/data/local/tmp/ui.xml")
        tree = adb("shell", "cat", "/data/local/tmp/ui.xml").decode("utf8", "replace")
        for node in re.findall(r"<node [^>]*>", tree):
            names = [html.unescape(n) for n in re.findall(r'(?:text|content-desc)="([^"]*)"', node)]
            if any(text == n or (part and text in n) for n in names):
                return [int(v) for v in re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]', node).groups()]
        time.sleep(1)
    sys.exit(f"not found on screen: {text}")


for step in sys.argv[1:]:
    action, _, value = step.partition(":")
    if action == "tap":
        x0, y0, x1, y1 = find(value)
        adb("shell", "input", "tap", str((x0 + x1) // 2), str((y0 + y1) // 2))
        time.sleep(1.2)
    elif action == "see":
        find(value)
        print("saw", value)
    elif action == "wait":
        time.sleep(float(value))
    elif action == "type":
        adb("shell", "input", "text", value)
    elif action == "key":
        adb("shell", "input", "keyevent", value)
    elif action == "shot":
        open(value, "wb").write(adb("exec-out", "screencap", "-p"))
