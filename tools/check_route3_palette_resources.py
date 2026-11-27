"""Verify the two opaque, day/night ColorOS palette values in the inspected local APK."""
import argparse
import hashlib
import re
import subprocess
from pathlib import Path

from check_route3_slot_dex import SHA

EXPECTED = {
    'coui_color_surface': {'': '#ffffffff', 'night': '#ff1e1e1e'},
    'launcher_all_apps_icon_text_color': {'': '#ff000000', 'night': '#ffffffff'},
}


def check(dump):
    current = None
    values = {}
    for line in dump.splitlines():
        if 'resource 0x' in line:
            match = re.fullmatch(r'\s*resource 0x[\da-f]+ color/(\w+)\s*', line)
            current = match[1] if match and match[1] in EXPECTED else None
            if current is not None:
                if current in values:
                    raise ValueError(f'duplicate color: {current}')
                values[current] = {}
        elif current is not None:
            match = re.fullmatch(r'\s*\(([^)]*)\)\s+(#[\da-f]{8})\s*', line)
            if not match or match[1] in values[current]:
                raise ValueError(f'unexpected value for {current}')
            values[current][match[1]] = match[2]
    if values != EXPECTED:
        raise ValueError('verified ColorOS color roles changed')


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('apk', type=Path)
    p.add_argument('--aapt2', default='aapt2')
    args = p.parse_args()
    with args.apk.open('rb') as apk:
        if hashlib.file_digest(apk, 'sha256').hexdigest() != SHA:
            raise ValueError('color contract is for the inspected 17.3.12 artifact only')
    result = subprocess.run([args.aapt2, 'dump', 'resources', str(args.apk)], check=True, capture_output=True, text=True)
    check(result.stdout)
    print('OK: two validated opaque ColorOS color resources have day and night values; not a runtime check')


if __name__ == '__main__':
    main()
