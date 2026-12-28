#!/usr/bin/env python3
"""Automated secret and privacy scanner for PocketCPE.

Never prints matched secret values; outputs file path, line number, and rule name only.
"""
import pathlib
import re
import sys

ROOT = pathlib.Path(sys.argv[1]) if len(sys.argv) > 1 else pathlib.Path(__file__).resolve().parent.parent

SKIP_DIRS = {'.git', 'build', 'node_modules', '__pycache__'}
SKIP_EXTS = {'.png', '.webp', '.jpg', '.jpeg', '.ttf', '.woff', '.woff2', '.jar', '.aar', '.so', '.apk', '.zip', '.p12', '.jks', '.keystore'}

FORBIDDEN_EXTS = {'.p12', '.jks', '.keystore', '.pem', '.key', '.idsig'}

RULES = {
    'private_key_block': re.compile(r'-----BEGIN (?:RSA |EC |DSA |OPENSSH |ENCRYPTED )?PRIVATE KEY-----'),
    'tailscale_key': re.compile(r'\btskey-[A-Za-z0-9_-]{10,}'),
    'duckdns_personal_domain': re.compile(r'pocketcpe9a\.duckdns\.org', re.I),
    'personal_win_path': re.compile(r'[A-Za-z]:\\(?:Users\\[^\\\s"\']+|Redmi9A-CPE)', re.I),
    'newyear_asset_ref': re.compile(r'backgrounds/newyear/|NY01\.webp|喜羊羊|灰太狼'),
    'hardcoded_token_assign': re.compile(r'(?:authkey|duckdns_token|api_key|secret_key|password)\s*[:=]\s*["\'][A-Za-z0-9_\-]{12,}["\']', re.I),
    'aws_key': re.compile(r'\bAKIA[0-9A-Z]{16}\b'),
    'github_token': re.compile(r'\bgh[pousr]_[A-Za-z0-9]{20,}\b'),
}

# Allow self-references inside the scanner script itself and docs explaining excluded items
IGNORE_FILES = {'scripts/scan-secrets.py', '.gitleaks.toml'}

findings = []
for f in sorted(ROOT.rglob('*')):
    if any(part in SKIP_DIRS for part in f.parts):
        continue
    if not f.is_file():
        continue
    rel = f.relative_to(ROOT).as_posix()
    if rel in IGNORE_FILES:
        continue
    if f.suffix.lower() in FORBIDDEN_EXTS:
        findings.append((rel, 0, 'forbidden_secret_file'))
        continue
    if f.suffix.lower() in SKIP_EXTS:
        continue
    try:
        lines = f.read_text(encoding='utf-8', errors='ignore').splitlines()
    except Exception:
        continue
    for i, line in enumerate(lines, 1):
        for rule, pat in RULES.items():
            if rule == 'newyear_asset_ref' and rel.startswith('docs/'):
                continue
            if rule == 'personal_win_path' and rel.startswith('docs/'):
                continue
            if pat.search(line):
                findings.append((rel, i, rule))

if findings:
    print(f'FAIL: {len(findings)} potential secret/privacy finding(s):')
    for rel, ln, rule in findings:
        print(f'  {rel}:{ln} [{rule}]')
    sys.exit(1)

print('PASS: 0 secret/privacy findings.')
