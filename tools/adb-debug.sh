#!/bin/sh
# 一键导出电视端 哔哩哔哩 TV 运行诊断日志与最近崩溃栈
set -e
PKG="tv.bilibili.lite"
OUT="bilitv-debug-$(date +%Y%m%d-%H%M%S).log"

echo "=== BilibiliTV ADB Diagnostics ===" > "$OUT"
adb shell getprop ro.product.model >> "$OUT" 2>&1 || true
adb shell getprop ro.build.version.release >> "$OUT" 2>&1 || true
echo "--- App Log File ---" >> "$OUT"
adb shell "cat /sdcard/Android/data/$PKG/files/logs/bilitv.log 2>/dev/null || run-as $PKG cat cache/last_crash.txt 2>/dev/null || true" >> "$OUT"
echo "--- Recent Logcat ---" >> "$OUT"
adb logcat -d -t 400 | grep -iE "BiliTV|ExoPlayer|AndroidRuntime" >> "$OUT" 2>&1 || true
echo "Saved diagnostic log to $OUT"
