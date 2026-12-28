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
New-Item -ItemType Directory -Force $KeystoreDir | Out-Null
$ks = Join-Path $KeystoreDir 'pocketcpe-release.p12'
if (Test-Path $ks) {
  throw "Release keystore already exists at $ks. Refusing to overwrite."
}
Write-Host "Creating PKCS12 RSA-4096 release keystore at: $ks"
& keytool -genkeypair -v `
  -storetype PKCS12 `
  -keystore $ks `
  -alias $Alias `
  -keyalg RSA `
  -keysize 4096 `
  -validity 10950 `
  -dname "CN=PocketCPE,O=Archie-Leo,C=CN"
if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
Write-Host ""
Write-Host "Keystore created. Back up '$ks' to encrypted offline storage immediately."
Write-Host "Certificate fingerprint:"
& keytool -list -v -keystore $ks -alias $Alias
