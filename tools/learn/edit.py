"""One edit, described by 34 numbers. Works on batches and can be learned through."""

import torch, torch.nn.functional as F, math

KN = ['sky', 'person', 'plants', 'water', 'solid', 'skin']
NP = 5 + 5 * 4 + 2 + 6 + 1
# layout: curve at L 10,30,50,70,90 | per area sky,person,plants,water,solid: light, contrast, colour, hue | skin: light, warmth | tint (a,b) of shadows, middle, highlights | overall colour
SC = torch.tensor(
    [6, 9, 9, 9, 6] + [10, 0.35, 0.35, 0.16] * 5 + [10, 2.5] + [2.5, 3.5] * 3 + [0.3]
)  # size of one unit


def rgb2lab(x):
    x = torch.where(x <= 0.04045, x / 12.92, ((x.clamp(min=0) + 0.055) / 1.055) ** 2.4)
    M = x.new_tensor(
        [
            [0.412453, 0.357580, 0.180423],
            [0.212671, 0.715160, 0.072169],
            [0.019334, 0.119193, 0.950227],
        ]
    )
    y = torch.einsum('ij,bjhw->bihw', M, x) / x.new_tensor([0.950456, 1, 1.088754]).view(1, 3, 1, 1)
    f = torch.where(y > 0.008856, y.clamp(min=1e-6) ** (1 / 3), 7.787 * y + 16 / 116)
    return torch.stack(
        [116 * f[:, 1] - 16, 500 * (f[:, 0] - f[:, 1]), 200 * (f[:, 1] - f[:, 2])], 1
    )


def lab2rgb(l):
    fy = (l[:, 0] + 16) / 116
    f = torch.stack([fy + l[:, 1] / 500, fy, fy - l[:, 2] / 200], 1)
    y = torch.where(f > 0.206893, f**3, (f - 16 / 116) / 7.787) * l.new_tensor(
        [0.950456, 1, 1.088754]
    ).view(1, 3, 1, 1)
    M = l.new_tensor(
        [
            [3.240479, -1.537150, -0.498535],
            [-0.969256, 1.875992, 0.041556],
            [0.055648, -0.204043, 1.057311],
        ]
    )
    x = torch.einsum('ij,bjhw->bihw', M, y).clamp(0, 1.2)
    return torch.where(x <= 0.0031308, 12.92 * x, 1.055 * x.clamp(min=1e-6) ** (1 / 2.4) - 0.055)


def blur(x, s):
    r = max(1, int(math.ceil(2.5 * s)))
    t = torch.arange(-r, r + 1, dtype=x.dtype)
    k = torch.exp(-t * t / (2 * s * s))
    k = k / k.sum()
    x = F.conv2d(F.pad(x, (r, r, 0, 0), mode='replicate'), k.view(1, 1, 1, -1))
    return F.conv2d(F.pad(x, (0, 0, r, r), mode='replicate'), k.view(1, 1, -1, 1))


def skin(l):
    h = torch.rad2deg(torch.atan2(l[:, 2], l[:, 1]))
    c = torch.hypot(l[:, 1], l[:, 2])
    up = lambda x, p, q: ((x - p) / (q - p)).clamp(0, 1)
    return (
        up(h, 8, 20)
        * up(-h, -80, -68)
        * up(c, 7, 12)
        * up(-c, -52, -42)
        * up(l[:, 0], 12, 22)
        * up(-l[:, 0], -94, -88)
    )


def areas(p):
    """8 maps of kinds -> sky, person, plants, water, solid"""
    return torch.stack([p[:, 0], p[:, 1], p[:, 2], p[:, 3], p[:, 4] + p[:, 5] + p[:, 6]], 1)


KX = torch.tensor([0.0, 10, 30, 50, 70, 90, 100])


def curve(L, o):
    """Smooth curve through offsets o (B,5) at the knots; ends stay."""
    y = torch.cat([torch.zeros_like(o[:, :1]), o, torch.zeros_like(o[:, :1])], 1)
    B = L.shape[0]
    # keep it rising
    v = KX + y
    v = torch.cummax(v + torch.arange(7) * 0.8, 1)[0] - torch.arange(7) * 0.8
    m = (v[:, 1:] - v[:, :-1]) / (KX[1:] - KX[:-1])
    d = torch.cat([m[:, :1], (m[:, 1:] + m[:, :-1]) / 2, m[:, -1:]], 1)
    x = L.flatten(1).clamp(0, 100)
    i = (torch.bucketize(x, KX) - 1).clamp(0, 5)
    x0 = KX[i]
    h = (KX[1:] - KX[:-1])[i]
    t = (x - x0) / h
    g = lambda a, j: torch.gather(a, 1, j)
    y0, y1, d0, d1 = g(v, i), g(v, i + 1), g(d, i) * h, g(d, i + 1) * h
    t2 = t * t
    t3 = t2 * t
    return (
        (
            (2 * t3 - 3 * t2 + 1) * y0
            + (t3 - 2 * t2 + t) * d0
            + (-2 * t3 + 3 * t2) * y1
            + (t3 - t2) * d1
        )
        .view_as(L)
        .clamp(0, 100)
    )


def apply(lab, A, sk, q):
    """lab: B,3,H,W; A: B,5,H,W maps; sk: B,H,W; q: B,34 in units of SC."""
    q = q * SC
    B, _, H, W = lab.shape
    L = lab[:, 0]
    n = curve(L, q[:, :5])
    R = q[:, 5:25].view(B, 5, 4)
    f = lambda j: (A * R[:, :, j].view(B, 5, 1, 1)).sum(1)
    dl = f(0) + sk * q[:, 25].view(B, 1, 1)
    co = f(1)
    ga = f(2)
    hu = f(3) * (1 - 0.8 * sk)
    base = blur(n[:, None], max(H, W) * 0.028)[:, 0]
    mid = (n / 16).clamp(0, 1) * ((100 - n) / 14).clamp(0, 1)
    n = (n + mid * (co * (n - base) + dl)).clamp(0, 100)
    z = torch.stack(
        [
            (1 - n / 45).clamp(0, 1),
            1 - ((n - 50) / 40).abs().clamp(max=1),
            ((n - 55) / 40).clamp(0, 1),
        ],
        1,
    )
    z = z / (z.sum(1, keepdim=True) + 1e-6)
    fade = (n / 12).clamp(0, 1) * ((101 - n) / 8).clamp(0, 1)
    t = q[:, 27:33].view(B, 3, 2)
    ta = (z * t[:, :, 0].view(B, 3, 1, 1)).sum(1) * (1 - 0.5 * sk)
    tb = (z * t[:, :, 1].view(B, 3, 1, 1)).sum(1) * (1 - 0.5 * sk) + sk * q[:, 26].view(B, 1, 1)
    c = (
        ((n.clamp(min=1) / L.clamp(min=1)) ** 0.75).clamp(0.6, 1.5)
        * (1 + ga).clamp(min=0)
        * (1 + q[:, 33].view(B, 1, 1) * (1 - 0.6 * sk)).clamp(min=0)
    )
    a = lab[:, 1] * c
    b = lab[:, 2] * c
    cs, sn = torch.cos(hu), torch.sin(hu)
    return torch.stack([n, a * cs - b * sn + ta * fade, a * sn + b * cs + tb * fade], 1)
