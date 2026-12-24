#!/usr/bin/env python3
"""Makes full-size photos for the test on an emulator, from public domain pictures.

NASA's portrait of Eileen Collins, a cup of coffee, a cat and a rocket ship with scikit-image; the first
is in the public domain, the others are CC0. They are enlarged to what a phone's camera delivers.
Usage: make-photos.py FOLDER
"""
import os
import struct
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


def save_raw(array, path, size, light):
    """The same scene as a phone's sensor would see it: 16-bit numbers behind red, green and blue filters.

    light: how much of it there is; RAW files are often dark. Writes a plain DNG file.
    """
    w, h = size
    im = Image.fromarray(array).convert("RGB")
    k = max(w / im.width, h / im.height)
    im = im.resize((round(im.width * k), round(im.height * k)), Image.LANCZOS)
    # Stored on its side with a note to turn it.
    im = im.crop((0, 0, w, h)).rotate(90, expand=True)
    w, h = im.size
    x = np.asarray(im, dtype=np.float32) / 255
    x = np.where(x <= 0.04045, x / 12.92, ((x + 0.055) / 1.055) ** 2.4) * light
    to_xyz = np.array([[0.4124, 0.3576, 0.1805], [0.2126, 0.7152, 0.0722], [0.0193, 0.1192, 0.9505]])
    camera = np.array([[0.9, -0.25, -0.08], [-0.35, 1.2, 0.15], [-0.05, 0.15, 0.65]])
    seen = np.clip(x @ (camera @ to_xyz).T.astype(np.float32), 0, None)
    white = camera @ to_xyz @ np.ones(3)
    white /= white.max()
    m = np.empty((h, w), np.float32)
    m[0::2, 0::2] = seen[0::2, 0::2, 0]
    m[0::2, 1::2] = seen[0::2, 1::2, 1]
    m[1::2, 0::2] = seen[1::2, 0::2, 1]
    m[1::2, 1::2] = seen[1::2, 1::2, 2]
    raw = np.clip(m * (16383 - 1024) + 1024, 0, 16383).astype("<u2").tobytes()

    byte, text, short, whole, ratio, signed = 1, 2, 3, 4, 5, 10
    tags = [
        (254, whole, [0]), (256, whole, [w]), (257, whole, [h]), (258, short, [16]), (259, short, [1]),
        (262, short, [32803]), (271, text, "Test"), (272, text, "Test camera"), (273, whole, None),
        (274, short, [6]), (277, short, [1]), (278, whole, [h]), (279, whole, [len(raw)]), (284, short, [1]),
        (306, text, "2026:12:20 18:00:00"), (33421, short, [2, 2]), (33422, byte, [0, 1, 1, 2]),
        (50706, byte, [1, 4, 0, 0]), (50707, byte, [1, 1, 0, 0]), (50708, text, "Test camera"),
        (50710, byte, [0, 1, 2]), (50711, short, [1]), (50713, short, [1, 1]), (50714, short, [1024]),
        (50717, whole, [16383]), (50721, signed, [(round(v * 10000), 10000) for v in camera.ravel()]),
        (50728, ratio, [(round(v * 1000000), 1000000) for v in white]), (50778, short, [21]),
    ]
    start = 8 + 2 + 12 * len(tags) + 4
    more = b""
    entries = []
    for number, kind, v in tags:
        count = 1 if v is None else len(v) + (kind == text)
        if v is None:
            data_ = None
        elif kind == text:
            data_ = v.encode() + b"\0"
        elif kind in (ratio, signed):
            data_ = b"".join(struct.pack("<ii" if kind == signed else "<II", *r) for r in v)
        else:
            data_ = struct.pack("<%d%s" % (len(v), {byte: "B", short: "H", whole: "I"}[kind]), *v)
        if data_ is not None and len(data_) > 4:
            more += b"\0" * (len(more) % 2)
            at = start + len(more)
            more += data_
            data_ = struct.pack("<I", at)
        entries.append((number, kind, count, data_))
    pixels = start + len(more)
    pixels += pixels % 2
    out = b"II*\0" + struct.pack("<IH", 8, len(tags))
    for number, kind, count, data_ in entries:
        out += struct.pack("<HHI", number, kind, count)
        out += struct.pack("<I", pixels) if data_ is None else data_.ljust(4, b"\0")
    out = (out + b"\0" * 4 + more).ljust(pixels, b"\0") + raw
    with open(path, "wb") as f:
        f.write(out)
    print(path, (h, w))


folder = sys.argv[1]
os.makedirs(folder, exist_ok=True)
portrait = data.astronaut()
save(portrait, folder + "/portrait.jpg", (3072, 4096), 1 / 120, 100, turn=1)
# The same in the shade: 1.6 stops darker.
dark = (255 * (((portrait / 255.0) ** 2.2) / 3) ** (1 / 2.2)).astype(np.uint8)
save(dark, folder + "/shade.jpg", (3072, 4096), 1 / 50, 400)
save(data.coffee(), folder + "/coffee.jpg", (4096, 3072), 1 / 30, 800, place=(55.9486, -3.1999))
save(data.chelsea(), folder + "/cat.jpg", (4096, 3072), 1 / 60, 200, taken="2025:07:04 09:00:00")
save_raw(data.rocket(), folder + "/rocket.dng", (4000, 2668), 0.3)
