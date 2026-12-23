# Raw Darkroom

A photo editor for Android that finds photos like yours and works back to how those were edited. Open
a photo; the app says what it sees, compares it with a library of 25,000 photos by photographers, and
offers the looks they gave to photos like it, worked out for yours. The best match is chosen already.

- **Your photos in a grid.** Tap one, choose a look, save. A slider makes the look weaker or stronger.
- **Search them** by what is in them, where and when: `dog`, `orange chair`, `Edinburgh`, `last summer`,
  `dog in Edinburgh 2025`.
- **It learns your taste.** Looks you save come sooner the next time.
- **New photos automatically.** If you like, every photo you take with your camera gets an edited copy
  in its best match a few seconds later.
- **The RAW darkroom.** Develop RAW (DNG) files, with sliders for the ones that need a nudge.

Originals are never changed. No account, no cloud, no analytics and no Internet permission: photos
never leave the phone. Android 11+ (API 30); targets Android 16 (API 36). Plain Java, no third-party
libraries.

This is an independent project, not affiliated with Hasselblad or OnePlus. What the app sees in a
photo builds on [TinyCLIP](https://github.com/wkcn/TinyCLIP) (Microsoft, MIT License); how it edits
was learned for this app, see `tools/learn`. Place names: [GeoNames](https://www.geonames.org), CC BY 4.0.

Up to version 0.9 this was a camera app with an engine of its own for RAW bursts. The phone's camera
turned out to be the better camera, so version 1.0 is an editor only. The camera is still there at
the tag [v0.9.1](https://github.com/bags156/raw-darkroom/tree/v0.9.1).

## Searching

The field above the photos searches as you type; the best match comes first.

- **What is in them**: `dog`, `christmas lights`, `woman with a dog`, `power lines`. Any English words
  work, there is no fixed list.
- **Where**: a town, state or country, for photos that carry their location. `Bentonville`, `Scotland`.
- **When**: `yesterday`, `last week`, `december`, `july 4 2025`, `last summer`, `2023`.
- All together, and folders by name: `whatsapp images`.

How it works (`search/`): the network that recognises scenes for editing gives each photo a fingerprint
of 512 numbers. Its other half gives words the same kind of fingerprint (`photo/Words.java`), and the
photos closest to the words are the results. Places come from a list of 78,000 towns inside the app. The
app looks at each photo once, the newest first, while it is open, and goes on in the background for as
long as Android allows. What it finds stays in the app's own storage.

It does not read text in photos and does not know people by name.

## Editing a photo

The home screen shows the photos on the phone, and under **Edited** the copies this app made. The app is
also in the Share and Edit menus of other apps. Several photos shared at once are each saved in their
best match.

- **Looks** are under the photo, the best match first. The first three are natural improvements; styles
  that tint, fade or darken come after them. **Original** is at the start of the row.
- **Hold the photo** to see the original. Pinch or double-tap to look closer.
- **Strength** goes from the original (0%) to the look (100%).
- **Save** writes `<original>_edited.jpg` to `Pictures/RawDarkroom` at full size, with capture time,
  camera, exposure and location. **Share** saves it first if needed.

What happens to a photo (`photo/Retoucher.java`):

1. **It looks at the photo.** A neural network recognises the kind of scene, and roughly where there
   is sky, people, plants, water or something solid (`photo/Eye.java`).
2. **It repairs what needs it**, gently: a pale sky, a face in the shade (`photo/Taste.java`,
   `photo/Edit.java`).
3. **It finds the most similar scenes** among 400 that the library was sorted into, and which looks
   photographers chose for them (`photo/Library.java`).
4. **It works back to the edit.** A look says how photos in it differ from others with the same
   content: their light, the tint of shadows and highlights, and each family of colours. From that the
   app subtracts what this photo already has. So the same look is a different edit for each photo
   (`photo/Look.java`).
5. **It orders the looks**: by what is usual for such scenes, by how much the result should please, and
   by what you saved before. Looks that would make the photo dark, pale or tinted come later, and the
   first three are natural ones, unless you chose a style several times.

Areas follow the edges in the photo, without glows. A look hardly darkens faces, does not wash out the
sky or turn it purple, and strong colours do not turn neon. Detail and noise are left as the camera
made them.

Display P3 photos keep their wide colours, and Ultra HDR photos their brighter highlights.

## New photos automatically

Turn on **Edit new photos automatically** in the settings and allow access to all photos. Android starts the app
for a moment whenever the photo library changes (`auto/AutoConvert.java`); there is no notification
and nothing keeps running. A photo is left alone for 8 seconds first, because the camera may still
be working on it. On ColorOS, also turn on Auto launch and Allow background activity for the app, or
photos can arrive hours late.

## The RAW darkroom

For DNG files, such as those from the camera's Master mode. Open it from the settings, or
share a DNG to Raw Darkroom. It does the work for you:

1. **Give it photos.** Tap **Open**. DNG, JPEG, HEIF, PNG and WebP all work.
2. **It develops each one automatically.** It measures the photo, then sets exposure, regional
   shadow and highlight balance, contrast and white balance, and applies the look.
3. **It saves them.** With "Save automatically" ticked (the default), full-resolution JPEGs
   (quality 95) go to `Pictures/RawDarkroom` as `<original>_RD.jpg`, with capture time, camera,
   exposure and location metadata copied across.

How the automatic development decides:

- **Exposure**: moves the photo part of the way towards a normal mid-tone. A dark scene whose
  brightest parts are already bright (dusk, night, a stage) is treated as intentionally dark.
- **Shadows and highlights by region**: a blurred brightness map of the photo lets it lift a dark
  area or hold back a bright sky as a whole, so the detail inside keeps its contrast. This is what
  keeps the result natural rather than flat. Pure black stays black and clipped white stays white.
- **White balance**: corrects only about a third of any colour cast, and ignores small ones. The
  camera is usually right, and warm or cool light is often the point of the photo.
- **The look**: a gentle film S-curve (more mid-tone depth, softer toe and shoulder), slightly
  restrained colour, firmer control of neon-vivid colours, and highlights that fade towards white
  instead of clipping to a flat colour.

When a photo needs a nudge:

- **Touch and hold the photo** to compare with the original.
- **Adjust** reveals sliders (Look, Exposure, Contrast, Highlights, Shadows, Warmth, Tint,
  Saturation) plus **Auto** and **Reset**. **Save** writes the adjusted version as a new file.
- **Rotate** if a photo opens sideways.
- Untick "Save automatically" to review first and use **Save** / **Save all** yourself.

The automatic development is statistical image analysis, not a neural network. It needs no model
file, runs in milliseconds, and its decisions are explainable (`core/AutoTune.java`).

## Install

**With Obtainium:** add `https://github.com/bags156/raw-darkroom` as an app source. Each release
carries a signed APK, so updates install in place.

**By hand:** open the repository's **Releases** page, download `Raw-Darkroom-vX.Y.Z.apk` from the
latest release and open it on the phone. Allow installation from that source if Android asks.

Every build is signed with the public key in `signing/`, so a new build installs over the old one.

To publish a new release, change `version.txt` (for example to `1.0.1`) and push to `main`.

## Known limits

- **The best match is a good guess, not a certainty.** Photographers give similar photos very different
  looks: what is in a photo foretells the look only a little better than chance. That is why there is a
  choice, and why the app learns from what you save.
- **Rooms are matched less closely than landscapes.** Few of the photos in the library are indoors.
- **Search makes mistakes.** Its network is small, so that it fits a phone. Common things work well;
  brands, names, text in a photo and small things in the background do not. Places need photos that
  carry a location.
- **It cannot bring back what the camera threw away**: detail that was smoothed over, blown-out
  highlights, motion blur.
- **It can mistake what it sees**, such as a pale wall for a sky, and then edits it as such. The word
  above the looks (Lake, Indoors, Cat) is only shown when the app is fairly sure, and is still wrong at
  times. It does not decide anything: the matching uses the whole fingerprint.
- **Noise stays**, and brightening a dark photo makes it easier to see.
- A photo the camera rewrites more than 8 seconds after taking it (very long night shots) may be
  edited from the earlier version.
- HDR photos in HEIC keep their brighter highlights only where Android can read them.
- 50 MP photos need a few hundred MB of memory for a moment.

The RAW darkroom:

- **Decoding uses Android's built-in DNG decoder**, which hands the app an already-rendered 8-bit
  image rather than the sensor's full linear data. Colour and tone editing work well on it, but
  deeply blown highlights cannot be recovered the way a true RAW converter can. A native linear
  DNG decoder is the main planned improvement.
- **RAW Max files are untested.** If Android's decoder cannot read them, the app reports that the
  photo could not be opened; regular RAW should still work.
- **No noise reduction or sharpening** yet. High-ISO RAW files will look noisier than the stock
  camera's JPEGs.
- **Orientation**: if a RAW opens sideways, use Rotate; the export follows what you see.
- Opening the same photos again with automatic saving on saves them again (Android adds a number
  to the file name).
- Very strong shadow or highlight settings can leave a faint glow along hard edges between very
  dark and very bright areas. The automatic settings stay below that range.
- A 50 MP export needs a few hundred MB of memory for a moment.
- Exports are 8-bit sRGB JPEG.

## Code map

```
app/src/main/java/io/github/bags156/rawdarkroom/
  HomeActivity.java      the photos on the phone, and the edited ones, with the search
  EditActivity.java      one photo: its looks, strength, save, share
  SettingsActivity.java  automatic editing, and the way to the RAW darkroom
  MainActivity.java      the RAW darkroom
  Media.java             finding, reading and saving photos, with their colour space, HDR and details
  auto/                  Converter (edits and saves), and the background job that watches for new
                         photos
  photo/                 the editor: Retoucher, Eye, Library, Look, Taste, and what they need; and
                         Words, which reads what is searched for. Pure Java.
  search/                Finder (searches), Places, When, and Indexer, which gets photos ready
  core/                  colour tables, Oklab, and the RAW darkroom's processing. Pure Java.
  ui/                    the photo with zoom, the row of looks, the live preview, and the app's style
tools/learn/             how the app learned what it knows
tools/app-test.sh        uses the app on an emulator and checks what it saves
```

## Tests

`./gradlew testDebugUnitTest` checks the editor on drawn scenes: the networks decide as their originals
do, the looks on offer really differ, one look is a different edit for each photo, faces do not get
dark, skies do not turn purple, nothing gets a glow; and that searches find what they should. `connectedDebugAndroidTest` checks
on a device that wide colours, HDR and capture details survive. The **App test** workflow does both
and then uses the app on an emulator.
