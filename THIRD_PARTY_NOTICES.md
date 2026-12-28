# Third-Party Notices

This document lists third-party components, libraries, fonts, APIs, and media assets referenced or bundled by the PocketCPE open-source candidate (`v0.1.0-beta`).

## 1. Runtime & Build Libraries

| Name | Version | Source | License | Modified | Redistribution & Attribution |
| --- | --- | --- | --- | --- | --- |
| WebRTC Android SDK (`io.github.webrtc-sdk:android`) | `125.6422.07` | Maven Central (`https://repo1.maven.org/maven2/io/github/webrtc-sdk/android/125.6422.07/android-125.6422.07.aar`) | BSD-3-Clause | No (extracts `classes.jar` & `libjingle_peerconnection_so.so`) | Retain copyright, license conditions, disclaimer; do not use author names for endorsement. Pinned SHA256: `A0AE793A4539F0DA6FC9B71806ACE876E50B008C30C66FD2EC5EEE38EE030474`. |

## 2. Fonts (Bundled under `app/assets/wallpapers/fonts/`)

| Name | Source | License | Modified | License File |
| --- | --- | --- | --- | --- |
| Baloo 2 ExtraBold | Google Fonts (The Baloo 2 Project Authors, 2019) | SIL OFL 1.1 | Static ExtraBold instance generated from variable font | `app/assets/wallpapers/licenses/OFL-Baloo2.txt` |
| Resource Han Rounded CN | GitHub (`CyanoHao/Resource-Han-Rounded`) | SIL OFL 1.1 | UI subset (`RhrRounded-Bold-ui.ttf`, `RhrRounded-Medium-ui.ttf`) | `app/assets/wallpapers/licenses/ResourceHanRounded-OFL.txt` |
| Barlow Condensed | Google Fonts | SIL OFL 1.1 | No | `app/assets/wallpapers/fonts/barlow-condensed-OFL.txt` |
| Bodoni Moda | Google Fonts | SIL OFL 1.1 | No | `app/assets/wallpapers/fonts/bodoni-moda-OFL.txt` |
| Inter | Google Fonts | SIL OFL 1.1 | No | `app/assets/wallpapers/fonts/inter-OFL.txt` |
| Varela Round | Google Fonts | SIL OFL 1.1 | No | `app/assets/wallpapers/licenses/VarelaRound-OFL.txt` |

## 3. Wallpaper Assets (Bundled under `app/assets/wallpapers/backgrounds/`)

- **Landscape Theme (`L01`–`L12`)**: Wikimedia Commons photographs resized/cropped to 1600×720 WebP. Licenses include CC0, Public Domain, CC BY 2.0/3.0/4.0, and **CC BY-SA 3.0/4.0**. Full attribution and source URLs are maintained in [`app/assets/wallpapers/CREDITS.md`](app/assets/wallpapers/CREDITS.md).
  - Note: **CC BY-SA** images require ShareAlike licensing for adapted image works; keep asset licensing clearly separated from source code licensing (or replace with CC0/CC-BY-only assets before final release).
- **Planet Theme (`P01`–`P12`)**: Confirmed by the project owner as **AI-generated assets**. Kept unmodified in `app/assets/wallpapers/backgrounds/{horizon,classic,minimal}/`. Do not attribute to third-party photography licenses; the project owner must confirm the generating tool's redistribution terms before public release (see `docs/LICENSE_AUDIT.md`).

## 4. External Services / Integrations (No Code Bundled)

| Name | Usage | License / Terms |
| --- | --- | --- |
| Tailscale | User-installed VPN for Tailnet private networking (`100.64.0.0/10`) | Not bundled; client software governed by Tailscale terms / BSD-3-Clause (OSS client) |
| Open-Meteo API | Runtime HTTPS weather & geocoding queries | Not bundled; API terms (`CC BY 4.0` attribution recommended for non-commercial use) |
| Magisk | Optional user-installed root framework for experimental smart charging | Not bundled, not auto-installed |
| ACC (Advanced Charging Controller) | Conceptual reference only (no GPL code copied) | **Zero GPL code copied into PocketCPE** |

## 5. Excluded Assets

- **New Year theme (`NY01` / Pleasant Goat and Big Big Wolf)**: Strictly excluded from the public repository and public APK.
- **UI reference screenshots / brand mockups**: Excluded from the public repository.
