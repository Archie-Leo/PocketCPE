# Contributing to PocketCPE

Thank you for your interest in contributing to **PocketCPE**!

## Guidelines

1. **Keep Changes Focused**: Reuse existing architecture (`app/src/core/`, `app/src/media/`, `web/`, `modules/smart-charging/`). Do not introduce unnecessary heavy frameworks.
2. **Never Commit Secrets or Personal Data**:
   - No signing keystores (`.p12`, `.jks`, `.keystore`), TLS certificates/keys, Tailscale auth keys, DuckDNS tokens, personal domains/IPs, or device serials.
   - Run `python scripts/scan-secrets.py` before opening a pull request.
3. **Respect Third-Party Licenses**:
   - Do **not** copy GPL code (e.g., ACC) into PocketCPE.
   - Document any new third-party dependency or asset in `THIRD_PARTY_NOTICES.md`.
4. **Safety First for Smart Charging**:
   - Smart charging changes must keep default-off behavior, ownership protection, lease expiration, and persistent fault lockout (`FAULT_LOCKED`) intact.
   - Never add arbitrary shell execution to the privileged helper.
5. **Run Offline Tests**:
   ```powershell
   powershell -ExecutionPolicy Bypass -File scripts/run-tests.ps1
   ```

## License Note

Contributions will be licensed under the repository's finalized source license (proposed: Apache-2.0; see `LICENSE.PROPOSED`).
