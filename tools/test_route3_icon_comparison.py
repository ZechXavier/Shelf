import tempfile
import unittest
from pathlib import Path

from check_route3_icon_comparison import Frame, Rect, compare

NATIVE, SAMPLE, CONTROL = Rect(0, 0, 2, 2), Rect(2, 0, 2, 2), Rect(4, 0, 2, 2)


def frame(a=17, b=0, c=33):
    return Frame(6, 2, (bytes([a]) * 6 + bytes([b]) * 6 + bytes([c]) * 6) * 2)


class IconFrameComparisonTest(unittest.TestCase):
    def comparison(self, during, after=None):
        return compare(frame(), during, after or frame(), NATIVE, SAMPLE, CONTROL)

    def test_plain_match_reports_only_supplied_pixels(self):
        result = self.comparison(frame(b=17))
        self.assertEqual(result['verdict'], 'exact_rgb_match_in_supplied_regions_only')
        self.assertEqual(result['sample_appearance']['changed_pixels'], 4)
        self.assertEqual(result['sample_residual']['changed_pixels'], 0)

    def test_appearance_is_not_inferred_from_equal_blank_frames(self):
        image = frame(a=0)
        result = compare(image, image, image, NATIVE, SAMPLE, CONTROL)
        self.assertEqual(result['verdict'], 'inconclusive_no_visible_sample_change')

    def test_artifact_or_backdrop_cannot_pass_as_icon_parity(self):
        self.assertEqual(self.comparison(frame(b=16))['sample_vs_native'], {'changed_pixels': 4, 'max_channel_delta': 1})
        self.assertEqual(self.comparison(frame(b=16))['verdict'], 'visible_pixel_difference_review_backdrop_and_icon')
        self.assertEqual(self.comparison(frame(b=17), frame(b=1))['verdict'], 'inconclusive_sample_region_not_restored')

    def test_wallpaper_or_native_change_denies_comparison(self):
        self.assertEqual(self.comparison(frame(b=17, c=34))['verdict'], 'inconclusive_changed_native_or_control')
        self.assertEqual(self.comparison(frame(a=18, b=18))['verdict'], 'inconclusive_changed_native_or_control')

    def test_invalid_or_overlapping_regions_and_different_canvas_are_rejected(self):
        for bad in (NATIVE, Rect(5, 0, 2, 2), Rect(2, 0, 2, 1)):
            with self.assertRaises(ValueError):
                compare(frame(), frame(b=17), frame(), NATIVE, bad, CONTROL)
        with self.assertRaises(ValueError):
            compare(frame(), Frame(2, 2, bytes(12)), frame(), NATIVE, SAMPLE, CONTROL)

    def test_ppm_reader_preserves_whitespace_in_first_pixel_and_rejects_malformed_payload(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / 'fixture.ppm'
            good = b'P6\n2 2\n255\n' + b'\n\x07\x08' * 4
            path.write_bytes(good)
            self.assertEqual(Frame.load(path), Frame(2, 2, b'\n\x07\x08' * 4))
            for bad in (good[:-1], good + b'0', good.replace(b'255', b'65535')):
                with self.assertRaises(ValueError):
                    path.write_bytes(bad)
                    Frame.load(path)
