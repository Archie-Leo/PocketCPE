# Generalization, Permissions & Compatibility

## 1. Generalization Changes Completed (P8.2)

| Item | Before (`D:\Redmi9A-CPE`) | After (`D:\PocketCPE`) |
| --- | --- | --- |
| App Display Label | `Redmi CPE` | `PocketCPE` |
| Device Name in Web API (`/status`) | Hardcoded `"Redmi 9A"` | Dynamic `Build.MODEL` (fallback `"PocketCPE Device"`) |
| Web UI Strings | Hardcoded `"Redmi 9A"` | Generic `"PocketCPE"` |
| `Panel.PUBLIC_HOSTNAME` | Hardcoded personal DuckDNS domain | Default empty `""` (configurable) |
| Helper/HTTPS Setup Scripts | Hardcoded personal DuckDNS domain | Placeholder `your-device.example.org` |
| Build Paths & SDK | Hardcoded `../sdk/android-13` relative to `P3/` | `ANDROID_SDK_ROOT` / `ANDROID_HOME` or CLI params |
| Signing Keys | Required `../local.p12` & `../pass.local` | Ephemeral dev keystore (gitignored) or user-supplied release keystore |
| Smart Charging Module | Mixed with `P7/` scripts/outputs | Isolated in `modules/smart-charging/` (optional, disabled by default) |

## 2. Not Yet Generalized (Deferred / Intentional)

- **Java Package / `applicationId`**: Kept as `io.github.archieleo.pocketcpe` in `v0.1.0-beta` candidate to avoid breaking internal IPC authorities, `SharedPreferences` paths, and `PrivilegedChargeHelper` token lookup during feature freeze. Renaming to e.g. `io.github.<org>.pocketcpe` is recommended for **P8.4/P8.5** before first public release.
- **Native ABI**: WebRTC native library currently packs `arm64-v8a` only (matches most modern Android phones; `armeabi-v7a` / `x86_64` not bundled to keep APK size ~12 MB).
- **Smart Charging Hardware Backend**: Only `dandelion` / `SGM41513` / kernel `4.19.127` (`/proc/mtk_battery_cmd/current_cmd`) is implemented. All other devices safely receive `UNSUPPORTED` and never write charging nodes.

## 3. Permissions & Safe Degradation (No Root Required)

- **Standard APK works without Root**: Hotspot guarding, CPE mode, traffic stats (requires `GET_USAGE_STATS`), Tailscale Web dashboard, StandBy wallpaper, auto weather (coarse location optional; manual city search available), and WebRTC intercom all run without Root.
- **Without `WRITE_SECURE_SETTINGS` / ADB one-time init**: System animation scaling, Bluetooth toggle, and background AppOps limits degrade gracefully (`appCanControl=false`).
- **Without `DEVICE_POWER`**: Soft screen-off only (black overlay + brightness 0).
- **Without Smart Charging Helper**: Battery monitoring stays read-only; charging remains under factory OS management.

## 4. Unverified / Pending Test Items (Do NOT Mark Passed)

- Magisk permanent deployment and cross-reboot persistence.
- 24h–72h unattended stability test on real hardware.
- Multi-device compatibility (non-MediaTek / Android 14–15 devices).
- Full physical verification of `BLK-01` latched lockout fix (not yet implemented).
