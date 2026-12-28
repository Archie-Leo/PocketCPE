# Security Policy & Architecture

## Security Boundaries

- **Tailnet-Only Access**: The embedded Web server (`Panel.java`) binds exclusively to Tailscale `100.64.0.0/10` addresses and rejects non-Tailnet peer IPs. It never binds `0.0.0.0`.
- **No Public Exposure**: Do not port-forward, reverse-proxy publicly, or expose port `8787` to the public internet.
- **No Independent Web Login in `v0.1.0-beta`**: Access relies on trusted Tailnet membership plus strict `Host`, same-origin `Origin`, and `X-CPE-Action: 1` checks on state-changing `POST` requests. Network isolation is **not** equivalent to independent application-layer user authentication.
  - **Recommended**: Use Tailscale **ACLs / Grants** to restrict which Tailnet devices may access port `8787`.
- **HTTPS / TLS**: Use your own PKCS12 certificate (no default shared keys or certs are bundled in PocketCPE).
- **Backup Disabled**: `android:allowBackup="false"` prevents extraction of private app state via backups.
- **Home Intercom Privacy**: Camera and microphone run only inside the isolated `:media` process when explicitly initiated. Always obtain consent from everyone near the device.

## Smart Charging Safety (Experimental)

- Disabled by default; standard features do **not** require Root.
- The optional privileged helper (`modules/smart-charging/`) listens only on `127.0.0.1:18765`, verifies a per-install token in constant time, accepts only fixed commands (`QUERY`/`PAUSE`/`RENEW`/`RESUME`), and **never** executes arbitrary shell commands.
- Enforces ownership tracking and 60-second leases so foreign charging control states are never overwritten.
- **Persistent Fault Lockout (`FAULT_LOCKED`)**: Severe temperature (`≥50.0°C`), sensor, control, release-failure, or state-mismatch faults immediately attempt to revoke pause (`0 0`), verify readback, persist lock state across APP/`:core`/Helper/device restarts, and require explicit manual reset (`POST /charge/reset` or Web UI button) once conditions are safe.

## Reporting a Vulnerability

Please report security issues privately to the repository maintainer instead of opening a public issue containing exploit details or personal data. Never include real certificates, tokens, Tailnet IPs, or device serials in reports.

For the detailed P8.3/P8.3.1 audit findings, see [`SECURITY_AUDIT.md`](SECURITY_AUDIT.md).
