#!/usr/bin/env bash
# Installs GS1300 Home on an Android 14 emulator, drives it, takes screenshots, checks for crashes.
set -u
PKG=com.zamazmi.gs1300home
OUT=shots
mkdir -p "$OUT"
RESULT=ok

shot() { adb exec-out screencap -p > "$OUT/$1.png"; echo "shot $1"; }

tap_text() {
  for try in 1 2; do
    adb shell uiautomator dump --compressed /sdcard/ui.xml >/dev/null 2>&1
    adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1
    xy=$(python3 - "$1" <<'EOF'
import re, sys
t = sys.argv[1]
try: s = open('/tmp/ui.xml', encoding='utf-8').read()
except Exception: sys.exit()
for n in re.findall(r'<node [^>]*>', s):
    if f'text="{t}"' in n:
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
        x1, y1, x2, y2 = map(int, b.groups())
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
EOF
)
    if [ -n "$xy" ]; then adb shell input tap $xy; echo "tapped '$1' at $xy"; return 0; fi
    sleep 2
  done
  if [ -n "${2:-}" ]; then adb shell input tap $2 $3; echo "tapped '$1' at fallback $2 $3"; return 0; fi
  echo "::warning::Could not find '$1' on screen"; RESULT=fail; return 1
}

alive() {
  if adb shell pidof $PKG >/dev/null; then echo "app alive"; else echo "::error::App not running ($1)"; RESULT=fail; fi
}

adb shell wm size 1024x600
adb shell wm density 160
adb shell settings put global enable_freeform_support 1
adb shell settings put global force_resizable_activities 1
adb shell settings put secure immersive_mode_confirmations confirmed
sleep 8
adb reboot
adb wait-for-device
until [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = "1" ]; do sleep 3; done
sleep 10
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell settings get global enable_freeform_support
adb shell settings put secure immersive_mode_confirmations confirmed

adb install -r -g GS1300-Home.apk || { echo "::error::Install failed"; exit 1; }
adb shell appops set $PKG REQUEST_INSTALL_PACKAGES allow
adb logcat -c

adb shell am start -n $PKG/.MainActivity
sleep 2
shot 00_splash
sleep 8
shot 01_home
alive "after start"

# GPS: fake a moving fix (~100 km/h, velocity in knots)
for i in 1 2 3 4 5; do adb emu geo fix 101.50$i 3.10$i 30 8 54 >/dev/null; sleep 1; done
sleep 2
shot 02_gps
alive "after gps"

tap_text "Apps" 840 35 && sleep 3 && shot 03_apps_drawer
tap_text "Check update" 707 34 && sleep 3 && shot 04_check_update
alive "after update check"
tap_text "Close" 948 34; sleep 2

tap_text "YouTube" 776 490 && sleep 40 && shot 05_youtube_installer
alive "after youtube tap"

adb shell input keyevent KEYCODE_HOME; sleep 3
shot 06_home_again

# Waze-in-the-box mechanism, with our app set as the real Home screen (like on the bike)
adb shell cmd package set-home-activity $PKG/.MainActivity
adb shell input keyevent KEYCODE_HOME; sleep 4
adb shell am start -n $PKG/.MainActivity --es box_test_pkg com.google.android.deskclock
sleep 15
shot 07_box_test
# give focus back to our launcher (tap empty header area) and see if the system bars hide again
adb shell input tap 450 35; sleep 4
shot 08_box_focus_launcher
adb shell dumpsys activity activities | grep -E "Task\{" | head -8 > "$OUT/tasks_after_tap.txt"
adb shell input tap 800 150; sleep 4
shot 09_tap_speedo
adb shell dumpsys activity activities | grep -E "Task\{" | head -8 >> "$OUT/tasks_after_tap.txt"
cat "$OUT/tasks_after_tap.txt"
adb shell dumpsys window | grep -i -E "mCurrentFocus|mFocusedApp" > "$OUT/focus.txt"
adb shell dumpsys window | grep -i -A2 -E "InsetsPolicy|forceShow|mForceShowSystemBars" | head -30 >> "$OUT/focus.txt"
cat "$OUT/focus.txt"
adb shell dumpsys activity activities > "$OUT/activities.txt"
adb shell pm list features | grep -i freeform > "$OUT/features.txt"; adb logcat -d -s GS1300Box > "$OUT/boxlog.txt"; cat "$OUT/features.txt" "$OUT/boxlog.txt"
grep -i "deskclock" "$OUT/activities.txt" | grep -i -o "windowingMode=[a-z]*\|mode=[a-z]*\|bounds=[^ ]*" | head -10 > "$OUT/box_window.txt"
cat "$OUT/box_window.txt"

# Waze frame (double-tap big Waze box), using Calendar as a stand-in for Waze
# A) app not running yet
adb shell am start -n $PKG/.MainActivity --es frame_test_pkg com.google.android.calendar
sleep 15
shot 10_frame_fresh
# close the framed app with the X on its window bar -> launcher should leave the frame
adb shell input tap 983 76; sleep 5
shot 11_frame_exit
adb logcat -d -s GS1300Box > "$OUT/frame_log.txt"
cat "$OUT/frame_log.txt"
# B) app was opened full screen first (single tap), then framed
adb shell monkey -p com.google.android.calendar -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 6
shot 12_calendar_fullscreen
adb shell input keyevent KEYCODE_HOME; sleep 3
adb shell am start -n $PKG/.MainActivity --es frame_test_pkg com.google.android.calendar
sleep 12
shot 13_frame_after_fullscreen
adb shell dumpsys activity activities | grep -E "Task\{" | head -6 > "$OUT/tasks_after_frame.txt"
cat "$OUT/tasks_after_frame.txt"

# Dashboard mode (double-tap big Waze box): app full screen + BMW panel on the right
adb shell appops set $PKG SYSTEM_ALERT_WINDOW allow
adb shell input keyevent KEYCODE_HOME; sleep 3
adb shell am start -n $PKG/.MainActivity --es dash_test_pkg com.google.android.contacts
sleep 14
shot 20_dashboard
adb shell input tap 760 40; sleep 0.15; adb shell input tap 760 40; sleep 4
shot 22_fullmode
adb shell input tap 512 585; sleep 0.15; adb shell input tap 512 585; sleep 4
shot 23_back_to_small
adb shell input keyevent KEYCODE_HOME; sleep 4
shot 21_dashboard_home

adb logcat -d -b crash > "$OUT/crash.txt"
adb logcat -d -s AndroidRuntime:E > "$OUT/runtime.txt"
if grep -q "$PKG" "$OUT/crash.txt"; then echo "::error::Crash found"; cat "$OUT/crash.txt"; RESULT=fail; fi

echo "RESULT=$RESULT"
echo "$RESULT" > "$OUT/result.txt"
find "$OUT" -type f -empty -delete
[ "$RESULT" = ok ]
