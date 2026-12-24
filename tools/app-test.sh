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
  for _ in 1 2 3 4 5 6 7 8 9 10; do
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

# slide "LABEL" PERCENT: puts a finger on a slider and leaves it at that share of its length.
slide() {
  local xy
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  xy=$(adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep -E "content-desc=\"$1\"" \
    | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' | head -1)
  [ -n "$xy" ] || { fail "no slider for $1"; return 1; }
  # shellcheck disable=SC2086
  set -- $2 $xy
  local y=$((($3 + $5) / 2)) from=$((($2 + $4) / 2)) to=$(($2 + ($4 - $2) * $1 / 100))
  adb shell input swipe $from $y $to $y 900
}

# looks: the names of the looks on offer, in the order of the strip.
looks() {
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  adb shell cat /sdcard/ui.xml | tr '>' '\n' \
    | grep -oE 'content-desc="(Slate|Bright|Earthy|Fresh|Bold|Cinema|Faded|Teal|Azure|Airy|Vivid|Moody|Cool|Rich|Golden|Dramatic|Olive|Muted|Warm)[^"]*"' \
    | sed -E 's/content-desc="([^"]*)"/\1/'
}

# Without access to photos the home screen offers two ways to one.
for p in READ_MEDIA_IMAGES ACCESS_MEDIA_LOCATION; do adb shell pm revoke $PKG android.permission.$p; done
# Icons that were made when the app was a camera still open it.
adb shell am start -W -n "$PKG/.camera.CameraActivity" | grep -E "Status|Error"
sleep 3
screen home-noaccess
wait_for "Show my photos" || fail "no way to allow photos"
adb shell am force-stop "$PKG"
for p in READ_MEDIA_IMAGES ACCESS_MEDIA_LOCATION; do adb shell pm grant $PKG android.permission.$p; done
adb shell am start -W -n "$PKG/.camera.CameraActivity" > /dev/null
sleep 4
screen home

# first: the names of the photos shown, in their order.
first() {
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep -oE 'content-desc="[^"]+\.(jpg|png)"' \
    | sed -E 's/content-desc="([^"]*)"/\1/' | head -"$1" | tr '\n' ' '
}

# search TEXT EXPECTED: the first photo found must be the expected one.
search() {
  adb shell input text "$(echo "$1" | sed 's/ /%s/g')"
  sleep 3
  local got
  got=$(first 4)
  echo "search \"$1\": $got"
  case "$got" in "$2 "*) ;; *) fail "searching $1 found $got instead of $2" ;; esac
}

tap "Search your photos"
sleep 3
screen search-open
search "cat" cat.jpg
screen search-cat
tap "Clear search"
sleep 1
for try in "cup of coffee|coffee.jpg" "Edinburgh|coffee.jpg" "july 2025|cat.jpg" "astronaut|portrait.jpg"; do
  tap "Search your photos"
  search "${try%|*}" "${try#*|}"
  screen "search-$(echo "${try%|*}" | tr ' ' '-')"
  tap "Clear search"
  sleep 1
done
adb shell am force-stop "$PKG"
adb shell am start -W -n "$PKG/.camera.CameraActivity" > /dev/null
sleep 3
tap "Search your photos"
sleep 2
screen search-again
# Back leaves the search before it leaves the app.
adb shell input text cat
sleep 1
adb shell input keyevent KEYCODE_BACK
sleep 1
adb shell input keyevent KEYCODE_BACK
sleep 2
wait_for "Search your photos" || fail "going back left the app instead of the search"
[ "$(first 9 | wc -w)" -ge 5 ] || fail "leaving the search does not show all photos"

for photo in portrait shade coffee cat; do
  before=$(count)
  if [ "$photo" = portrait ]; then
    tap "portrait.jpg"
    sleep 0.4
    screen "opening"
  else
    id=$(adb shell content query --uri content://media/external/images/media --projection _id \
      --where "\"_display_name='$photo.jpg'\"" | sed -nE 's/.*_id=([0-9]+).*/\1/p' | tail -1 | tr -d '\r')
    [ -n "$id" ] || { fail "$photo is not in the library"; continue; }
    adb shell am start -W -a android.intent.action.SEND -t image/jpeg \
      --eu android.intent.extra.STREAM "content://media/external/images/media/$id" \
      --grant-read-uri-permission -n "$PKG/.EditActivity" > /dev/null
  fi
  wait_for "Save" || fail "$photo never got ready"
  screen "edit-$photo"
  echo "$photo looks: $(looks | tr '\n' ' ')"
  if [ "$photo" = coffee ]; then
    # Another look, at half strength.
    third=$(looks | sed -n 3p)
    tap "$third"
    sleep 2
    tap "How strong the look is"
    sleep 1
    screen "slider-$photo"
    adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
    adb shell cat /sdcard/ui.xml | grep -qE 'text="(4[89]|5[012])%"' || fail "the slider is not in the middle"
    # The other controls: warmer and lighter.
    tap "Warmth"
    sleep 1
    slide "Warmer or cooler" 70
    sleep 1
    tap "Light"
    sleep 1
    slide "Lighter or darker" 65
    sleep 3
    screen "tuned-$photo"
    adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
    adb shell cat /sdcard/ui.xml | grep -q 'text="Warmth •"' || fail "warmth is not marked as changed"
    # Hold the photo: the original shows.
    adb shell input swipe 500 700 500 700 1500 &
    sleep 1
    screen "hold-$photo"
    wait
  fi
  if tap "Save"; then
    if wait_more "$before"; then
      sleep 2
      file=$(adb shell "ls -t $SAVED | head -1" | tr -d '\r')
      adb pull "$SAVED/$file" "$OUT/$photo-after.jpg" > /dev/null
      cp "test-photos/$photo.jpg" "$OUT/$photo-before.jpg"
      echo "$photo: $file"
      [ "$photo" = portrait ] && screen "saved-$photo"
      wait_for "Saved" ; adb shell cat /sdcard/ui.xml | grep -q 'text="Saved"' || fail "$photo: the button does not say Saved"
    else
      fail "$photo: nothing was saved"; screen "failed-$photo"
    fi
  fi
  tap "Close"
  sleep 1
done

# A RAW file opens like any other photo.
before=$(count)
id=$(adb shell content query --uri content://media/external/images/media --projection _id \
  --where "\"_display_name='rocket.dng'\"" | sed -nE 's/.*_id=([0-9]+).*/\1/p' | tail -1 | tr -d '\r')
if [ -z "$id" ]; then
  fail "the RAW file is not in the library"
else
  adb shell am start -W -a android.intent.action.SEND -t image/x-adobe-dng \
    --eu android.intent.extra.STREAM "content://media/external/images/media/$id" \
    --grant-read-uri-permission -n "$PKG/.EditActivity" > /dev/null
  wait_for "Save" || fail "the RAW file never got ready"
  sleep 1
  screen raw
  echo "raw looks: $(looks | tr '\n' ' ')"
  if tap "Save" && wait_more "$before"; then
    sleep 3
    adb pull "$SAVED/rocket_edited.jpg" "$OUT/rocket-after.jpg" > /dev/null || fail "no copy of the RAW file"
  else
    fail "the RAW file was not saved"; screen failed-raw
  fi
  tap "Close"
fi

# Every other kind of picture that turns up on a phone. Files: tools/make-odd-photos.py.
adb shell mkdir -p /sdcard/Pictures/Odd
adb push odd-photos/. /sdcard/Pictures/Odd/ > /dev/null
scan
sleep 4
for path in odd-photos/*; do
  file=$(basename "$path")
  key=$(echo "${file%.*}" | tr -cd 'A-Za-z0-9')
  before=$(count)
  id=$(adb shell content query --uri content://media/external/images/media --projection _id:_display_name \
    | tr -d '\r' | grep -F "_display_name=$file" | sed -nE 's/.*_id=([0-9]+).*/\1/p' | tail -1)
  if [ -z "$id" ]; then
    # Android itself does not list what is no picture.
    [ "$key" = broken ] && echo "$file: not in the library" || fail "$file is not in the library"
    continue
  fi
  adb shell am start -W -a android.intent.action.SEND -t "image/*" \
    --eu android.intent.extra.STREAM "content://media/external/images/media/$id" \
    --grant-read-uri-permission -n "$PKG/.EditActivity" > /dev/null
  if [ "$key" = broken ]; then
    sleep 4
    screen odd-broken
    adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
    adb shell cat /sdcard/ui.xml | grep -q "Could not open this photo" || fail "$file: no word that it cannot be opened"
  elif wait_for "Save" && tap "Save" && wait_more "$before"; then
    wait_for "Share"
    sleep 1
    [ "$key" = panorama ] || [ "$key" = tiny ] || [ "$key" = clear ] || [ "$key" = cut ] && screen "odd-$key"
    saved=$(adb shell "ls -t $SAVED | head -1" | tr -d '\r')
    echo "$file: $saved"
    adb pull "$SAVED/$saved" "$OUT/odd-$key-after.jpg" > /dev/null || fail "$file: no copy"
  else
    fail "$file was not edited"; screen "failed-$key"
  fi
  tap "Close"
done
adb shell am force-stop "$PKG"
adb shell am start -W -n "$PKG/.camera.CameraActivity" > /dev/null
sleep 6
screen home-odd

# New photos from the camera, by themselves.
adb shell am force-stop "$PKG"
adb shell am start -W -n "$PKG/.camera.CameraActivity" > /dev/null
sleep 2
tap "Settings"
sleep 1
if tap "Edit new photos automatically"; then
  sleep 2
  screen settings
  before=$(count)
  adb push test-photos/coffee.jpg /sdcard/DCIM/Camera/IMG_20261003_123456.jpg > /dev/null
  scan
  if wait_more "$before" && adb shell ls "$SAVED" | grep -q "IMG_20261003_123456_edited"; then
    echo "camera photo: edited by itself"
  else
    fail "a new camera photo was not edited"
  fi
fi
tap "Back"
sleep 1
tap "Edited"
sleep 3
screen home-edited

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
