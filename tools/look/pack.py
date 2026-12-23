"""Packs the pro look's numbers for the app.

python3 tools/look/pack.py <Image-Adaptive-3DLUT>/pretrained_models/sRGB \
    app/src/main/resources/io/github/bags156/rawdarkroom/photo/pro.bin
"""
import sys

import numpy as np

import safeload

source, out = sys.argv[1:]
net = safeload.load(source + '/classifier.pth')
tables = safeload.load(source + '/LUTs.pth')
N = 33


def smooth(t):
    """Irons out small wrinkles between neighbouring nodes, which would show as bands in a sky."""
    d = t
    for axis in (1, 2, 3):
        p = np.concatenate([2 * d.take([0], axis) - d.take([1], axis), d,
                            2 * d.take([-1], axis) - d.take([-2], axis)], axis)
        d = 0.25 * p.take(range(0, N), axis) + 0.5 * p.take(range(1, N + 1), axis) \
            + 0.25 * p.take(range(2, N + 2), axis)
    return d


parts = []
for k, v in net.items():
    parts.append(v.numpy().ravel())
for k in sorted(tables, key=str):
    parts.append(smooth(tables[k]['LUT'].numpy()).transpose(1, 2, 3, 0).ravel())
flat = np.concatenate(parts).astype('>f2')
assert np.isfinite(flat.astype(np.float32)).all()
open(out, 'wb').write(flat.tobytes())
print([(k, tuple(v.shape)) for k, v in net.items()], len(flat), 'numbers')
