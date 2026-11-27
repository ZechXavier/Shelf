"""Offline structural check for the distinct ColorOS workspace and drawer icon components."""
import argparse
import hashlib
import re
import subprocess
from pathlib import Path
from zipfile import ZipFile

from check_route2_entry_dex import declarations
from check_route3_slot_dex import SHA

BASE = 'com.android.launcher3.BubbleTextView'
OPLUS = 'com.android.launcher3.OplusBubbleTextView'
LAYOUTS = {
    'app_icon': (OPLUS, 0, True),
    'all_apps_icon': (OPLUS, 1, False),
    'all_apps_icon_twoline': (BASE, 1, False),
}


def require_layout(xmltree, layout):
    expected, display, wallpaper = LAYOUTS[layout]
    elements = re.findall(r'^\s*E:\s+(\S+)', xmltree, re.M)
    if elements != [expected]:
        raise ValueError(f'{layout}: not the expected single icon view')

    def attribute(name):
        values = re.findall(rf'^\s*A:\s+[^\s]*:{name}\(0x[0-9a-f]+\)=([^\s]+)', xmltree, re.M)
        if len(values) > 1:
            raise ValueError(f'{layout}: duplicate {name}')
        return values[0] if values else None

    if attribute('iconDisplay') != str(display):
        raise ValueError(f'{layout}: wrong native icon presentation mode')
    if attribute('isTextColorByWallpaper') != ('true' if wallpaper else None):
        raise ValueError(f'{layout}: wallpaper text-color policy changed')
    if attribute('isNeedDoubleShadow') != ('true' if wallpaper else None):
        raise ValueError(f'{layout}: desktop shadow policy changed')


def require_classes(classes):
    def descriptor(name):
        return 'L' + name.replace('.', '/') + ';'

    def require_members(owner, parent, methods):
        entry = classes.get(descriptor(owner))
        if entry is None:
            raise ValueError(f'missing {owner}')
        actual_parent, declared, _ = entry
        if parent is not None and actual_parent != descriptor(parent):
            raise ValueError(f'{owner}: superclass drift')
        for name, signature in methods:
            flags = declared.get((name, signature), 0)
            if not flags & 0x1 or flags & (0x8 | 0x40 | 0x400):
                raise ValueError(f'{owner}.{name}{signature}: expected public instance implementation')

    ctor = ('<init>', '(Landroid/content/Context;Landroid/util/AttributeSet;)V')
    require_members(OPLUS, BASE, [ctor, ('setTag', '(Ljava/lang/Object;)V')])
    require_members(BASE, 'android.widget.TextView', [
        ctor, ('setIcon', '(Landroid/graphics/drawable/Drawable;)V'), ('onTouchEvent', '(Landroid/view/MotionEvent;)Z'),
        ('onAttachedToWindow', '()V'), ('onDetachedFromWindow', '()V'),
    ])
    require_members('com.android.launcher3.BubbleTextViewExtImplOplus', None, [
        ('onAttachFromWindowExitPoint', '()V'), ('onDetachedFromWindowEntryPoint', '()V'),
        ('onInterceptSetIcon', '(Landroid/graphics/drawable/Drawable;)Z'),
    ])


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('apk', type=Path)
    cli.add_argument('--aapt2', default='aapt2')
    args = cli.parse_args()
    with args.apk.open('rb') as apk:
        if hashlib.file_digest(apk, 'sha256').hexdigest() != SHA:
            raise ValueError('icon contract is pinned to the inspected Launcher 17.3.12 APK')
    with ZipFile(args.apk) as apk:
        classes = dict(member for name in apk.namelist() if re.fullmatch(r'classes(?:\d+)?\.dex', name)
                       for member in declarations(apk.read(name)))
    require_classes(classes)
    for name in LAYOUTS:
        xml = subprocess.check_output([args.aapt2, 'dump', 'xmltree', '--file', f'res/layout/{name}.xml', str(args.apk)], text=True)
        require_layout(xml, name)
    print('OK: workspace/drawer icon layouts, context constructors and lifecycle signatures; not a runtime safety claim')


if __name__ == '__main__':
    main()
