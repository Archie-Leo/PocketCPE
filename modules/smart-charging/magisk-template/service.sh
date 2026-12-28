#!/system/bin/sh
# PocketCPE P7.2 可选 Magisk 模块服务脚本（本阶段仅打包，不安装/不刷写）
# 独立的 root 特权服务；默认不暂停充电，只有 APP 在 CPE 模式且智能充电保护开启时才会通过令牌请求 PAUSE。
# 看门狗：helper 退出/被杀后立即拉起；helper 启动时自己会先写回 current_cmd="0 0" 恢复原厂充电管理。

MODDIR=${0%/*}
LOGDIR=/data/adb/pocketcpe-charge
mkdir -p "$LOGDIR"

i=0
while [ "$(getprop sys.boot_completed 2>/dev/null)" != "1" ] && [ "$i" -lt 60 ]; do
  sleep 2
  i=$((i + 1))
done

while true; do
  CLASSPATH="$MODDIR/helper.jar" app_process /system/bin io.github.archieleo.pocketcpe.charge.PrivilegedChargeHelper >> "$LOGDIR/helper.out" 2>&1
  sleep 1
done
