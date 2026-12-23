#!/usr/bin/env python3
"""Makes full-size photos for the test on an emulator, from public domain pictures.

NASA's portrait of Eileen Collins, a cup of coffee and a cat ship with scikit-image; the first is in
the public domain, the others are CC0. They are enlarged to what a phone's camera delivers.
Usage: make-photos.py FOLDER
"""
import os
import sys

import numpy as np
from PIL import Image
from skimage import data


def save(array, path, size, seconds, iso, turn=0, taken="2026:10:03 12:34:56", place=None):
    im = Image.fromarray(array).convert("RGB")
    w, h = size
    k = max(w / im.width, h / im.height)
    im = im.resize((round(im.width * k), round(im.height * k)), Image.LANCZOS)
    x, y = (im.width - w) // 2, (im.height - h) // 3
    im = im.crop((x, y, x + w, y + h))
    exif = Image.Exif()
    exif[0x010F] = "Test"
    exif[0x0110] = "Test camera"
    details = exif.get_ifd(0x8769)
    details[0x9003] = taken
    details[0x829A] = seconds
    details[0x8827] = iso
    details[0x829D] = 1.8
    if place:
        gps = exif.get_ifd(0x8825)
        for i, (v, plus, minus) in enumerate(((place[0], "N", "S"), (place[1], "E", "W"))):
            gps[1 + 2 * i] = plus if v > 0 else minus
            v = abs(v)
            gps[2 + 2 * i] = (int(v), int(v * 60) % 60, round(v * 3600 % 60, 2))
    if turn:
        # Stored on its side with a note to turn it, as phones do.
        im = im.rotate(90, expand=True)
        exif[0x0112] = 6
    im.save(path, quality=95, exif=exif)
    print(path, im.size)


folder = sys.argv[1]
os.makedirs(folder, exist_ok=True)
portrait = data.astronaut()
save(portrait, folder + "/portrait.jpg", (3072, 4096), 1 / 120, 100, turn=1)
# The same in the shade: 1.6 stops darker.
dark = (255 * (((portrait / 255.0) ** 2.2) / 3) ** (1 / 2.2)).astype(np.uint8)
save(dark, folder + "/shade.jpg", (3072, 4096), 1 / 50, 400)
save(data.coffee(), folder + "/coffee.jpg", (4096, 3072), 1 / 30, 800, place=(55.9486, -3.1999))
save(data.chelsea(), folder + "/cat.jpg", (4096, 3072), 1 / 60, 200, taken="2025:07:04 09:00:00")
