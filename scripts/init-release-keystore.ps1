<#
.SYNOPSIS
  Generate a dedicated long-term PKCS12 RSA-4096 release keystore OUTSIDE the repository.
  Never commit .p12, .jks, .keystore, or password files to Git.
  You will be prompted interactively by keytool to choose a strong password.
#>
param(
  [string]$KeystoreDir = (Join-Path $env:USERPROFILE '.pocketcpe-signing'),
  [string]$Alias = 'pocketcpe-release'
)
$ErrorActionPreference = 'Stop'

# Ensure keytool is available
$keytoolCmd = Get-Command keytool -ErrorAction SilentlyContinue
if (-not $keytoolCmd) {
  if ($env:JAVA_HOME) {
    $cand = Join-Path $env:JAVA_HOME 'bin\keytool.exe'
    if (Test-Path -LiteralPath $cand) { $keytoolCmd = $cand }
  }
}
if (-not $keytoolCmd) {
  throw "keytool not found. Install JDK 17+ and set JAVA_HOME or add its bin directory to PATH."
}
$keytoolExe = if ($keytoolCmd -is [System.Management.Automation.CommandInfo]) { $keytoolCmd.Source } else { [string]$keytoolCmd }

New-Item -ItemType Directory -Force -Path $KeystoreDir | Out-Null
$ks = Join-Path $KeystoreDir 'pocketcpe-release.p12'
if (Test-Path -LiteralPath $ks) {
  throw "Release keystore already exists at $ks. Refusing to overwrite."
}

Write-Host "Creating PKCS12 RSA-4096 release keystore at: $ks"
$global:LASTEXITCODE = 0
& $keytoolExe -genkeypair -v `
  -storetype PKCS12 `
  -keystore $ks `
  -alias $Alias `
  -keyalg RSA `
  -keysize 4096 `
  -validity 10950 `
  -dname "CN=PocketCPE,O=Archie-Leo,C=CN"
$genExit = $LASTEXITCODE
if ($genExit -ne 0) {
  throw "keytool -genkeypair failed with exit code $genExit. Keystore was NOT created."
}
if (-not (Test-Path -LiteralPath $ks) -or (Get-Item -LiteralPath $ks).Length -le 0) {
  throw "keytool reported success, but keystore file is missing or empty: $ks"
}

Write-Host ""
Write-Host "Keystore created successfully: $ks"
Write-Host "Back up this file to encrypted offline storage immediately."
Write-Host "Certificate fingerprint:"
$global:LASTEXITCODE = 0
& $keytoolExe -list -v -keystore $ks -alias $Alias
$listExit = $LASTEXITCODE
if ($listExit -ne 0) {
  throw "keytool -list failed with exit code $listExit. Verify your keystore password and alias."
}
