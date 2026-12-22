"""Trains the night network on pairs from NightData: python3 train.py train.bin minutes net.pt"""
import copy
import math
import sys
import time

import numpy as np
import torch

from net import Net

C = 448  # Side of a stored picture; each record is noisy then clean, brightness then colours.
REC = C * C * 4 + C * C * 2 + 16
P = 96
BATCH = 16
FLIPS = {"x": [1, 0, 3, 2, 4, 5], "y": [2, 3, 0, 1, 4, 5], "turn": [0, 2, 1, 3, 4, 5]}

data = np.memmap(sys.argv[1], np.uint8, "r")
minutes = float(sys.argv[2])
rng = np.random.default_rng(2)


def cut(j, offset, x, y):
    """A P x P patch of 2x2 cells as 6 planes."""
    at = REC * j + offset
    a = np.frombuffer(data, "<u2", C * C, at).reshape(C, C)
    a = a[2 * y:2 * y + 2 * P, 2 * x:2 * x + 2 * P].astype(np.float32)
    planes = [a[::2, ::2], a[::2, 1::2], a[1::2, ::2], a[1::2, 1::2]]
    for q in range(2):
        c = np.frombuffer(data, "<i2", C * C // 4, at + C * C * 2 + q * C * C // 2)
        planes.append(c.reshape(C // 2, C // 2)[y:y + P, x:x + P].astype(np.float32))
    return np.stack(planes) / 64 / 255


def batch():
    noisy, clean = [], []
    for _ in range(BATCH):
        j = int(rng.integers(len(data) // REC))
        x, y = rng.integers(0, C // 2 - P, 2)
        pair = [cut(j, 0, x, y), cut(j, REC // 2 - 8, x, y)]
        if rng.random() < .5:
            pair = [p[:, :, ::-1][FLIPS["x"]] for p in pair]
        if rng.random() < .5:
            pair = [p[:, ::-1][FLIPS["y"]] for p in pair]
        if rng.random() < .5:
            pair = [p.transpose(0, 2, 1)[FLIPS["turn"]] for p in pair]
        noisy.append(pair[0].copy())
        clean.append(pair[1].copy())
    return torch.from_numpy(np.stack(noisy)), torch.from_numpy(np.stack(clean))


def loss(p, x, t):
    """Error relative to the noise there was, for tones and for edges; highlights do not count."""
    m = ((t[:, :4].amax(1, True) < .96) & (x[:, :4].amax(1, True) < 1.05)).float()
    w = 1 / ((x - t).abs().mean((1, 2, 3), True) + .012)
    tones = (torch.sqrt((p - t) ** 2 + 1e-6) * m * w).mean()
    p, t = p * m, t * m

    def off(a, b):
        return ((a - b).abs() * w).mean()

    def inside(z):
        return torch.cat([z[:, 1:2] - z[:, 0:1], z[:, 3:4] - z[:, 2:3],
                          z[:, 2:3] - z[:, 0:1], z[:, 3:4] - z[:, 1:2]], 1)

    u, v = p[:, :4].mean(1, True), t[:, :4].mean(1, True)
    across = off(u[..., 1:] - u[..., :-1], v[..., 1:] - v[..., :-1])
    down = off(u[..., 1:, :] - u[..., :-1, :], v[..., 1:, :] - v[..., :-1, :])
    return tones + .4 * off(inside(p), inside(t)) + .3 * (across + down)


torch.manual_seed(1)
net = Net()
with torch.no_grad():
    net.out.weight *= .1
    net.out.bias *= 0
average = copy.deepcopy(net)
opt = torch.optim.AdamW(net.parameters(), 1.6e-3, weight_decay=1e-4)
start = time.time()
step = 0
while (done := (time.time() - start) / 60 / minutes) < 1:
    for g in opt.param_groups:
        g["lr"] = 1.6e-3 * min(1, (step + 1) / 200) * (.5 + .5 * math.cos(math.pi * done)) + 1e-5
    x, t = batch()
    now = loss(net(x), x, t)
    opt.zero_grad()
    now.backward()
    torch.nn.utils.clip_grad_norm_(net.parameters(), 1.)
    opt.step()
    step += 1
    keep = min(.999, step / (step + 20))
    with torch.no_grad():
        for a, b in zip(average.parameters(), net.parameters()):
            a.lerp_(b, 1 - keep)
    if step % 250 == 0:
        print(step, "%.1f min, loss %.4f" % ((time.time() - start) / 60, now.item()), flush=True)
        torch.save(average.state_dict(), sys.argv[3])
torch.save(average.state_dict(), sys.argv[3])
