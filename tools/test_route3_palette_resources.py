import unittest

from check_route3_palette_resources import check


VALID = '''
    resource 0x7f060528 color/coui_color_surface
      () #ffffffff
      (night) #ff1e1e1e
    resource 0x7f0607c1 color/launcher_all_apps_icon_text_color
      () #ff000000
      (night) #ffffffff
    resource 0x7f0607c5 color/launcher_all_apps_search_normal_bg_color
      () #33ffffff
'''.lstrip('\n')


class PaletteResourceTest(unittest.TestCase):
    def test_exact_roles_can_coexist_with_unrelated_translucent_colors(self):
        check(VALID)

    def test_translucent_or_reference_role_is_rejected(self):
        for value in ('#331e1e1e', '@0x7f06001f'):
            with self.subTest(value=value), self.assertRaises(ValueError):
                check(VALID.replace('#ff1e1e1e', value))

    def test_missing_night_or_reused_name_with_wrong_type_is_rejected(self):
        with self.assertRaises(ValueError):
            check(VALID.replace('      (night) #ff1e1e1e\n', ''))
        with self.assertRaises(ValueError):
            check(VALID.replace('color/coui_color_surface', 'drawable/coui_color_surface'))
