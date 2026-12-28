#!/bin/bash
# P3.2 系统级低功耗配置（ADB，可逆；不涉及充电节点、不删除应用、不改内核/刷新率）
# 用法：bash lowpower.sh [revert]
set -e
ADB="$(cd "$(dirname "$0")" && pwd)/../../platform-tools/adb.exe"
[ -x "$ADB" ] || ADB=adb
sh_() { "$ADB" -d shell "$1"; }
APPS="com.netease.edu.ucmooc com.netease.cloudmusic"
if [ "$1" = "revert" ]; then
  echo "[P3.2] 恢复 AppOps / 蓝牙 / 系统窗口动画"
  for p in $APPS; do
    sh_ "cmd appops set $p RUN_IN_BACKGROUND default"
    sh_ "cmd appops set $p RUN_ANY_IN_BACKGROUND default"
  done
  sh_ "svc bluetooth enable"
  sh_ "settings put global window_animation_scale 1"
  sh_ "settings put global transition_animation_scale 1"
else
  echo "[P3.2] 限制后台高耗电应用（可逆 AppOps，不卸载）"
  for p in $APPS; do
    sh_ "cmd appops set $p RUN_IN_BACKGROUND ignore"
    sh_ "cmd appops set $p RUN_ANY_IN_BACKGROUND ignore"
    sh_ "am force-stop $p"
  done
  echo "[P3.2] 关闭未使用的蓝牙（热点使用 Wi-Fi）"
  sh_ "svc bluetooth disable"
  echo "[P3.2] 关闭系统窗口/转场动画（保留 animator_duration_scale=1）"
  sh_ "settings put global window_animation_scale 0"
  sh_ "settings put global transition_animation_scale 0"
  echo "[P3.2] 完成。未改动：充电策略、CPU 调频、SELinux、刷新率、系统应用。"
fi
