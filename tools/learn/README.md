# How the app learned to edit

The app edits each photo by itself: `photo/Retoucher.java` looks at it, decides on 34 numbers, and
carries them out. All of what it knows is in one file of 11 MB, `photo/eye.bin`. This is where that
comes from.

**The eye** says what is in a photo: the kind of scene, and roughly where there is sky, people,
plants, water, or something solid. It is the picture half of
[TinyCLIP](https://github.com/wkcn/TinyCLIP) ViT-8M/16 (Wu and others, ICCV 2023; Microsoft, MIT
License, see `LICENSE-TinyCLIP`), unchanged, with 8.3 million numbers. It learned from captioned
photos which words fit a picture; the words for the areas are in `eye.py`.

**The taste** is two small networks that turn what the eye saw, and 69 numbers about the light, into
an edit. They learned from 25,000 finished photos by photographers, the [Unsplash Lite
Dataset](https://github.com/unsplash/datasets). Nobody has the "before" of those photos, so each was
spoiled on purpose, as phones and difficult light do: a pale sky, dark faces, flat contrast, a tint.
The networks had to find the edit that brings the photographer's version back.

Neither the photos nor anything they could be restored from is in this repository or in the app:
their terms allow learning from them, not passing them on.

On photos that were kept out of the training, the edit brings a spoiled photo closer to the
photographer's version in about 3 of 4 cases, and takes away about a quarter of the difference (from
10.8 to 8.2 in the measure that `train.py` uses).

Two things were first tried and dropped:

- **Looking up similar photos** in the library and moving towards their average look. It made skies
  dull or grey, because an average of good photos is not a good photo.
- **Published networks that rate photos.** Tuning an edit to please them gives dark, harsh pictures.

## What the app adds

- The networks are careful, so the app does 2.3 times what they say (`Retoucher.BOLDNESS`), chosen
  by eye. Very large edits are held back (`Edit`).
- A face may get lighter, never darker, and keeps its colour.
- Maps of the areas follow edges in the photo, and contrast is measured against surroundings of
  about the same lightness, so that heads and roofs in front of the sky get no glow.
- Strong colours get neither much lighter nor much stronger.

## Doing it again

Needs Python with PyTorch, open_clip and opencv-contrib-python 5.0. `prepare.py` takes about 20
minutes on two cores for all photos, `train.py` as long again.

```
python3 prepare.py TinyCLIP-ViT-8M-16-Text-3M-YFCC15M.pt photos/ prepared.npz
python3 train.py 14 net.pt photos.tsv000 prepared.npz
python3 pack.py TinyCLIP-ViT-8M-16-Text-3M-YFCC15M.pt net.pt net2.pt eye.bin
```

- `photos/` holds the library's photos, named by their id, a few hundred pixels wide;
  `photos.tsv000` is its list. Photos that more people downloaded count for more.
- The app's second network is the first after five more rounds, in which another network also tried to
  tell its results from real photos. That helped little and is left out here. A second run of
  `train.py` with another seed can take its place, though that is untested.
- The guided filter of OpenCV 5.0 ignores faint edges in colour pictures. The networks learned with
  that, so `Taste` measures the light the same way.
- `RetoucherTest` compares the app's Java with the networks in PyTorch on three drawn scenes.
