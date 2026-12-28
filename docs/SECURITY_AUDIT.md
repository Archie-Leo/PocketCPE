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
| Web Authentication | **No independent application-layer login/password authentication.** Access is restricted to trusted Tailnet members (`100.64.0.0/10`) plus `Host`/`Origin`/`X-CPE-Action: 1`. Network isolation is **not** independent user authentication. | **DOCUMENTED** |

## 2.1 Web Access Control Boundary (User Decision — P8.3.1)

- The project intentionally does **not** include a separate web login page or password authentication in `v0.1.0-beta`.
- **Trusted Tailnet members only**: Only devices admitted into the owner's Tailnet should be able to reach the management port (`8787`).
- **Use Tailscale ACLs / Grants**: Restrict access to the PocketCPE device port using Tailscale ACLs or Grants.
- **Never expose to the public internet**: Do not port-forward, reverse-proxy publicly, or bind `0.0.0.0`.
- **Honest security boundary**: Network isolation (Tailnet) is **not** equivalent to independent application-layer user identity authentication.

## 3. Release Blockers Status

### `BLK-01` (FIXED IN CODE in P8.3.1 — Physical Validation Pending)
- **Location**: `app/src/core/ChargeController.java`, `ChargeManager.java`, `Core.java`, `Panel.java`, `web/panel.html`, `web/p6.js`.
- **Fix**: Implemented persistent latched safety lockout (`FAULT_LOCKED`). Severe temperature (`≥50.0°C`), sensor, control, revoke-failure, or state-mismatch faults immediately attempt to revoke pause (`0 0`), verify readback, persist lock state across APP/`:core`/Helper/phone restarts, refuse reset while unsafe or release-unconfirmed, and require explicit manual reset (`POST /charge/reset` or Web UI button).
- **Status**: Offline regression tests passed. Smart charging remains **experimental and disabled by default** until physical device acceptance is completed.

### `BLK-02` (CLOSED BY DESIGN — Documented Trade-off)
- Per owner decision, no independent login page is added. Risks and Tailscale ACL/Grants guidance are documented clearly above and in `README.md`.

### `BLK-03` (REDUCED — AI-Generated Asset Terms Verification)
- See `docs/LICENSE_AUDIT.md`. Planet wallpapers `P01`–`P12` are recorded as AI-generated; owner to verify the generating tool's redistribution terms before public release.

## 4. Credential Rotation Reminder

No live secret keys, private certificates, DuckDNS tokens, or Tailscale auth keys were found in the migrated candidate repository. However, the original personal development repo previously contained a personal DuckDNS hostname in scripts/code (removed in `D:\PocketCPE`). If any real DuckDNS token or signing keystore was ever exposed outside local storage, rotate it before public launch.
