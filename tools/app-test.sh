#!/bin/bash
# Uses the app on a running emulator the way a person would and checks the photos it saves.
# Expects test-photos/ from tools/make-photos.py and a finished build.
set -u
APK=app/build/outputs/apk/release/app-release.apk
PKG=io.github.bags156.rawdarkroom
SAVED=/sdcard/Pictures/RawDarkroom
OUT=app-test
mkdir -p "$OUT"
FAILED=0

fail() { echo "FAIL: $*"; FAILED=1; }
screen() { adb exec-out screencap -p > "$OUT/screen-$1.png"; }
scan() { adb shell content call --uri content://media --method scan_volume --arg external_primary > /dev/null; }
count() { adb shell "ls $SAVED 2>/dev/null | wc -l" | tr -d '\r '; }

# tap TEXT: touches the middle of whatever carries this text or description.
tap() {
  local xy
  for _ in 1 2 3 4 5 6; do
    adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
    xy=$(adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep -E "(text|content-desc)=\"$1\"" | grep 'enabled="true"' \
      | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' | head -1)
    if [ -n "$xy" ]; then
      set -- $xy
      adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2))
      return 0
    fi
    sleep 3
  done
  fail "nothing says \"$1\""
  screen "missing"
  return 1
}

# wait_for TEXT: waits until something that can be used carries this text.
wait_for() {
  for _ in 1 2 3 4 5 6; do
    adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
    adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep "text=\"$1\"" | grep -q 'enabled="true"' && return 0
    sleep 2
  done
  return 1
}

# wait_more N: waits until more than N copies are saved.
wait_more() {
  for _ in $(seq 1 90); do
    [ "$(count)" -gt "$1" ] && return 0
    sleep 1
  done
  return 1
}

adb wait-for-device
adb shell settings put global hide_error_dialogs 1
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard

echo "--- tests inside Android"
./gradlew --no-daemon connectedDebugAndroidTest > "$OUT/connected.txt" 2>&1 \
  || { fail "tests inside Android"; grep -vE "^\s*$" "$OUT/connected.txt" | tail -40;
       cat app/build/outputs/androidTest-results/connected/debug/*.xml 2>/dev/null | head -60; }
grep -E "tests on|Finished|BUILD" "$OUT/connected.txt"

adb install -r -g "$APK" || exit 1
adb shell dumpsys deviceidle whitelist +$PKG > /dev/null
adb shell "rm -rf $SAVED; mkdir -p /sdcard/Pictures/Test /sdcard/DCIM/Camera"
adb push test-photos/. /sdcard/Pictures/Test/ > /dev/null
scan
sleep 3
adb logcat -c

# Icons that were made when the app was a camera still open it.
adb shell am start -W -n "$PKG/.camera.CameraActivity" | grep -E "Status|Error"
sleep 3
screen home-new

for photo in portrait shade coffee cat; do
  id=$(adb shell content query --uri content://media/external/images/media --projection _id \
    --where "\"_display_name='$photo.jpg'\"" | sed -nE 's/.*_id=([0-9]+).*/\1/p' | tail -1 | tr -d '\r')
  [ -n "$id" ] || { fail "$photo is not in the library"; continue; }
  before=$(count)
  adb shell am start -W -a android.intent.action.SEND -t image/jpeg \
    --eu android.intent.extra.STREAM "content://media/external/images/media/$id" \
    --grant-read-uri-permission -n "$PKG/.EditActivity" > /dev/null
  sleep 1
  if [ "$photo" = coffee ] && wait_for "Save copy" && tap "How strong the edit is"; then
    # The middle of the slider. The preview has to be edited again for it.
    sleep 3
    screen "slider-$photo"
    wait_for "75%" || fail "the slider does not say 75%"
    adb logcat -d | grep -E "Darkroom *: edited 2400x1800" | wc -l | tr -d ' ' > "$OUT/edits.txt"
    [ "$(cat "$OUT/edits.txt")" -ge 2 ] || fail "the preview was not edited again"
  fi
  if tap "Save copy"; then
    screen "edit-$photo"
    if wait_more "$before"; then
      sleep 2
      file=$(adb shell "ls -t $SAVED | head -1" | tr -d '\r')
      adb pull "$SAVED/$file" "$OUT/$photo-after.jpg" > /dev/null
      cp "test-photos/$photo.jpg" "$OUT/$photo-before.jpg"
      echo "$photo: $file"
      [ "$photo" = portrait ] && screen "saved-$photo"
    else
      fail "$photo: nothing was saved"; screen "failed-$photo"
    fi
  fi
  adb shell input keyevent KEYCODE_BACK
  sleep 1
done

# New photos from the camera, by themselves.
adb shell am force-stop "$PKG"
adb shell am start -W -n "$PKG/.camera.CameraActivity" > /dev/null
sleep 2
if tap "Improve new photos from your camera automatically"; then
  sleep 3
  before=$(count)
  adb push test-photos/coffee.jpg /sdcard/DCIM/Camera/IMG_20261003_123456.jpg > /dev/null
  scan
  if wait_more "$before" && adb shell ls "$SAVED" | grep -q "IMG_20261003_123456_edited"; then
    echo "camera photo: improved by itself"
  else
    fail "a new camera photo was not improved"
  fi
fi
sleep 3
screen home-used
adb shell input swipe 500 1700 500 500 300
sleep 2
screen home-scrolled
adb shell input swipe 500 1700 500 300 300
sleep 1
tap "Open the RAW darkroom" && { sleep 2; screen raw; adb shell input keyevent KEYCODE_BACK; }

for action in SEND EDIT; do
  adb shell cmd package query-activities -a "android.intent.action.$action" -t image/jpeg \
    | grep -q "$PKG" || fail "the app is missing from the $action menu"
done
adb shell dumpsys package "$PKG" | grep -q "android.permission.CAMERA" && fail "still asks for the camera"

adb logcat -d > "$OUT/log.txt"
echo "--- app log"
grep -E " Darkroom|AndroidRuntime|FATAL" "$OUT/log.txt" | tail -60
grep -A3 "FATAL EXCEPTION" "$OUT/log.txt" | grep -q "$PKG" && fail "the app crashed"
/tmp/py/bin/python tools/check-photos.py "$OUT" || FAILED=1
exit $FAILED
