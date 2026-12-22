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


def tints(path, exchange=False):
    """How far each cell of a photo leans to red and to blue."""
    small = Image.open(path).convert("RGB").resize((24, 32), Image.BOX)
    if exchange:
        small = Image.merge("RGB", small.split()[::-1])
    data = small.convert("YCbCr").tobytes()
    cells = [data[i:i + 3] for i in range(0, len(data), 3)]
    out = []
    for c in (1, 2):
        values = [(p[c] - 128) / max(20, p[0]) for p in cells]
        middle = sum(values) / len(values)
        out += [v - middle for v in values]
    return out


def alike(a, b):
    size = (sum(x * x for x in a) * sum(y * y for y in b)) ** 0.5
    return sum(x * y for x, y in zip(a, b)) / (size + 1e-9)


# With mistakes made on purpose, colours must still be those of the first photo.
first = os.path.join(folder, "back.jpg")
for path in sorted(glob.glob(os.path.join(folder, "back-fault-*.jpg"))):
    if os.path.exists(first):
        right = alike(tints(first), tints(path))
        wrong = alike(tints(first), tints(path, True))
        print(os.path.basename(path), "colours follow the first photo: %.2f, red and blue exchanged:"
              " %.2f" % (right, wrong))
        if right < 0.5 or right < wrong + 0.25:
            print("FAIL: red and blue have changed places")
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
