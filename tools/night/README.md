# The night network

`photo/NightCleaner.java` removes the noise that is left after merging a dim RAW burst. Its
numbers (`app/src/main/resources/.../photo/night.bin`) were trained with the files here.

Training pairs are simulated: a known picture is made dim, photographed by a pretend sensor with
hand shake, movement and noise, and merged by the app's own `RawMerger`. The network learns to get
from that back to the picture. No photos from the OnePlus, Hasselblad or any other camera's output
were used.

The pictures were 180 public-domain (CC0) scenes from [Poly Haven](https://polyhaven.com) (studios,
interiors, streets, industry, 2K HDR) and 19 of the 24 pictures of the Kodak PhotoCD PCD0992 set,
which Kodak released for unrestricted use. The rest were kept aside to measure the result.

```
S=app/src/main/java/io/github/bags156/rawdarkroom
javac -d build/night $S/core/*.java $S/photo/*.java tools/night/NightData.java
java -Xmx4g -cp build/night NightData pictures.txt train.bin 2700 1
pip install torch numpy
python3 tools/night/train.py train.bin 70 net.pt
python3 tools/night/export.py net.pt \
    app/src/main/resources/io/github/bags156/rawdarkroom/photo/night.bin
```

`pictures.txt` lists one `.hdr` or `.png` per line. Training takes about 70 minutes on two
processor cores; no graphics card is needed.

## How well it does

On 20 scenes it had never seen, dimmed to ISO 1600 and taken as 12 simulated frames, finished photos
came out closer to the noise-free scene than with the app's older cleaning: 28.6 dB instead of
26.6 dB on average (structural similarity 0.82 instead of 0.75). All 20 improved in structure, 19 of
20 in dB. On a real handheld RAW burst from another phone it removes the speckles the old cleaning
left, but the sensor's own faint stripes, which the training data does not have, can leave slight
traces, so photos cleaned this way are sharpened less.
