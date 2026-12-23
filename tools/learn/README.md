# How the app learned to edit

The app looks at each photo (the eye), repairs it a little (the taste), finds photos like it and works
back to how those were edited (the looks). For editing it knows two files: `photo/eye.bin` (10 MB, the
eye and the taste) and `photo/looks.bin` (1 MB). Searching has two more, see the end. This is where they come from.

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

On photos that were kept out of the training, the edit brings a spoiled photo closer to the
photographer's version in about 3 of 4 cases, and takes away about a quarter of the difference (from
10.8 to 8.2 in the measure that `train.py` uses). It only repairs, and does nearly the same to every
photo: darker shadows, brighter highlights, a deeper sky. Up to version 1.1 that was the whole edit.

**The looks** are what photographers add on purpose. `looks.py` finds them in the same 25,000 photos:

1. Each photo's toning becomes 27 numbers: how light it is at nine shares of the picture, the tint of
   the greys in shadows, middle and highlights, and how strong and which hue each of six families of
   colours is.
2. Much of that comes from what is in the picture: snow is bright, forests are green. The part that the
   content explains, by a linear fit on the eye's fingerprint, is taken away. What is left is style.
3. Styles are sorted into 24 groups. Five with a dull or purple cast are left out; 19 got names.
4. The photos are also sorted into 400 kinds of scene by their fingerprint. For each kind of scene the
   file holds how often each look was chosen and what it does there, as averages.

**The order of the looks** was learned on 1,200 photos, spoiled like those of phones. All 19 looks were
made for each and shown to the eye, which scored them: closer to "a stunning photo" than to "a bad
photo", closer to photos that many people download, closer to finished photos than to spoiled ones. A
linear fit foretells those scores from the photo, so that the app does not have to try all of them. It
puts the best of the 19 among its first three in about 6 of 10 photos it did not learn from (one fixed
order for all photos: 5 of 10). Looks that score well on everything are held back, or one of them would
come first on half of all photos. Those scores like styles more than people do, so the app starts with the
six looks that change light and colour without a tint, and measures for each photo how much a look darkens,
fades, burns out or tints it (`Library.dull`).

What this can and cannot do: on photos kept out, the look that the photographer chose is among the six
that are most usual for such scenes in 38% of cases, where chance gives 32%. Content says little about
style. The choice, and learning from what gets saved, matter more than the first suggestion.

Neither the photos nor anything they could be restored from is in this repository or in the app:
their terms allow learning from them, not passing them on. `looks.bin` holds averages, each over at least
five photos, nothing about any single one.

Published networks that rate photos were tried and dropped: tuning an edit to please them gives dark,
harsh pictures.

## What the app adds

- The repair is done at 0.8 of what the networks say (`Retoucher.REPAIR`), so that the looks can do the
  rest.
- A look is an average, which makes it tame, so the app does 1.5 times what it says (`Look.GAIN`), minus
  part of what the photo already has. A few quiet looks were made stronger and two loud ones weaker.
- The repair never darkens a face, a look hardly does, and faces keep their colour. Blue skies may turn
  towards teal, not towards purple.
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
- `python3 looks.py prepared.npz photos.tsv000 scenes.npz` finds the looks and scenes. Names were given
  by eye, for this run. The scripts that learned the order of the looks and that write `looks.bin` are
  not here; `photo/Library.java` shows what is in the file.
- `RetoucherTest` compares the app's Java with the networks in PyTorch on three drawn scenes.

## Search

`photo/words.bin` (11 MB) is the text half of the same TinyCLIP, with its 49,408 word pieces, written by
`words.py`: 4 bits for what each piece means, 8 for the rest. Its fingerprints agree with the original's
to 0.997 or better. What all texts of the form "a photo of ..." have in common is taken off a search,
which puts more of the right photos first.

Larger ones were tried on 6,000 photos of the library, with 85 searches for common things and 2,400 whole
captions. Of the first 12 results for a common thing 69% are right with this one, 71% with TinyCLIP
ViT-40M/32 and 72% with ViT-39M/16. A caption finds its own photo among the first 12 in 46%, 52% and
57% of cases. The larger ones are five times as large and take up to five times as long for each photo,
so the small one stays.

`search/places.bin` (1.5 MB) is written by `places.py` from the files of the Python packages
`geonamescache` and `reverse_geocoder`, both made from GeoNames (CC BY 4.0).
