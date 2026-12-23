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
- Around it, `ProLook.table` keeps white white, keeps the hue of reds, oranges and skin, holds the
  darkest tones up a little, and turns beige towards amber in lamp light, which FiveK has little of.
- `Finisher` uses less of the look for streets at night, and limits how much it may brighten.

```
git clone https://github.com/HuiZeng/Image-Adaptive-3DLUT
python3 tools/look/pack.py Image-Adaptive-3DLUT/pretrained_models/sRGB \
    app/src/main/resources/io/github/bags156/rawdarkroom/photo/pro.bin
```

`safeload.py` reads the original files, which are Python pickles, without letting them run code.

## How well it does

Four rooms, photographed with the phone's own camera and used as scenes for a simulated RAW burst,
judged by four published networks that rate photos. Gains over the phone's own photo, in standard
deviations of good photos:

| Judge | v0.8.4 | with the pro look | rooms better than the phone's |
|---|---|---|---|
| MUSIQ (AVA) | +0.38 | +0.41 | 4 of 4 |
| TOPIQ (AVA) | +0.38 | +0.43 | 4 of 4 |
| MUSIQ (KonIQ) | +0.14 | +0.10 | 3 of 4 |
| TOPIQ (KonIQ) | +0.22 | +0.33 | 4 of 4 |

These judges were only used to check. Tuning a look to please them gives dark, harsh pictures.
