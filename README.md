# Raw Darkroom

A photo editor for Android that does the editing itself. Open a photo; the app looks at what is in it
and edits its light and colour the way it learned from 25,000 photos by photographers. One slider
makes that weaker or stronger.

- **Open a photo**, or share one to the app from your gallery. Compare before and after, save a
  full-size copy, or share it.
- **New photos automatically.** If you like, every photo you take with your camera gets an improved
  copy a few seconds later.
- **The RAW darkroom.** Develop RAW (DNG) files, with sliders for the ones that need a nudge.

Originals are never changed. No account, no cloud, no analytics and no Internet permission: photos
never leave the phone. Android 11+ (API 30); targets Android 16 (API 36). Plain Java, no third-party
libraries.

This is an independent project, not affiliated with Hasselblad or OnePlus. What the app sees in a
photo builds on [TinyCLIP](https://github.com/wkcn/TinyCLIP) (Microsoft, MIT License); how it edits
was learned for this app, see `tools/learn`.

Up to version 0.9 this was a camera app with an engine of its own for RAW bursts. The phone's camera
turned out to be the better camera, so version 1.0 is an editor only. The camera is still there at
the tag [v0.9.1](https://github.com/bags156/raw-darkroom/tree/v0.9.1).

## Improving a photo

**Open photos** on the home screen takes one photo or many. One opens on the screen; several are
improved and saved one after the other. The app is also in the Share and Edit menus of other apps.

- **Drag the divider** to compare the original with the improved photo.
- **Strength** makes the edit weaker or stronger. 100% is what the app thinks suits the photo; it goes
  up to 150%.
- **Save copy** writes `<original>_edited.jpg` to `Pictures/RawDarkroom` at full size, with capture
  time, camera, exposure and location. **Share** saves it first if needed.

What happens to a photo (`photo/Retoucher.java`):

1. **It looks at the photo.** A neural network recognises the kind of scene, and roughly where there
   is sky, people, plants, water or something solid (`photo/Eye.java`).
2. **It decides on an edit.** Two small networks turn that, and the light of each area, into 34
   numbers: a tone curve; light, contrast, colour and hue for each area; light and warmth for skin;
   tints (`photo/Taste.java`, `photo/Edit.java`). They learned it by restoring 25,000 good photos that
   had been spoiled on purpose, see `tools/learn`.
3. **It carries that out** at full size. Areas follow the edges in the photo, without glows. A face
   may get lighter, never darker. Strong colours do not turn neon.

Two photos of different things get different edits. Detail and noise are left as the camera made them.

Display P3 photos keep their wide colours, and Ultra HDR photos their brighter highlights.

## New photos automatically

Turn on **Improve new photos automatically** and allow access to all photos. Android starts the app
for a moment whenever the photo library changes (`auto/AutoConvert.java`); there is no notification
and nothing keeps running. A photo is left alone for 8 seconds first, because the camera may still
be working on it. On ColorOS, also turn on Auto launch and Allow background activity for the app, or
photos can arrive hours late.

## The RAW darkroom

For DNG files, such as those from the camera's Master mode. Open it at the bottom of the home
screen, or share a DNG to Raw Darkroom. It does the work for you:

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

- **It is a matter of taste.** The app learned from photos that people put online to be admired: deep
  skies, clear contrast. Use the slider if that is more than you like.
- **Rooms change less than landscapes.** Only a few hundred of the photos it learned from are indoors.
- **It cannot bring back what the camera threw away**: detail that was smoothed over, blown-out
  highlights, motion blur.
- **It can mistake what it sees**, such as a pale wall for a sky, and then edits it as such.
- **Noise stays**, and brightening a dark photo makes it easier to see.
- A photo the camera rewrites more than 8 seconds after taking it (very long night shots) may be
  improved from the earlier version.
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
  HomeActivity.java      open photos, automatic conversion, strength, recent photos
  EditActivity.java      one photo: before and after, strength, save, share
  CompareActivity.java   an earlier result, full screen
  MainActivity.java      the RAW darkroom
  Media.java             reading and saving photos, with their colour space, HDR and details
  auto/                  Converter (improves and saves), and the background job that watches for
                         new photos
  photo/                 the editor: Retoucher, Eye, Taste, and what they need. Pure Java.
  core/                  colour tables, Oklab, and the RAW darkroom's processing. Pure Java.
  ui/                    the before-and-after view, the live preview, and the app's look
tools/learn/             how the app learned to edit
tools/app-test.sh        uses the app on an emulator and checks what it saves
```

## Tests

`./gradlew testDebugUnitTest` checks the editor on drawn scenes: the networks decide as their originals
do, every scene gets its own edit, faces do not get darker, nothing gets a glow. `connectedDebugAndroidTest` checks
on a device that wide colours, HDR and capture details survive. The **App test** workflow does both
and then uses the app on an emulator.
