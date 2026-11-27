import unittest
from check_route3_search_glyph import verify


TREE = '''
E: vector (line=5)
 A: android:height(0x01010155)=20.000000dp
 A: android:width(0x01010159)=20.000000dp
 E: path (line=9)
  A: android:fillColor(0x01010404)=?0x7f0402e4
  A: android:pathData(0x01010405)="M0,0L1,1"
'''


class SearchGlyphContractTest(unittest.TestCase):
    def test_requires_exact_theme_role_and_vector_size(self):
        verify(TREE, '0x7f0402e4')
        for replacement in (TREE.replace('20.000000dp', '16.000000dp', 1),
                            TREE.replace('?0x7f0402e4', '#ffffffff'),
                            TREE.replace('E: path', 'E: group\n E: path')):
            with self.subTest(tree=replacement), self.assertRaises(ValueError):
                verify(replacement, '0x7f0402e4')
