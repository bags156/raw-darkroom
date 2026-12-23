"""Scene fingerprint and a coarse map of what is where, from one small CLIP model."""

import torch, torch.nn.functional as F
import open_clip
from open_clip.model import CLIP


def load(path):
    """The smallest TinyCLIP, from its published checkpoint."""
    c = torch.load(path, map_location='cpu', weights_only=True)
    c = c.get('state_dict', c)
    for part in ('module.', '_image_encoder.', '_text_encoder.', '_logit_scale.'):
        c = {k.replace(part, ''): v for k, v in c.items()}
    m = CLIP(
        embed_dim=512,
        vision_cfg=dict(image_size=224, layers=10, width=256, patch_size=16),
        text_cfg=dict(context_length=77, vocab_size=49408, width=256, heads=4, layers=3),
        quick_gelu=False,
    ).eval()
    m.load_state_dict(c)
    return m


MEAN = torch.tensor(open_clip.OPENAI_DATASET_MEAN).view(1, 3, 1, 1)
STD = torch.tensor(open_clip.OPENAI_DATASET_STD).view(1, 3, 1, 1)
WORDS = {
    'sky': ['the sky', 'clouds in the sky', 'a blue sky', 'an overcast sky'],
    'person': ['a person', 'a face', 'people', 'clothes', 'a jacket', 'hair'],
    'plants': ['trees', 'grass', 'leaves', 'plants', 'a forest', 'flowers'],
    'water': ['water', 'the sea', 'a lake', 'a river'],
    'building': [
        'a building',
        'a city',
        'houses',
        'a stone wall',
        'a street',
        'a road',
        'rocks',
        'a mountain',
        'the ground',
    ],
    'room': [
        'a wall in a room',
        'the ceiling',
        'the floor',
        'furniture',
        'a lamp',
        'a window',
        'a door',
    ],
    'thing': ['an object', 'food', 'a car', 'an animal', 'a cup'],
}
KINDS = list(WORDS)


class Eye:
    def __init__(s, path):
        s.m = load(path)
        s.v = s.m.visual
        tok = open_clip.get_tokenizer('ViT-B-32')
        with torch.no_grad():
            T = []
            for w in KINDS:
                e = s.m.encode_text(
                    tok(
                        [
                            t.format(x)
                            for x in WORDS[w]
                            for t in ('a photo of {}.', '{} in the scene.')
                        ]
                    )
                )
                e = e / e.norm(dim=-1, keepdim=True)
                e = e.mean(0)
                T.append(e / e.norm())
            s.T = torch.stack(T)

    @torch.no_grad()
    def both(s, x):
        """x: N,3,H,W in 0..1. -> fingerprints N x 512 and maps N x kinds x h x w, in one pass."""
        v = s.v
        y = v.conv1((x - MEAN) / STD)
        N = len(x)
        gh, gw = y.shape[-2:]
        y = y.flatten(2).permute(0, 2, 1)
        pe = v.positional_embedding
        if gh != 14 or gw != 14:
            pe = torch.cat(
                [
                    pe[:1],
                    F.interpolate(
                        pe[1:].T.reshape(1, -1, 14, 14),
                        (gh, gw),
                        mode='bicubic',
                        align_corners=False,
                    )
                    .flatten(2)[0]
                    .T,
                ]
            )
        y = v.ln_pre(
            torch.cat([v.class_embedding.view(1, 1, -1).expand(N, 1, -1), y], 1) + pe[None]
        )
        bl = v.transformer.resblocks
        for b in bl[:-1]:
            y = b(y)
        b = bl[-1]
        f = v.ln_post(b(y)[:, 0]) @ v.proj
        f = f / f.norm(dim=-1, keepdim=True)
        q = b.ln_1(y)
        a = b.attn
        d = q.shape[-1]
        n = a.num_heads
        V = (
            F.linear(q, a.in_proj_weight, a.in_proj_bias)
            .chunk(3, -1)[2]
            .reshape(N, -1, n, d // n)
            .transpose(1, 2)
        )
        U = F.normalize(V, dim=-1)
        o = a.out_proj(
            (((U @ U.transpose(-1, -2)) * 20).softmax(-1) @ V).transpose(1, 2).reshape(N, -1, d)
        )
        z = (v.ln_post(o) @ v.proj)[:, 1:]
        z = z / z.norm(dim=-1, keepdim=True)
        return (
            f.numpy(),
            (z @ s.T.T * 130).softmax(-1).transpose(1, 2).reshape(N, len(KINDS), gh, gw).numpy(),
        )
