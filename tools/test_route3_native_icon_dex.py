import unittest

from check_route3_native_icon_dex import (
    BASE, OPLUS, WORKSPACE_FIELDS, WORKSPACE_GETTERS, require_classes, require_layout, require_workspace_source,
)


def tree(cls, mode, desktop=False):
    lines = [f'  E: {cls} (line=22)',
             f'    A: http://schemas.android.com/apk/res-auto:iconDisplay(0x7f04069a)={mode}']
    if desktop:
        lines += ['    A: auto:isTextColorByWallpaper(0x7f040703)=true',
                  '    A: auto:isNeedDoubleShadow(0x7f0406fa)=true']
    return '\n'.join(lines)


class NativeIconContractTest(unittest.TestCase):
    def test_distinguishes_workspace_and_drawer_even_when_class_matches(self):
        require_layout(tree(OPLUS, 0, desktop=True), 'app_icon')
        require_layout(tree(OPLUS, 1), 'all_apps_icon')
        require_layout(tree(BASE, 1), 'all_apps_icon_twoline')
        with self.assertRaisesRegex(ValueError, 'presentation mode'):
            require_layout(tree(OPLUS, 1, desktop=True), 'app_icon')

    def test_rejects_missing_workspace_style_and_nested_layout(self):
        with self.assertRaisesRegex(ValueError, 'wallpaper'):
            require_layout(tree(OPLUS, 0), 'app_icon')
        with self.assertRaisesRegex(ValueError, 'single icon view'):
            require_layout(tree(OPLUS, 0, desktop=True) + '\n    E: TextView (line=23)', 'app_icon')

    def test_missing_private_or_bridge_icon_binding_is_not_valid(self):
        key = 'Lcom/android/launcher3/OplusBubbleTextView;'
        parent = 'Lcom/android/launcher3/BubbleTextView;'
        ctor = ('<init>', '(Landroid/content/Context;Landroid/util/AttributeSet;)V')
        for access in (0, 0x2, 0x1041):
            with self.subTest(access=access), self.assertRaisesRegex(ValueError, '<init>'):
                require_classes({key: (parent, {ctor: access}, {})})
        with self.assertRaisesRegex(ValueError, 'superclass'):
            require_classes({key: ('Landroid/widget/TextView;', {ctor: 0x10001}, {})})

    def test_workspace_source_requires_exact_fields_and_getters(self):
        classes = {}
        for owner, field, typ, flags in WORKSPACE_FIELDS:
            classes.setdefault(owner, (None, {}, {}))[2][field, typ] = flags
        for owner, method, typ in WORKSPACE_GETTERS:
            classes.setdefault(owner, (None, {}, {}))[1][method, '()' + typ] = 0x1
        require_workspace_source(classes)
        owner, field, typ, flags = WORKSPACE_FIELDS[0]
        classes[owner][2][field, typ] = 0x1
        with self.assertRaisesRegex(ValueError, 'mDisplay'):
            require_workspace_source(classes)
        classes[owner][2][field, typ] = flags
        owner, method, typ = WORKSPACE_GETTERS[0]
        classes[owner][1][method, '()' + typ] = 0x9
        with self.assertRaisesRegex(ValueError, 'getShortcutsAndWidgets'):
            require_workspace_source(classes)
