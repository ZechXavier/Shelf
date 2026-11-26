"""Exercise the aggregation with a synthetic FrameTimeline schema using the SQLite stdlib.

This proves the grouping and null semantics, not Android/Perfetto collection compatibility.
"""
from pathlib import Path
import sqlite3
import unittest


class FrameSummaryTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(':memory:')
        self.db.row_factory = sqlite3.Row
        self.db.create_function('trace_start', 0, lambda: 0)
        self.db.create_function('trace_end', 0, lambda: 500_000_000)
        self.db.executescript('''
            CREATE TABLE process(upid INTEGER, name TEXT);
            CREATE TABLE expected_frame_timeline_slice(
                upid INTEGER, surface_frame_token INTEGER, display_frame_token INTEGER, ts INTEGER, dur INTEGER, layer_name TEXT);
            CREATE TABLE actual_frame_timeline_slice(
                upid INTEGER, surface_frame_token INTEGER, display_frame_token INTEGER, ts INTEGER, dur INTEGER,
                on_time_finish INTEGER, present_type TEXT, prediction_type TEXT, jank_type TEXT, layer_name TEXT);
            INSERT INTO process VALUES (1, 'com.android.launcher'), (2, '/system/bin/surfaceflinger'), (3, 'private.example');
        ''')
        self.query = Path(__file__).with_name('shelf_frametimeline.sql').read_text(encoding='utf-8')

    def tearDown(self):
        self.db.close()

    def test_no_data_is_not_a_performance_pass(self):
        for row in self.db.execute(self.query):
            self.assertEqual(row['observed_frames'], 0)
            self.assertIsNone(row['past_expected_end_pct'])

    def test_layer_duplicates_unpaired_and_surfaceflinger_attribution(self):
        ms = 1_000_000
        self.db.executemany('INSERT INTO expected_frame_timeline_slice(upid,surface_frame_token,display_frame_token,ts,dur) VALUES (?,?,?,?,?)', [
            (1, 11, 900, 10*ms, 10*ms), (1, 12, 901, 30*ms, 10*ms), (1, 13, 902, 50*ms, 10*ms),
            (2, 0, 900, 10*ms, 10*ms), (2, 0, 999, 10*ms, 10*ms),
        ])
        self.db.executemany('INSERT INTO actual_frame_timeline_slice(upid,surface_frame_token,display_frame_token,ts,dur,on_time_finish,present_type,prediction_type,jank_type) VALUES (?,?,?,?,?,?,?,?,?)', [
            (1, 11, 900, 10*ms, 13*ms, 0, 'Late Present', 'Valid', 'App Deadline Missed'),
            (1, 11, 900, 10*ms, 11*ms, 0, 'Late Present', 'Valid', 'App Deadline Missed'),
            (1, 12, 901, 30*ms, 8*ms, 1, 'On-time Present', 'Valid', 'None'),
            (1, 13, 902, 50*ms, 50*ms, 0, 'Dropped Frame', 'Expired Prediction', 'None'),
            (3, 88, 999, 10*ms, 900*ms, 0, 'Late Present', 'Valid', 'App Deadline Missed'),
            (2, 0, 900, 10*ms, 15*ms, 0, 'Late Present', 'Valid', 'SurfaceFlinger GPU Deadline Missed'),
            (2, 0, 999, 10*ms, 25*ms, 0, 'Late Present', 'Valid', 'SurfaceFlinger CPU Deadline Missed'),
        ])
        rows = {r['scope']: dict(r) for r in self.db.execute(self.query)}
        app = rows['Launcher']
        self.assertEqual((app['observed_frames'], app['paired_frames'], app['unpaired_or_expired']), (3, 2, 1))
        self.assertEqual((app['app_deadline_jank'], app['late_present'], app['dropped']), (1, 1, 1))
        self.assertEqual((app['past_expected_end_pct'], app['p95_expected_end_delta_ms']), (50.0, 3.0))
        sf = rows['SurfaceFlinger (Launcher-linked)']
        self.assertEqual((sf['observed_frames'], sf['sf_cpu_deadline_jank'], sf['sf_gpu_deadline_jank']), (1, 0, 1))

    def test_explicit_process_mapping_and_layer_filter(self):
        self.db.executescript("""
            UPDATE process SET name = NULL;
            INSERT INTO actual_frame_timeline_slice VALUES (1, 1, 900, 0, 1, 1, '', '', '', 'Main');
            INSERT INTO actual_frame_timeline_slice VALUES (1, 2, 901, 0, 1, 1, '', '', '', 'Other');
            INSERT INTO actual_frame_timeline_slice VALUES (2, NULL, 900, 0, 1, 1, '', '', '', NULL);
        """)
        query = self.query.replace('VALUES (0.0, NULL, NULL, NULL, NULL)', "VALUES (0.0, NULL, 1, 2, 'Main')")
        rows = {r['scope']: dict(r) for r in self.db.execute(query)}
        self.assertEqual(rows['Launcher']['observed_frames'], 1)
        self.assertEqual(rows['SurfaceFlinger (Launcher-linked)']['observed_frames'], 1)


if __name__ == '__main__':
    unittest.main()
