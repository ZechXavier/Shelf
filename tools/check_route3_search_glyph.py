"""Offline check for the COUI search glyph resource, not a Launcher runtime probe."""
import hashlib
import re
import subprocess
import sys
from pathlib import Path

from check_route3_slot_dex import SHA


def verify(tree, attribute):
    if re.findall(r'^\s*E:\s+(\S+)', tree, re.M) != ['vector', 'path']:
        raise ValueError('unexpected native glyph elements')
    for name in ('height', 'width'):
        if not re.search(rf':{name}\(0x[0-9a-f]+\)=20\.000000dp\s*$', tree, re.M):
            raise ValueError('unexpected native glyph size')
    match = re.search(r':fillColor\(0x[0-9a-f]+\)=\?(0x[0-9a-f]+)\s*$', tree, re.M)
    if not match or match.group(1) != attribute:
        raise ValueError('native glyph does not use expected theme attribute')
    if not re.search(r':pathData\(0x[0-9a-f]+\)="[^"]+"', tree):
        raise ValueError('missing native glyph path')


def main(apk, aapt2):
    with apk.open('rb') as f:
        if hashlib.file_digest(f, 'sha256').hexdigest() != SHA:
            raise ValueError('unrecognized Launcher firmware')
    resources = subprocess.check_output([aapt2, 'dump', 'resources', str(apk)], text=True)
    names = re.findall(r'^\s*resource (0x[0-9a-f]+) attr/couiColorSecondNeutral\s*$', resources, re.M)
    if len(names) != 1:
        raise ValueError('missing or duplicate neutral theme attribute')
    tree = subprocess.check_output([aapt2, 'dump', 'xmltree', '--file', 'res/drawable/coui_search_view_icon_normal.xml', str(apk)], text=True)
    verify(tree, names[0])
    print('OK: native COUI 20dp search vector uses expected neutral theme attribute; runtime contrast still needs verification')


if __name__ == '__main__':
    main(Path(sys.argv[1]), sys.argv[2])
