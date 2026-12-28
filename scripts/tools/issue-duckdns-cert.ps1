param(
  [ValidateSet('Staging','Production')]
  [string]$Mode = 'Staging',
  [string]$Domain = 'your-device.example.org',
  [string]$DuckDomain = 'pocketcpe9a',
  [string]$TokenFile = ''
)
# 使用 Posh-ACME + DuckDNS 插件通过 Let's Encrypt DNS-01 签发证书。
# Token 从本机 DPAPI 加密文件解密到 SecureString，不打印、不落明文盘。
$ErrorActionPreference = 'Stop'
$ConfirmPreference = 'None'
$p4 = Split-Path $PSScriptRoot -Parent
if (-not $TokenFile) { $TokenFile = Join-Path $p4 'https\duckdns-token.dpapi' }
if (-not (Test-Path $TokenFile)) { throw "缺少本机加密 Token 文件：$TokenFile（请先运行 input-duckdns-token.ps1）" }
$enc = [System.IO.File]::ReadAllText($TokenFile, [System.Text.Encoding]::ASCII).Trim()
if (-not $enc) { throw 'Token 文件为空' }
$tokenSecure = ConvertTo-SecureString $enc

$homeDir = Join-Path $p4 'https\posh-acme'
New-Item -ItemType Directory -Force $homeDir | Out-Null
$env:POSHACME_HOME = $homeDir
$modulePath = Join-Path $p4 '.tools\PSModules\Posh-ACME\Posh-ACME.psd1'
if (-not (Test-Path $modulePath)) { throw "未找到 Posh-ACME 模块：$modulePath" }
Import-Module $modulePath -Force

$serverName = if ($Mode -eq 'Staging') { 'LE_STAGE' } else { 'LE_PROD' }
Set-PAServer $serverName | Out-Null
$acct = Get-PAAccount -List | Select-Object -First 1
if (-not $acct) {
  $acct = New-PAAccount -AcceptTOS -KeyLength ec-384 -Force
}
Set-PAAccount -ID $acct.id | Out-Null

$pluginArgs = @{
  DuckToken  = $tokenSecure
  DuckDomain = $DuckDomain
}
$certParams = @{
  Domain              = $Domain
  Plugin              = 'DuckDNS'
  PluginArgs          = $pluginArgs
  UseSerialValidation = $true
  CertKeyLength       = '2048'
  AcceptTOS           = $true
  Force               = $true
  DnsSleep            = 30
  ValidationTimeout   = 300
}
$cert = New-PACertificate @certParams
if (-not $cert) { throw 'New-PACertificate 未返回证书对象' }

$result = [ordered]@{
  Mode          = $Mode
  Server        = $serverName
  Domain        = $Domain
  Issuer        = "$($cert.Issuer)"
  Subject       = "$($cert.Subject)"
  SANs          = @($cert.SANs) -join ','
  NotBefore     = "$($cert.NotBefore)"
  NotAfter      = "$($cert.NotAfter)"
  Thumbprint    = "$($cert.Thumbprint)"
  CertFile      = "$($cert.CertFile)"
  KeyFile       = "$($cert.KeyFile)"
  ChainFile     = "$($cert.ChainFile)"
  FullChainFile = "$($cert.FullChainFile)"
  Folder        = "$($cert.Folder)"
}
$outFile = Join-Path $p4 "https\acme-result-$($Mode.ToLower()).json"
[System.IO.File]::WriteAllText($outFile, ($result | ConvertTo-Json -Depth 4), [System.Text.Encoding]::UTF8)
$result.GetEnumerator() | ForEach-Object { Write-Output ("{0}: {1}" -f $_.Key, $_.Value) }
