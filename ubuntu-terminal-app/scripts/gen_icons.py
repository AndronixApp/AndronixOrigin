#!/usr/bin/env python3
"""Generate launcher icon PNGs (all densities) for the Ubuntu Terminal APK.

A generic terminal-window glyph: Ubuntu aubergine background, orange
window, white ">_" prompt. Original artwork, no Ubuntu trademark.
"""
from PIL import Image, ImageDraw

FG = (233, 84, 32, 255)      # Ubuntu orange
BG = (44, 0, 30, 255)        # Ubuntu deep aubergine
WHITE = (255, 255, 255, 255)

SIZES = {
    "mdpi": 48,
    "hdpi": 72,
    "xhdpi": 96,
    "xxhdpi": 144,
    "xxxhdpi": 192,
}

BASE = 512


def rounded(d, box, r, fill):
    d.rounded_rectangle(box, radius=r, fill=fill)


def render(size):
    img = Image.new("RGBA", (BASE, BASE), BG)
    d = ImageDraw.Draw(img)
    s = BASE  # scale factor

    # terminal window: centered rounded rect
    win = (96, 146, 416, 366)
    rounded(d, win, 28, FG)
    # title bar dots
    for i, cx in enumerate((130, 162, 194)):
        d.ellipse((cx - 10, 168 - 10, cx + 10, 168 + 10), fill=BG)
    # prompt ">"
    d.line((140, 236, 172, 258), fill=WHITE, width=16)
    d.line((172, 258, 140, 280), fill=WHITE, width=16)
    # cursor "_"
    d.line((196, 284, 260, 284), fill=WHITE, width=16)
    # window bottom-right "ubuntu" hint dot
    d.ellipse((370 - 14, 330 - 14, 370 + 14, 330 + 14), fill=WHITE)

    return img.resize((size, size), Image.LANCZOS)


import os

out_root = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "res")
for name, px in SIZES.items():
    d = os.path.join(out_root, f"mipmap-{name}")
    os.makedirs(d, exist_ok=True)
    render(px).save(os.path.join(d, "ic_launcher.png"))
    print(name, px, "ok")
