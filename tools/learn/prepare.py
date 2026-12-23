"""prepare.py CHECKPOINT PHOTOS OUT.npz: spoils finished photos the way phones do, and notes what the eye sees in them.

Every photo is kept only as a 64x64 copy, with a fingerprint and maps of what is where. To use more cores, run it on parts of
the photos and give train.py all the files.
"""

import sys, glob, os, zlib, numpy as np, cv2, torch, torch.nn.functional as F, time
import eye as see, edit as ex

torch.set_num_threads(1)
cv2.setNumThreads(1)
checkpoint, photos, out = sys.argv[1:4]
FL = sorted(glob.glob(photos + '/*.jpg'))
rng = np.random.default_rng(zlib.crc32(out.encode()))
eye = see.Eye(checkpoint)


def spoil(n):
    g = lambda m, s, k=1: rng.normal(m, s, (n, k))
    q = np.zeros((n, ex.NP))
    s = rng.uniform(0, 1.25, (n, 1))
    flat = g(0.45, 0.8)
    expo = g(0.1, 0.7)
    hdr = g(0.35, 0.6)
    q[:, :5] = (
        flat * np.array([0.8, 0.7, 0.1, -0.6, -0.8])
        + expo * np.array([0.4, 0.8, 1, 0.9, 0.4])
        + hdr * np.array([0, 0.2, 0.8, 0.7, 0])
        + g(0, 0.2, 5)
    )
    on = lambda: (rng.random((n, 1)) < 0.75)
    for i, (l, c, h) in enumerate(
        [
            (0.45, -0.35, -0.35),
            (-0.4, -0.05, -0.05),
            (-0.05, -0.15, -0.1),
            (0.05, -0.15, -0.15),
            (-0.05, -0.15, -0.05),
        ]
    ):
        k = 5 + 4 * i
        q[:, k : k + 1] = g(l, 0.65) * on()
        q[:, k + 1 : k + 2] = g(c, 0.6) * on()
        q[:, k + 2 : k + 3] = g(h, 0.6) * on()
        q[:, k + 3 : k + 4] = g(0, 0.6) * on()
    q[:, 25:26] = g(-0.4, 0.65) * on()
    q[:, 26:27] = g(-0.1, 0.6) * on()
    q[:, 27:33] = (g(0, 0.45, 6) + np.tile(g(0, 0.4, 2), 3)) * on()
    q[:, 33:34] = g(-0.1, 0.6) * on()
    return torch.from_numpy((q * s).astype(np.float32))


def fine(m, im, size):
    g = cv2.resize(im, (size, size), interpolation=cv2.INTER_AREA).astype(np.float32) / 255
    o = np.stack(
        [
            cv2.ximgproc.guidedFilter(
                g,
                cv2.resize(c, (size, size), interpolation=cv2.INTER_CUBIC),
                max(2, size // 16),
                2e-3,
            )
            for c in m
        ]
    )
    o = np.clip(o, 0, 1)
    return o / np.maximum(o.sum(0), 1e-4)


ids = []
Y64 = []
X64 = []
M = []
E = []
EY = []
Qs = []
t = time.time()
for i in range(0, len(FL), 32):
    ims = []
    nm = []
    for f in FL[i : i + 32]:
        im = cv2.imread(f)
        if im is None or min(im.shape[:2]) < 64:
            continue
        ims.append(cv2.resize(im, (224, 224), interpolation=cv2.INTER_AREA)[..., ::-1].copy())
        nm.append(os.path.basename(f)[:-4])
    if not ims:
        continue
    y = torch.from_numpy(np.stack(ims)).permute(0, 3, 1, 2).float() / 255
    fy, my = eye.both(F.interpolate(y, (112, 112), mode='area'))
    q = spoil(len(ims))
    my = np.stack([fine(m, im, 112) for m, im in zip(my, ims)])
    with torch.no_grad():
        yl = ex.rgb2lab(F.interpolate(y, (112, 112), mode='area'))
        A = ex.areas(torch.from_numpy(my).float())
        xl = ex.apply(yl, A, ex.skin(yl) * A[:, 1], q)
        # the change, put on the full 224 pixels
        d = F.interpolate(xl - yl, (224, 224), mode='bilinear', align_corners=False)
        x = ex.lab2rgb(ex.rgb2lab(y) + d).clamp(0, 1)
    fx, mx = eye.both(x)
    xs = (x.permute(0, 2, 3, 1).numpy() * 255 + 0.5).astype(np.uint8)
    mx = np.stack([fine(m, im, 64) for m, im in zip(mx, xs)])
    r = lambda a: np.stack([cv2.resize(k, (64, 64), interpolation=cv2.INTER_AREA) for k in a])
    X64.append(r(xs))
    Y64.append(r(np.stack(ims)))
    M.append((ex.areas(torch.from_numpy(mx).float()).numpy() * 255 + 0.5).astype(np.uint8))
    E.append(fx.astype(np.float16))
    EY.append(fy.astype(np.float16))
    Qs.append(q.numpy())
    ids += nm
    if i % 1600 == 0:
        print(len(ids), '%.0f s' % (time.time() - t), flush=True)
np.savez(
    out,
    ids=np.array(ids),
    y=np.concatenate(Y64),
    x=np.concatenate(X64),
    m=np.concatenate(M),
    e=np.concatenate(E),
    ey=np.concatenate(EY),
    q=np.concatenate(Qs),
)
print('done', len(ids), '%.0f s' % (time.time() - t))
