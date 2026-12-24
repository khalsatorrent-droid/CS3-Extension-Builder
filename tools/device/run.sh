#!/usr/bin/env bash
# Runs every device test on the connected phone or emulator, each on its own so that one crash does
# not hide the rest. Results (pictures, notes, logs, captures) land in $OUT.
#   tools/device/run.sh [name pattern]
set -u
PKG=com.khalsatorrent.cs3builder; OUT=${OUT:-device-out}; PATTERN=${1:-.}
SRC=app/src/androidTest/java/com/khalsatorrent/cs3builder/DeviceTest.kt
mkdir -p "$OUT/logs"; : > "$OUT/summary.txt"
adb() { timeout -k 5 120 adb "$@"; }  # a stuck emulator must not hold everything up
adb install -r -g app/build/outputs/apk/debug/app-debug.apk || exit 1
adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk || exit 1
for s in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $s 0; done
adb shell settings put global hide_error_dialogs 1  # "Pixel Launcher isn't responding" on slow machines
adb shell settings put secure immersive_mode_confirmations confirmed
adb shell svc power stayon true; adb shell wm dismiss-keyguard
# A machine that has just started is busy for minutes, and then everything "isn't responding"
for i in $(seq 1 30); do load=$(adb shell cat /proc/loadavg | cut -d. -f1); [ "${load:-0}" -lt 4 ] && break; sleep 5; done
failed=0
for t in $(grep -oE '@Test fun [a-z0-9A-Z_]+' "$SRC" | awk '{print $3}' | grep -E "$PATTERN"); do
  adb logcat -c 2>/dev/null
  for try in 1 2; do
    timeout -k 5 240 adb shell am instrument -w -r -e class "$PKG.DeviceTest#$t" "$PKG.test/androidx.test.runner.AndroidJUnitRunner" > "$OUT/logs/$t.txt" 2>&1
    adb logcat -d -v brief '*:W' DeviceTest:I chromium:I ActivityManager:I 2>/dev/null | grep -v "Scheduling restart of crashed" | tail -500 > "$OUT/logs/$t.logcat.txt"
    # Android closes our app along with Google Play services when it updates those: not our crash
    grep -qE "Killing .*$PKG.*(depends on provider|dying proc)|stop com.google.android" "$OUT/logs/$t.logcat.txt" && ! grep -q '^OK (1 test)' "$OUT/logs/$t.txt" && [ $try = 1 ] && { echo "again $t (closed by the system)" >> "$OUT/summary.txt"; continue; }
    break
  done
  if grep -q '^OK (1 test)' "$OUT/logs/$t.txt"; then echo "PASS $t" >> "$OUT/summary.txt"
  else
    failed=$((failed+1)); echo "FAIL $t  $(grep -m1 -A3 'INSTRUMENTATION_STATUS: stack=' "$OUT/logs/$t.txt" | tr '\n' ' ' | cut -c1-600)" >> "$OUT/summary.txt"
  fi
  # Crashes and freezes count even when the test itself did not notice
  adb logcat -d -b crash 2>/dev/null | grep -A14 "Process: $PKG" | head -40 > "$OUT/logs/$t.crash.txt"; [ -s "$OUT/logs/$t.crash.txt" ] || rm "$OUT/logs/$t.crash.txt"
  adb logcat -d 2>/dev/null | grep -E "ANR in $PKG|Skipped [0-9]{3,} frames" >> "$OUT/logs/$t.slow.txt"; [ -s "$OUT/logs/$t.slow.txt" ] || rm "$OUT/logs/$t.slow.txt"
  adb logcat -b crash -c 2>/dev/null
done
adb exec-out run-as $PKG tar c -C files out 2>/dev/null | tar x -C "$OUT" 2>/dev/null
if [ "$PATTERN" = monkey ]; then
  MONKEY=${MONKEY:-5000}
  adb logcat -c; adb logcat -b crash -c 2>/dev/null
  for seed in 11 22 33; do
    adb shell am force-stop $PKG
    timeout -k 5 400 adb shell monkey -p $PKG -s $seed --throttle 60 --pct-syskeys 0 --pct-appswitch 3 --kill-process-after-error -v "$MONKEY" > "$OUT/logs/monkey-$seed.txt" 2>&1
    if grep -qE "CRASH|NOT RESPONDING" "$OUT/logs/monkey-$seed.txt"; then failed=$((failed+1)); echo "FAIL monkey-$seed $(grep -m1 -A4 -E 'CRASH|NOT RESPONDING' "$OUT/logs/monkey-$seed.txt" | tr '\n' ' ' | cut -c1-600)" >> "$OUT/summary.txt"; else echo "PASS monkey-$seed" >> "$OUT/summary.txt"; fi
  done
  adb logcat -d -b crash > "$OUT/logs/monkey.crash.txt" 2>/dev/null
fi
if [ "$PATTERN" != monkey ] && echo "$PATTERN" | grep -q b; then
  # The system closes apps in the background; coming back must show the same page and requests
  shot() { adb exec-out screencap -p > "$OUT/out/$1.png"; }
  adb shell am force-stop $PKG; adb shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 6
  adb shell uiautomator dump /sdcard/u.xml >/dev/null; B=$(adb shell cat /sdcard/u.xml | grep -oE 'resource-id="[^"]*etUrl"[^>]*bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"' | grep -oE '[0-9]+' | tail -4 | tr '\n' ' '); set -- $B
  adb shell input tap $((($1+$3)/2)) $((($2+$4)/2)); sleep 2; adb shell input text http://lab.test/second; adb shell input keyevent 66; sleep 6; shot death-1-before
  adb shell input keyevent 3; sleep 3; adb shell am kill $PKG; sleep 2; adb shell pidof $PKG > "$OUT/logs/death.txt"
  adb shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 7; shot death-2-after
  adb shell uiautomator dump /sdcard/u.xml >/dev/null; adb shell cat /sdcard/u.xml > "$OUT/logs/death.xml"
  if grep -q 'text="http://lab.test/second"' "$OUT/logs/death.xml"; then echo "PASS death" >> "$OUT/summary.txt"; else failed=$((failed+1)); echo "FAIL death (page not back after the system closed the app)" >> "$OUT/summary.txt"; fi
fi
cat "$OUT/summary.txt"; echo "$failed failed"
exit 0
