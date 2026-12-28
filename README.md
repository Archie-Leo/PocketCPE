<div align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/branding/logo-dark.svg">
    <source media="(prefers-color-scheme: light)" srcset="assets/branding/logo.svg">
    <img alt="PocketCPE" src="assets/branding/logo.svg" width="380">
  </picture>

  <p><strong>Turn your spare Android phone into a smart, remotely managed CPE.</strong></p>

  <p>
    <a href="README.md">English</a> · <a href="README.zh-CN.md">简体中文</a>
  </p>

  <p>
    <img alt="Planned version" src="https://img.shields.io/badge/version-v0.1.0--beta-0281FD">
    <img alt="Proposed source license" src="https://img.shields.io/badge/license-Apache--2.0%20(source)-blue">
    <img alt="Platform" src="https://img.shields.io/badge/platform-Android%208.0%2B-3DDC84">
    <img alt="Root" src="https://img.shields.io/badge/root-not%20required%20(core)-lightgrey">
  </p>
</div>

<p align="center">
  <img src="docs/images/overview.png" alt="PocketCPE Overview" width="880">
</p>

---

## Features

- **Automatic Hotspot Guard & Boot Recovery** — Keeps mobile hotspot active and automatically recovers on unexpected drops and device reboot.
- **Dedicated CPE Mode** — Separates always-on router behavior from normal phone usage, cleanly restoring previous settings on exit.
- **Tailscale-Based Remote Management** — Binds exclusively to private Tailnet addresses (`100.64.0.0/10`) with no public ports exposed.
- **Mobile-First Web Dashboard** — Clean, dark Apple-inspired interface for checking status, toggling hotspot/CPE mode, and adjusting display settings.
- **Traffic Usage & Data Plan Management** — Tracks cellular data usage, displays monthly plan progress, and alerts at 80% usage.
- **Home Intercom (View, Video Call & Voice-Only)** — Isolated WebRTC `:media` process with adaptive bitrate, hardware H.264 priority + VP8 fallback, and weak-network recovery.
- **StandBy Desktop Display** — Landscape clock, lunar calendar, auto weather (Open-Meteo), and planet/landscape wallpaper themes.
- **Night Soft-Sleep & Low-Power Display** — Configurable always-on, timed sleep, on-demand wake, and scheduled night soft-sleep window.
- **Optional Smart Charging Protection (Experimental)** — Disabled by default; 60%–80% hysteresis control with persistent fault lockout and manual reset on supported hardware.

## Showcase

<table>
  <tr>
    <td width="50%"><img src="docs/images/web-dashboard.png" alt="Web Dashboard (Demo)"></td>
    <td width="50%"><img src="docs/images/standby-mode.png" alt="StandBy Mode (Demo)"></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/images/family-call.png" alt="Home Intercom (Demo)"></td>
    <td width="50%"><img src="docs/images/smart-charging.png" alt="Smart Charging (Demo)"></td>
  </tr>
</table>

<p align="center">
  <img src="docs/images/architecture.svg" alt="PocketCPE Architecture" width="900">
</p>

## Quick Start

See the full step-by-step guide in [`docs/QUICK_START.md`](docs/QUICK_START.md) ([简体中文](docs/QUICK_START.zh-CN.md)) and build instructions in [`docs/BUILD.md`](docs/BUILD.md).

## Important Notes & Scope

- **No Root Required for Standard Features** — Hotspot guarding, CPE mode, Tailscale dashboard, traffic tracking, StandBy display, and WebRTC calls work without Root.
- **Smart Charging Is Optional & Experimental** — Requires a compatible device and an optional privileged helper module ([`modules/smart-charging/`](modules/smart-charging/README.md)). It is **disabled by default** and is **not** physical bypass charging.
- **Primary Tested Device** — Currently validated on **Redmi 9A** (`M2006C3LC` / `dandelion`, LineageOS 20 / Android 13). Other Android devices have not yet completed full compatibility verification.
- **Long-Term Magisk Deployment** — Permanent Magisk deployment and multi-day unattended stability tests are not yet verified.
- **Security Boundary** — Remote management is strictly for trusted Tailnet members. There is no separate application-layer login page in `v0.1.0-beta`; use Tailscale ACLs/Grants and never expose port `8787` to the public internet. See [`docs/SECURITY.md`](docs/SECURITY.md).
- **Audio/Video Consent** — Home intercom features (camera/microphone) must only be used with explicit consent from everyone present near the device.

## Documentation

- [Quick Start (EN)](docs/QUICK_START.md) · [快速开始 (中文)](docs/QUICK_START.zh-CN.md)
- [Build from Source](docs/BUILD.md)
- [Architecture](docs/ARCHITECTURE.md)
- [Compatibility & Limitations](docs/COMPATIBILITY.md)
- [Security Policy](docs/SECURITY.md)
- [Brand Guidelines](assets/branding/BRAND.md)
- [Contributing](CONTRIBUTING.md)
- [Third-Party Notices](THIRD_PARTY_NOTICES.md)

## License

Source code is proposed to be licensed under **Apache-2.0** (see [`LICENSE.PROPOSED`](LICENSE.PROPOSED); finalization pending release). Bundled fonts, Wikimedia Commons landscape photos, AI-generated planet wallpapers, and third-party libraries remain under their respective terms documented in [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) and [`docs/LICENSE_AUDIT.md`](docs/LICENSE_AUDIT.md).
