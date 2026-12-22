"""Writes a trained network the way the app reads it: python3 export.py net.pt night.bin"""
import sys

import torch

from net import LAYERS, Net

net = Net()
net.load_state_dict(torch.load(sys.argv[1]))
with open(sys.argv[2], "wb") as f:
    for name in LAYERS:
        layer = getattr(net, name)
        for part in (layer.weight, layer.bias):
            f.write(part.detach().numpy().astype(">f2").tobytes())
