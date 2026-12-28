param(
  [string]$Domain = 'your-device.example.org',
  [switch]$Force,
  [switch]$Deploy
)
# 检查并按 Let's Encrypt 续期窗口更新 DuckDNS 证书；有新证书时重建 PKCS12。
# 可配合 Windows 计划任务定期运行（例如每天一次）；-Deploy 需要 USB ADB 连接红米。
$ErrorActionPreference = 'Stop'
$ConfirmPreference = 'None'
$P4 = Split-Path $PSScriptRoot -Parent
$homeDir = Join-Path $P4 'https\posh-acme'
$env:POSHACME_HOME = $homeDir
$modulePath = Join-Path $P4 '.tools\PSModules\Posh-ACME\Posh-ACME.psd1'
if (-not (Test-Path $modulePath)) { throw "未找到 Posh-ACME 模块：$modulePath" }
Import-Module $modulePath -Force

Set-PAServer LE_PROD | Out-Null
$acct = Get-PAAccount -List | Select-Object -First 1
if (-not $acct) { throw '未找到生产 ACME 账户，请先运行 issue-duckdns-cert.ps1 -Mode Production' }
Set-PAAccount -ID $acct.id | Out-Null
$before = Get-PACertificate -MainDomain $Domain -ErrorAction SilentlyContinue
$oldThumb = if ($before) { "$($before.Thumbprint)" } else { '' }
if ($before) { Write-Output "当前证书: $($before.MainDomain) 到期 $($before.NotAfter) 指纹 $oldThumb" }

$submitted = Submit-Renewal -MainDomain $Domain -Force:$Force
$cert = Get-PACertificate -MainDomain $Domain
if (-not $cert) { throw '续期后未找到证书' }
$newThumb = "$($cert.Thumbprint)"
if ($newThumb -eq $oldThumb) {
  Write-Output "证书仍在有效期内，无需续期（到期 $($cert.NotAfter)）。"
  exit 0
}
Write-Output "已获得新证书: 到期 $($cert.NotAfter) 指纹 $newThumb"

$p12 = Join-Path $P4 'https\panel-tls.p12'
$passFile = Join-Path $P4 'https\panel-tls.pass'
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$backupDir = Join-Path $P4 "https\backup-renew-$stamp"
New-Item -ItemType Directory -Force $backupDir | Out-Null
foreach ($f in @($p12, $passFile)) { if (Test-Path $f) { Copy-Item $f $backupDir -Force } }

$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$bytes = New-Object byte[] 24
$rng.GetBytes($bytes)
$pass = ($bytes | ForEach-Object { $_.ToString('x2') }) -join ''
[System.IO.File]::WriteAllText($passFile, $pass, [System.Text.Encoding]::ASCII)
$fullchain = "$($cert.FullChainFile)"
$keyFile = "$($cert.KeyFile)"
if (-not (Test-Path $fullchain) -or -not (Test-Path $keyFile)) { throw "证书文件不完整：$fullchain / $keyFile" }
if (Test-Path $p12) { Remove-Item $p12 -Force }
& openssl pkcs12 -export -legacy -out $p12 -inkey $keyFile -in $fullchain -passout "file:$passFile" -name pocketcpe
if ($LASTEXITCODE -ne 0) {
  Copy-Item (Join-Path $backupDir 'panel-tls.p12') $p12 -Force -ErrorAction SilentlyContinue
  Copy-Item (Join-Path $backupDir 'panel-tls.pass') $passFile -Force -ErrorAction SilentlyContinue
  throw 'PKCS12 生成失败，已恢复原文件'
}
Write-Output "PKCS12 已更新: $p12"
if ($Deploy) {
  & (Join-Path $PSScriptRoot 'deploy-panel-cert.ps1') -P12 $p12 -PassFile $passFile
}
