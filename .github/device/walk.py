#!/usr/bin/env python3
"""walk.py <walk>...   uses the app on a running emulator and keeps pictures and window dumps in out/."""
import subprocess, sys, time, os

APP = "de.finnbusse.betternotes"
os.makedirs("out", exist_ok=True)


def adb(*args, timeout=120):
    r = subprocess.run(["adb", *args], capture_output=True, timeout=timeout)
    return (r.stdout + r.stderr).decode("utf-8", "replace")


def shot(name):
    png = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout
    open(f"out/{name}.png", "wb").write(png)
    print("shot", name, len(png), flush=True)


for step, apk in enumerate(["old.apk", "new.apk"]):
    print(adb("install", "-r", apk, timeout=300))
    print(adb("shell", "monkey", "-p", APP, "-c", "android.intent.category.LAUNCHER", "1"))
    time.sleep(12)
    shot(f"{step}-{apk[:3]}")
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    adb("pull", "/sdcard/ui.xml", f"out/{step}.xml")
