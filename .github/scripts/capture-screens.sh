#!/usr/bin/env bash
# Installs the DEMO build on the running emulator and saves a screenshot of each main screen at two
# window sizes: a Fold's cover screen and its unfolded inner screen. Output goes to ./shots.
set -u
APK=$(ls android/app/build/outputs/apk/demo/debug/*.apk | head -1)
PKG=com.noop.whoop.demo.debug
ACT=com.noop.ui.MainActivity
ROUTES="${SHOT_ROUTES:-today places workout_live workout_rest workout_summary trends sleep stress workouts health calls lab more settings today_classic}"

adb install -g "$APK"
# Match the phone: dark theme.
adb shell cmd uimode night yes
mkdir -p shots

# Warm-up launch: the demo build seeds its sample data on first start.
adb shell am start -W -n "$PKG/$ACT" --es noop.shot.route today >/dev/null
sleep 40

for mode in folded unfolded; do
  # The emulator's panel is 1080x1920, so sizes are kept within 1920. Widths match a Fold: about
  # 411dp folded and 731dp unfolded at this density.
  if [ "$mode" = folded ]; then
    adb shell wm size 1080x1920
  else
    adb shell wm size 1920x1920
  fi
  adb shell wm density 420
  sleep 4
  for r in $ROUTES; do
    adb shell am force-stop "$PKG"
    adb shell am start -W -n "$PKG/$ACT" --es noop.shot.route "$r" >/dev/null
    sleep 8
    adb exec-out screencap -p > "shots/${mode}_${r}_1.png"
    for page in 2 3; do
      adb shell input swipe 540 1350 540 300 500
      sleep 2
      adb exec-out screencap -p > "shots/${mode}_${r}_${page}.png"
    done
  done
done

adb shell wm size reset
adb shell wm density reset
ls -la shots
