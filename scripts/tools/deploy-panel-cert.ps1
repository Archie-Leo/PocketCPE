param(
  [string]$P12 = '',
  [string]$PassFile = '',
  [switch]$NoVerify
)
# 将已生成的 panel-tls.p12 / panel-tls.pass 部署到红米应用私有目录并重启 :core 加载。
# 仅临时使用 adb root 推送应用私有文件，完成后自动 adb unroot；不引入永久 root 依赖。
$ErrorActionPreference = 'Stop'
$P4 = Split-Path $PSScriptRoot -Parent
$ROOT = Split-Path $P4 -Parent
$ADB = Join-Path $ROOT 'platform-tools\adb.exe'
if (-not $P12) { $P12 = Join-Path $P4 'https\panel-tls.p12' }
if (-not $PassFile) { $PassFile = Join-Path $P4 'https\panel-tls.pass' }
if (-not (Test-Path $P12)) { throw "缺少证书文件：$P12" }
if (-not (Test-Path $PassFile)) { throw "缺少密码文件：$PassFile" }
$targetDir = '/data/user_de/0/io.github.archieleo.pocketcpe/files'
$targetP12 = "$targetDir/panel-tls.p12"
$targetPass = "$targetDir/panel-tls.pass"
Write-Output "部署 $P12 -> $targetP12"
$ErrorActionPreference = 'Continue'
& $ADB -d root 2>$null | Out-Null
Start-Sleep -Seconds 3
& $ADB -d push $P12 $targetP12 2>$null | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'adb push p12 失败' }
& $ADB -d push $PassFile $targetPass 2>$null | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'adb push pass 失败' }
$remote = 'UG=$(stat -c "%u:%g" /data/user_de/0/io.github.archieleo.pocketcpe/files); chown "$UG" /data/user_de/0/io.github.archieleo.pocketcpe/files/panel-tls.p12 /data/user_de/0/io.github.archieleo.pocketcpe/files/panel-tls.pass; chmod 600 /data/user_de/0/io.github.archieleo.pocketcpe/files/panel-tls.p12 /data/user_de/0/io.github.archieleo.pocketcpe/files/panel-tls.pass; chcon u:object_r:app_data_file:s0 /data/user_de/0/io.github.archieleo.pocketcpe/files/panel-tls.p12 /data/user_de/0/io.github.archieleo.pocketcpe/files/panel-tls.pass; ls -lZ /data/user_de/0/io.github.archieleo.pocketcpe/files/panel-tls.p12 /data/user_de/0/io.github.archieleo.pocketcpe/files/panel-tls.pass; CORE=$(pidof io.github.archieleo.pocketcpe:core); echo core=$CORE; [ -n "$CORE" ] && kill -9 $CORE; sleep 5; tail -4 /data/user_de/0/io.github.archieleo.pocketcpe/files/events'
& $ADB -d shell $remote
& $ADB -d unroot 2>$null | Out-Null
Start-Sleep -Seconds 2
if (-not $NoVerify) {
  Write-Output '等待 :core 重新监听后校验 HTTPS ...'
  Start-Sleep -Seconds 2
  $url = 'https://your-device.example.org:8787/status'
  $ok = $false
  for ($i = 0; $i -lt 4; $i++) {
    $raw = & curl.exe -sS --ssl-no-revoke --max-time 30 $url 2>$null
    if ($raw) {
      try {
        $j = $raw | ConvertFrom-Json
        Write-Output ("HTTPS 校验成功: https=$($j.https) intercom=$($j.intercom.state) net=$($j.net.overall)")
        $ok = $true; break
      } catch { }
    }
    Start-Sleep -Seconds 3
  }
  if (-not $ok) { Write-Output 'HTTPS 校验暂未通过（可能 Tailscale 中继较慢或证书未加载），请查看 events 日志' }
}
