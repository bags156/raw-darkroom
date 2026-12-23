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
    if same < 0.93:
        fail(f"{name}: does not look like the original")
    if change < 1.5:
        fail(f"{name}: nothing was done")
if os.path.exists(f"{folder}/shade-after.jpg"):
    if middle(load(f"{folder}/shade-after.jpg")[1]) < middle(load(f"{folder}/shade-before.jpg")[1]) + 6:
        fail("the photo in the shade should get lighter")

for path in sorted(glob.glob(folder + "/*.jpg") + glob.glob(folder + "/*.png")):
    im = Image.open(path)
    im = ImageOps.exif_transpose(im).convert("RGB")
    im.thumbnail((900, 900) if "screen" in path else (640, 640))
    out = io.BytesIO()
    im.save(out, "JPEG", quality=82)
    print("IMAGE " + os.path.basename(path) + " " + base64.b64encode(out.getvalue()).decode())
sys.exit(bad)
