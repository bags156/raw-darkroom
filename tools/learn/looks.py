"""looks.py PREPARED.npz [PREPARED2.npz ...] photos.tsv000 OUT.npz: finds the looks in a library of finished photos.

Describes how each photo is toned, takes away what its content explains, sorts what is left into looks, and notes for 400
kinds of scene how often each look was chosen and what it does there. Prints the looks, to be named by eye.
"""

import csv, sys, cv2, numpy as np

SHARES = np.array([0.01, 0.05, 0.15, 0.3, 0.5, 0.7, 0.85, 0.95, 0.99])
HUES = np.array([25, 60, 100, 145, 245, 320.0])  # red, orange, yellow, green, blue, purple
LOOKS, SCENES, CONTENT = 24, 400, 64


def lab(y):
    x = y.astype(np.float32) / 255
    return cv2.cvtColor(x.reshape(-1, 1, 3), cv2.COLOR_RGB2LAB).reshape(x.shape)


def belongs(h):
    """How much a hue belongs to each family: all at its centre, nothing at its neighbours'."""
    c = np.append(HUES, HUES[0] + 360)
    h = np.mod(h - HUES[0], 360) + HUES[0]
    out = []
    for i in range(6):
        lo = c[i - 1] if i else c[5] - 360
        d = np.where(h - c[i] > 180, h - 360 - c[i], h - c[i])
        out.append(np.clip(np.where(d < 0, 1 + d / (c[i] - lo), 1 - d / (c[i + 1] - c[i])), 0, 1))
    return np.stack(out, -1)


def describe(l):
    """Lab photos, n x 64 x 64 x 3: light at SHARES, tint of three zones, log chroma and hue of the families."""
    n = len(l)
    L, a, b = (l[..., i].reshape(n, -1) for i in range(3))
    C = np.hypot(a, b)
    H = np.degrees(np.arctan2(b, a))
    tone = np.quantile(L, SHARES, axis=1).T
    tint, tint_there = [], []
    for lo, hi in ((-1, 35), (35, 65), (65, 101)):
        w = np.clip((20 - C) / 8, 0, 1) * ((L > lo) & (L <= hi))
        s = w.sum(1)
        tint.append(np.stack([(w * a).sum(1), (w * b).sum(1)], -1) / (s + 40)[:, None])
        tint_there.append(s / L.shape[1])
    f = belongs(H) * np.clip((C - 6) / 8, 0, 1)[..., None]
    s = f.sum(1)
    off = (H[..., None] - HUES + 180) % 360 - 180
    chroma = (f * np.log(np.maximum(C, 1))[..., None]).sum(1) / (s + 1e-6)
    hue = (f * off).sum(1) / (s + 1e-6)
    return tone, np.stack(tint, 1), np.stack(tint_there, 1), chroma, hue, s / L.shape[1], C.mean(1)


*prepared, listing, out = sys.argv[1:]
D = [np.load(p) for p in prepared]
whole = lambda k: np.concatenate([d[k] for d in D])
ids, photos = whole('ids'), whole('y')
eye = whole('ey').astype(np.float32)
eye /= np.linalg.norm(eye, axis=1, keepdims=True)
area = whole('m').reshape(len(ids), 5, -1).mean(2) / 255
csv.field_size_limit(10**9)
loads = {
    r['photo_id']: float(r['stats_downloads'] or 0)
    for r in csv.DictReader(open(listing, encoding='utf-8'), delimiter='\t')
}
popular = np.log1p([loads[i] for i in ids])
parts = [describe(lab(photos[i : i + 1000])) for i in range(0, len(ids), 1000)]
tone, tint, tint_there, chroma, hue, there, colour = (np.concatenate(x) for x in zip(*parts))
n = len(ids)
grey = colour < 2.5
ok = ~grey & (tone[:, 7] - tone[:, 1] > 18)  # nearly blank pictures say nothing about toning

# What the content explains, and what is left.
mean = eye[ok].mean(0)
axes = np.linalg.svd((eye[ok] - mean)[::3], full_matrices=False)[2][:CONTENT]
content = (eye - mean) @ axes.T
content = content / content[ok].std(0)
A = np.concatenate([np.ones((n, 1)), content, (area - area.mean(0)) / 0.2], 1)


def rest(y, w):
    X = A[ok] * w[ok][:, None]
    return y - A @ np.linalg.solve(X.T @ A[ok] + 30 * np.eye(A.shape[1]), X.T @ y[ok])


style = [rest(tone, np.ones(n))]
for z in range(3):
    w = np.minimum(tint_there[:, z] / 0.05, 1)
    style.append(rest(tint[:, z], w + 1e-3) * w[:, None])
for v in (chroma, hue):
    w = np.minimum(there / 0.02, 1)
    style.append(np.stack([rest(v[:, h : h + 1], w[:, h] + 1e-3)[:, 0] * w[:, h] for h in range(6)], 1))
style = np.concatenate(style, 1).astype(np.float32)

# Looks: photos with a similar style. Each group of numbers counts about the same.
scale = np.concatenate(
    [
        np.full(9, 1.3 / 3 / 11),
        1.1 / 6**0.5 / np.array([2.2, 3.5] * 3),
        np.full(6, 1.7 / 6**0.5 / 0.35),
        np.full(6, 1 / 6**0.5 / 14),
    ]
)
X = np.clip(style[ok] * scale, -1.1, 1.1)
w = popular[ok] / popular[ok].mean()
rng = np.random.default_rng(4)
C = X[rng.choice(len(X), LOOKS, False, p=w / w.sum())]
for _ in range(60):
    j = ((X[:, None] - C[None]) ** 2).sum(-1).argmin(1)
    C = np.stack(
        [
            np.average(X[j == k], weights=w[j == k], axis=0) if (j == k).sum() > 5 else X[rng.integers(len(X))]
            for k in range(LOOKS)
        ]
    )
look = np.full(n, -1)
look[ok] = j
does = np.stack([style[look == k].mean(0) for k in range(LOOKS)])
for k in range(LOOKS):
    v = does[k]
    print('%2d %5d photos | light' % (k, (look == k).sum()), v[[1, 3, 4, 5, 7]].round(), end=' ')
    print('| tint', v[9:15].round(1), '| chroma x', np.exp(v[15:21]).round(2))

# Kinds of scene, by what the eye sees.
rng = np.random.default_rng(2)
S = eye[rng.choice(n, SCENES, False)]
for _ in range(40):
    j = np.concatenate([(eye[i : i + 4000] @ S.T).argmax(1) for i in range(0, n, 4000)])
    S = np.stack([eye[j == s].mean(0) if (j == s).sum() > 4 else eye[rng.integers(n)] for s in range(SCENES)])
    S /= np.linalg.norm(S, axis=1, keepdims=True)
share = np.zeros((SCENES, LOOKS + 1), np.float32)  # the last is black and white
there_does = np.zeros((SCENES, LOOKS, style.shape[1]), np.float32)
for s in range(SCENES):
    m = j == s
    for k in range(LOOKS):
        x = m & (look == k)
        share[s, k] = popular[x].sum() / popular[m].sum()
        # Nothing that comes from fewer than five photos is written down.
        there_does[s, k] = (style[x].sum(0) + 10 * does[k]) / (x.sum() + 10) if x.sum() >= 5 else does[k]
    share[s, LOOKS] = popular[m & grey].sum() / popular[m].sum()
np.savez(out, scenes=S, photos=np.bincount(j, minlength=SCENES), share=share, does=there_does, everywhere=does)
print('scenes of', np.bincount(j, minlength=SCENES).min(), 'to', np.bincount(j, minlength=SCENES).max(), 'photos')
