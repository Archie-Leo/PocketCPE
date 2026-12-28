# P3.2 系统级低功耗配置（ADB，可逆；不涉及充电节点、不删除应用、不改内核/刷新率）
# 用法：powershell -File lowpower.ps1            应用
#       powershell -File lowpower.ps1 -Revert    恢复
param([switch]$Revert)
$ErrorActionPreference = 'Stop'
$adb = Join-Path $PSScriptRoot '..\..\platform-tools\adb.exe'
if (-not (Test-Path $adb)) { $adb = 'adb' }
function Run([string]$cmd) {
  & $adb -d shell $cmd | Out-Host
  if ($LASTEXITCODE -ne 0) { throw "adb shell failed: $cmd" }
}
$apps = @('com.netease.edu.ucmooc', 'com.netease.cloudmusic')
if ($Revert) {
  Write-Host '[P3.2] 恢复后台应用、蓝牙与系统窗口动画设置'
  foreach ($p in $apps) {
    Run "cmd appops set $p RUN_IN_BACKGROUND default"
    Run "cmd appops set $p RUN_ANY_IN_BACKGROUND default"
  }
  Run 'svc bluetooth enable'
  Run 'settings put global window_animation_scale 1'
  Run 'settings put global transition_animation_scale 1'
  Write-Host '[P3.2] 已恢复（后台应用可能需重新打开）'
} else {
  Write-Host '[P3.2] 限制后台高耗电应用（可逆 AppOps，不卸载）'
  foreach ($p in $apps) {
    Run "cmd appops set $p RUN_IN_BACKGROUND ignore"
    Run "cmd appops set $p RUN_ANY_IN_BACKGROUND ignore"
    Run "am force-stop $p"
  }
  Write-Host '[P3.2] 关闭未使用的蓝牙（热点使用 Wi-Fi，不受影响）'
  Run 'svc bluetooth disable'
  Write-Host '[P3.2] 关闭系统窗口/转场动画（保留 animator_duration_scale=1，P3 自身动画仍生效）'
  Run 'settings put global window_animation_scale 0'
  Run 'settings put global transition_animation_scale 0'
  Write-Host '[P3.2] 完成。未改动：充电策略、CPU 调频、SELinux、刷新率、系统应用。'
}
