<#
.SYNOPSIS
  Build a signed PocketCPE release APK + SHA256SUMS.txt using an external keystore.
  Prompts for password interactively if -KeystorePassFile is not provided.
#>
param(
  [string]$Keystore = (Join-Path $env:USERPROFILE '.pocketcpe-signing\pocketcpe-release.p12'),
  [string]$KeystorePassFile = "",
  [string]$KeyAlias = 'pocketcpe-release',
  [string]$VersionName = '0.1.0-beta',
  [string]$SdkJar = "",
  [string]$BuildToolsDir = "",
  [string]$WebRtcAar = ""
)
$ErrorActionPreference = 'Stop'
if (-not (Test-Path $Keystore)) {
  throw "Release keystore not found: $Keystore. Run scripts/init-release-keystore.ps1 first."
}
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$outApk = Join-Path $root "build/releases/PocketCPE-v$VersionName.apk"

$passArg = ""
if ($KeystorePassFile) {
  $passArg = (Get-Content -Raw $KeystorePassFile).Trim()
} else {
  $sec = Read-Host -Prompt "Enter keystore password" -AsSecureString
  $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec)
  try { $passArg = [Runtime.InteropServices.Marshal]::PtrToStringAuto($bstr) }
  finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
}

try {
  $params = @{
    Keystore = $Keystore
    KeystorePass = $passArg
    KeyAlias = $KeyAlias
    VersionName = $VersionName
    OutApk = $outApk
  }
  if ($SdkJar) { $params.SdkJar = $SdkJar }
  if ($BuildToolsDir) { $params.BuildToolsDir = $BuildToolsDir }
  if ($WebRtcAar) { $params.WebRtcAar = $WebRtcAar }
  & (Join-Path $PSScriptRoot 'build.ps1') @params
  if ($LASTEXITCODE -ne 0) { throw "build.ps1 failed" }
} finally {
  $passArg = $null
}

$sumFile = Join-Path $root "build/releases/SHA256SUMS.txt"
$apkHash = (Get-FileHash $outApk -Algorithm SHA256).Hash.ToLowerInvariant()
"$apkHash  $(Split-Path $outApk -Leaf)" | Out-File -Encoding ascii $sumFile
Write-Host "Wrote $sumFile"
