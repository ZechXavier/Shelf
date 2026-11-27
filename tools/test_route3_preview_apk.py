from io import BytesIO
import unittest
from zipfile import ZipFile

from check_route3_preview_apk import ACTIVITY, PACKAGE, check_archive, check_manifest


class PreviewArtifactTest(unittest.TestCase):
    def test_manifest_has_no_home_role_or_extra_component(self):
        tree = 'E: manifest\n E: application\n  E: activity\n   E: intent-filter'
        badging = f"package: name='{PACKAGE}' versionCode='1'\nlaunchable-activity: name='{ACTIVITY}' label=''"
        check_manifest(tree, badging, 'package: ' + PACKAGE)
        for changed in (tree + '\nE: provider', tree + '\n E: activity', tree + '\n android.intent.category.HOME'):
            with self.assertRaises(ValueError):
                check_manifest(changed, badging, '')
        with self.assertRaises(ValueError):
            check_manifest(tree, badging, "uses-permission: name='android.permission.INTERNET'")
        with self.assertRaises(ValueError):
            check_manifest(tree, badging.replace(PACKAGE, 'dev.roy.applibrary'), '')

    def test_archive_rejects_native_or_framework_entry(self):
        for path in ('META-INF/xposed/java_init.list', 'assets/xposed_init', 'lib/arm64-v8a/library.so'):
            buf = BytesIO()
            with ZipFile(buf, 'w') as out:
                out.writestr(path, '')
            with ZipFile(buf) as apk, self.assertRaisesRegex(ValueError, 'framework registration'):
                check_archive(apk)

    def test_empty_archive_is_not_a_preview(self):
        buf = BytesIO()
        with ZipFile(buf, 'w'):
            pass
        with ZipFile(buf) as apk, self.assertRaisesRegex(ValueError, 'missing from DEX'):
            check_archive(apk)
