#!/usr/bin/env bash
# Mac / Linux 局域网自动发现 NVIDIA SHIELD TV 并一键安装启动 哔哩哔哩 TV
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
if [ -f "$SCRIPT_DIR/BilibiliTV-1.0.0.apk" ]; then
    APK="$SCRIPT_DIR/BilibiliTV-1.0.0.apk"
elif [ -f "$SCRIPT_DIR/../build/BilibiliTV-1.0.0.apk" ]; then
    APK="$SCRIPT_DIR/../build/BilibiliTV-1.0.0.apk"
elif [ -f "$HOME/Downloads/BilibiliTV-1.0.0.apk" ]; then
    APK="$HOME/Downloads/BilibiliTV-1.0.0.apk"
else
    echo "未找到 BilibiliTV-1.0.0.apk，请先下载到 ~/Downloads 目录或传入 APK 路径作为参数。"
    exit 1
fi
[ -n "${1:-}" ] && [ -f "${1:-}" ] && APK="$1"

if command -v adb >/dev/null 2>&1; then
    ADB="$(command -v adb)"
elif [ -x "$HOME/Library/Android/sdk/platform-tools/adb" ]; then
    ADB="$HOME/Library/Android/sdk/platform-tools/adb"
elif [ -x "/opt/homebrew/bin/adb" ]; then
    ADB="/opt/homebrew/bin/adb"
else
    echo "未检测到 adb，请先在 Mac 终端执行: brew install --cask android-platform-tools"
    exit 1
fi

TARGET_IP="${SHIELD_IP:-}"

# 1. 若未指定 IP，先检查当前已连接的 adb 设备
if [ -z "$TARGET_IP" ]; then
    EXISTING=$("$ADB" devices | awk 'NR>1 && $2=="device" {print $1; exit}')
    if [ -n "$EXISTING" ]; then
        echo ">>> 检测到已连接的 Android TV 设备: $EXISTING"
        TARGET_IP="$EXISTING"
    fi
fi

# 2. 自动扫描本机局域网内开放 5555 (ADB 网络调试) 端口的 NVIDIA SHIELD TV
if [ -z "$TARGET_IP" ]; then
    LOCAL_IP=$(ipconfig getifaddr en0 2>/dev/null || ipconfig getifaddr en1 2>/dev/null || hostname -I 2>/dev/null | awk '{print $1}' || true)
    PREFIX=$(echo "$LOCAL_IP" | awk -F. 'NF==4 {print $1"."$2"."$3}')
    if [ -n "$PREFIX" ]; then
        echo ">>> 正在扫描局域网 ${PREFIX}.1-254 寻找开启网络调试 (5555) 的 SHIELD TV..."
        FOUND_FILE="$(mktemp)"
        for i in $(seq 1 254); do
            ip="${PREFIX}.${i}"
            [ "$ip" = "$LOCAL_IP" ] && continue
            (nc -G 1 -w 1 -z "$ip" 5555 >/dev/null 2>&1 && echo "$ip" >> "$FOUND_FILE") &
            if [ $((i % 64)) -eq 0 ]; then wait; fi
        done
        wait
        if [ -s "$FOUND_FILE" ]; then
            TARGET_IP="$(head -n 1 "$FOUND_FILE"):5555"
            echo ">>> 发现局域网电视设备: $TARGET_IP"
        fi
        rm -f "$FOUND_FILE"
    fi
fi

if [ -z "$TARGET_IP" ]; then
    echo "未自动扫到开放 5555 端口的设备，请确认 SHIELD TV 已开启「开发者选项 -> 网络调试」，或手动运行:"
    echo "  SHIELD_IP=192.168.x.x bash $0"
    exit 1
fi

case "$TARGET_IP" in
    *:*) ;;
    *.*.*.*) TARGET_IP="${TARGET_IP}:5555" ;;
esac

if echo "$TARGET_IP" | grep -q ":"; then
    "$ADB" connect "$TARGET_IP"
fi

echo ">>> 正在向 $TARGET_IP 安装 $APK ..."
"$ADB" -s "$TARGET_IP" install -r "$APK"
echo ">>> 正在 SHIELD TV 上启动 哔哩哔哩 TV ..."
"$ADB" -s "$TARGET_IP" shell am start -n tv.bilibili.lite/.MainActivity
echo ">>> 安装并启动成功！"
