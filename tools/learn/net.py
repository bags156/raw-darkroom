"""Looks at what the eye saw and at the light, area by area, and says how to edit."""

import torch, torch.nn as nn, torch.nn.functional as F
import edit as ex

QS = torch.tensor([0.02, 0.1, 0.25, 0.5, 0.75, 0.9, 0.98])


def stats(lab, A, sk):
    """lab B,3,64,64; A B,5,64,64; sk B,64,64 -> B x 69"""
    B = lab.shape[0]
    v = lab.flatten(2)
    L, a, b = v[:, 0], v[:, 1], v[:, 2]
    c = torch.sqrt(a * a + b * b + 1e-3)
    sk = sk.detach()
    o = [
        torch.quantile(L, QS, 1).T / 50 - 1,
        c.mean(1, keepdim=True) / 15 - 1,
        torch.quantile(c, 0.9, 1).unsqueeze(1) / 30 - 1,
    ]
    grey = (c < 14).float()
    for lo, hi in ((3, 33), (33, 66), (66, 98)):
        w = grey * ((L >= lo) & (L < hi)).float()
        s = w.sum(1) + 20
        o += [((a * w).sum(1) / s / 4)[:, None], ((b * w).sum(1) / s / 6)[:, None]]
    W = torch.cat([A, sk[:, None]], 1).flatten(2)
    for k in range(6):
        w = W[:, k]
        w = torch.where(w > 0.35, w, torch.zeros_like(w))
        s = w.sum(1, keepdim=True)
        have = (s > (6 if k == 5 else 60)).float()
        i = L.argsort(1)
        cw = w.gather(1, i).cumsum(1) / (s + 1e-6)
        Ls = L.gather(1, i)
        q = [
            Ls.gather(1, (cw < t).sum(1, keepdim=True).clamp(max=L.shape[1] - 1)) / 50 - 1
            for t in (0.1, 0.5, 0.9)
        ]
        m = lambda z: (z * w).sum(1, keepdim=True) / (s + 1e-6)
        dt = torch.sqrt(m((L - m(L)) ** 2) + 1e-3) / 15 - 1
        o += (
            [have, torch.sqrt(s / 4096 + 1e-5)]
            + [have * z for z in q]
            + [have * m(a) / 12, have * m(b) / 15, have * (m(c) / 15 - 1), have * dt]
        )
    return torch.cat(o, 1)


NS = 7 + 2 + 6 + 6 * 9


class Net(nn.Module):
    def __init__(s, h=384, drop=0.15):
        super().__init__()
        s.eye = nn.Sequential(nn.Linear(512, 128), nn.GELU())
        s.light = nn.Sequential(nn.Linear(NS, 192), nn.GELU())
        s.body = nn.Sequential(
            nn.Dropout(drop),
            nn.Linear(320, h),
            nn.GELU(),
            nn.Dropout(drop),
            nn.Linear(h, h),
            nn.GELU(),
            nn.Dropout(drop),
        )
        s.out = nn.Linear(h, ex.NP)
        nn.init.zeros_(s.out.weight)
        nn.init.zeros_(s.out.bias)
        s.res = nn.Linear(NS, h)

    def forward(s, e, st):
        z = torch.cat([s.eye(e * 8), s.light(st)], 1)
        return s.out(s.body(z) + s.res(st))
