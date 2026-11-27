import unittest

from check_route3_folder_resources import require_shape, resource_ids


SIMPLE = '''
    E: shape (line=3)
      A: android:shape(0x0101019a)=0
        E: solid (line=4)
          A: android:color(0x010101a5)=@0x7f060bde
        E: corners (line=5)
          A: android:radius(0x010101a8)=@0x7f0701f1
'''


class FolderResourceContractTest(unittest.TestCase):
    def test_requires_exact_references_and_no_unsupported_renderer_extensions(self):
        require_shape(SIMPLE, '0x7f060bde', '0x7f0701f1')
        with self.assertRaisesRegex(ValueError, 'renderer semantics'):
            require_shape(SIMPLE + '        E: smooth-weight (line=6)\n', '0x7f060bde', '0x7f0701f1')
        with self.assertRaisesRegex(ValueError, 'color'):
            require_shape(SIMPLE, '0x7f060bdf', '0x7f0701f1')

    def test_resource_names_cannot_be_omitted_or_confused_with_layouts(self):
        with self.assertRaisesRegex(ValueError, 'missing native'):
            resource_ids('resource 0x7f080757 layout/big_folder_bg_bright_without_smooth\n')
