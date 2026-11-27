"""Verify build artifact boundaries of Shelf's standalone route-three preview."""
import argparse
from pathlib import Path
import re
import subprocess
from zipfile import ZipFile

from check_route2_entry_dex import declarations

PACKAGE = 'dev.roy.shelf.preview'
ACTIVITY = PACKAGE + '.PreviewActivity'
PREVIEW = 'Ldev/roy/shelf/preview/'
UI = 'Ldev/roy/applibrary/lsp/route3/ui/'


def generated_support(kind, members):
    # D8's debug global synthetics include missing platform API guard classes and VarHandle
    # emulation. Do not broadly allow android.* classes or a whole DEX file.
    _, methods, fields = members
    if kind.startswith('Landroid/') or kind in {'Ljava/lang/ReflectiveOperationException;', 'Ljava/lang/Record;'}:
        return not fields and len(methods) == 1 and all(access & 0x1000 for access in methods.values()) and (
            ('<clinit>', '()V') in methods or ('<init>', '()V') in methods
        )
    return kind in {
        'Ljava/lang/invoke/MethodHandles$Lookup;', 'Ljava/lang/invoke/VarHandle;',
        'Lcom/android/tools/r8/annotations/LambdaMethod;',
    }


def check_archive(archive):
    names = archive.namelist()
    if len(names) != len(set(names)):
        raise ValueError('APK contains duplicate entries')
    if any(n.startswith(('META-INF/xposed/', 'lib/')) or n in ('assets/xposed_init', 'assets/native_init') for n in names):
        raise ValueError('preview contains native libraries or framework registration')
    dex = [n for n in names if re.fullmatch(r'classes(?:\d+)?\.dex', n)]
    classes = {kind: members for n in dex for kind, members in declarations(archive.read(n))}
    if {PREVIEW + 'PreviewActivity;', UI + 'Route3ContentPage;'} - classes.keys():
        raise ValueError('preview or shared Shelf page missing from DEX')
    allowed = (PREVIEW, UI, 'Lkotlin/', 'Lkotlinx/', 'Lorg/jetbrains/annotations/', 'Lorg/intellij/lang/annotations/')
    extra = sorted(t for t, members in classes.items() if not t.startswith(allowed) and not generated_support(t, members))
    if extra:
        raise ValueError(f'non-preview classes: {extra[:5]}')


def check_manifest(tree, badging, permissions):
    if not re.search(rf"^package: name='{re.escape(PACKAGE)}' ", badging, re.M):
        raise ValueError('wrong preview package')
    if not re.search(rf"^launchable-activity: name='{re.escape(ACTIVITY)}' ", badging, re.M):
        raise ValueError('wrong preview launchable activity')
    if 'uses-permission' in permissions:
        raise ValueError('preview declares permissions')
    forbidden = {
        'provider', 'receiver', 'service', 'activity-alias', 'instrumentation', 'queries',
        'uses-permission', 'uses-permission-sdk-23', 'permission', 'meta-data',
    }
    elements = re.findall(r'^\s*E:\s+([\w-]+)', tree, re.M)
    if set(elements) & forbidden or elements.count('activity') != 1 or elements.count('intent-filter') != 1:
        raise ValueError('preview manifest contains an unexpected entrypoint or registration')
    if 'android.intent.category.HOME' in tree or 'de.robv.android.xposed.category' in tree:
        raise ValueError('preview must not be a HOME or Xposed target')


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('apk', type=Path)
    p.add_argument('--aapt2', default='aapt2')
    args = p.parse_args()

    def dump(*flags):
        return subprocess.run([args.aapt2, 'dump', *flags, str(args.apk)], check=True, capture_output=True, text=True).stdout

    check_manifest(dump('xmltree', '--file', 'AndroidManifest.xml'), dump('badging'), dump('permissions'))
    with ZipFile(args.apk) as archive:
        check_archive(archive)
    print('OK: independent preview package, one launchable Activity, no permissions or Xposed entrypoints, UI-only DEX')


if __name__ == '__main__':
    main()
