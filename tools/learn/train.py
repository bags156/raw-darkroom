"""train.py ROUNDS OUT.pt photos.tsv000 PREPARED.npz...: learns to undo damage, with fresh damage in every round."""

import sys, numpy as np, torch, torch.nn.functional as F, time, csv, zlib
import edit as ex, net

torch.set_num_threads(2)
torch.manual_seed(1)
csv.field_size_limit(1 << 30)
EP = int(sys.argv[1])
out = sys.argv[2]
D = [np.load(f) for f in sys.argv[4:]]
g = lambda k: np.concatenate([d[k] for d in D])
ids = g('ids')
R = {r['photo_id']: r for r in csv.DictReader(open(sys.argv[3], encoding='utf-8'), delimiter='\t')}
yr = np.array([int(R[i]['photo_submitted_at'][:4]) for i in ids])
dl = np.array([float(R[i]['stats_downloads'] or 0) for i in ids])
pop = np.zeros(len(ids))
for y in np.unique(yr):
    k = yr == y
    pop[k] = (np.argsort(np.argsort(dl[k])) + 0.5) / k.sum()
Y = []
y8 = g('y')
m8 = torch.from_numpy(g('m'))
for i in range(0, len(ids), 512):
    l = ex.rgb2lab(torch.from_numpy(y8[i : i + 512]).permute(0, 3, 1, 2).float() / 255)
    Y.append(l.half())
Y = torch.cat(Y)
E = torch.from_numpy(g('e').astype(np.float32))
del D, y8
ch = torch.hypot(Y[:, 1].float(), Y[:, 2].float()).mean((1, 2))
mid = Y[:, 0].float().flatten(1).median(1)[0]
ok = ((ch > 4) & (mid > 14) & (mid < 93)).numpy()
w = torch.from_numpy(((0.15 + pop**1.5) * ok).astype(np.float32))
# people are what most photos are about, and the library has few
ppl = (m8[:, 1].float().mean((1, 2)) / 255 > 0.08).numpy()
w = w * torch.from_numpy(np.where(ppl, 2.2, 1.0).astype(np.float32))
val = np.array([zlib.crc32(i.encode()) % 20 == 0 for i in ids])
tr = torch.from_numpy(np.where(~val & ok)[0])
va = torch.from_numpy(np.where(val & ok)[0])
print(len(tr), len(va), 'with people', int((ppl & ok).sum()), flush=True)


def spoil(n):
    N = torch.randn
    q = torch.zeros(n, ex.NP)
    s = 0.15 + 1.25 * torch.rand(n, 1) ** 1.0
    gg = lambda m, sd, k=1: m + sd * N(n, k)
    on = lambda p=0.8: (torch.rand(n, 1) < p).float()
    T = torch.tensor
    q[:, :5] = (
        gg(0.6, 0.7) * T([0.9, 0.8, 0.1, -0.6, -0.8])
        + gg(0.05, 0.6) * T([0.4, 0.8, 1, 0.9, 0.4])
        + gg(0.4, 0.6) * T([0, 0.2, 0.8, 0.7, 0])
        + gg(0, 0.15, 5)
    )
    for i, (l, c, h) in enumerate(
        [
            (0.7, -0.45, -0.5),
            (-0.6, -0.05, -0.05),
            (-0.1, -0.2, -0.2),
            (0.05, -0.2, -0.25),
            (-0.05, -0.2, -0.1),
        ]
    ):
        k = 5 + 4 * i
        q[:, k : k + 1] = gg(l, 0.6) * on()
        q[:, k + 1 : k + 2] = gg(c, 0.5) * on()
        q[:, k + 2 : k + 3] = gg(h, 0.55) * on()
        q[:, k + 3 : k + 4] = gg(0, 0.5) * on(0.6)
    q[:, 25:26] = gg(-0.55, 0.55) * on()
    q[:, 26:27] = gg(-0.15, 0.5) * on(0.6)
    q[:, 27:33] = (gg(0, 0.3, 6) + gg(0, 0.45, 2).repeat(1, 3)) * on(0.7)
    q[:, 33:34] = gg(-0.2, 0.55) * on()
    return q * s


def hdr(l, n):
    """What a phone's HDR does: squeezes large differences in light, keeps small ones."""
    b = ex.blur(l[:, :1], 4.0)
    k = 0.35 * torch.rand(n, 1, 1, 1) * (torch.rand(n, 1, 1, 1) < 0.6)
    m = b.mean((2, 3), keepdim=True)
    return torch.cat([(l[:, :1] - k * (b - m)).clamp(0, 100), l[:, 1:]], 1)


def make(i, fixed=None):
    if fixed is not None:
        torch.manual_seed(fixed)
    y = Y[i].float()
    a = m8[i].float() / 255
    n = len(i)
    with torch.no_grad():
        x = ex.apply(hdr(y, n), a, ex.skin(y) * a[:, 1], spoil(n))
        x = ex.rgb2lab(((ex.lab2rgb(x).clamp(0, 1) * 255).round() / 255))
        k = ex.skin(x) * a[:, 1]
        st = net.stats(x, a, k)
    return x, y, a, k, st


WL = torch.tensor([1.0, 1.35, 1.35]).view(1, 3, 1, 1)


def err(o, y, k):
    d = (o - y) * WL
    c = F.avg_pool2d(d, 8)
    return (
        (torch.sqrt((d**2).sum(1) + 1) * (1 + 5 * k)).mean((1, 2))
        - 1
        + 0.5 * (torch.sqrt((c**2).sum(1) + 1).mean((1, 2)) - 1)
    )


M = net.Net(512, 0.05)
BS = 96
steps = EP * (len(tr) // BS)
om = torch.optim.AdamW(M.parameters(), lr=5e-4, weight_decay=0.01, betas=(0.8, 0.99))
sm = torch.optim.lr_scheduler.OneCycleLR(om, 1.5e-3, total_steps=steps, pct_start=0.12)
t = time.time()
bad = 0
for ep in range(EP):
    M.train()
    p = tr[torch.multinomial(w[tr], len(tr), replacement=True)]
    T = 0
    ns = len(p) // BS
    for j in range(ns):
        i = p[j * BS : (j + 1) * BS]
        x, y, a, k, st = make(i)
        e = E[i]
        q = M(e, st)
        o = ex.apply(x, a, k, q)
        l = err(o, y, k).mean() + 0.01 * (q**2).mean()
        om.zero_grad()
        l.backward()
        gn = torch.nn.utils.clip_grad_norm_(M.parameters(), 1.0)
        if not torch.isfinite(gn):
            bad = bad + 1
            assert bad < 20, 'too many broken steps'
            continue
        om.step()
        sm.step()
        T += l.item()
    M.eval()
    A = []
    B = []
    Q = []
    with torch.no_grad():
        for n_, j in enumerate(range(0, len(va), 256)):
            i = va[j : j + 256]
            x, y, a, k, st = make(i, 1000 + n_)
            q = M(E[i], st)
            A.append(err(ex.apply(x, a, k, q), y, k))
            B.append(err(x, y, k))
            Q.append(q)
    torch.manual_seed(ep * 7 + 3)
    A = torch.cat(A)
    B = torch.cat(B)
    Q = torch.cat(Q)
    print(
        'round %d learning %.3f | off by %.2f, after %.2f, better in %.0f%% | edits %.2f, vary %.2f, usual %.2f | %.0f s'
        % (
            ep + 1,
            T / ns,
            B.mean(),
            A.mean(),
            100 * (A < B).float().mean(),
            Q.abs().mean(),
            Q.std(0).mean(),
            Q.mean(0).abs().mean(),
            time.time() - t,
        ),
        flush=True,
    )
    torch.save(M.state_dict(), out)
