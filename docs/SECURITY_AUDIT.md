# P8.3 Security & Privacy Audit Report

## 1. Automated Scanning & Static Checks

- **Scanner**: `scripts/scan-secrets.py` (custom rule-based scanner checking private key blocks, `tskey-`, personal DuckDNS hostname, personal Windows paths, excluded New Year asset references, hardcoded token assignments, AWS/GitHub tokens, forbidden secret file extensions).
- **Result**: `PASS: 0 secret/privacy findings.`
- **APK Content Audit**: `scripts/audit-apk.py build/releases/PocketCPE-v0.1.0-beta-dev.apk`
  - 54 entries, 24 wallpapers, 8 web assets, 1 native library (`lib/arm64-v8a/libjingle_peerconnection_so.so`).
  - `PASS: APK content audit clean.` (Zero signing keys, certificates, `newyear`/`NY01`, personal domains, or `p7_charge.xml`).
- **Gitleaks**: Not installed in the current local Windows environment; `.gitleaks.toml` and `.github/workflows/ci.yml` (`gitleaks/gitleaks-action@v2`) are configured for CI enforcement on GitHub.

## 2. Security Architecture Review

| Area | Current Implementation | Status |
| --- | --- | --- |
| Network Binding | `Panel.java` binds only to Tailscale `100.64.0.0/10` addresses, rejects non-Tailnet peer IPs, never binds `0.0.0.0`. | PASS |
| HTTPS / TLS | Uses user-supplied PKCS12 certificate (`local.p12` NOT included in repo). No shared default private key or cert bundled. | PASS |
| Host / Origin / CSRF | `PanelSecurity.java` enforces strict `Host` whitelist (default `PUBLIC_HOSTNAME=""`), same-origin `Origin`, and `X-CPE-Action: 1` on all `POST` requests. | PASS |
| Response Headers | `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`, `Cache-Control: no-store`. | PASS |
| Privileged Helper IPC | `PrivilegedChargeHelper` binds `127.0.0.1:18765`, constant-time SHA-256 token verification, fixed commands (`QUERY`/`PAUSE`/`RENEW`/`RESUME`), NO arbitrary shell execution. | PASS |
| Token Lifecycle | Per-install token in app-private `p7_charge.xml` (not bundled, gitignored, never logged). | PASS |
| Backup & Direct Boot | `android:allowBackup="false"` prevents ADB/cloud extraction of private app state. | PASS |
| Camera / Mic Permissions | Only requested/used in isolated `:media` process during explicit user-initiated calls/viewing. | PASS |
| Web Authentication | Relies on Tailnet device membership + `Host`/`Origin`/`X-CPE-Action: 1`; **no separate app-level login/bearer session** for Tailnet peers. | **REVIEW (`BLK-02`)** |

## 3. Release Blockers Found

### `BLK-01` (HIGH — Safety Recovery Auto-Reclaim in Smart Charging)
- **Location**: `app/src/core/ChargeController.java` (lines ~281–284, ~325–327)
- **Finding**: When an emergency safety recovery occurs (temperature ≥ `50.0°C` triggering `Fault.SENSOR`, or `STATE_MISMATCH` / `CONTROL` / `RELEASE` entering `ERROR_RECOVERING` and restoring `current_cmd = 0 0`), the controller automatically calls `clearFault()` on the very next `onBattery` (if temp dips below 50°C) or `tick` (once backend reports `paused=false`). If battery level is still ≥ 80%, the APP **automatically re-issues `PAUSE` (`0 1`)** without requiring explicit user acknowledgment/reset.
- **Required Mitigation**: Smart charging MUST remain **experimental and disabled by default** until a sticky/latched safety lockout (requiring manual user re-enable or cooldown/reset policy) is implemented and verified.

### `BLK-02` (MEDIUM — Web Panel Authentication Depth)
- **Location**: `app/src/core/Panel.java`
- **Finding**: Remote access security relies on Tailnet network isolation + `Host`/`Origin`/`X-CPE-Action: 1`. Any device allowed onto the same Tailnet ACL can reach the management panel without an additional user password/pairing token.
- **Recommendation**: Document Tailnet ACL scoping strongly for `v0.1.0-beta`, and consider adding an optional pairing token / session auth layer in a future release.

### `BLK-03` (HIGH — Copyright Verification for Planet Wallpapers)
- See `docs/LICENSE_AUDIT.md`.

## 4. Credential Rotation Reminder

No live secret keys, private certificates, DuckDNS tokens, or Tailscale auth keys were found in the migrated candidate repository. However, the original personal development repo previously contained a personal DuckDNS hostname in scripts/code (removed in `D:\PocketCPE`). If any real DuckDNS token or signing keystore was ever exposed outside local storage, rotate it before public launch.
