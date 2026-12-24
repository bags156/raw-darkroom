#!/usr/bin/env python3
"""Makes the kinds of picture files that turn up on a phone besides ordinary photos.

From the same public domain pictures as make-photos.py. Usage: make-odd-photos.py FOLDER
"""
import io
import os
import sys

import numpy as np
import pillow_heif
from PIL import Image, ImageDraw
from skimage import data

pillow_heif.register_heif_opener()
folder = sys.argv[1]
os.makedirs(folder, exist_ok=True)


def scene(array, w, h):
    im = Image.fromarray(array).convert("RGB")
    k = max(w / im.width, h / im.height)
    im = im.resize((round(im.width * k) + 1, round(im.height * k) + 1), Image.BICUBIC)
    x, y = (im.width - w) // 2, (im.height - h) // 3
    return im.crop((x, y, x + w, y + h))


def save(im, name, **how):
    im.save(f"{folder}/{name}", **how)
    print(name, im.size, im.mode, os.path.getsize(f"{folder}/{name}"))


cat, coffee, woman, rocket = data.chelsea(), data.coffee(), data.astronaut(), data.rocket()
save(scene(woman, 3072, 4096), "heic.heic", quality=85)
save(scene(cat, 2048, 1536), "avif.avif", quality=80)
save(scene(coffee, 1600, 1200), "webp.webp", quality=90)
save(scene(cat, 640, 480).convert("P", palette=Image.ADAPTIVE), "gif.gif")
save(scene(woman, 1080, 1440).convert("L"), "gray.jpg", quality=92)
save(scene(coffee, 2000, 1500).convert("CMYK"), "print.jpg", quality=92)
save(scene(rocket, 2400, 1600), "progressive.jpg", quality=90, progressive=True)
save(scene(coffee, 8160, 6120), "large50.jpg", quality=92)
save(scene(np.concatenate([rocket[:, :, :3], rocket[:, ::-1, :3]], 1), 12000, 3000), "panorama.jpg", quality=90)
save(scene(cat, 60, 40), "tiny.jpg", quality=95)
save(scene(coffee, 1600, 1200), "Caf\u00e9 am See (1).jpg", quality=92)

# Without a background.
logo = scene(cat, 900, 900).convert("RGBA")
mask = Image.new("L", logo.size, 0)
ImageDraw.Draw(mask).ellipse((100, 100, 800, 800), fill=255)
logo.putalpha(mask)
save(logo, "clear.png")

# All the ways a camera can be held, and mirrored as some front cameras do.
back = {2: Image.FLIP_LEFT_RIGHT, 3: Image.ROTATE_180, 4: Image.FLIP_TOP_BOTTOM, 5: Image.TRANSPOSE,
        6: Image.ROTATE_90, 7: Image.TRANSVERSE, 8: Image.ROTATE_270}
for turn in (3, 5, 7, 8):
    exif = Image.Exif()
    exif[0x0112] = turn
    save(scene(woman, 1200, 1600).transpose(back[turn]), f"turn{turn}.jpg", quality=92, exif=exif)

# A motion photo: a short film hangs on behind the picture.
b = io.BytesIO()
scene(cat, 2000, 1500).save(b, "JPEG", quality=92)
with open(f"{folder}/motion.jpg", "wb") as f:
    f.write(b.getvalue() + b"\0\0\0\x18ftypmp42\0\0\0\0mp42isom" + bytes(200000))
# Cut short, as after a broken download.
with open(f"{folder}/cut.jpg", "wb") as f:
    f.write(b.getvalue()[: int(len(b.getvalue()) * 0.6)])
# Not a picture at all.
with open(f"{folder}/broken.jpg", "wb") as f:
    f.write(np.random.default_rng(1).integers(0, 256, 50000, dtype=np.uint8).tobytes())
