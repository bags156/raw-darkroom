"""Checks photos fetched from the emulator, and prints small copies into the log as base64."""
import base64
import glob
import io
import os
import sys

from PIL import Image, ImageStat

folder = sys.argv[1]
bad = 0
photos = sorted(glob.glob(os.path.join(folder, "*.jpg")))
if not photos:
    print("FAIL: no photos to check")
    bad = 1
for path in photos:
    data = open(path, "rb").read()
    im = Image.open(io.BytesIO(data))
    im.load()
    stat = ImageStat.Stat(im.convert("RGB"))
    exif = im.getexif()
    detail = exif.get_ifd(0x8769)
    print(os.path.basename(path), im.size, len(data) // 1024, "KB",
          "mean", [round(m) for m in stat.mean], "spread", [round(s) for s in stat.stddev],
          "model", exif.get(0x110), "taken", detail.get(0x9003), "iso", detail.get(0x8827),
          "exposure", detail.get(0x829A), "gain map", b"hdrgm" in data)
    if max(stat.stddev) < 4:
        print("FAIL: the photo is blank")
        bad = 1
    if im.size[1] <= im.size[0]:
        print("FAIL: the photo is not upright (the phone was held upright)")
        bad = 1
    if not detail.get(0x9003):
        print("FAIL: no capture time")
        bad = 1
for path in photos + sorted(glob.glob(os.path.join(folder, "*.png"))):
    try:
        im = Image.open(path).convert("RGB")
    except OSError as e:
        print("unreadable", path, e)
        continue
    im.thumbnail((560, 560))
    out = io.BytesIO()
    im.save(out, "JPEG", quality=80)
    print("IMAGE " + os.path.basename(path) + " " + base64.b64encode(out.getvalue()).decode())
sys.exit(bad)
