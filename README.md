# Raw Darkroom

A photo editor for Android that does the editing itself. Open a photo and its light, colour and
detail are improved to suit it; one slider says how much of that to keep.

- **Open a photo**, or share one to the app from your gallery. Compare before and after, save a
  full-size copy, or share it.
- **New photos automatically.** If you like, every photo you take with your camera gets an improved
  copy a few seconds later.
- **The RAW darkroom.** Develop RAW (DNG) files, with sliders for the ones that need a nudge.

Originals are never changed. No account, no cloud, no analytics and no Internet permission: photos
never leave the phone. Android 11+ (API 30); targets Android 16 (API 36). Plain Java, no third-party
libraries.

This is an independent project, not affiliated with Hasselblad or OnePlus. The pro look builds on
[Image-Adaptive 3D Lookup Tables](https://github.com/HuiZeng/Image-Adaptive-3DLUT) (Apache License
2.0), see `tools/look`.

Up to version 0.9 this was a camera app with an engine of its own for RAW bursts. The phone's camera
turned out to be the better camera, so version 1.0 is an editor only. The camera is still there at
the tag [v0.9.1](https://github.com/bags156/raw-darkroom/tree/v0.9.1).

## Improving a photo

**Open photos** on the home screen takes one photo or many. One opens on the screen; several are
improved and saved one after the other. The app is also in the Share and Edit menus of other apps.

- **Drag the divider** to compare the original with the improved photo.
- **Strength** says how much of the change to keep.
- **Save copy** writes `<original>_edited.jpg` to `Pictures/RawDarkroom` at full size, with capture
  time, camera, exposure and location. **Share** saves it first if needed.

What happens to a photo (`photo/Finisher.java`, about a second for 12 megapixels):

1. **Noise.** Whatever is left in calm areas is measured, by brightness and size, and only that is
   cleaned. Colour noise goes first.
2. **Detail.** Texture gets a little stronger at the size a phone's screen shows it. Edges do not,
   so they grow no halos, and faces get less of it.
3. **Light, by region.** Dark areas are opened and highlights kept as areas, so the contrast inside
   them stays. Photos are only made brighter as a whole, never darker. A dim room gets lighter; a
   street at night, told by the camera's exposure and by how lamps stand out, stays dark. Faces lost
   in the shade get more light.
4. **The pro look.** A network of 270,000 numbers, trained on 5,000 photos that a professional
   retouched, mixes a colour table for this photo (`photo/ProLook.java`, `tools/look`).
5. **What must not change.** Blue skies keep their own colour and depth, sunsets do not get paler,
   white stays white, skin keeps its hue, and brown does not turn to gold.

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

- **Good photos change little**, by intention. The largest gains are in rooms, shade and backlight.
- **It cannot bring back what the camera threw away**: detail that was smoothed over, blown-out
  highlights, motion blur.
- **Tuned on few photos**: a dozen from a OnePlus 13 and a OnePlus 15 and ten from a Pixel. The
  5,000 photos behind the pro look came from SLR cameras, few of them in lamp light or at night.
- **Faces are found when they look at the camera.** Others are treated like the rest of the photo.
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
  auto/                  Converter (improves and saves), Shot (night? faces?), and the
                         background job that watches for new photos
  photo/                 the engine: Finisher, ProLook, and what they need. Pure Java.
  core/                  colour tables, Oklab, and the RAW darkroom's processing. Pure Java.
  ui/                    the before-and-after view and the app's look
tools/look/              where the pro look comes from
tools/app-test.sh        uses the app on an emulator and checks what it saves
```

## Tests

`./gradlew testDebugUnitTest` checks the engine on made-up photos: greys stay grey and in order,
skies do not fade, night stays dark, faces in the shade get light. `connectedDebugAndroidTest` checks
on a device that wide colours, HDR and capture details survive. The **App test** workflow does both
and then uses the app on an emulator.
