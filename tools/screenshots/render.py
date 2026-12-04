#!/usr/bin/env python3
"""
Turns raw IDE screenshots into publication-ready images.

Reads tools/screenshots/shots.json and, for every shot whose raw file exists in screenshots/raw/, renders
  - screenshots/out/readme/<id>.png       1600x1000, title + subtitle above the framed screenshot (README, docs)
  - screenshots/out/marketplace/<id>.png  2560x1600 (16:10), the IDE fills the image, restrained caption
                                           (JetBrains Marketplace: >= 1200x760, default theme, no ads)

Per shot (all optional except id/raw/title):
  crop:       [x, y, w, h] in raw pixels - the part of the raw screenshot to show
  highlights: [[x, y, w, h], ...] in raw pixels - rounded outlines that draw the eye to a feature
  callouts:   [{"x": .., "y": .., "text": ".."}] in raw pixels - small labels next to a highlight
  targets:    ["readme", "marketplace"] - which outputs to render (default: both)
  docs:       file name (without .png) in docs/assets/screenshots/ that receives a copy of the readme rendering

Only the Python standard library, macOS `sips` and Google Chrome (headless) are used.

Usage:  python3 tools/screenshots/render.py [shot-id ...]
"""
import html
import json
import os
import shutil
import subprocess
import sys
import tempfile

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
SPEC = os.path.join(os.path.dirname(__file__), "shots.json")
RAW = os.path.join(ROOT, "screenshots", "raw")
OUT = os.path.join(ROOT, "screenshots", "out")
DOCS = os.path.join(ROOT, "docs", "assets", "screenshots")
CHROME = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"

FORMATS = {
    "readme": {"w": 1600, "h": 1000},
    "marketplace": {"w": 2560, "h": 1600},
}

FONT = "-apple-system, BlinkMacSystemFont, 'SF Pro Display', 'Inter', 'Segoe UI', sans-serif"
ACCENT = "#7c5cff"


def image_size(path):
    out = subprocess.run(["sips", "-g", "pixelWidth", "-g", "pixelHeight", path], capture_output=True, text=True, check=True).stdout
    values = [int(line.split(":")[1]) for line in out.splitlines() if "pixel" in line]
    return values[0], values[1]


def overlay(shot, crop, scale):
    """Highlight rectangles and callouts, positioned in screen pixels relative to the shown crop."""
    cx, cy = crop[0], crop[1]
    parts = []
    for x, y, w, h in shot.get("highlights", []):
        parts.append(
            f'<div class="hl" style="left:{(x - cx) * scale - 6}px;top:{(y - cy) * scale - 6}px;'
            f'width:{w * scale + 12}px;height:{h * scale + 12}px"></div>'
        )
    for c in shot.get("callouts", []):
        parts.append(
            f'<div class="co" style="left:{(c["x"] - cx) * scale}px;top:{(c["y"] - cy) * scale}px">{html.escape(c["text"])}</div>'
        )
    return "".join(parts)


def page(shot, raw_path, fmt):
    raw_w, raw_h = image_size(raw_path)
    crop = shot.get("crop") or [0, 0, raw_w, raw_h]
    title = html.escape(shot["title"])
    subtitle = html.escape(shot.get("subtitle", ""))
    W, H = FORMATS[fmt]["w"], FORMATS[fmt]["h"]

    if fmt == "readme":
        pad, header = 64, 170
        box_w, box_h = W - 2 * pad, H - header - pad
    else:
        pad, header = 56, 190
        box_w, box_h = W - 2 * pad, H - header - pad
    scale = min(box_w / crop[2], box_h / crop[3])
    shown_w, shown_h = crop[2] * scale, crop[3] * scale
    hl_scale = 1.0 if fmt == "readme" else 1.4
    css = f"""
    * {{ box-sizing: border-box; }}
    html, body {{ margin: 0; width: {W}px; height: {H}px; overflow: hidden; font-family: {FONT}; }}
    body {{ background: {'radial-gradient(1200px 700px at 15% 0%, #3b2a8f 0%, #17132e 55%, #0e0c1d 100%)' if fmt == 'readme' else '#1e1f22'};
           color: #fff; display: flex; flex-direction: column; align-items: center; }}
    header {{ height: {header}px; display: flex; flex-direction: column; justify-content: center; align-items: center; text-align: center; padding: 0 {pad}px; }}
    h1 {{ margin: 0; font-size: {46 if fmt == 'readme' else 54}px; font-weight: 700; letter-spacing: -0.5px; }}
    p {{ margin: 10px 0 0; font-size: {22 if fmt == 'readme' else 28}px; color: rgba(255,255,255,.72); font-weight: 400; }}
    .frame {{ position: relative; width: {shown_w}px; height: {shown_h}px; border-radius: {14 if fmt == 'readme' else 10}px; overflow: hidden;
             box-shadow: 0 30px 80px rgba(0,0,0,.55), 0 0 0 1px rgba(255,255,255,.08); }}
    .shot {{ position: absolute; left: {-crop[0] * scale}px; top: {-crop[1] * scale}px; width: {raw_w * scale}px; height: {raw_h * scale}px; }}
    .hl {{ position: absolute; border: {3 * hl_scale}px solid {ACCENT}; border-radius: 10px;
          box-shadow: 0 0 0 {4 * hl_scale}px rgba(124,92,255,.25), 0 0 24px rgba(124,92,255,.55); }}
    .co {{ position: absolute; transform: translateY(-50%); background: {ACCENT}; color: #fff; font-weight: 600;
          font-size: {18 * hl_scale}px; padding: {6 * hl_scale}px {12 * hl_scale}px; border-radius: 999px; white-space: nowrap;
          box-shadow: 0 6px 18px rgba(0,0,0,.35); }}
    """
    header_html = f"<header><h1>{title}</h1>{f'<p>{subtitle}</p>' if subtitle else ''}</header>"
    return f"""<!doctype html><html><head><meta charset="utf-8"><style>{css}</style></head><body>
    {header_html}
    <div class="frame"><img class="shot" src="file://{raw_path}">{overlay(shot, crop, scale)}</div>
    </body></html>"""


def render(shot, fmt, workdir):
    raw_path = os.path.join(RAW, shot["raw"])
    html_path = os.path.join(workdir, f"{shot['id']}-{fmt}.html")
    with open(html_path, "w", encoding="utf-8") as f:
        f.write(page(shot, raw_path, fmt))
    os.makedirs(os.path.join(OUT, fmt), exist_ok=True)
    target = os.path.join(OUT, fmt, f"{shot['id']}.png")
    size = FORMATS[fmt]
    subprocess.run(
        [CHROME, "--headless=new", "--disable-gpu", "--hide-scrollbars", "--force-device-scale-factor=1",
         "--allow-file-access-from-files", f"--user-data-dir={os.path.join(workdir, 'profile')}",
         f"--window-size={size['w']},{size['h']}", f"--screenshot={target}", f"file://{html_path}"],
        capture_output=True, check=True,
    )
    return target


def main():
    with open(SPEC, encoding="utf-8") as f:
        shots = json.load(f)["shots"]
    wanted = set(sys.argv[1:])
    with tempfile.TemporaryDirectory() as workdir:
        for shot in shots:
            if wanted and shot["id"] not in wanted:
                continue
            if not os.path.exists(os.path.join(RAW, shot["raw"])):
                print(f"skip   {shot['id']:28} (missing screenshots/raw/{shot['raw']})")
                continue
            for fmt in shot.get("targets", list(FORMATS)):
                target = render(shot, fmt, workdir)
                print(f"render {shot['id']:28} -> {os.path.relpath(target, ROOT)}")
                if fmt == "readme" and shot.get("docs"):
                    os.makedirs(DOCS, exist_ok=True)
                    shutil.copyfile(target, os.path.join(DOCS, shot["docs"] + ".png"))


if __name__ == "__main__":
    main()
