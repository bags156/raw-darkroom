# The pro look

`photo/ProLook.java` tones and colours each photo by itself. A small network looks at a 256x256
copy and decides how to mix three colour tables into one for that photo.

The network and the tables come from [Image-Adaptive 3D Lookup
Tables](https://github.com/HuiZeng/Image-Adaptive-3DLUT) by Hui Zeng, Jianrui Cai, Lida Li, Zisheng
Cao and Lei Zhang (IEEE TPAMI 2020), Apache License 2.0, see `LICENSE-Image-Adaptive-3DLUT`. Their
authors trained them on the MIT-Adobe FiveK dataset: 5,000 photos, each retouched by hand by a
professional ("expert C"). The dataset itself is meant for research; no photo from it is in here.

What was changed:

- The network is written anew in plain Java. A test compares it with the original.
- The numbers are stored as half precision (`photo/pro.bin`), with small wrinkles between
  neighbouring table entries smoothed out.
- Around it, `ProLook.table` keeps white white, holds the darkest tones up a little, keeps the hue of
  reds and oranges and all of skin's, lets colours grow only with the light, and keeps the blue of
  skies, which the professional made paler.
- `Finisher` uses less of the look for streets at night, and limits how much it may brighten.

```
git clone https://github.com/HuiZeng/Image-Adaptive-3DLUT
python3 tools/look/pack.py Image-Adaptive-3DLUT/pretrained_models/sRGB \
    app/src/main/resources/io/github/bags156/rawdarkroom/photo/pro.bin
```

`safeload.py` reads the original files, which are Python pickles, without letting them run code.

## How well it does

The whole editor, look and light together, on 21 finished phone photos: rooms, streets, gardens, a
portrait of two, ten landscapes in full size. Rated before and after by four published networks that
judge photos (MUSIQ and TOPIQ, each trained on AVA and on KonIQ), as the mean gain in standard
deviations of ordinary photos:

| Photos | Gain | Better than the original |
|---|---|---|
| OnePlus 13 and 15, 11 photos | +0.20 | 11 of 11 |
| Pixel, 10 photos | +0.18 | 10 of 10 |

Photos that were good already gained least (+0.01 to +0.10), rooms and backlit scenes most (up to
+0.51). The same photos were used while tuning, so expect a little less on others. The judges were
only used to check: tuning a look to please them gives dark, harsh pictures.
