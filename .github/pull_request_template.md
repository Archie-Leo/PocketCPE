## Summary

- What changed?
- Why is it needed?

## Checklist

- [ ] No secrets, certificates, personal IPs/domains, device serials, or private logs committed
- [ ] `python scripts/scan-secrets.py` passes
- [ ] `scripts/run-tests.ps1` passes
- [ ] Any new third-party dependency or asset is documented in `THIRD_PARTY_NOTICES.md`
- [ ] Smart charging safety boundaries (default OFF, ownership, lease, fault lockout) preserved (if touched)
