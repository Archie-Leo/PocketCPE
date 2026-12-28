param()
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$core = Join-Path $root 'app/src/core'
$media = Join-Path $root 'app/src/media/io/github/archieleo/pocketcpe'
$out = Join-Path $root 'build/test'
if (Test-Path $out) { Remove-Item -Recurse -Force $out }
New-Item -ItemType Directory -Force $out | Out-Null

function Run-Suite {
  param([string]$Name, [string[]]$Files, [string[]]$MainClasses)
  Write-Host "=== Compiling $Name ==="
  & javac '-encoding' 'UTF-8' '--release' '8' '-Xlint:-options' '-d' $out @Files
  if ($LASTEXITCODE -ne 0) { throw "javac failed for $Name" }
  foreach ($cls in $MainClasses) {
    Write-Host "--- Running $cls ---"
    & java '-cp' $out $cls
    if ($LASTEXITCODE -ne 0) { throw "Test failed: $cls" }
  }
}

$coreFiles = @(
  "$core/ModePolicy.java", "$core/BatteryPolicy.java", "$core/UiModel.java",
  "$core/PowerPolicy.java", "$core/ToggleSnapshot.java", "$core/ModeExtensions.java",
  "$core/CoreSettings.java", "$core/NetGuardPolicy.java", "$core/PanelSecurity.java",
  "$root/tests/core/ModeTest.java", "$root/tests/core/UiTest.java",
  "$root/tests/core/PowerTest.java", "$root/tests/core/CorePolicyTest.java"
)
Run-Suite 'Core Policy Tests' $coreFiles @(
  'io.github.archieleo.pocketcpe.ModeTest', 'io.github.archieleo.pocketcpe.UiTest',
  'io.github.archieleo.pocketcpe.PowerTest', 'io.github.archieleo.pocketcpe.CorePolicyTest'
)

$mediaFiles = @(
  "$media/MediaPolicy.java", "$media/FrameScalePolicy.java", "$media/VideoAdaptPolicy.java",
  "$root/tests/media/MediaPolicyTest.java"
)
Run-Suite 'Media Policy Tests' $mediaFiles @('io.github.archieleo.pocketcpe.MediaPolicyTest')

$wpFiles = @(
  "$core/UiModel.java",
  "$core/WallpaperCatalog.java", "$core/ShuffleBag.java", "$core/WallpaperTiming.java",
  "$core/WallpaperText.java", "$core/WallpaperGesturePolicy.java",
  "$core/AutoWeatherPolicy.java", "$core/WeatherModel.java",
  "$root/tests/wallpaper/WallpaperModelTest.java", "$root/tests/wallpaper/P51PolicyTest.java"
)
Run-Suite 'Wallpaper & Weather Tests' $wpFiles @(
  'io.github.archieleo.pocketcpe.WallpaperModelTest', 'io.github.archieleo.pocketcpe.P51PolicyTest'
)

$p6Files = @(
  "$core/CoreSettings.java", "$core/DisplayPolicy.java", "$core/PowerPolicy.java",
  "$root/tests/web/P6PolicyTest.java"
)
Run-Suite 'Web Display Policy Tests' $p6Files @('io.github.archieleo.pocketcpe.P6PolicyTest')

$chgFiles = @(
  "$core/ChargePolicy.java", "$core/ChargeBackend.java", "$core/ChargeController.java",
  "$root/tests/smart-charging/MockChargeBackend.java",
  "$root/tests/smart-charging/ChargeControlTest.java"
)
Run-Suite 'Smart Charging Policy Tests' $chgFiles @('io.github.archieleo.pocketcpe.ChargeControlTest')

Write-Host "ALL OFFLINE JAVA TEST SUITES PASSED"
