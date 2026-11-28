"""Check the shipped manual Launcher Demo's boundaries. Does not install or run it."""
import argparse
import re
import subprocess
from pathlib import Path
from zipfile import ZipFile

from check_route2_entry_dex import declarations

PACKAGE = 'dev.roy.shelf.route3lab'
ACTIVITY = PACKAGE + '.LabActivity'
PROVIDER = 'io.github.libxposed.service.XposedProvider'
PREFIX = 'META-INF/xposed/'
METADATA = {
    'java_init.list': [PACKAGE + '.HostLabEntry'],
    'scope.list': ['com.android.launcher'],
    'module.prop': ['minApiVersion=102', 'targetApiVersion=102', 'staticScope=true', 'exceptionMode=protective'],
}
REQUIRED = {
    'Ldev/roy/shelf/route3lab/HostLabEntry;',
    'Ldev/roy/shelf/route3lab/HostLabPanel;',
    'Ldev/roy/applibrary/lsp/route3/catalog/Route3CatalogPageBinding;',
    'Ldev/roy/applibrary/lsp/route3/ui/Route3ContentPage;',
}
FORBIDDEN = {'AppLibraryModule', 'LauncherCategoryPageHooker', 'Route3PlatformLaunch',
             'Route3OemTerminalInput', 'Route3WindowExperiment', 'Route3WorkspaceTerminalRead'}


def check_classes(classes):
    if not REQUIRED <= classes:
        raise ValueError('missing Demo entry or shared catalog/content classes')
    for name in classes:
        owner = name.removesuffix(';').rsplit('/', 1)[-1].split('$', 1)[0]
        if owner in FORBIDDEN or name.startswith(('Ldev/roy/applibrary/lsp/route2/', 'Lio/github/libxposed/api/')):
            raise ValueError(f'unexpected bundled class: {name}')


def check_archive(archive):
    names = archive.namelist()
    if len(names) != len(set(names)):
        raise ValueError('duplicate APK entries')
    if {n for n in names if n.startswith(PREFIX)} != {PREFIX + n for n in METADATA}:
        raise ValueError('unexpected modern Xposed metadata entries')
    for name, expected in METADATA.items():
        if archive.read(PREFIX + name).decode().split() != expected:
            raise ValueError(f'unexpected contents of {name}')
    if any(n.startswith('lib/') or n in ('assets/xposed_init', 'assets/native_init') for n in names):
        raise ValueError('native library or legacy Xposed entry present')
    classes = set()
    for name in names:
        if not re.fullmatch(r'classes(?:\d+)?\.dex', name):
            continue
        for cls, _ in declarations(archive.read(name)):
            if cls in classes:
                raise ValueError(f'duplicate DEX declaration: {cls}')
            classes.add(cls)
    check_classes(classes)


def check_manifest(tree, badging, permissions):
    if not re.search(rf"^package: name='{re.escape(PACKAGE)}' ", badging, re.M):
        raise ValueError('wrong Demo package')
    if not re.search(rf"^launchable-activity: name='{re.escape(ACTIVITY)}' ", badging, re.M):
        raise ValueError('wrong Demo launcher Activity')
    elements = re.findall(r'^\s*E:\s+([\w-]+)', tree, re.M)
    forbidden = {'permission', 'service', 'receiver', 'activity-alias', 'instrumentation', 'meta-data'}
    if set(elements) & forbidden or any(x.startswith('uses-permission') for x in elements) or 'uses-permission' in permissions:
        raise ValueError('unexpected Demo registration or permission')
    if any(elements.count(name) != 1 for name in ('activity', 'provider', 'intent-filter')):
        raise ValueError('unexpected Demo component count')
    if 'android.intent.category.HOME' in tree:
        raise ValueError('Demo must not be a HOME handler')
    if f'name(0x01010003)="{PROVIDER}"' not in tree or f'authorities(0x01010018)="{PACKAGE}.XposedService"' not in tree:
        raise ValueError('unexpected Demo provider')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', type=Path)
    parser.add_argument('--aapt2', default='aapt2')
    args = parser.parse_args()

    def dump(*flags):
        return subprocess.check_output([args.aapt2, 'dump', *flags, str(args.apk)], text=True)

    check_manifest(dump('xmltree', '--file', 'AndroidManifest.xml'), dump('badging'), dump('permissions'))
    with ZipFile(args.apk) as archive:
        check_archive(archive)
    print('OK: independent manual Demo, Launcher-only Xposed scope, shared catalog/content, no legacy entry or gesture/launch adapter')


if __name__ == '__main__':
    main()
