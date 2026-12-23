# Raw Darkroom

A camera app for the OnePlus 15, built to bring back the colour of the Hasselblad-era OnePlus
phones.

- **The camera.** Every photo is a burst of up to 20 frames, taken as RAW where the phone allows
  it: normal frames are aligned and merged to remove noise, short ones bring back blown-out
  highlights and long ones open the shadows. The result is tone mapped, sharpened and given
  Natural Colour: accurate hues, believable skin, deep skies, highlights that fade to
  white. The viewfinder shows the look live; touch and hold it to see the plain camera image.
- **Stock-camera conversion.** For shots you still take with the built-in camera (video, or a
  lens ColorOS keeps to itself), the app can save a Natural Colour copy of each one
  automatically.
- **The RAW darkroom.** Develop RAW (DNG) files, or any photo, with automatic exposure, regional
  shadows and highlights, and a film-style look.

No account, no cloud, no analytics and no Internet permission. Photos never leave the phone.
Android 11+ (API 30); targets Android 16 (API 36). Plain Java, no third-party libraries.

**Status: v0.8. The photo engine is unit-tested and was tuned on real handheld phone bursts and
RAW files from other cameras. Taking, processing and saving photos, RAW bursts included, is tested
on an Android emulator with virtual cameras. It has not been measured or tuned on a OnePlus 15
yet.** See "Known limits".

This is an independent project. Natural Colour is a hand-tuned interpretation (tuned by eye) of
the natural-colour look. It is not measured from, derived from, or affiliated with Hasselblad's
or OnePlus's processing.

## The camera

Opening the app opens the camera. Allow camera access the first time.

- **Shutter**, or either **volume key**. The shutter's centre is orange while Natural Colour is
  on; a thin arc circles it while photos are still being saved. Photos go to `DCIM/Camera` as
  `IMG_<date>_<time>.jpg`, so they sit in your gallery's Camera album, with the camera's EXIF
  (exposure, lens, time).
- **Zoom buttons** (0.6, 1, 2, 3.5, 7) appear for the lenses ColorOS lets apps use. From 3.5× on the
  app opens the telephoto itself instead of trusting the phone to switch to it; 7× is the middle of
  the telephoto's picture; pinch for
  anything in between. The lens test shows which lenses that is.
- **Tap** to focus and meter on a point (held for 8 seconds). **Touch and hold** to see the
  photo without Natural Colour.
- **NATURAL** (top) turns the look on or off for the viewfinder and the photos. **FLASH**
  cycles off, auto and on.
- **The thumbnail** opens the last photo in your gallery. **The arrows** switch to the selfie
  camera. **VIDEO** opens the stock camera's video mode.
- **•••** opens settings: Natural Colour strength, stock-camera conversion, the darkroom and the
  lens test.

Controls turn with the phone, like the stock camera's, while the screen itself stays upright.

### What Android does not let a camera app do

- **Answer other apps' "take a photo" buttons.** Since Android 11 only the phone's built-in
  camera can; that is Google's rule for every phone.
- **Take over the double-press power shortcut or the lock-screen camera**, most likely: those
  are ColorOS's and open the stock camera. A launcher can open Raw Darkroom instead (it answers
  "open the camera" requests).

## How a photo is made

**With RAW bursts** (the default where the phone allows them):

1. **Capture.** 6 RAW frames in good light and up to 10 in the dark, at the exposure the viewfinder
   shows; then 2 at an eighth of it for the highlights and 2 at up to four times it (never longer
   than an eighth of a second) for the shadows. A few of the phone's ordinary frames are taken in
   the same instant. If the RAW frames do not come, the app stops waiting within about a second.
2. **Merge on the sensor's own numbers.** Movement is measured to a small fraction of a pixel, and
   the frames are combined without guessing the missing colours of each pixel first: hand shake
   moves every colour over every spot, so the burst fills them in. Each reading counts by how much
   light it caught, and readings that disagree with the sharpest frame by more than noise are left
   out, so moving things leave no ghosts. How bright the darker and longer frames really
   are is measured from the pictures, because phones do not always expose by exactly what they
   report, and a few per cent leave pink streaks on bright white edges.
3. **Development.** Lens shading, white balance, the maker's colour calibration for this sensor,
   lens distortion and zoom, from what the camera reports. Placeholder values, which some phones
   give, are recognised and replaced; how much the corners darken, and how they are tinted, is checked
   against the phone's own picture whatever is reported. Brightness follows the phone's exposure meter, and what is grey in
   the phone's picture is grey in ours. Which sensor pixels are red and which are blue is not taken
   on trust either: all four possible layouts are tried against the phone's picture.
4. **Self-check.** The result is compared with the phone's ordinary frame of the same instant, and
   that frame with a tiny copy of the viewfinder. If the view or the colours do not match, the
   ordinary frames below are used instead, and after two misses in a row that lens stays with them
   until the next update.
5. **Night cleaning.** In dim light a small neural network (about 107,000 numbers, in the app, no
   Internet) removes what noise is left. See `tools/night`.
6. **Finishing, colour and HDR** as below.

**With ordinary frames**, where a lens has no RAW, or with RAW bursts switched off in the lens test:

1. **Capture.** At the exposure the viewfinder shows: 5 frames in good light, up to 12 in dim
   light, within about a second. Then 3 frames about six times darker. The phone's own noise
   smoothing and sharpening are turned down, because they blur detail that merging can keep.
2. **Merge.** The crispest frame leads. Every other frame is lined up with it, coarse to fine, in
   tiles, and averaged in only where it agrees with the leader to within the noise, which is
   measured from the burst itself. Whatever moved keeps the leader's version, so no ghosts.
3. **Highlights.** Where the photo is blown out, the darker frames fill in what was really there.
   How much darker they are is measured from the pictures rather than taken on trust.
4. **Finishing.** In dim light, coloured specks that the phone's smoothing left in fine texture are
   taken out first. Leftover colour blotches are cleaned (both colour axes together, so hues do not
   shift). Fine, medium and coarse detail are each strengthened where they stand clear of the
   noise, with less at hard edges to avoid halos. Tone mapping lifts dark areas and holds back
   bright ones by region, but only as far as the scene needs it. In a dim room, the middle
   comes out as bright as in a well-lit one, a lamp in view is held back, and a black corner does
   not lighten the rest along with it. A street at night stays dark.
5. **Colour and HDR.** The Natural look, set for each scene (firmer in flat light and at night,
   gentler in harsh light, calmer in lamp light and where colours are already vivid), then an Ultra HDR gain map, so
   real highlights glow on an HDR screen (Android 14 and later).

The slow steps of the RAW path run in machine code (`app/src/main/cpp`), several times faster than
the Java versions, which remain for phones without it and as the reference
(`tools/native-test.sh` compares the two).

This happens in the background, so you can take the next photo meanwhile; an arc circles the
shutter until it is done. The lens test shows how long your last photo took. If anything
goes wrong, the best single frame is saved instead.

With the flash, or on a camera that cannot stream full-size frames, a photo is one frame, finished
the same way.

## Lens test

Settings (•••) → **Lens test**. It lists every camera ColorOS shows the app, with each lens's
focal length, zoom range, photo sizes, RAW support, night and HDR modes offered to apps, and
Ultra HDR support, then sums it up in plain words. It also reports how your last photo was made:
how long capturing took, RAW or not (and why not), frames merged, highlights recovered, noise, and timing. The switch
**RAW bursts** turns them off and on, and gives every lens a new chance. After you have tapped each zoom button in the
camera, it also shows which lens each one really used. **Share report** sends the whole thing as
text.

## Converting stock-camera photos

1. Open settings (•••) and switch on **Convert stock camera photos**. Android asks for access to
   your photos: choose **Allow all** (the app has to see new photos from the stock camera). It
   then asks to let the app run in the background: allow it, or Android may hold conversions
   back for hours.
2. Take photos with the stock camera as usual. A few seconds after each one, a copy named
   `<original>_NC.jpg` appears in `Pictures/RawDarkroom`, sorted next to the original in your
   gallery. Capture time, camera details and location are copied across. Originals are never
   changed.
3. Settings shows your latest conversion **before and after**: drag the divider. Tap
   **Full screen** or a recent photo for a larger view, then open it in Photos or share it.

- **Strength** (settings) sets how strong the look is, for the camera and for conversions.
  Dragging it previews the change on your latest conversion.
- **Convert photos you already have** converts photos you pick, with or without automatic mode.
- Only photos taken *after* you switch it on are converted, and only from the camera folder
  (`DCIM/Camera`), JPEG or HEIF. Screenshots, downloads and Raw Darkroom's own photos are left
  alone.
- If photos arrive late on ColorOS, also turn on **Auto launch** and **Allow background
  activity** for Raw Darkroom in its app settings (there is a link in settings).

How it works: the job never runs on a schedule. Android wakes it when the photo library changes;
it waits until the camera has finished writing the photo (8 seconds without changes), converts
it, and goes back to sleep. There is no notification and no always-running service.

## The camera's look

The camera aims for the calm, clear rendering Hasselblad-era OnePlus phones were liked for: clean
blacks, open shadows, a steady middle tone, skin and reds that keep their hue, and greens and skies
that are never vivid (`core/FilmLook.java`, `photo/NaturalLook.java`).

It was tuned by comparing brightness, colour and contrast statistics of published sample photos: six
scenes shot on both a OnePlus 13 and a OnePlus 15, and 35 more from a OnePlus 13 review. Only
those statistics were used. The app contains no photos, tables or code from Hasselblad, OPPO or
OnePlus, and is not affiliated with them.

## What Natural Colour does to stock-camera photos

Everything happens in a perceptual colour space (Oklab), baked into a 3D lookup table:

| | |
|---|---|
| Reds | slightly calmer, a touch less crimson |
| Skin and orange | hues gathered gently together, a little lighter |
| Yellows | a little calmer |
| Greens | quieter, a little deeper |
| Cyans | calmer, nudged towards blue |
| Blues | deeper skies |
| Purples, magentas | calmer |
| Any very vivid colour | compressed softly instead of left neon |
| Tone | a gentle film S-curve; colour fades in the brightest and darkest tones |
| Neutrals | unchanged apart from a very slight mid-tone warmth |

Display P3 photos are processed in Display P3, so their wide colours are kept, and Ultra HDR
photos keep their HDR gain map.

## The RAW darkroom

Open it from settings (•••), or share photos to **Raw Darkroom editor** from your gallery.

The darkroom does the work for you:

1. **Give it photos.** Tap **Open**, or pick photos in your gallery and **Share** them to Raw
   Darkroom editor. DNG, JPEG, HEIF, PNG and WebP all work.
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

To publish a new release, change `version.txt` (for example to `0.2.0`) and push to `main`.

## Known limits

The camera:

- **RAW bursts are only partly tested on a OnePlus 15.** They work on the main lens. The other lenses,
  and how long developing takes there, are not known yet. The lens test says what happened, and each
  photo carries the same report in its "user comment" field.
- **7× is not the stock camera's 7×.** That one reads the middle of the telephoto's sensor at full
  50 MP resolution; this app gets the ordinary 12.5 MP picture and crops it, so 7× starts from about
  3 MP and wins some detail back from the burst. The lens test shows whether the full resolution is
  offered to apps.
- **Tuned on other cameras' bursts so far.** Strength of detail, noise cleaning and tone may need
  adjusting for the OnePlus 15. The numbers are in `photo/Style.java`; the "Last photo" part of
  the lens test report says what the engine measured.
- **Hold still for the burst**, up to about two seconds in the dark. Movement is handled, but moving
  things are made from fewer frames, so they are noisier.
- **No portrait blur, and no tripod mode** with exposures of several seconds.
- **No video yet**: VIDEO hands off to the stock camera (convert those shots if you like).
- **No location in photos yet** (the app has no location permission).
- **About 12.5 MP photos**, the lenses' normal binned size. The lens test shows whether a full
  50 MP mode is available to apps.

Natural Colour:

- **Tuned by eye, not measured.** Matched photo pairs from a OnePlus 12 or 13 (the same scenes
  shot on both phones) would let the profile be fitted to the real thing. The parameters to fit
  are the hue bands at the top of `core/NaturalColour.java`.
- **It re-renders colour only.** Exposure, dynamic range and detail stay exactly as the stock
  camera made them.
- **Not yet run on a phone.** Things to watch on first use: whether ColorOS delays the background
  job, whether HDR photos still show their brighter highlights, and whether location data
  carries over.
- A photo the camera rewrites more than 8 seconds after taking it (very long night shots) may be
  converted from the earlier version.
- 50 MP photos need a few hundred MB of memory for a moment while they convert.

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

- `core/Params.java`: one edit's slider values.
- `core/Pipeline.java`: the colour and tone maths. Pure Java, thread-safe, unit-tested.
- `core/LocalMap.java`: the blurred brightness map behind regional shadows and highlights.
- `core/AutoTune.java`: the on-device analysis that proposes slider values.
- `core/NaturalColour.java`: the Natural Colour look, baked into a table. Pure Java, unit-tested.
- `core/FilmLook.java`: the camera's colour look. Pure Java, unit-tested.
- `core/Lut3D.java`: the 3D lookup table with tetrahedral interpolation.
- `auto/AutoConvert.java`: the background job (JobScheduler, triggered by new photos).
- `auto/Scanner.java`: finds new camera photos and converts the ones not handled yet.
- `auto/Converter.java`: decode, apply the table across the cores, save the copy.
- `camera/CameraActivity.java`: the camera screen.
- `camera/CameraController.java`: Camera2: preview, zoom, focus, flash, burst capture.
- `camera/Burst.java`: a photo's frames, held outside the Java heap.
- `camera/RawBurst.java`, `RawSetup.java`, `RawPolicy.java`: RAW frames, what the camera says about
  them, and which lenses they work on.
- `photo/`: the photo engine, pure Java, unit-tested. `RawFlow` and `RawMerger` make one clean
  photo from RAW frames, `Aligner` and `BurstMerger` from ordinary ones, `NightCleaner` runs the
  night network, `FilterPattern` finds red and blue on the sensor, `Glimpse` is the viewfinder's
  tiny copy, `SameScene` is the self-check, `Finisher` does noise, detail, tone and colour, `Style`
  has the dials.
- `app/src/main/cpp/`: the RAW merge and the night network in C++.
- `tools/night/`: how the night network was trained, to do it again or improve it.
- `tools/camera-test.sh`: takes photos on an emulator (run by the Camera test workflow).
- `camera/PreviewRenderer.java`: the live viewfinder, with the look applied on the GPU.
- `camera/CaptureSaver.java`: runs the engine, saves to DCIM/Camera with metadata and HDR map.
- `camera/LensCatalog.java`, `camera/LensTestActivity.java`: lenses, zoom stops, the lens test.
- `HomeActivity.java`, `CompareActivity.java`, `ui/`: settings and the before/after screens.
- `Media.java`: decoding and saving through MediaStore, metadata copying.
- `MainActivity.java`: the darkroom editor (picker, share target, preview, sliders, export).

Run the tests with `./gradlew testDebugUnitTest`.
