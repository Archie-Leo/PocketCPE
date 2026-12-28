# Quick Start Guide

This guide walks through installing and configuring **PocketCPE** without Root.

## Prerequisites

- An Android phone (Android 8.0 / API 26+, `arm64-v8a`) with an active SIM / mobile data plan.
- [Tailscale](https://tailscale.com/) installed and signed in on both the Android phone and your remote control device (phone/laptop).

## 1. Install the APK

Download or build the APK (see [`BUILD.md`](BUILD.md)) and install it:

```bash
adb install -r PocketCPE-v0.1.0-beta.apk
```

Open **PocketCPE** from the launcher once to initialize services.

## 2. Grant Required Permissions

- **Modify System Settings** (`WRITE_SETTINGS`): Required for brightness and display policies in CPE mode.
- **Usage Access** (`GET_USAGE_STATS`): Required for cellular traffic statistics and data plan progress:
  ```bash
  adb shell appops set io.github.archieleo.pocketcpe GET_USAGE_STATS allow
  ```
- **Optional Permissions**:
  - **Coarse Location**: Only if you want automatic weather location in StandBy mode (manual city search is also available).
  - **Camera & Microphone**: Only if you explicitly use home intercom features (with consent from device users).

## 3. Configure Hotspot & Tailscale

1. Configure your desired Wi-Fi hotspot SSID and password in Android system settings and enable the hotspot once.
2. Start **Tailscale** and confirm the device has a `100.64.0.0/10` Tailnet IP.
3. Configure Tailscale ACLs / Grants so only your trusted devices can access TCP port `8787`.

## 4. Access the Remote Web Dashboard

From another device in your Tailnet, open:

- HTTP (default without custom cert): `http://<device-tailnet-ip>:8787/`
- HTTPS (recommended when using your own TLS certificate; see `scripts/tools/`): `https://<your-domain>:8787/`

> **Security notice**: Never forward port `8787` to the public internet.

## 5. Enable CPE Mode

Toggle **CPE Mode** on from either the Android app or the Web dashboard. Exiting CPE mode restores your previous display and control settings.

## Optional: Smart Charging Protection (Experimental)

Smart charging is **not** part of the standard setup and is **disabled by default**. It requires compatible hardware (`dandelion` / `SGM41513`) and an optional privileged helper module — see [`modules/smart-charging/README.md`](../modules/smart-charging/README.md).

## Rollback / Uninstall

- To disable all PocketCPE management, turn off **CPE Mode** first so display settings are restored.
- You can then uninstall PocketCPE normally from Android settings or with `adb uninstall io.github.archieleo.pocketcpe`.
