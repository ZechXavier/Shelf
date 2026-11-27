"""Verify native static big-folder shapes in a saved ColorOS 17.3.12 APK."""
import argparse
import hashlib
import re
import subprocess
from pathlib import Path

from check_route3_slot_dex import SHA

SHAPES = {
    'big_folder_bg_bright_without_smooth': 'oplus_folder_bg_bright',
    'big_folder_bg_dark_without_smooth': 'oplus_folder_bg_dark',
    'big_folder_bg_bright_wallpaper_without_smooth': 'folder_bg_bright_wallpaper',
    'big_folder_bg_dark_wallpaper_without_smooth': 'folder_bg_dark_wallpaper',
}


def require_shape(xml, color_id, radius_id):
    if re.findall(r'^\s*E:\s+(\w[\w-]*)', xml, re.M) != ['shape', 'solid', 'corners']:
        raise ValueError('either not a simple rectangle or requires extra renderer semantics')
    for attr, expected in [('shape', '0'), ('color', '@' + color_id), ('radius', '@' + radius_id)]:
        entries = re.findall(rf'^\s*A:\s+\S*:{attr}\(0x[0-9a-f]+\)=([^\s]+)', xml, re.M)
        if entries != [expected]:
            raise ValueError(f'missing or changed {attr} reference')


def resource_ids(dump):
    entries = re.findall(r'^\s*resource (0x[0-9a-f]+) ((?:color|drawable|dimen)/\w+)\s*$', dump, re.M)
    ids = {name: value for value, name in entries}
    required = ['color/' + name for name in SHAPES.values()] + ['drawable/' + name for name in SHAPES] + [
        'dimen/big_folder_bg_radius', 'dimen/big_folder_icon_default_size', 'dimen/big_folder_content_padding',
    ]
    if any(name not in ids for name in required):
        raise ValueError('missing native big-folder resource')
    return ids


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('apk', type=Path)
    cli.add_argument('--aapt2', default='aapt2')
    args = cli.parse_args()
    with args.apk.open('rb') as apk:
        if hashlib.file_digest(apk, 'sha256').hexdigest() != SHA:
            raise ValueError('folder resource contract is pinned to the saved Launcher APK')

    def dump(*flags):
        return subprocess.check_output([args.aapt2, 'dump', *flags, str(args.apk)], text=True)

    ids = resource_ids(dump('resources'))
    for name, color in SHAPES.items():
        shape = dump('xmltree', '--file', f'res/drawable/{name}.xml')
        require_shape(shape, ids['color/' + color], ids['dimen/big_folder_bg_radius'])
    print('OK: four native flat large-folder shapes reference OEM colors/radius; backdrop and blur not verified')


if __name__ == '__main__':
    main()
