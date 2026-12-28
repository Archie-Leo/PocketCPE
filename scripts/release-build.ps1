<#
.SYNOPSIS
  Build a signed PocketCPE release APK + SHA256SUMS.txt using an external keystore.
  Prompts for password securely in the local terminal (never logged, never passed on CLI).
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

# 1. Fail fast: verify keystore exists before checking toolchain / prompting password
if (-not (Test-Path -LiteralPath $Keystore)) {
  throw "Release keystore not found: $Keystore. Run scripts/init-release-keystore.ps1 first."
}
if ($KeystorePassFile -and -not (Test-Path -LiteralPath $KeystorePassFile)) {
  throw "Keystore password file not found: $KeystorePassFile"
}

# 2. Pre-flight resolve Android SDK BEFORE prompting for password
$sdkCandidates = @()
if ($env:ANDROID_SDK_ROOT) { $sdkCandidates += $env:ANDROID_SDK_ROOT }
if ($env:ANDROID_HOME) { $sdkCandidates += $env:ANDROID_HOME }
if ($env:LOCALAPPDATA) { $sdkCandidates += (Join-Path $env:LOCALAPPDATA 'Android\Sdk') }

if (-not $SdkJar) {
  foreach ($sdkRoot in $sdkCandidates) {
    foreach ($api in @('33', '34', '35')) {
      $cand = Join-Path $sdkRoot "platforms\android-$api\android.jar"
      if (Test-Path -LiteralPath $cand) { $SdkJar = $cand; break }
    }
    if ($SdkJar) { break }
  }
}
if (-not $BuildToolsDir) {
  foreach ($sdkRoot in $sdkCandidates) {
    $btParent = Join-Path $sdkRoot 'build-tools'
    if (Test-Path -LiteralPath $btParent) {
      $latest = Get-ChildItem -LiteralPath $btParent -Directory | Sort-Object Name -Descending | Select-Object -First 1
      if ($latest) { $BuildToolsDir = $latest.FullName; break }
    }
  }
}
if (-not $SdkJar -or -not (Test-Path -LiteralPath $SdkJar)) {
  throw "Android SDK platform jar not found. Set ANDROID_SDK_ROOT or pass -SdkJar <path\to\android.jar>."
}
if (-not $BuildToolsDir -or -not (Test-Path -LiteralPath $BuildToolsDir)) {
  throw "Android build-tools directory not found. Set ANDROID_SDK_ROOT or pass -BuildToolsDir <path\to\build-tools\ver>."
}
if ($WebRtcAar -and -not (Test-Path -LiteralPath $WebRtcAar)) {
  throw "WebRTC AAR not found at specified path: $WebRtcAar"
}

# Ensure JDK tools are resolvable
foreach ($tool in @('java', 'javac', 'jar')) {
  if (-not (Get-Command $tool -ErrorAction SilentlyContinue)) {
    if ($env:JAVA_HOME -and (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME "bin\$tool.exe"))) {
      $env:PATH = "$(Join-Path $env:JAVA_HOME 'bin');$env:PATH"
    } else {
      throw "Required JDK tool '$tool' not found. Set JAVA_HOME or add JDK bin directory to PATH."
    }
  }
}

$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$outApk = Join-Path $root "build/releases/PocketCPE-v$VersionName.apk"

# 3. Read password securely (never echoed, never placed on command line)
$passValue = ""
$prevEnvPass = $env:POCKETCPE_KS_PASS
try {
  if ($KeystorePassFile) {
    $passValue = (Get-Content -Raw -LiteralPath $KeystorePassFile).Trim()
    if (-not $passValue) { throw "Keystore password file is empty: $KeystorePassFile" }
  } else {
    $sec = Read-Host -Prompt "Enter keystore password" -AsSecureString
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec)
    try { $passValue = [Runtime.InteropServices.Marshal]::PtrToStringAuto($bstr) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
    if (-not $passValue) { throw "Empty password entered. Aborting." }
  }

  $env:POCKETCPE_KS_PASS = $passValue
  $params = @{
    Keystore = $Keystore
    KeystorePassEnv = 'POCKETCPE_KS_PASS'
    KeyAlias = $KeyAlias
    VersionName = $VersionName
    SdkJar = $SdkJar
    BuildToolsDir = $BuildToolsDir
    OutApk = $outApk
  }
  if ($WebRtcAar) { $params.WebRtcAar = $WebRtcAar }

  & (Join-Path $PSScriptRoot 'build.ps1') @params
  if ($LASTEXITCODE -ne 0) {
    throw "build.ps1 failed with exit code $LASTEXITCODE"
  }
} finally {
  $passValue = $null
  if ($null -eq $prevEnvPass) { Remove-Item Env:POCKETCPE_KS_PASS -ErrorAction SilentlyContinue }
  else { $env:POCKETCPE_KS_PASS = $prevEnvPass }
}

if (-not (Test-Path -LiteralPath $outApk) -or (Get-Item -LiteralPath $outApk).Length -le 0) {
  throw "Release build finished, but APK is missing or empty: $outApk"
}

$sumFile = Join-Path $root "build/releases/SHA256SUMS.txt"
$apkHash = (Get-FileHash -LiteralPath $outApk -Algorithm SHA256).Hash.ToLowerInvariant()
"$apkHash  $(Split-Path $outApk -Leaf)" | Out-File -Encoding ascii $sumFile
Write-Host "Wrote $sumFile"
