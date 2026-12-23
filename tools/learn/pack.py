"""pack.py CHECKPOINT NET1.pt NET2.pt OUT: packs the eye and two edit networks for the app.

Weights become 8-bit steps, with a scale for every 16. The first layer sees raw pixels and stays exact.
"""

import sys, numpy as np, torch
import eye, net

OUT = sys.argv[4]
G = 16
E = eye.Eye(sys.argv[1])
v = E.v
f = open(OUT, 'wb')


def read(x):
    m = net.Net(512)
    m.load_state_dict(torch.load(x, weights_only=True))
    return m


def half(x):
    h = x.detach().numpy().astype('>f2')
    f.write(h.tobytes())
    return h.astype(np.float32)


def mat(
    w,
):  # w: out x in. Stored in x out, 8 bits, with one scale (half) for each 16 numbers, scales first.
    t = w.detach().numpy().T.copy()
    r, c = t.shape
    k = c + (-c) % G
    t = np.pad(t, ((0, 0), (0, k - c))).reshape(-1, G)
    s = (np.abs(t).max(1, keepdims=True) / 127).astype(np.float16).astype(np.float32)
    s[s == 0] = 1e-4
    q = np.clip(np.round(t / s), -127, 127).astype(np.int8)
    f.write(s.astype('>f2').tobytes())
    f.write(q.reshape(r, k)[:, :c].tobytes())
    w.data.copy_(
        torch.from_numpy(
            (q * s.astype(np.float16).astype(np.float32)).reshape(r, k)[:, :c].T.copy()
        )
    )


def vec(x):
    x.data.copy_(torch.from_numpy(half(x)))


f.write(b'EYE1')
c = v.conv1.weight
w = torch.from_numpy(half(c.data.reshape(256, -1).T))
c.data.copy_(w.T.reshape(c.shape))
vec(v.class_embedding)
vec(v.positional_embedding)
vec(v.ln_pre.weight)
vec(v.ln_pre.bias)
for b in v.transformer.resblocks:
    vec(b.ln_1.weight)
    vec(b.ln_1.bias)
    mat(b.attn.in_proj_weight)
    vec(b.attn.in_proj_bias)
    mat(b.attn.out_proj.weight)
    vec(b.attn.out_proj.bias)
    vec(b.ln_2.weight)
    vec(b.ln_2.bias)
    mat(b.mlp.c_fc.weight)
    vec(b.mlp.c_fc.bias)
    mat(b.mlp.c_proj.weight)
    vec(b.mlp.c_proj.bias)
vec(v.ln_post.weight)
vec(v.ln_post.bias)
p = v.proj.data.T.clone()
mat(p)
v.proj.data.copy_(p.T)
vec(E.T)
for m in (read(sys.argv[2]), read(sys.argv[3])):
    for l in (m.eye[0], m.light[0], m.body[1], m.body[4], m.out, m.res):
        mat(l.weight)
        vec(l.bias)
f.close()
print(OUT)
