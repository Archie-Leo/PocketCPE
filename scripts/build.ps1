param(
  [string]$SdkJar = "",
  [string]$BuildToolsDir = "",
  [string]$WebRtcAar = "",
  [string]$Keystore = "",
  [string]$KeystorePass = "",
  [string]$KeystorePassFile = "",
  [string]$KeystorePassEnv = "",
  [string]$KeyAlias = "",
  [string]$VersionName = "0.1.0-beta",
  [string]$OutApk = ""
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$build = Join-Path $root 'build'
$deps = Join-Path $build 'deps'
$classesDir = Join-Path $build 'classes'
$apkWork = Join-Path $build 'apk'
$releases = Join-Path $build 'releases'
New-Item -ItemType Directory -Force $deps, $classesDir, (Join-Path $apkWork 'lib/arm64-v8a'), $releases | Out-Null

function Invoke-Checked {
  param([string]$program, [string[]]$arguments)
  & $program @arguments
  if ($LASTEXITCODE -ne 0) { throw "$program failed (exit $LASTEXITCODE)" }
}

# Resolve Android SDK (env vars or explicit params — no hardcoded personal paths)
$sdkRoot = $env:ANDROID_SDK_ROOT
if (-not $sdkRoot) { $sdkRoot = $env:ANDROID_HOME }
if (-not $SdkJar) {
  if ($sdkRoot) {
    foreach ($api in @('33', '34', '35')) {
      $cand = Join-Path $sdkRoot "platforms\android-$api\android.jar"
      if (Test-Path $cand) { $SdkJar = $cand; break }
    }
  }
}
if (-not $BuildToolsDir) {
  if ($sdkRoot) {
    $btParent = Join-Path $sdkRoot 'build-tools'
    if (Test-Path $btParent) {
      $latest = Get-ChildItem $btParent -Directory | Sort-Object Name -Descending | Select-Object -First 1
      if ($latest) { $BuildToolsDir = $latest.FullName }
    }
  }
}
if (-not $SdkJar -or -not (Test-Path $SdkJar)) {
  throw "Android SDK platform jar not found. Set ANDROID_SDK_ROOT or pass -SdkJar <path/to/android.jar>."
}
if (-not $BuildToolsDir -or -not (Test-Path $BuildToolsDir)) {
  throw "Android build-tools not found. Set ANDROID_SDK_ROOT or pass -BuildToolsDir <path/to/build-tools/ver>."
}

# WebRTC Android SDK (pinned version + SHA256, BSD-3-Clause)
$webrtcVer = '125.6422.07'
$webrtcSha = 'A0AE793A4539F0DA6FC9B71806ACE876E50B008C30C66FD2EC5EEE38EE030474'
if (-not $WebRtcAar) {
  $WebRtcAar = Join-Path $deps "webrtc-sdk-android-$webrtcVer.aar"
}
if (-not (Test-Path $WebRtcAar)) {
  Write-Host "Downloading io.github.webrtc-sdk:android:$webrtcVer ..."
  Invoke-WebRequest -Uri "https://repo1.maven.org/maven2/io/github/webrtc-sdk/android/$webrtcVer/android-$webrtcVer.aar" -OutFile $WebRtcAar
}
$actualSha = (Get-FileHash $WebRtcAar -Algorithm SHA256).Hash.ToUpperInvariant()
if ($actualSha -ne $webrtcSha) {
  throw "WebRTC AAR SHA256 mismatch! Expected $webrtcSha, got $actualSha"
}

$webrtcClasses = Join-Path $deps 'webrtc-classes.jar'
$soOut = Join-Path $apkWork 'lib/arm64-v8a/libjingle_peerconnection_so.so'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::OpenRead($WebRtcAar)
try {
  $e1 = $zip.GetEntry('classes.jar')
  [System.IO.Compression.ZipFileExtensions]::ExtractToFile($e1, $webrtcClasses, $true)
  $e2 = $zip.GetEntry('jni/arm64-v8a/libjingle_peerconnection_so.so')
  [System.IO.Compression.ZipFileExtensions]::ExtractToFile($e2, $soOut, $true)
} finally { $zip.Dispose() }

# Clean previous classes
if (Test-Path $classesDir) { Remove-Item -Recurse -Force $classesDir }
New-Item -ItemType Directory -Force $classesDir | Out-Null

# Stage combined assets (app/assets + web/) into build/assets without modifying source dirs
$stagedAssets = Join-Path $build 'assets'
if (Test-Path $stagedAssets) { Remove-Item -Recurse -Force $stagedAssets }
New-Item -ItemType Directory -Force $stagedAssets | Out-Null
Copy-Item (Join-Path $root 'app/assets/*') $stagedAssets -Recurse -Force
Copy-Item (Join-Path $root 'web/*') $stagedAssets -Recurse -Force

# Compile core + media Java sources (Java 8 bytecode)
$javaFiles = @()
$javaFiles += Get-ChildItem (Join-Path $root 'app/src/core') -Filter '*.java' | ForEach-Object { $_.FullName }
$javaFiles += Get-ChildItem (Join-Path $root 'app/src/media') -Recurse -Filter '*.java' | ForEach-Object { $_.FullName }

Write-Host "Compiling $($javaFiles.Count) Java sources ..."
Invoke-Checked javac (@('-parameters', '-encoding', 'UTF-8', '--release', '8', '-Xlint:-options', '-cp', "$SdkJar;$webrtcClasses", '-d', $classesDir) + $javaFiles)

$appJar = Join-Path $build 'app.jar'
if (Test-Path $appJar) { Remove-Item $appJar }
Invoke-Checked jar @('cf', $appJar, '-C', $classesDir, 'io')

$d8Jar = Join-Path $BuildToolsDir 'lib/d8.jar'
Invoke-Checked java @('-cp', $d8Jar, 'com.android.tools.r8.D8', '--min-api', '26', '--lib', $SdkJar, '--output', $build, $appJar, $webrtcClasses)

$aapt = Join-Path $BuildToolsDir 'aapt.exe'
$zipalign = Join-Path $BuildToolsDir 'zipalign.exe'
$apksigner = Join-Path $BuildToolsDir 'lib/apksigner.jar'

$unsigned = Join-Path $build 'unsigned.apk'
Invoke-Checked $aapt @('package', '-A', $stagedAssets, '-S', (Join-Path $root 'app/res'), '-f', '-M', (Join-Path $root 'app/AndroidManifest.xml'), '-I', $SdkJar, '-F', $unsigned)
Copy-Item (Join-Path $build 'classes.dex') (Join-Path $apkWork 'classes.dex') -Force
Push-Location $apkWork
try {
  Invoke-Checked $aapt @('add', '../unsigned.apk', 'classes.dex', 'lib/arm64-v8a/libjingle_peerconnection_so.so')
} finally { Pop-Location }

$aligned = Join-Path $build 'aligned.apk'
Invoke-Checked $zipalign @('-f', '4', $unsigned, $aligned)

# Signing: use provided release keystore, or auto-generate an ephemeral dev debug keystore
$signArgs = @('-jar', $apksigner, 'sign')
if ($Keystore) {
  $signArgs += @('--ks', $Keystore)
  if ($KeystorePassEnv) { $signArgs += @('--ks-pass', "env:$KeystorePassEnv") }
  elseif ($KeystorePassFile) { $signArgs += @('--ks-pass', "file:$KeystorePassFile") }
  elseif ($KeystorePass) { $signArgs += @('--ks-pass', "pass:$KeystorePass") }
  else { throw "Provide -KeystorePassEnv, -KeystorePassFile, or -KeystorePass when using -Keystore." }
  if ($KeyAlias) { $signArgs += @('--ks-key-alias', $KeyAlias) }
} else {
  $devKs = Join-Path $build 'dev-debug.keystore'
  if (-not (Test-Path $devKs)) {
    Write-Host "Generating ephemeral development debug keystore (do NOT use for production releases) ..."
    Invoke-Checked keytool @('-genkeypair', '-v', '-keystore', $devKs, '-storepass', 'android', '-keypass', 'android', '-alias', 'pocketcpe-dev', '-keyalg', 'RSA', '-keysize', '2048', '-validity', '365', '-dname', 'CN=PocketCPE Dev,O=Local,C=US')
  }
  $signArgs += @('--ks', $devKs, '--ks-pass', 'pass:android', '--ks-key-alias', 'pocketcpe-dev')
}

if (-not $OutApk) {
  $OutApk = Join-Path $releases "PocketCPE-v$VersionName-unsigned-dev.apk"
  if ($Keystore) { $OutApk = Join-Path $releases "PocketCPE-v$VersionName.apk" }
  else { $OutApk = Join-Path $releases "PocketCPE-v$VersionName-dev.apk" }
}
$signArgs += @('--out', $OutApk, $aligned)
Invoke-Checked java $signArgs
Invoke-Checked java @('-jar', $apksigner, 'verify', '--print-certs', $OutApk)
$hash = (Get-FileHash $OutApk -Algorithm SHA256).Hash.ToLowerInvariant()
Write-Host "Built: $OutApk"
Write-Host "SHA256: $hash"
