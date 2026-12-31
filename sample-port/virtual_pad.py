# SPDX-License-Identifier: MIT
# Copyright 2026 Paradoxity and contributors
"""Virtual controllers for testing Paradoxity Launcher without the hardware.

Writes a script for Android's own `/system/bin/uinput` tool (the one CTS uses). The adb shell user
is in the `uhid` group, so this works on a stock emulator or phone without root. The pad gets a
real vendor/product id, so Android loads that pad's key layout and the launcher detects it as it
would the real thing.

    python sample-port/virtual_pad.py nintendo --press "right a" -o pad.evs
    adb push pad.evs /data/local/tmp/
    adb shell uinput /data/local/tmp/pad.evs        # the pad exists until this exits

`uinput` applies delays per device, so run one process per pad and start them when you want each
pad to appear (that is how a hot-swap is tested).
"""
import argparse
import json
import sys

PADS = {  # name, vendor, product, bus
    "nintendo": ("Pro Controller", 0x057E, 0x2009, "usb"),
    "xbox": ("Xbox Wireless Controller", 0x045E, 0x0B13, "bluetooth"),
    "playstation": ("DualSense Wireless Controller", 0x054C, 0x0CE6, "usb"),
    "unknown": ("USB Gamepad", 0x1234, 0x5678, "usb"),   # no vendor/name match: the launcher offers the check
    # Retroid's built-in pad (ids from libretro's joypad autoconfig). The real one is internal; a
    # virtual one is external, which only matters for the device-table fallback.
    "retroid": ("Retroid Pocket Controller", 0x2022, 0x3001, "usb"),
    "retroid_xbox": ("Xbox Wireless Controller", 0x2022, 0x3002, "usb"),   # Retroid "Xbox Controller Style"
}
# Pads whose firmware sends face buttons by label: the bottom button arrives as B, the left as Y.
BY_LABEL = {"retroid_xbox"}
LABEL_SWAP = {"a": "b", "b": "a", "x": "y", "y": "x"}
BUTTONS = {"a": 0x130, "b": 0x131, "x": 0x133, "y": 0x134, "lb": 0x136, "rb": 0x137,
           "lt": 0x138, "rt": 0x139, "select": 0x13A, "start": 0x13B, "home": 0x13C}
# --press names physical positions: a = bottom, b = right, x = left, y = top.
HAT = {"left": (16, -1), "right": (16, 1), "up": (17, -1), "down": (17, 1)}
AXES = [0, 1, 3, 4, 16, 17]  # sticks and the d-pad hat


def script(kind, presses, gap_ms, hold_s, start_ms):
    name, vid, pid, bus = PADS[kind]
    info = [{"code": a, "info": {"value": 0, "minimum": -1 if a >= 16 else -32768,
                                 "maximum": 1 if a >= 16 else 32767, "fuzz": 0, "flat": 0, "resolution": 0}}
            for a in AXES]
    out = [{"id": 1, "command": "register", "name": name, "vid": vid, "pid": pid, "bus": bus,
            "configuration": [{"type": 100, "data": [1, 3]},
                              {"type": 101, "data": sorted(BUTTONS.values()) + [0x13D, 0x13E]},
                              {"type": 103, "data": AXES}],
            "abs_info": info},
           {"id": 1, "command": "delay", "duration": start_ms}]
    for p in presses:
        if p in HAT:
            axis, v = HAT[p]
            down, up = [3, axis, v, 0, 0, 0], [3, axis, 0, 0, 0, 0]
        elif p in BUTTONS:
            code = BUTTONS[LABEL_SWAP.get(p, p) if kind in BY_LABEL else p]
            down, up = [1, code, 1, 0, 0, 0], [1, code, 0, 0, 0, 0]
        else:
            sys.exit(f"unknown press {p!r}; use {', '.join([*HAT, *BUTTONS])}")
        out += [{"id": 1, "command": "inject", "events": down}, {"id": 1, "command": "delay", "duration": 80},
                {"id": 1, "command": "inject", "events": up}, {"id": 1, "command": "delay", "duration": gap_ms}]
    out.append({"id": 1, "command": "delay", "duration": hold_s * 1000})
    return "\n".join(json.dumps(o) for o in out) + "\n"


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("pad", choices=PADS)
    ap.add_argument("--press", default="", help='space-separated presses, e.g. "right right a b"')
    ap.add_argument("--start", type=int, default=2000, help="ms before the first press (default 2000)")
    ap.add_argument("--gap", type=int, default=1000, help="ms between presses (default 1000)")
    ap.add_argument("--hold", type=int, default=600, help="seconds the pad stays plugged in afterwards (default 600)")
    ap.add_argument("-o", "--out", help="output file (default: stdout)")
    a = ap.parse_args()
    text = script(a.pad, a.press.split(), a.gap, a.hold, a.start)
    if a.out:
        with open(a.out, "w", newline="\n") as f:
            f.write(text)
    else:
        sys.stdout.write(text)


if __name__ == "__main__":
    main()
