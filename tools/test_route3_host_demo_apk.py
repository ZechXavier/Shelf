import unittest
from io import BytesIO
from zipfile import ZipFile

from check_route3_host_demo_apk import (
    ACTIVITY, METADATA, PACKAGE, PREFIX, PROVIDER, REQUIRED, check_archive, check_classes, check_manifest,
)


class HostDemoArtifactTest(unittest.TestCase):
    def test_requires_shared_page_but_excludes_legacy_and_disabled_entrypoints(self):
        check_classes(REQUIRED)
        for name in ('LauncherCategoryPageHooker$Companion', 'Route3OemTerminalInput', 'Route3PlatformLaunch'):
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, 'bundled class'):
                check_classes(REQUIRED | {f'Ldev/roy/applibrary/{name};'})
        with self.assertRaisesRegex(ValueError, 'missing Demo'):
            check_classes(set())

    def test_scope_and_modern_entry_cannot_drift(self):
        for name in ('scope.list', 'java_init.list'):
            buf = BytesIO()
            with ZipFile(buf, 'w') as archive:
                for item, lines in METADATA.items():
                    archive.writestr(PREFIX + item, '\n'.join(lines + (['unexpected'] if item == name else [])))
            with ZipFile(buf) as archive, self.assertRaisesRegex(ValueError, 'unexpected contents'):
                check_archive(archive)

    def test_manifest_rejects_home_role_and_extra_permissions_or_provider(self):
        tree = (f'E: application\n E: activity\n  E: intent-filter\n E: provider\n'
                f'  A: android:name(0x01010003)="{PROVIDER}"\n'
                f'  A: android:authorities(0x01010018)="{PACKAGE}.XposedService"')
        badging = f"package: name='{PACKAGE}' versionCode='2'\nlaunchable-activity: name='{ACTIVITY}' label=''"
        check_manifest(tree, badging, '')
        for extra in ('android.intent.category.HOME', 'E: provider', 'E: uses-permission-sdk-23'):
            with self.subTest(extra=extra), self.assertRaises(ValueError):
                check_manifest(tree + '\n ' + extra, badging, '')
