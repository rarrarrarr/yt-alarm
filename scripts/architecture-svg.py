#!/usr/bin/env python3
"""Draws docs/architecture.svg, the README's diagram of the app's parts ("How it works").

    python3 scripts/architecture-svg.py      (on Windows: python scripts/architecture-svg.py)

To change it, edit COLS (the columns), B (the blocks: column, row, shape, ring path or not, and their lines, the
bold name first) and the arrows at the end, then run it. Rows and box heights work themselves out; lines don't
wrap, so keep each under about 25 characters. Check the result in a browser before committing.
"""
import os
from xml.sax.saxutils import escape

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "docs", "architecture.svg")

FONT = "-apple-system, 'Segoe UI', Helvetica, Arial, sans-serif"
TITLE_LH, LINE_LH, PAD_T, PAD_B = 19, 17, 12, 10
GAP = 76          # between sections, where the arrows and their labels run
SEC_PAD = 14      # a section's edge to its blocks
ROW_GAP = 30
SEC_TOP = 46      # room above the sections for their titles

# columns: (section title, block width)
COLS = [
    ("Android", 150),
    ("Entry points and screens (ui/)", 176),
    ("Alarm core (alarm/)", 184),
    ("Kept on the phone", 204),
    ("Outside the phone", 140),
]

# id: (column, row, kind, ring path?, lines: bold title first)
B = {
    "am":       (0, 0, "box", False, ["AlarmManager", "fires at the time", "AlarmScheduler set"]),
    "banner":   (0, 1, "box", False, ["Ring notification", "the banner, if the", "screen can't open"]),
    "launcher": (0, 2, "box", False, ["Launcher icon", "you open the app"]),
    "boot":     (0, 3, "box", False, ["Reboot", "or clock change:", "Android forgets alarms"]),
    "receiver": (1, 0, "box", True,  ["AlarmReceiver", "starts the ring service"]),
    "ring":     (1, 1, "box", True,  ["Ring screen", "YouTube embed or the", "saved file; STOP,", "Snooze, steps left"]),
    "main":     (1, 2, "box", False, ["Main screen", "time, days, video,", "Test in 10 s"]),
    "bootrx":   (1, 3, "box", False, ["BootReceiver", "sets alarms again;", "rings a missed one late"]),
    "others":   (1, 4, "box", False, ["Settings, Alarm log", "their screens"]),
    "service":  (2, 0, "box", True,  ["AlarmService", "foreground service that", "runs a ring: watches the", "video, plays the tone", "when it isn't heard,", "raises volumes, counts", "steps, vibrates"]),
    "ringing":  (2, 1, "box", True,  ["Ringing", "the ring in progress,", "where service and", "screen meet"]),
    "scheduler":(2, 2, "box", False, ["AlarmScheduler", "sets daily, snooze and", "test alarms; restores", "them"]),
    "log":      (3, 0, "db",  False, ["AlarmLog", "one JSON line per event;", "CrashLog adds crashes", "and exits"]),
    "videos":   (3, 1, "db",  False, ["VideoLibrary", "library.json and the", "saved video files"]),
    "settings": (3, 2, "db",  False, ["AlarmSettingsRepository", "settings and ring records,", "in DataStore"]),
    "downloads":(3, 3, "box", False, ["Downloads", "a WorkManager job saves", "videos with yt-dlp"]),
    "updater":  (3, 4, "box", False, ["YtDlpUpdater", "weekly, signature checked"]),
    "issues":   (4, 0, "ext", False, ["GitHub issues", "you send them"]),
    "backup":   (4, 2, "ext", False, ["Google backup", "settings, video list"]),
    "youtube":  (4, 3, "ext", False, ["YouTube", "streams, downloads"]),
    "releases": (4, 4, "ext", False, ["GitHub releases", "yt-dlp"]),
}

DB_E = 8  # a cylinder's top ellipse, half height


def height(kind, lines):
    h = PAD_T + TITLE_LH + LINE_LH * (len(lines) - 1) + PAD_B
    return h + (DB_E * 2 if kind == "db" else 0) + (8 if kind == "ext" else 0)


# columns' x
col_x, x = [], 16
for title, w in COLS:
    col_x.append(x)
    x += SEC_PAD * 2 + w + GAP
width = x - GAP + 16

# rows: as tall as their tallest block
nrows = 1 + max(r for _, r, *_ in B.values())
row_h = [max(height(k, l) for c, r, k, _, l in B.values() if r == row) for row in range(nrows)]
row_c, y = [], SEC_TOP + SEC_PAD
for row in range(nrows):
    gap = 48 if row == 1 else ROW_GAP  # room for the arrow from AlarmService down to Ringing
    if row:
        y += gap
    row_c.append(y + row_h[row] / 2)
    y += row_h[row]
sec_bottom = y + SEC_PAD
total_h = sec_bottom + 16

box = {}
for i, (c, r, k, pink, lines) in B.items():
    w = COLS[c][1]
    h = height(k, lines)
    bx = col_x[c] + SEC_PAD
    box[i] = (bx, row_c[r] - h / 2, w, h)

out = []
add = out.append
add(f"<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 {width:.0f} {total_h:.0f}' width='{width:.0f}' height='{total_h:.0f}' role='img' aria-labelledby='t d'>")
add("<title id='t'>YT Alarm architecture</title>")
add("<desc id='d'>AlarmManager fires AlarmReceiver, which starts AlarmService; it keeps the ring in Ringing, which opens the ring screen. "
    "The main screen and BootReceiver set alarms through AlarmScheduler, which saves them in AlarmSettingsRepository. "
    "AlarmService logs to AlarmLog. Data stays on the phone; issue reports, backups, YouTube and yt-dlp releases are outside it.</desc>")
add("<defs><marker id='a' viewBox='0 0 10 10' refX='9' refY='5' markerWidth='7' markerHeight='7' orient='auto-start-reverse'>"
    "<path d='M0,0 L10,5 L0,10 z' fill='#444'/></marker></defs>")
add(f"<rect width='100%' height='100%' rx='12' fill='#ffffff'/>")
add(f"<g font-family=\"{FONT}\">")

# sections
for c, (title, w) in enumerate(COLS):
    sx = col_x[c]
    add(f"<rect x='{sx}' y='{SEC_TOP}' width='{w + SEC_PAD * 2}' height='{sec_bottom - SEC_TOP:.0f}' rx='10' fill='#f6f6f3' stroke='#dcdcd6'/>")
    add(f"<text x='{sx + 2}' y='{SEC_TOP - 10}' font-size='14' font-weight='600' fill='#555'>{escape(title)}</text>")

# blocks
for i, (c, r, k, pink, lines) in B.items():
    bx, by, w, h = box[i]
    fill, stroke = ("#f9c6d4", "#b0335c") if pink else ("#ececea", "#b9b9b3")
    if k == "box":
        add(f"<rect x='{bx}' y='{by:.1f}' width='{w}' height='{h}' rx='8' fill='{fill}' stroke='{stroke}'/>")
        ty = by
    elif k == "db":
        e = DB_E
        add(f"<path d='M{bx},{by + e:.1f} A{w / 2},{e} 0 0 1 {bx + w},{by + e:.1f} V{by + h - e:.1f} A{w / 2},{e} 0 0 1 {bx},{by + h - e:.1f} Z' fill='{fill}' stroke='{stroke}'/>")
        add(f"<ellipse cx='{bx + w / 2}' cy='{by + e:.1f}' rx='{w / 2}' ry='{e}' fill='{fill}' stroke='{stroke}'/>")
        ty = by + e * 2 - 4
    else:  # outside the phone: a dashed pill
        add(f"<rect x='{bx}' y='{by:.1f}' width='{w}' height='{h}' rx='{h / 2:.1f}' fill='#ffffff' stroke='#8a8a84' stroke-dasharray='5 4'/>")
        ty = by + 4
    cx = bx + w / 2
    add(f"<text x='{cx}' y='{ty + PAD_T + 14:.1f}' text-anchor='middle' font-size='14.5' font-weight='700' fill='#1f1f1f'>{escape(lines[0])}</text>")
    for n, line in enumerate(lines[1:]):
        add(f"<text x='{cx}' y='{ty + PAD_T + 14 + TITLE_LH + n * LINE_LH:.1f}' text-anchor='middle' font-size='13' fill='#3a3a3a'>{escape(line)}</text>")


def right(i):
    bx, by, w, h = box[i]
    return bx + w, by + h / 2


def left(i):
    bx, by, w, h = box[i]
    return bx, by + h / 2


def label(x, y, text):
    for n, line in enumerate(text.split("\n")):
        add(f"<text x='{x:.1f}' y='{y + n * 14:.1f}' text-anchor='middle' font-size='12' fill='#555'>{escape(line)}</text>")


def across(a, b, text="", both=False):
    (x1, y1), (x2, y2) = right(a), left(b)
    start = " marker-start='url(#a)'" if both else ""
    add(f"<path d='M{x1},{y1:.1f} H{x2 - 1}' stroke='#444' stroke-width='1.5' fill='none' marker-end='url(#a)'{start}/>")
    if text:
        n = text.count("\n")
        label((x1 + x2) / 2, y1 - 7 - n * 14, text)


across("am", "receiver", "fires")
across("receiver", "service", "starts")
across("ring", "ringing","opens it,\nreports", both=True)
across("banner", "ring", "tap")
across("launcher", "main")
across("main", "scheduler", "Set alarm,\nTest")
across("boot", "bootrx")
across("service", "log", "logs every\nstep")
across("scheduler", "settings", "saves")
across("log", "issues", "Report an\nissue")
across("settings", "backup", "backed up")
across("downloads", "youtube", "downloads")
across("updater", "releases", "checks\nweekly")

# AlarmService down to Ringing
sx, sy, sw, sh = box["service"]
_, ry, _, _ = box["ringing"]
add(f"<path d='M{sx + sw / 2},{sy + sh:.1f} V{ry - 1:.1f}' stroke='#444' stroke-width='1.5' fill='none' marker-end='url(#a)'/>")

# BootReceiver across, then up into AlarmScheduler
x1, y1 = right("bootrx")
kx, ky, kw, kh = box["scheduler"]
add(f"<path d='M{x1},{y1:.1f} H{kx + kw / 2} V{ky + kh + 1:.1f}' stroke='#444' stroke-width='1.5' fill='none' marker-end='url(#a)'/>")
label((x1 + kx) / 2, y1 - 7, "sets again")

add("</g></svg>")
open(OUT, "w", encoding="utf-8", newline="\n").write("\n".join(out) + "\n")
print(f"{width:.0f} x {total_h:.0f}")
