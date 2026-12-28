#!/usr/bin/env python3
"""Audit built APK entries to ensure no personal data, keys, or excluded assets are bundled."""
import pathlib
import sys
import zipfile

if len(sys.argv) < 2:
    print('Usage: audit-apk.py <path-to-apk>', file=sys.stderr)
    sys.exit(2)

apk = pathlib.Path(sys.argv[1])
if not apk.exists():
    print(f'ERROR: APK not found: {apk}', file=sys.stderr)
    sys.exit(2)

FORBIDDEN_SUBSTRINGS = [
    'newyear', 'NY01', 'local.p12', 'pass.local', '.pem', '.key',
    'pocketcpe9a', 'Redmi9A-CPE', 'p7_charge.xml',
]

with zipfile.ZipFile(apk, 'r') as z:
    names = z.namelist()
    bad = []
    for n in names:
        for s in FORBIDDEN_SUBSTRINGS:
            if s.lower() in n.lower():
                bad.append((n, s))
    wp = [n for n in names if n.startswith('assets/wallpapers/backgrounds/')]
    web = [n for n in names if n.startswith('assets/') and not n.startswith('assets/wallpapers/')]
    so = [n for n in names if n.endswith('.so')]
    print(f'APK: {apk.name} ({apk.stat().st_size} bytes, {len(names)} entries)')
    print(f'  Wallpapers: {len(wp)} files')
    print(f'  Web assets: {len(web)} files')
    print(f'  Native libs: {so}')
    if bad:
        print('FAIL: Forbidden entries found:')
        for n, s in bad:
            print(f'  {n} (matched {s})')
        sys.exit(1)
    print('PASS: APK content audit clean.')
