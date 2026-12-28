# PocketCPE Architecture

## 1. Module Overview

```text
PocketCPE/
├── app/
│   ├── AndroidManifest.xml       # Package: io.github.archieleo.pocketcpe (see COMPATIBILITY.md for rename plan)
│   ├── src/core/                 # Main UI, StandBy wallpaper, Guard, Core state, HTTPS Panel, ChargeController
│   ├── src/media/                # Isolated :media process (WebRTC, adaptive video, Tailnet detection)
│   └── assets/wallpapers/        # 24 WebP wallpapers (planet + landscape), OFL fonts, licenses, CREDITS.md
├── web/                          # Mobile-first Web dashboard (HTML/CSS/JS, PWA manifest, icons)
├── modules/
│   └── smart-charging/           # Optional experimental privileged helper & Magisk template
├── tests/                        # Offline Java & JS policy test suites
├── scripts/                      # Cross-platform build, helper build, test runner, secret scan, APK audit
└── docs/                         # Architecture, security, license, compatibility & P8 report
```

## 2. Process Isolation

1. **Main Process (`io.github.archieleo.pocketcpe`)**:
   - `Start` Activity, `StandbyView`, `WallpaperView`, `CallOverlayView`.
   - Talks to `:core` via `CoreClient` -> `CoreProvider` and to `:media` via `MediaClient` -> `MediaProvider`.
2. **Core Process (`:core`)**:
   - `Boot` receiver (`LOCKED_BOOT_COMPLETED`, `BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`).
   - `Guard` foreground service, `Core` state store, `NetMonitor`, `Panel` HTTPS server (Tailnet-only).
   - `ChargeManager` / `ChargeController` (optional, disabled by default; calls `PrivilegedChargeBackend` over `127.0.0.1:18765`).
3. **Media Process (`:media`)**:
   - `MediaService` foreground service (`camera|microphone`), `WebRtcSession`, `VideoAdaptPolicy`.
   - Strictly isolated from `:core` so media crashes do not interrupt hotspot guarding.

## 3. Module Dependency Direction

```mermaid
flowchart LR
  UI["app/src/core (UI)"] --> Core["app/src/core (:core)"]
  UI --> Media["app/src/media (:media)"]
  Web["web/ (Browser UI)"] -->|HTTPS / Tailnet only| Core
  Core --> ChargeCtrl["ChargeController (disabled by default)"]
  ChargeCtrl -.->|"127.0.0.1:18765 + token"| Helper["modules/smart-charging (optional root helper)"]
  Media --> WebRTC["io.github.webrtc-sdk:android:125.6422.07"]
```

- The main APK has **zero runtime dependency on Root, Magisk, ACC, or `modules/smart-charging`**.
- `modules/smart-charging` is built and packaged separately (`scripts/build-helper.ps1`).
