#!/usr/bin/env python3
# Генерация иконок Ai-2sound без внешних зависимостей (только stdlib).
# Фон: тёмно-синий градиент; символ: звуковая волна + контур листа заметки.
import os
import struct
import zlib

BASE = os.path.expanduser("~/ai2sound/app/src/main/res")
TOP = (30, 48, 84)
BOTTOM = (12, 18, 32)
LIGHT = (232, 240, 255)


def write_png(path, width, height, rows):
    raw = b"".join(b"\x00" + row for row in rows)
    comp = zlib.compress(raw, 9)

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))

    with open(path, "wb") as fh:
        fh.write(b"\x89PNG\r\n\x1a\n")
        fh.write(chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)))
        fh.write(chunk(b"IDAT", comp))
        fh.write(chunk(b"IEND", b""))


def inside_rounded(x, y, x0, y0, x1, y1, r):
    if x < x0 or x > x1 or y < y0 or y > y1:
        return False
    cx = min(max(x, x0 + r), x1 - r)
    cy = min(max(y, y0 + r), y1 - r)
    dx = x - cx
    dy = y - cy
    return dx * dx + dy * dy <= r * r


def make_icon(size, round_=False):
    scale = 4
    s = size * scale
    buf = bytearray(s * s * 4)

    # фон
    for y in range(s):
        t = y / max(1, s - 1)
        r = int(TOP[0] * (1 - t) + BOTTOM[0] * t)
        g = int(TOP[1] * (1 - t) + BOTTOM[1] * t)
        b = int(TOP[2] * (1 - t) + BOTTOM[2] * t)
        for x in range(s):
            if round_:
                dx = x - s / 2
                dy = y - s / 2
                inside = dx * dx + dy * dy <= (s / 2) ** 2
            else:
                inside = inside_rounded(x, y, 0, 0, s - 1, s - 1, int(s * 0.22))
            if inside:
                i = (y * s + x) * 4
                buf[i] = r
                buf[i + 1] = g
                buf[i + 2] = b
                buf[i + 3] = 255

    def put(x, y):
        if 0 <= x < s and 0 <= y < s:
            i = (y * s + x) * 4
            buf[i] = LIGHT[0]
            buf[i + 1] = LIGHT[1]
            buf[i + 2] = LIGHT[2]
            buf[i + 3] = 255

    # звуковая волна
    bars = [0.42, 0.66, 0.86, 0.60, 0.36]
    w = s * 0.062
    gap = s * 0.030
    total = len(bars) * w + (len(bars) - 1) * gap
    bx = s * 0.46 - total / 2
    cy = s * 0.5
    for amp in bars:
        h = s * 0.62 * amp
        x0, x1 = int(bx), int(bx + w)
        y0, y1 = int(cy - h / 2), int(cy + h / 2)
        radius = int(w / 2)
        for yy in range(y0, y1 + 1):
            for xx in range(x0, x1 + 1):
                if inside_rounded(xx, yy, x0, y0, x1, y1, radius):
                    put(xx, yy)
        bx += w + gap

    # контур листа заметки
    lx0, ly0 = int(s * 0.645), int(s * 0.30)
    lx1, ly1 = int(s * 0.845), int(s * 0.70)
    lw = max(2, int(s * 0.022))
    lr = int(s * 0.035)
    for yy in range(ly0, ly1 + 1):
        for xx in range(lx0, lx1 + 1):
            outer = inside_rounded(xx, yy, lx0, ly0, lx1, ly1, lr)
            inner = inside_rounded(xx, yy, lx0 + lw, ly0 + lw, lx1 - lw, ly1 - lw,
                                   max(0, lr - lw))
            if outer and not inner:
                put(xx, yy)
    # загнутый уголок: диагональ среза
    c = int(s * 0.12)
    for k in range(c + 1):
        for t in range(-lw // 2, lw // 2 + 1):
            put(lx1 - c + k + t, ly0 + k)
    # лёгкие строки текста на листе
    for line in range(3):
        yy = ly0 + int(s * 0.10) + line * int(s * 0.07)
        for xx in range(lx0 + int(s * 0.03), lx1 - int(s * 0.03)):
            put(xx, yy)

    # уменьшение в 4 раза (box-фильтр)
    rows = []
    for y in range(size):
        row = bytearray(size * 4)
        for x in range(size):
            r = g = b = a = 0
            for dy in range(scale):
                for dx in range(scale):
                    i = ((y * scale + dy) * s + (x * scale + dx)) * 4
                    r += buf[i]
                    g += buf[i + 1]
                    b += buf[i + 2]
                    a += buf[i + 3]
            n = scale * scale
            j = x * 4
            row[j] = r // n
            row[j + 1] = g // n
            row[j + 2] = b // n
            row[j + 3] = a // n
        rows.append(bytes(row))
    return rows


SIZES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
for dpi, px in SIZES.items():
    folder = os.path.join(BASE, "mipmap-" + dpi)
    os.makedirs(folder, exist_ok=True)
    write_png(os.path.join(folder, "ic_launcher.png"), px, px, make_icon(px, False))
    write_png(os.path.join(folder, "ic_launcher_round.png"), px, px, make_icon(px, True))

os.makedirs(os.path.join(BASE, "mipmap-anydpi-v26"), exist_ok=True)
ADAPTIVE = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_background" />
    <foreground android:drawable="@drawable/ic_launcher_foreground" />
</adaptive-icon>
"""
for name in ("ic_launcher.xml", "ic_launcher_round.xml"):
    with open(os.path.join(BASE, "mipmap-anydpi-v26", name), "w", encoding="utf-8") as fh:
        fh.write(ADAPTIVE)

os.makedirs(os.path.join(BASE, "values"), exist_ok=True)
with open(os.path.join(BASE, "values", "colors.xml"), "w", encoding="utf-8") as fh:
    fh.write('<?xml version="1.0" encoding="utf-8"?>\n<resources>\n'
             '    <color name="ic_launcher_background">#101A2E</color>\n</resources>\n')

os.makedirs(os.path.join(BASE, "drawable"), exist_ok=True)
FOREGROUND = """<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path
        android:fillColor="#E8F0FF"
        android:pathData="M34,47 h5 v14 h-5 z M41.5,42 h5 v24 h-5 z M49,37 h5 v34 h-5 z M56.5,43 h5 v22 h-5 z M64,48 h5 v12 h-5 z" />
    <path
        android:strokeColor="#C8E8F0FF"
        android:strokeWidth="2.2"
        android:fillColor="#00000000"
        android:pathData="M71,38 h10 a3,3 0 0 1 3,3 v9 l-6,6 v8 a2,2 0 0 1 -2,2 h-5 a2,2 0 0 1 -2,-2 v-24 a2,2 0 0 1 2,-2 z" />
</vector>
"""
with open(os.path.join(BASE, "drawable", "ic_launcher_foreground.xml"), "w", encoding="utf-8") as fh:
    fh.write(FOREGROUND)

print("готово:", sorted(os.listdir(os.path.join(BASE, "mipmap-xxxhdpi"))))
