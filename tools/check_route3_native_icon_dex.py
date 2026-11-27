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


def require_material_contract(classes):
    model = 'Lcom/android/launcher3/model/data/ItemInfoWithIcon;'
    bitmap = 'Lcom/android/launcher3/icons/BitmapInfo;'
    fast = 'Lcom/android/launcher3/icons/FastBitmapDrawable;'
    oplus = 'Lcom/oplus/icons/OplusFastBitmapDrawable;'
    factory = ('newIcon', '(Landroid/content/Context;I)' + fast)
    for owner, field, field_type, flags in (
        (model, 'bitmap', bitmap, 0x1),
        (bitmap, 'icon', 'Landroid/graphics/Bitmap;', 0x11),
        (bitmap, 'badgeInfo', bitmap, 0x1),
        (bitmap, 'flags', 'I', 0x1),
        (bitmap, 'mUserHandle', 'Landroid/os/UserHandle;', 0x1),
    ):
        if classes.get(owner, (None, {}, {}))[2].get((field, field_type)) != flags:
            raise ValueError(f'{owner}.{field}: unexpected material field or lifetime')
    for owner, method, flags in ((model, factory, 0x1), (bitmap, factory, 0x1),
                                  (bitmap, ('isNullOrLowRes', '()Z'), 0x11),
                                  (fast, ('getConstantState', '()Landroid/graphics/drawable/Drawable$ConstantState;'), 0x11)):
        if classes.get(owner, (None, {}, {}))[1].get(method) != flags:
            raise ValueError(f'{owner}.{method[0]}: unexpected material factory declaration')
    parent, methods, _ = classes.get(oplus, (None, {}, {}))
    if parent != fast or any(name == 'newConstantState' for name, _ in methods):
        raise ValueError('OEM bitmap drawable no longer matches the inherited copy contract')


WORKSPACE_FIELDS = (
    ('Lcom/android/launcher3/BubbleTextView;', 'mDisplay', 'I', 0x14),
    ('Lcom/android/launcher3/model/data/WorkspaceItemInfo;', 'intent', 'Landroid/content/Intent;', 0x1),
    ('Lcom/android/launcher3/model/data/WorkspaceItemInfo;', 'status', 'I', 0x1),
    ('Lcom/android/launcher3/model/data/ItemInfo;', 'itemType', 'I', 0x1),
    ('Lcom/android/launcher3/model/data/ItemInfo;', 'container', 'I', 0x1),
    ('Lcom/android/launcher3/model/data/ItemInfo;', 'user', 'Landroid/os/UserHandle;', 0x1),
    ('Lcom/android/launcher3/icons/FastBitmapDrawable;', 'mIconColor', 'I', 0x14),
    ('Lcom/android/launcher3/icons/FastBitmapDrawable;', 'mTransX', 'F', 0x4),
    ('Lcom/android/launcher3/icons/FastBitmapDrawable;', 'mTransY', 'F', 0x4),
)
WORKSPACE_GETTERS = (
    ('Lcom/android/launcher3/CellLayout;', 'getShortcutsAndWidgets', 'Lcom/android/launcher3/ShortcutAndWidgetContainer;'),
    ('Lcom/android/launcher3/BubbleTextView;', 'getIcon', 'Landroid/graphics/drawable/Drawable;'),
    ('Lcom/android/launcher3/icons/FastBitmapDrawable;', 'getBitmap', 'Landroid/graphics/Bitmap;'),
    ('Lcom/android/launcher3/icons/FastBitmapDrawable;', 'isDisabled', 'Z'),
    ('Lcom/android/launcher3/icons/FastBitmapDrawable;', 'getScale', 'F'),
    ('Lcom/android/launcher3/icons/FastBitmapDrawable;', 'getSubLayerBitmap', 'Landroid/graphics/Bitmap;'),
    ('Lcom/android/launcher3/icons/FastBitmapDrawable;', 'isBadgeVisible', 'Z'),
    ('Lcom/oplus/icons/OplusFastBitmapDrawable;', 'getBadge', 'Landroid/graphics/drawable/Drawable;'),
    ('Lcom/oplus/icons/OplusFastBitmapDrawable;', 'getCoverDrawable', 'Lcom/oplus/icons/AbstractCoverDrawable;'),
)


def require_workspace_source(classes):
    for owner, field, typ, flags in WORKSPACE_FIELDS:
        if classes.get(owner, (None, {}, {}))[2].get((field, typ)) != flags:
            raise ValueError(f'{owner}.{field}: invalid workspace field declaration')
    for owner, method, typ in WORKSPACE_GETTERS:
        if classes.get(owner, (None, {}, {}))[1].get((method, '()' + typ)) != 0x1:
            raise ValueError(f'{owner}.{method}: invalid workspace getter declaration')


def require_shortcut_initializer(classes):
    owner = 'Lcom/android/launcher/Launcher;'
    descriptor = '(Lcom/android/launcher3/BubbleTextView;Lcom/android/launcher3/model/data/WorkspaceItemInfo;Landroid/view/ViewGroup;Z)V'
    if classes.get(owner, (None, {}, {}))[1].get(('initShortcutView', descriptor)) != 0x1:
        raise ValueError('OEM Launcher.initShortcutView declaration changed')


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
                       for member in declarations(apk.read(name), typed_fields=True))
    require_classes(classes)
    require_material_contract(classes)
    require_workspace_source(classes)
    require_shortcut_initializer(classes)
    for owner, key, flags in (
        ('Lcom/oplus/icons/OplusFastBitmapDrawable;', ('<init>', '(Landroid/graphics/Bitmap;I)V'), 0x10001),
        ('Lcom/android/launcher3/icons/FastBitmapDrawable;', ('setBadge', '(Landroid/graphics/drawable/Drawable;)V'), 0x1),
    ):
        if classes.get(owner, (None, {}, {}))[1].get(key) != flags:
            raise ValueError(f'{owner}.{key[0]}: invalid independent layer construction declaration')
    for name in LAYOUTS:
        xml = subprocess.check_output([args.aapt2, 'dump', 'xmltree', '--file', f'res/layout/{name}.xml', str(args.apk)], text=True)
        require_layout(xml, name)
    print('OK: native icon layouts, lifecycle signatures, and BitmapInfo material/copy declarations; not runtime verification')


if __name__ == '__main__':
    main()
