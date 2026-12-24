#!/usr/bin/env python3
"""Checks the copies that tools/app-test.sh made, and prints small versions of them to the log."""
import base64
import glob
import io
import os
import sys

import numpy as np
from PIL import Image, ImageOps

folder = sys.argv[1]
bad = 0


def fail(message):
    global bad
    bad = 1
    print("FAIL:", message)


def load(path):
    im = Image.open(path)
    return im, ImageOps.exif_transpose(im).convert("RGB")


def middle(im):
    return float(np.median(np.asarray(im.convert("L").resize((400, 400)))))


for name in ("portrait", "shade", "coffee", "cat"):
    after = f"{folder}/{name}-after.jpg"
    if not os.path.exists(after):
        fail(f"{name}: no copy")
        continue
    raw_b, b = load(f"{folder}/{name}-before.jpg")
    raw_a, a = load(after)
    if a.size != b.size:
        fail(f"{name}: {b.size} became {a.size}")
        continue
    details = raw_a.getexif()
    if details.get(0x0110) != "Test camera" or details.get(0x0112, 1) != 1:
        fail(f"{name}: details lost, or turned twice")
    x = np.asarray(b.resize((300, 300))).astype(float)
    y = np.asarray(a.resize((300, 300))).astype(float)
    same = np.corrcoef(x.ravel(), y.ravel())[0, 1]
    change = np.abs(x - y).mean()
    print(f"{name}: {a.size}, middle {middle(b):.0f} -> {middle(a):.0f}, change {change:.1f}, likeness {same:.3f}")
    if same < 0.85:
        fail(f"{name}: does not look like the original")
    if change < 4:
        fail(f"{name}: nothing was done")
# Her face keeps its shape and its healthy colour.
if os.path.exists(f"{folder}/portrait-after.jpg"):
    from skimage.color import rgb2lab

    tones = []
    for part in ("before", "after"):
        raw, im = load(f"{folder}/portrait-{part}.jpg")
        w, h = im.size
        face = im.crop((int(0.39 * w), int(0.32 * h), int(0.45 * w), int(0.34 * h))).resize((40, 20))
        tones.append(rgb2lab(np.asarray(face) / 255.0).mean((0, 1)))
    print("face: light %.0f -> %.0f, red %.1f -> %.1f" % (tones[0][0], tones[1][0], tones[0][1], tones[1][1]))
    if tones[1][0] > tones[0][0] + 5 or tones[1][0] < tones[0][0] - 5 or tones[1][1] < 0.93 * tones[0][1]:
        fail("portrait: the face changed too much")
# The RAW file: turned upright, developed and saved.
if os.path.exists(f"{folder}/rocket-after.jpg"):
    from skimage import data

    raw, im = load(f"{folder}/rocket-after.jpg")
    x = np.asarray(Image.fromarray(data.rocket()).resize((300, 200)).convert("L")).astype(float)
    y = np.asarray(im.resize((300, 200)).convert("L")).astype(float)
    same = np.corrcoef(x.ravel(), y.ravel())[0, 1]
    print(f"rocket: {im.size}, middle {np.median(x):.0f} -> {np.median(y):.0f}, likeness {same:.3f}")
    if im.size != (4000, 2668) or same < 0.8:
        fail("rocket: the RAW photo came out wrong")
    if np.median(y) < 0.7 * np.median(x):
        fail("rocket: the RAW photo stayed dark")
else:
    fail("rocket: no copy of the RAW photo")
for path in sorted(glob.glob(folder + "/*.jpg") + glob.glob(folder + "/*.png")):
    im = Image.open(path)
    im = ImageOps.exif_transpose(im).convert("RGB")
    im.thumbnail((900, 900) if "screen" in path else (640, 640))
    out = io.BytesIO()
    im.save(out, "JPEG", quality=82)
    print("IMAGE " + os.path.basename(path) + " " + base64.b64encode(out.getvalue()).decode())
sys.exit(bad)
