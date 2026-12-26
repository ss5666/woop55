#!/usr/bin/env bash
# Installs the DEMO build on the running emulator and saves a screenshot of each main screen at two
# window sizes: a Fold's cover screen and its unfolded inner screen. Output goes to ./shots.
set -u
APK=$(ls android/app/build/outputs/apk/demo/debug/*.apk | head -1)
PKG=com.noop.whoop.demo.debug
ACT=com.noop.ui.MainActivity
ROUTES="${SHOT_ROUTES:-today trends sleep stress workouts health calls lab more settings today_classic}"

adb install -g "$APK"
mkdir -p shots

# Warm-up launch: the demo build seeds its sample data on first start.
adb shell am start -W -n "$PKG/$ACT" --es noop.shot.route today >/dev/null
sleep 40

for mode in folded unfolded; do
  if [ "$mode" = folded ]; then
    adb shell wm size 1080x2520
  else
    adb shell wm size 1968x2184
  fi
  adb shell wm density 420
  sleep 4
  for r in $ROUTES; do
    adb shell am force-stop "$PKG"
    adb shell am start -W -n "$PKG/$ACT" --es noop.shot.route "$r" >/dev/null
    sleep 8
    adb exec-out screencap -p > "shots/${mode}_${r}_1.png"
    adb shell input swipe 540 1800 540 500 400
    sleep 2
    adb exec-out screencap -p > "shots/${mode}_${r}_2.png"
  done
done

adb shell wm size reset
adb shell wm density reset
ls -la shots
