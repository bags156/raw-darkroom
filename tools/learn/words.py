"""words.py CHECKPOINT OUT.bin: packs the text half of TinyCLIP and its word pieces for the app, for searching."""

import struct, sys, numpy as np, open_clip, torch
from open_clip.tokenizer import bytes_to_unicode
import eye
CK, OUT = sys.argv[1:3]
G = 16
m = eye.load(CK).float()
tok = open_clip.tokenizer.SimpleTokenizer()
f = open(OUT, 'wb')


def half(x):
    h = x.detach().numpy().astype('>f2')
    f.write(h.tobytes())
    x.data.copy_(torch.from_numpy(h.astype(np.float32)))


def mat(w, bits=8):
    """w: out x in, stored input by input like in pack.py, with one scale for each 16 numbers."""
    t = w.detach().numpy().T.copy()
    r, c = t.shape
    top = 2 ** (bits - 1) - 1
    t = t.reshape(-1, G)
    s = (np.abs(t).max(1, keepdims=True) / top).astype(np.float16).astype(np.float32)
    s[s == 0] = 1e-4
    q = np.clip(np.round(t / s), -top, top).astype(np.int8)
    f.write(s.astype('>f2').tobytes())
    if bits == 8:
        f.write(q.tobytes())
    else:
        q = q.reshape(-1).astype(np.int16) + 8
        f.write((q[::2] << 4 | q[1::2]).astype(np.uint8).tobytes())
        q = (q - 8).reshape(-1, G)
    w.data.copy_(torch.from_numpy((q * s).reshape(r, c).T.copy()))


f.write(b'WRD1')
# The bytes in the order of their pieces, then which two pieces make each longer one.
order = list(bytes_to_unicode())
f.write(bytes(order))
e = tok.encoder
pairs = sorted(tok.bpe_ranks, key=tok.bpe_ranks.get)
f.write(struct.pack('>i', len(pairs)))
for i, (a, b) in enumerate(pairs):
    assert e[a + b] == 512 + i
    f.write(struct.pack('>HH', e[a], e[b]))
t = m.token_embedding.weight.data.T.clone()  # 256 x pieces: one row for each piece in the file
t = torch.nn.Parameter(t)
mat(t, 4)
m.token_embedding.weight.data.copy_(t.data.T)
half(m.positional_embedding)
for b in m.transformer.resblocks:
    half(b.ln_1.weight); half(b.ln_1.bias)
    mat(b.attn.in_proj_weight); half(b.attn.in_proj_bias)
    mat(b.attn.out_proj.weight); half(b.attn.out_proj.bias)
    half(b.ln_2.weight); half(b.ln_2.bias)
    mat(b.mlp.c_fc.weight); half(b.mlp.c_fc.bias)
    mat(b.mlp.c_proj.weight); half(b.mlp.c_proj.bias)
half(m.ln_final.weight); half(m.ln_final.bias)
p = torch.nn.Parameter(m.text_projection.data.T.clone())
mat(p)
m.text_projection.data.copy_(p.data.T)
# What all searches have in common, which says nothing about any photo.
THINGS = 'dog,cat,car,person,building,tree,food,room,mountain,sea,flower,city,sky,table,street,bird,child,house,boat,book,phone,chair,lamp,road,river,snow,beach,cup,window,sign'.split(',')
with torch.no_grad():
    x = torch.nn.functional.normalize(m.encode_text(open_clip.get_tokenizer('ViT-B-32')(['a photo of ' + w for w in THINGS])), dim=-1).mean(0)
half(torch.nn.Parameter(x))
f.close()
print(OUT)
