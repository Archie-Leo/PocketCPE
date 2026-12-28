#!/bin/bash
# P4 实机测试前设备准备（通过 USB ADB，仅本机配置检查/修正）
set -e
cd "$(dirname "$0")/../.."
ADB="${ADB:-platform-tools/adb.exe}"
echo "[1/5] 设备连接检查"
"$ADB" -d shell 'getprop ro.product.device'
echo "[2/5] 关闭系统摄像头/麦克风隐私开关（应用权限已由用户授予）"
"$ADB" -d shell 'cmd sensor_privacy disable 0 camera; cmd sensor_privacy disable 0 microphone; dumpsys sensor_privacy | grep -A4 "sensor="'
echo "[3/5] 检查应用权限"
"$ADB" -d shell 'dumpsys package io.github.archieleo.pocketcpe | grep -E "CAMERA: granted|RECORD_AUDIO: granted|versionCode"'
echo "[4/5] 唤醒并打开 PocketCPE 界面（会以可见界面初始化媒体前台服务）"
"$ADB" -d shell 'input keyevent KEYCODE_WAKEUP; sleep 1; wm dismiss-keyguard; sleep 1; am start -n io.github.archieleo.pocketcpe/.Start >/dev/null; sleep 2; ps -A -o pid,args | grep io.github.archieleo.pocketcpe | grep -v grep'
echo "[5/5] 状态检查（DuckDNS HTTPS 域名，需电脑 Tailscale 在线并连接红米热点）"
IP=$("$ADB" -d shell 'ip -o -4 addr show tun1' | sed -n 's/.*inet \([0-9.]*\)\/.*/\1/p' | head -1)
URL="${P4_URL:-https://your-device.example.org:8787/}"
echo "Tailnet IP=$IP  URL=$URL"
OUT=$(curl -sS --ssl-no-revoke --max-time 30 "${URL}status" || true)
if [ -n "$OUT" ]; then
  echo "$OUT" | python -c "import sys,json; x=json.load(sys.stdin); print('https=',x.get('https'),'intercomEnabled=',x.get('intercomEnabled'),'state=',(x.get('intercom') or {}).get('state'),'ap=',x.get('ap'),'net=',(x.get('net') or {}).get('overall'))"
else
  echo "状态检查超时或失败：请确认电脑 Tailscale 在线、已连接红米热点后重试"
fi
