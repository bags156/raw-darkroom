#!/bin/bash
# Takes real photos with the app on a running emulator and checks what was saved.
# Usage: tools/camera-test.sh app-release.apk
set -u
APK="$1"
PKG=io.github.bags156.rawdarkroom
OUT=camera-test
mkdir -p "$OUT"
FAILED=0

fail() { echo "FAIL: $*"; FAILED=1; }
count() { adb shell "ls /sdcard/DCIM/Camera 2>/dev/null | grep -c '^IMG_.*jpg$'" | tr -d '\r'; }

adb wait-for-device
adb install -r -g "$APK" || exit 1
adb shell settings put global window_animation_scale 0
# On a slow machine the emulator's own apps can freeze; their dialogs would cover the camera.
adb shell settings put global hide_error_dialogs 1
adb shell settings put secure show_first_crash_dialog 0
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb logcat -c
adb shell am start -W -n "$PKG/.camera.CameraActivity"
sleep 12
adb exec-out screencap -p > "$OUT/viewfinder.png"

# The emulator's own home screen sometimes hangs, and the system's message about it would take the
# key presses. Only that message is closed; one about our app is a failure.
clear_messages() {
  local xy
  for _ in 1 2 3; do
    adb shell dumpsys window | grep -q "Application Not Responding" || return 0
    if adb shell dumpsys window | grep "Application Not Responding" | grep -q "$PKG"; then
      fail "our app is not responding"
      return 0
    fi
    adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
    xy=$(adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep 'text="Close app"' \
      | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' | head -1)
    if [ -n "$xy" ]; then
      set -- $xy
      adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2))
      echo "closed a message about the emulator's home screen"
    fi
    sleep 3
  done
}

# shoot NAME: press the shutter, wait for a new photo, fetch it.
shoot() {
  local before after file
  clear_messages
  before=$(count); before=${before:-0}
  adb shell input keyevent KEYCODE_CAMERA
  for _ in $(seq 1 90); do
    after=$(count); after=${after:-0}
    if [ "$after" -gt "$before" ]; then break; fi
    sleep 1
  done
  sleep 1
  if [ "${after:-0}" -le "$before" ]; then
    fail "$1: no photo was saved"
    adb exec-out screencap -p > "$OUT/$1-screen.png"
    return
  fi
  file=$(adb shell "ls -t /sdcard/DCIM/Camera | grep '^IMG_.*jpg$' | head -1" | tr -d '\r')
  adb pull "/sdcard/DCIM/Camera/$file" "$OUT/$1.jpg" > /dev/null
  echo "$1: $file"
}

shoot back
shoot back-again

# The same without RAW, which many phones will use. The switch lives in the lens test; here it is
# set directly, because that screen is not open to other programs.
PREFS=/data/data/$PKG/shared_prefs/natural_colour.xml
adb shell am force-stop "$PKG"
adb root > /dev/null; sleep 3; adb wait-for-device
adb shell "sed -i 's#</map>#<boolean name=\"raw_wanted\" value=\"false\" /></map>#; s#<map />#<map><boolean name=\"raw_wanted\" value=\"false\" /></map>#' $PREFS"
adb shell am start -W -n "$PKG/.camera.CameraActivity" > /dev/null
sleep 6
shoot back-without-raw
adb shell am force-stop "$PKG"
adb shell "sed -i '/raw_wanted/s#<boolean name=\"raw_wanted\" value=\"false\" />##' $PREFS"
# Make the app misread red and blue, first in the RAW frames, then in the ordinary ones. It has to
# notice by itself, and check-photos.py compares the results with the first photo.
for fault in raw frames; do
  adb shell am force-stop "$PKG"
  adb shell "sed -i '/raw_filter_/d; /frames_exchanged_/d; s#</map>#<string name=\"test_fault\">$fault</string></map>#' $PREFS"
  adb shell am start -W -n "$PKG/.camera.CameraActivity" > /dev/null
  sleep 6
  shoot "back-fault-$fault"
  adb shell am force-stop "$PKG"
  adb shell "sed -i 's#<string name=\"test_fault\">$fault</string>##' $PREFS"
done
adb shell am start -W -n "$PKG/.camera.CameraActivity" > /dev/null
sleep 6

# Leave the app right after pressing the shutter: the photo must still be saved.
clear_messages
before=$(count)
adb shell "input keyevent KEYCODE_CAMERA; input keyevent KEYCODE_HOME"
for _ in $(seq 1 60); do
  [ "$(count)" -gt "$before" ] && break
  sleep 1
done
if [ "$(count)" -gt "$before" ]; then echo "leaving: photo kept"; else fail "leaving the app lost the photo"; fi

# The front camera, through the flip button.
adb shell am start -W -n "$PKG/.camera.CameraActivity" > /dev/null
sleep 5
adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
XY=$(adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep 'content-desc="Switch camera"' \
  | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' | head -1)
if [ -n "$XY" ]; then
  set -- $XY
  adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2))
  sleep 6
  shoot front
else
  echo "front: flip button not found, skipped"
fi

adb shell am force-stop "$PKG"
echo "--- engine speed, fresh install"
BENCH="APK=\$(pm path $PKG | cut -d: -f2); CLASSPATH=\$APK app_process \
  -Dbench.dir=/data/local/tmp \
  -Ddarkroom.engine=\$APK!/lib/\$(getprop ro.product.cpu.abi)/libengine.so / $PKG.photo.Benchmark"
adb shell "$BENCH"
echo "--- engine speed, compiled ahead"
adb shell cmd package compile -m speed -f "$PKG"
adb shell "$BENCH"
adb logcat -d > "$OUT/log.txt"
echo "--- app log"
grep -E "CaptureSaver|PreviewRenderer|AndroidRuntime|FATAL" "$OUT/log.txt" | tail -150
if grep -q "FATAL EXCEPTION" "$OUT/log.txt" && grep -A3 "FATAL EXCEPTION" "$OUT/log.txt" | grep -q "$PKG"; then
  fail "the app crashed"
fi
grep -q "fast engine" "$OUT/log.txt" || fail "the native engine is not in use"
if [ "${EXPECT_DARK:-0}" = 1 ]; then
  grep -qE "[1-3] of 3 dark frames used" "$OUT/log.txt" \
    || fail "the darker frames were not recognised or not used"
  grep -qE "RAW burst: " "$OUT/log.txt" || fail "no RAW burst was developed"
  grep -qE "normal, [1-9] short, [1-9] long frames" "$OUT/log.txt" \
    || fail "the RAW burst lacks its short or long frames"
fi
if grep -q "RAW not used" "$OUT/log.txt"; then
  echo "note: a RAW burst was set aside:"
  grep -A12 "RAW not used" "$OUT/log.txt" | head -40
fi
if grep -q "full processing failed" "$OUT/log.txt"; then
  fail "the photo engine failed and a plain frame was saved"
fi

python3 tools/check-photos.py "$OUT" || FAILED=1
exit $FAILED
