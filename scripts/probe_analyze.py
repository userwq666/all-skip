"""End-to-end probe for the vision fallback service.

Grabs a screenshot plus a node dump from a running Android device, turns the dump into
candidate boxes, and asks the local service which one to tap. Running this before
touching the app keeps prompt and model problems out of the app's error paths.

Usage:
    python probe_analyze.py --scene 4
    python probe_analyze.py --png shot.png --xml win.xml --pkg com.demo.host

Set the ADB environment variable if adb is not on PATH.
"""

from __future__ import annotations

import argparse
import base64
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import urllib.request
from pathlib import Path

ADB = os.environ.get("ADB", "adb")
NODE_RE = re.compile(r"<node\b[^>]*>")
ATTR_RE = re.compile(r'([\w\-]+)="([^"]*)"')
BOUNDS_RE = re.compile(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]")
MIN_AREA = 0.0004
MAX_AREA = 0.5


def adb(*args: str, binary: bool = False) -> bytes | str:
    result = subprocess.run([ADB, *args], capture_output=True, check=False)
    if binary:
        return result.stdout
    return result.stdout.decode("utf-8", "ignore")


def capture(scene: int | None, png: Path, xml: Path) -> None:
    if scene is not None:
        adb("shell", "am", "force-stop", "com.a11yskip.demo")
        adb("shell", "am", "start", "-n", "com.a11yskip.demo/.AdHostActivity", "--ei", "scene", str(scene))
        # Wait for the ad window to actually take focus. A fixed sleep races with the
        # launch animation and silently produces screenshots of whatever was behind.
        for _ in range(20):
            focus = adb("shell", "dumpsys", "window")
            if any("AdHostActivity" in line and "mCurrentFocus" in line for line in focus.splitlines()):
                break
            time.sleep(0.25)
        time.sleep(0.6)

    png.write_bytes(adb("exec-out", "screencap", "-p", binary=True))
    adb("shell", "uiautomator", "dump", "/sdcard/window_dump.xml")
    xml.write_text(adb("shell", "cat", "/sdcard/window_dump.xml"), encoding="utf-8")


def parse_nodes(xml_text: str) -> tuple[list[dict], int, int]:
    nodes = []
    for tag in NODE_RE.findall(xml_text):
        attrs = dict(ATTR_RE.findall(tag))
        match = BOUNDS_RE.search(attrs.get("bounds", ""))
        if not match:
            continue
        left, top, right, bottom = (int(v) for v in match.groups())
        nodes.append(
            {
                "text": attrs.get("text", ""),
                "desc": attrs.get("content-desc", ""),
                "cls": attrs.get("class", ""),
                "clickable": attrs.get("clickable") == "true",
                "l": left,
                "t": top,
                "r": right,
                "b": bottom,
            }
        )
    width = max((n["r"] for n in nodes), default=1080) or 1080
    height = max((n["b"] for n in nodes), default=1920) or 1920
    return nodes, width, height


def build_candidates(nodes: list[dict], width: int, height: int) -> list[dict]:
    out = []
    for node in nodes:
        w = (node["r"] - node["l"]) / width
        h = (node["b"] - node["t"]) / height
        area = w * h
        if area < MIN_AREA or area > MAX_AREA:
            continue
        out.append(
            {
                "bounds": [
                    round(node["l"] / width, 3),
                    round(node["t"] / height, 3),
                    round(node["r"] / width, 3),
                    round(node["b"] / height, 3),
                ],
                "text": node["text"],
                "desc": node["desc"],
                "cls": node["cls"],
                "clickable": node["clickable"],
                "area": area,
            }
        )

    # A fully self-drawn page exposes nothing usable. Sending an empty list is
    # deliberate: the service then asks the model for a nine-cell compass anchor instead
    # of a numbered box, because mapping "top right" onto "row 1, column 4" is exactly
    # the spatial arithmetic vision models get wrong.
    if len(out) < 2:
        return []

    out.sort(key=lambda c: c["area"])
    trimmed = out[:40]
    for index, cand in enumerate(trimmed):
        cand["id"] = index
    return trimmed


def analyze(server: str, png: Path, pkg: str, width: int, height: int, candidates: list[dict]) -> dict:
    payload = {
        "image": base64.b64encode(png.read_bytes()).decode("ascii"),
        "pkg": pkg,
        "screen": [width, height],
        "candidates": [
            {"id": c["id"], "bounds": c["bounds"], "text": c["text"][:60], "cls": c["cls"]}
            for c in candidates
        ],
    }
    request = urllib.request.Request(
        f"{server.rstrip('/')}/analyze",
        data=json.dumps(payload).encode("utf-8"),
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(request, timeout=120) as response:
        return json.loads(response.read().decode("utf-8"))


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--scene", type=int, default=None, help="demo scene id to open first")
    parser.add_argument("--png")
    parser.add_argument("--xml")
    parser.add_argument("--pkg", default="com.a11yskip.demo")
    parser.add_argument("--server", default="http://127.0.0.1:8000")
    args = parser.parse_args()

    workdir = Path(tempfile.mkdtemp(prefix="probe_"))
    png = Path(args.png) if args.png else workdir / "shot.png"
    xml = Path(args.xml) if args.xml else workdir / "window.xml"

    if not args.png or not args.xml:
        capture(args.scene, png, xml)

    nodes, width, height = parse_nodes(xml.read_text(encoding="utf-8"))
    candidates = build_candidates(nodes, width, height)

    print(f"nodes={len(nodes)} screen={width}x{height} candidates={len(candidates)}")
    for cand in candidates[:12]:
        label = cand["text"] or cand["desc"] or cand["cls"].split(".")[-1]
        print(f"  [{cand['id']:>2}] {cand['bounds']} {'C' if cand['clickable'] else '-'} {label}")

    result = analyze(args.server, png, args.pkg, width, height, candidates)
    print("\nRESULT:", json.dumps(result, ensure_ascii=False))

    if result.get("ok") and result.get("target") is not None:
        chosen = next((c for c in candidates if c["id"] == result["target"]), None)
        if chosen:
            print("chosen:", chosen["text"] or chosen["desc"] or chosen["cls"], chosen["bounds"])
    return 0


if __name__ == "__main__":
    sys.exit(main())
