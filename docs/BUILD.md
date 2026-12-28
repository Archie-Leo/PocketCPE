# Build from Source

PocketCPE uses lightweight, reproducible shell/PowerShell build scripts (no Gradle required).

## Requirements

- **JDK 17+** (tested with JDK 21, targeting Java 8 bytecode via `--release 8`)
- **Android SDK** (`platforms/android-33` or `34`/`35`) and **build-tools** (`34.0.0` or newer)
- Environment variable `ANDROID_SDK_ROOT` (or `ANDROID_HOME`) pointing to your Android SDK directory
- Internet access on first build (or provide `-WebRtcAar` / `WEBRTC_AAR`) to fetch the pinned WebRTC AAR:
  - `io.github.webrtc-sdk:android:125.6422.07` (BSD-3-Clause)
  - Verified SHA256: `A0AE793A4539F0DA6FC9B71806ACE876E50B008C30C66FD2EC5EEE38EE030474`

## Windows (PowerShell)

```powershell
# Development build (auto-generates ephemeral debug keystore in build/, gitignored)
powershell -ExecutionPolicy Bypass -File scripts/build.ps1

# Release-signed build (provide your own keystore; NEVER commit keys)
powershell -ExecutionPolicy Bypass -File scripts/build.ps1 `
  -Keystore path\to\release.p12 `
  -KeystorePassFile path\to\pass.txt
```

Output: `build/releases/PocketCPE-v0.1.0-beta-dev.apk` (or `PocketCPE-v0.1.0-beta.apk`).

## Linux / macOS

```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk
bash scripts/build.sh
```

## Optional: Smart Charging Helper

```powershell
powershell -ExecutionPolicy Bypass -File scripts/build-helper.ps1
```

Outputs `build/releases/pocketcpe-charge-helper.jar` and `pocketcpe-charge-helper-magisk-experimental.zip`.

## Tests & Verification

```powershell
# Offline Java policy/unit tests
powershell -ExecutionPolicy Bypass -File scripts/run-tests.ps1

# Secret / privacy scan
python scripts/scan-secrets.py

# APK content audit
python scripts/audit-apk.py build/releases/PocketCPE-v0.1.0-beta-dev.apk
```
