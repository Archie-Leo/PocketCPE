# Changelog

## v0.1.0-beta (P8.1–P8.3 Open-Source Candidate, Unreleased)

- Reorganized phase-based development directories (`P0`–`P7`) into modular structure (`app/`, `web/`, `modules/smart-charging/`, `tests/`, `scripts/`, `docs/`).
- Excluded private research artifacts, build outputs, signing keys, raw device logs, `node_modules`, reference screenshots, and non-redistributable personal New Year theme assets (`NY01`).
- Generalized hardcoded device display name (`Redmi 9A` -> `Build.MODEL` / `PocketCPE`), manifest app label, and personal DuckDNS hostname (default empty, configurable placeholder in template scripts).
- Isolated optional experimental smart-charging helper and Magisk template under `modules/smart-charging/` (disabled by default; hardware adapter explicitly scoped to `dandelion` / `SGM41513`).
- Added cross-platform reproducible build scripts (`scripts/build.ps1`, `scripts/build.sh`) with pinned WebRTC AAR SHA256 verification and ephemeral dev keystore support.
- Added automated secret/privacy scanner (`scripts/scan-secrets.py`), APK content auditor (`scripts/audit-apk.py`), `.gitleaks.toml`, and `.github/workflows/ci.yml`.
- Completed security, privacy, and third-party license audit documentation under `docs/`.
- **Known release blocker (`BLK-01`)**: `ChargeController` auto-clears fault state after emergency safety recovery; smart charging remains experimental and disabled by default.
