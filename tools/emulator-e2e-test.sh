#!/usr/bin/env bash
# End-to-end Android TV Emulator verification suite for BilibiliTV (tv.bilibili.lite)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
if command -v adb >/dev/null 2>&1; then
    ADB="$(command -v adb)"
elif [ -x "${ANDROID_HOME:-}/platform-tools/adb" ]; then
    ADB="$ANDROID_HOME/platform-tools/adb"
elif [ -x "$HOME/Library/Android/sdk/platform-tools/adb" ]; then
    ADB="$HOME/Library/Android/sdk/platform-tools/adb"
else
    ADB="/opt/android-sdk/platform-tools/adb"
fi
APK="${APK:-$ROOT_DIR/build/BilibiliTV-1.0.0.apk}"
SHOT_DIR="${1:-$ROOT_DIR/build/emulator-shots}"
mkdir -p "$SHOT_DIR"

echo "[1/6] Waiting for emulator ADB & sys.boot_completed=1..."
"$ADB" wait-for-device
for i in $(seq 1 180); do
    boot=$("$ADB" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)
    if [ "$boot" = "1" ] && "$ADB" shell pm path android >/dev/null 2>&1; then
        echo "  Boot completed after $((i * 3))s!"
        break
    fi
    sleep 3
done

# Force landscape 960x540 160dpi TV viewport and dismiss lockscreen/ANR dialogs
"$ADB" shell wm size 960x540 || true
"$ADB" shell wm density 160 || true
"$ADB" shell settings put system accelerometer_rotation 0 || true
"$ADB" shell settings put system user_rotation 1 || true
"$ADB" shell wm dismiss-keyguard || "$ADB" shell input keyevent 82 || true
sleep 2

echo "[2/6] Installing $APK..."
"$ADB" install -r "$APK"
"$ADB" logcat -c || true

echo "[3/6] Launching MainActivity (Home Recommend Tab)..."
"$ADB" shell am start -W -n tv.bilibili.lite/.MainActivity
sleep 8
"$ADB" exec-out screencap -p > "$SHOT_DIR/01_home_recommend.png"
echo "  Saved 01_home_recommend.png"

echo "[4/6] Navigating Top Capsule Tabs via D-Pad Remote Keys (Hot -> Bangumi -> Live -> Search)..."
# Move RIGHT to Hot tab
"$ADB" shell input keyevent KEYCODE_DPAD_RIGHT
sleep 6
"$ADB" exec-out screencap -p > "$SHOT_DIR/02_hot_popular.png"
echo "  Saved 02_hot_popular.png"

# Move RIGHT to Bangumi/Cinema (PGC) tab
"$ADB" shell input keyevent KEYCODE_DPAD_RIGHT
sleep 6
"$ADB" exec-out screencap -p > "$SHOT_DIR/03_pgc_bangumi.png"
echo "  Saved 03_pgc_bangumi.png"

# Move RIGHT 3 times to Search tab (Live -> Dynamic -> Search)
"$ADB" shell input keyevent KEYCODE_DPAD_RIGHT
sleep 1
"$ADB" shell input keyevent KEYCODE_DPAD_RIGHT
sleep 1
"$ADB" shell input keyevent KEYCODE_DPAD_RIGHT
sleep 5
"$ADB" exec-out screencap -p > "$SHOT_DIR/04_search_lan_qr.png"
echo "  Saved 04_search_lan_qr.png"

echo "[5/6] Returning to Home Tab and opening VideoPlayerActivity via D-Pad..."
# Press BACK to jump straight back to Home tab, then DOWN into first video card, then CENTER/OK to play!
"$ADB" shell input keyevent KEYCODE_BACK
sleep 2
"$ADB" shell input keyevent KEYCODE_DPAD_DOWN
sleep 1
"$ADB" shell input keyevent KEYCODE_DPAD_DOWN
sleep 2
"$ADB" exec-out screencap -p > "$SHOT_DIR/05_card_focus.png"
"$ADB" shell input keyevent KEYCODE_DPAD_CENTER
sleep 12
"$ADB" exec-out screencap -p > "$SHOT_DIR/06_player_playing.png"
# Summon bottom Cinema OSD via DPAD_DOWN
"$ADB" shell input keyevent KEYCODE_DPAD_DOWN
sleep 2
"$ADB" exec-out screencap -p > "$SHOT_DIR/07_player_osd_danmaku.png"
echo "  Saved player & danmaku screenshots"

echo "[6/6] Testing LoginActivity QR Code Screen & Checking Crash Logs..."
"$ADB" shell am start -W -n tv.bilibili.lite/.LoginActivity
sleep 5
"$ADB" exec-out screencap -p > "$SHOT_DIR/08_qr_login.png"

echo "=== BiliTV Application & ExoPlayer Logcat Summary ==="
"$ADB" logcat -d | grep -iE "BiliTV|FATAL EXCEPTION|AndroidRuntime" | tail -n 60 || true
ls -lh "$SHOT_DIR"
