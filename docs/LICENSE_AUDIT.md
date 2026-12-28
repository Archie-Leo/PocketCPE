# Third-Party License & Copyright Audit

> **Proposed Project License**: Apache-2.0 (`LICENSE.PROPOSED`) — **NOT YET FINALIZED**. Final license selection requires owner confirmation after resolving `BLK-03` and deciding how to license bundled CC BY-SA assets.

## 1. Code & Library Dependencies

| Component | Version | License | Copied/Modified | Compatibility with Apache-2.0 |
| --- | --- | --- | --- | --- |
| `io.github.webrtc-sdk:android` | `125.6422.07` | BSD-3-Clause | Unmodified AAR (`classes.jar` + `libjingle_peerconnection_so.so`) | **Compatible** (retain copyright/notice in `THIRD_PARTY_NOTICES.md`) |
| Tailscale client | User-installed | BSD-3-Clause (OSS) / Commercial Terms | Not bundled | Compatible (external dependency) |
| Open-Meteo API | Runtime HTTPS | API Terms (CC BY 4.0 attribution recommended) | Not bundled | Compatible (attribution recommended) |
| Magisk | User-installed (optional) | GPL-3.0 | Not bundled, not auto-installed | Compatible (separate optional user-installed host tool) |
| ACC (Advanced Charging Controller) | Conceptual reference | GPL-3.0 | **Zero code copied** | Compatible (clean-room design) |

## 2. Fonts (Bundled)

| Font | License | Compatibility |
| --- | --- | --- |
| Baloo 2 ExtraBold (static instance) | SIL OFL 1.1 | Compatible with bundling (keep OFL notice, do not sell font standalone) |
| Resource Han Rounded CN (UI subset) | SIL OFL 1.1 | Compatible with bundling (keep OFL notice) |
| Barlow Condensed, Bodoni Moda, Inter, Varela Round | SIL OFL 1.1 | Compatible with bundling (keep OFL notice) |

## 3. Wallpapers & Visual Assets

| Asset Set | Status | License | Notes |
| --- | --- | --- | --- |
| New Year Theme (`NY01.webp`) | **EXCLUDED** | Unlicensed third-party IP (Pleasant Goat & Big Big Wolf) | Excluded from `D:\PocketCPE` and candidate APK; retained only in personal `D:\Redmi9A-CPE`. |
| Reference Screenshots / Mockups | **EXCLUDED** | N/A | Excluded from `D:\PocketCPE`. |
| Landscape (`L01`–`L12`) | **INCLUDED (separate license notice)** | CC0 / Public Domain / CC BY 2.0–4.0 / **CC BY-SA 3.0–4.0** | All Wikimedia Commons sources documented in `app/assets/wallpapers/CREDITS.md`. **Important**: CC BY-SA adapted images remain under CC BY-SA, not Apache-2.0. |
| Planet (`P01`–`P12`) | **INCLUDED (AI-generated)** | AI-generated asset (tool terms to be verified) | Project owner confirmed `P01`–`P12` are AI-generated. Existing images and layouts are retained without replacement. No fabricated source URLs or OSS licenses are assigned; confirm the generation tool's Terms of Service allow open-source redistribution prior to public release. |

## 4. Apple / Brand Assets Check

- `web/apple-touch-icon.png` is a project-generated PNG icon (1327 bytes) named after the standard HTML `<link rel="apple-touch-icon">` convention — not an Apple trademark asset.
- No Apple official screenshots, SF Symbols, or proprietary fonts are bundled.

## 5. License Blocker & Decision Options

### `BLK-03` (Updated — AI-Generated Planet Wallpapers Terms Check)
- `P01`–`P12` are recorded in `app/assets/wallpapers/CREDITS.md` and `THIRD_PARTY_NOTICES.md` as **AI-generated assets** confirmed by the project owner.
- Remaining action before public launch: project owner verifies that the specific AI generation service's Terms of Service permit public/open-source redistribution.

### License Scope Recommendation for Owner Confirmation
- Adopt **Apache-2.0** for **source code** (Java, JS/CSS/HTML, scripts), while explicitly noting in `LICENSE` / `THIRD_PARTY_NOTICES.md` that:
  - Fonts remain under **SIL OFL 1.1**.
  - Wikimedia Commons landscape wallpapers remain under their respective **CC0 / PD / CC BY / CC BY-SA** licenses.
  - WebRTC SDK remains under **BSD-3-Clause**.
