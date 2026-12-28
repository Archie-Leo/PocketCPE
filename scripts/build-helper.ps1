param(
  [string]$SdkJar = "",
  [string]$BuildToolsDir = ""
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$modDir = Join-Path $root 'modules/smart-charging'
$helperSrc = Join-Path $modDir 'helper/src/io/github/archieleo/pocketcpe/charge/PrivilegedChargeHelper.java'
$hbuild = Join-Path $root 'build/smart-charging'
$classes = Join-Path $hbuild 'classes'
$dexDir = Join-Path $hbuild 'dex'
$outDir = Join-Path $root 'build/releases'
New-Item -ItemType Directory -Force $classes, $dexDir, $outDir | Out-Null

$sdkRoot = $env:ANDROID_SDK_ROOT
if (-not $sdkRoot) { $sdkRoot = $env:ANDROID_HOME }
if (-not $SdkJar -and $sdkRoot) {
  foreach ($api in @('33', '34', '35')) {
    $cand = Join-Path $sdkRoot "platforms\android-$api\android.jar"
    if (Test-Path $cand) { $SdkJar = $cand; break }
  }
}
if (-not $BuildToolsDir -and $sdkRoot) {
  $btParent = Join-Path $sdkRoot 'build-tools'
  if (Test-Path $btParent) {
    $latest = Get-ChildItem $btParent -Directory | Sort-Object Name -Descending | Select-Object -First 1
    if ($latest) { $BuildToolsDir = $latest.FullName }
  }
}
if (-not $SdkJar -or -not (Test-Path $SdkJar)) { throw "Set ANDROID_SDK_ROOT or pass -SdkJar." }
if (-not $BuildToolsDir -or -not (Test-Path $BuildToolsDir)) { throw "Set ANDROID_SDK_ROOT or pass -BuildToolsDir." }

javac -encoding UTF-8 --release 8 -Xlint:-options -d $classes $helperSrc
if ($LASTEXITCODE -ne 0) { throw "javac failed" }
$classesJar = Join-Path $hbuild 'helper-classes.jar'
if (Test-Path $classesJar) { Remove-Item $classesJar }
jar cf $classesJar -C $classes '.'
if ($LASTEXITCODE -ne 0) { throw "jar failed" }
java -cp (Join-Path $BuildToolsDir 'lib/d8.jar') com.android.tools.r8.D8 --min-api 26 --lib $SdkJar --output $dexDir $classesJar
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

$py = @'
import pathlib, sys, zipfile
root = pathlib.Path(sys.argv[1])
dex = root / "build" / "smart-charging" / "dex" / "classes.dex"
out = root / "build" / "releases"
jar_out = out / "pocketcpe-charge-helper.jar"
with zipfile.ZipFile(jar_out, "w", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
mod = root / "modules" / "smart-charging" / "magisk-template"
zip_out = out / "pocketcpe-charge-helper-magisk-experimental.zip"
with zipfile.ZipFile(zip_out, "w", zipfile.ZIP_DEFLATED) as z:
    for src, arc, mode in [
        (mod / "module.prop", "module.prop", 0o644),
        (mod / "service.sh", "service.sh", 0o755),
        (jar_out, "helper.jar", 0o644),
    ]:
        data = src.read_bytes().replace(b"\r\n", b"\n") if arc.endswith(".sh") else src.read_bytes()
        info = zipfile.ZipInfo(arc)
        info.date_time = (2026, 12, 28, 0, 0, 0)
        info.compress_type = zipfile.ZIP_DEFLATED
        info.external_attr = (0o100000 | mode) << 16
        z.writestr(info, data)
print(jar_out)
print(zip_out)
'@
$py | Out-File -Encoding utf8 (Join-Path $hbuild 'pkg.py')
python -I (Join-Path $hbuild 'pkg.py') $root
if ($LASTEXITCODE -ne 0) { throw "package failed" }
