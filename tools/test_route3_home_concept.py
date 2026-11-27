import contextlib
import io
import unittest
from xml.etree import ElementTree as E

import render_route3_home_concept as home


class ApprovedHomeConceptTest(unittest.TestCase):
    def test_model_preserves_direct_four_and_overflow_after_three(self):
        self.assertEqual([('a',), ('b',), ('c',), ('d',)], home.folder_icons('a b c d'))
        self.assertEqual([('a',), ('b',), ('c',), ('d', 'e')], home.folder_icons('a b c d e'))
        self.assertEqual(('d', 'e', 'f', 'g'), home.folder_icons('a b c d e f g h')[-1])

    def test_six_categories_render_two_columns_without_old_title_or_buttons(self):
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            home.concept()
        xml = output.getvalue()
        root = E.fromstring(xml)
        ns = {'s': 'http://www.w3.org/2000/svg'}
        groups = [g for g in root.findall('s:g', ns) if 'data-category' in g.attrib]
        self.assertEqual(6, len(groups))
        self.assertNotIn('查看全部', xml)
        self.assertNotIn('应用资源库', ''.join(root.itertext()))
        for index, group in enumerate(groups):
            cells = group.findall('s:g', ns)
            self.assertEqual(4, len(cells))
            roles = [g.attrib['data-role'] for g in cells]
            if index == 4:
                self.assertEqual(['direct'] * 4, roles)
            else:
                self.assertEqual(['direct'] * 3 + ['overflow'], roles)
                self.assertLessEqual(len(cells[-1].findall('s:g', ns)), 4)
        self.assertLessEqual(home.PADDING + home.STEP + home.CELL, home.BOARD - home.PADDING)
        self.assertLessEqual(2 + home.MINI_STEP + home.MINI, home.CELL)
