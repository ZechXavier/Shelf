from io import BytesIO
import unittest
import warnings
from zipfile import ZipFile

from check_route2_quarantine_apk import entrypoints


class QuarantineArchiveTest(unittest.TestCase):
    JAVA = 'META-INF/xposed/java_init.list'
    EXPECTED = 'dev.roy.applibrary.AppLibraryModule\n'

    def archive(self, files):
        buffer = BytesIO()
        with ZipFile(buffer, 'w') as z, warnings.catch_warnings():
            warnings.filterwarnings('ignore', message='Duplicate name:')
            for name, content in files:
                z.writestr(name, content)
        return ZipFile(buffer)

    def test_all_dex_files_are_checked(self):
        with self.archive([(self.JAVA, self.EXPECTED), ('classes.dex', ''), ('classes2.dex', '')]) as z:
            self.assertEqual(['classes.dex', 'classes2.dex'], entrypoints(z))

    def test_legacy_and_native_alternate_roots_are_not_allowed(self):
        for alternate in ('META-INF/xposed/native_init.list', 'assets/xposed_init', 'assets/native_init'):
            with self.subTest(alternate=alternate), self.archive([(self.JAVA, self.EXPECTED), (alternate, '')]) as z:
                with self.assertRaisesRegex(ValueError, 'alternate'):
                    entrypoints(z)

    def test_wrong_or_duplicate_java_entry_is_ambiguous(self):
        for entries in ([], [(self.JAVA, 'OtherModule')], [(self.JAVA, self.EXPECTED)] * 2):
            with self.archive(entries) as z, self.assertRaisesRegex(ValueError, 'framework entry point'):
                entrypoints(z)

    def test_dex_path_duplicates_cannot_hide_code(self):
        with self.archive([(self.JAVA, self.EXPECTED), ('classes.dex', 'a'), ('classes.dex', 'b')]) as z:
            with self.assertRaisesRegex(ValueError, 'duplicate DEX'):
                entrypoints(z)
