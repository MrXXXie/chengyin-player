"""Check a captured synthetic album-detail screen. Does not connect to a device."""
import argparse
import math
import re
import xml.etree.ElementTree as ET


def check(tree, title, viewport, density):
    parent = {child: node for node in tree.iter() for child in node}
    matches = [n for n in tree.iter("node") if n.get("text") == title]
    required = math.ceil(48 * density)
    for node in matches:
        target = node
        while target is not None and target.get("clickable") != "true":
            target = parent.get(target)
        if target is None:
            continue

        def visible(n):
            bounds = re.fullmatch(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", n.get("bounds", ""))
            if not bounds:
                return 0, 0
            x1, y1, x2, y2 = map(int, bounds.groups())
            left, top, right, bottom = viewport
            return max(0, min(right, x2) - max(left, x1)), max(0, min(bottom, y2) - max(top, y1))

        tw, th = visible(node)
        w, h = visible(target)
        if tw > 0 and th > 0 and min(w, h) >= required:
            return f"PASS first title visible; actionable area {w} x {h}px (minimum {required}px)"
    return f"FAIL first title not visible with {required}px action target"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("xml", help="UI dump at initial detail entry without scrolling")
    parser.add_argument("title", help="expected first track from independent synthetic seed")
    parser.add_argument("viewport", type=int, nargs=4, metavar="COORD",
                        help="visible list bounds intersected with actual window and insets")
    parser.add_argument("--density", type=float, required=True, help="pixels per dp")
    args = parser.parse_args()
    if not math.isfinite(args.density) or args.density <= 0:
        parser.error("positive finite density required")
    verdict = check(ET.parse(args.xml).getroot(), args.title, args.viewport, args.density)
    print(verdict)
    raise SystemExit(0 if verdict.startswith("PASS") else 1)
