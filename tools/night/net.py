"""The night network: three sizes, 107,000 numbers. photo/NightCleaner.java runs the same steps."""
import torch
import torch.nn as nn
import torch.nn.functional as F


def conv(i, o, k=3, stride=1):
    return nn.Conv2d(i, o, k, stride, k // 2 if k == 3 else 0)


class Net(nn.Module):
    """In and out: 4 brightness values of a 2x2 cell and its two colour values, 1 = white."""

    def __init__(self, a=16, b=32, c=48):
        super().__init__()
        self.e1, self.e2 = conv(6, a), conv(a, a)
        self.d1 = conv(a, b, 2, 2)
        self.e3, self.e4 = conv(b, b), conv(b, b)
        self.d2 = conv(b, c, 2, 2)
        self.m1, self.m2, self.m3 = conv(c, c), conv(c, c), conv(c, c)
        self.u2, self.f2 = conv(c, b, 1), conv(b, b)
        self.u1, self.f1 = conv(b, a, 1), conv(a, a)
        self.out = conv(a, 6)

    def forward(self, x):
        r = F.relu
        a = r(self.e2(r(self.e1(x))))
        b = r(self.e4(r(self.e3(r(self.d1(a))))))
        c = r(self.d2(b))
        c = r(self.m3(r(self.m2(r(self.m1(c))))))
        u = r(self.f2(F.interpolate(self.u2(c), scale_factor=2) + b))
        v = r(self.f1(F.interpolate(self.u1(u), scale_factor=2) + a))
        return x - self.out(v)


# The order in which the app reads them.
LAYERS = ["e1", "e2", "d1", "e3", "e4", "d2", "m1", "m2", "m3", "u2", "f2", "u1", "f1", "out"]
