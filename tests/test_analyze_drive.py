"""Synthetic traces for the format emitted by TM Lab 1.33.0-tm.3 and later."""
import csv
import json
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest

from tools.analyze_drive import Shift, analyze, compare_shifts

HEADER = ("elapsed_ms", "speed_kmh", "pedal_input", "virtual_rpm", "virtual_gear",
          "eng_speed_raw", "rpm_call_ms", "rpm_read_delay_ms")
EPOCH = 1_790_000_000_000


def save(path, columns, rows):
    with path.open("w", encoding="utf-8", newline="") as stream:
        writer = csv.writer(stream)
        writer.writerow(columns)
        writer.writerows(rows)


class DriveAnalysisTest(unittest.TestCase):
    def setUp(self):
        workspace = TemporaryDirectory()
        self.addCleanup(workspace.cleanup)
        self.directory = Path(workspace.name)
        self.drive = self.directory / f"drive-{EPOCH}.csv"
        self.reference = self.directory / "reference.csv"
        self.rows = [
            (i * 200, 40 + i * 0.2, 0.24, 1800, 2 if i < 5 else 3,
             round((40 + i * 0.2) * (160 if i < 4 else 116)), 8, 15)
            for i in range(10)
        ]
        save(self.drive, HEADER, self.rows)

    def test_candidate_and_ratio_bands_without_reference(self):
        report = analyze(self.drive)
        candidate, = report["rpm_drop_candidates"]
        self.assertEqual(candidate["elapsed_ms"], 815)
        self.assertAlmostEqual(candidate["raw_drop_pct"], 27.1, places=0)
        self.assertEqual(len(report["ratio_bands"]), 2)
        self.assertIsNone(report["reference"])
        proxy, = report["virtual_vs_raw_candidates"]["matches"]
        self.assertEqual(proxy["delta_ms"], 185)
        self.assertNotIn("reference_gear", proxy)
        self.assertEqual(report["sample_quality"]["median_interval_ms"], 200)

    def test_absolute_opendbc_reference_aligns_and_uses_shift_brackets(self):
        marks = [(EPOCH + row[0] + 45, 2 if index < 4 else 3, row[5] / 4)
                 for index, row in enumerate(self.rows)]
        save(self.reference, ("wall_ms", "TCU12.CUR_GR", "EMS11.N"),
             [(EPOCH + 30, 2, self.rows[0][5] / 4), *marks])
        report = analyze(self.drive, self.reference, reference_offset_ms=-30)
        reference = report["reference"]
        self.assertEqual(reference["alignment"], "filename_epoch_approximate")
        self.assertEqual(reference["gear"]["compared_rows"], 10)
        self.assertEqual(reference["gear"]["mismatch_pct"], 10)
        self.assertEqual(reference["virtual_shift_timing"]["matches"][0]["delta_ms"], 185)
        self.assertEqual(reference["virtual_shift_timing"]["matches"][0]["reference_window_ms"], [615, 815])
        self.assertEqual(reference["raw_drop_timing"]["matches"][0]["delta_ms"], 0)
        self.assertAlmostEqual(reference["rpm"]["fit"]["slope"], 0.25)
        self.assertAlmostEqual(reference["rpm"]["fit"]["r_squared"], 1.0)

    def test_tm_8dct_reference_columns_keep_forward_gears_and_decoded_rpm(self):
        readings = [0, 14, 9, 2, 3, 3, 8, 8, 8, 8]
        save(self.reference, ("elapsed_ms", "LVR11.CF_Lvr_GearInf",
                              "TCU_DCT13.Cluster_Engine_RPM"), [
            (row[0], actual, row[5] / 4)
            for row, actual in zip(self.rows, readings)
        ])
        report = analyze(self.drive, self.reference)["reference"]
        self.assertEqual(report["gear"]["compared_rows"], 7)
        self.assertEqual(report["gear"]["mismatched_rows"], 5)
        self.assertAlmostEqual(report["rpm"]["fit"]["slope"], 0.25)

    def test_explicit_wall_clock_overrides_filename(self):
        save(self.drive, (*HEADER, "wall_ms"), [(*row, EPOCH + 3000 + row[0]) for row in self.rows])
        save(self.reference, ("wall_ms", "gear"), [
            (EPOCH + 3000 + row[0], row[4]) for row in self.rows
        ])
        self.assertEqual(analyze(self.drive, self.reference)["reference"]["alignment"], "wall_ms")

    def test_delayed_raw_values_are_excluded_without_bridging_a_gap(self):
        self.rows[4] = (*self.rows[4][:-1], 200)
        save(self.drive, HEADER, self.rows)
        report = analyze(self.drive)
        self.assertEqual(report["sample_quality"]["late_or_slow_rpm_rows"], 1)
        self.assertEqual(report["rpm_drop_candidates"], [])

    def test_gaps_and_neutral_do_not_create_virtual_shift(self):
        save(self.drive, HEADER, [
            (0, 40, .2, 1800, 2, 6400, 8, 0),
            (200, 40, .2, 1800, 0, 6400, 8, 0),
            (400, 40, .2, 1800, 3, 6400, 8, 0),
            (1200, 40, .2, 1800, 4, 6400, 8, 0),
        ])
        self.assertEqual(analyze(self.drive)["virtual_shifts"], [])

    def test_rpm_only_reference_does_not_supply_gear_accuracy(self):
        save(self.reference, ("elapsed_ms", "rpm"), [(row[0] + 15, row[5] / 4) for row in self.rows])
        reference = analyze(self.drive, self.reference)["reference"]
        self.assertIsNone(reference["gear"])
        self.assertEqual(reference["rpm"]["paired_rows"], 10)

    def test_ambiguous_repeated_shift_does_not_get_a_timing_match(self):
        transitions = (2, 2, 2, 2, 3, 2, 3, 3, 3, 3)
        save(self.reference, ("elapsed_ms", "gear"), [
            (row[0], gear) for row, gear in zip(self.rows, transitions)
        ])
        timing = analyze(self.drive, self.reference)["reference"]["virtual_shift_timing"]
        self.assertEqual(timing["matches"], [])
        self.assertEqual(timing["unmatched_reference"], 3)

    def test_shift_pair_cannot_cross_a_shared_recording_gap(self):
        spans = [(0, 220), (700, 1000)]
        key = lambda event: (event.old, event.new)
        timing = compare_shifts(
            [Shift(20, 200, 2, 3)], [Shift(700, 750, 2, 3)], spans, spans, 600, key)
        self.assertEqual(timing["matches"], [])
        self.assertEqual(timing["unmatched_reference"], 1)
        self.assertEqual(timing["unmatched_prediction"], 1)

    def test_reference_coverage_is_not_extrapolated(self):
        save(self.reference, ("elapsed_ms", "gear"), [(400, 2), (600, 2), (800, ""), (1000, 3), (1200, 3)])
        gear = analyze(self.drive, self.reference)["reference"]["gear"]
        self.assertEqual(gear["compared_rows"], 4)
        self.assertEqual(gear["mismatch_pct"], 0)

    def test_rpm_read_must_start_before_the_next_snapshot(self):
        self.rows[0] = (*self.rows[0][:-1], 201)
        save(self.drive, HEADER, self.rows)
        report = analyze(self.drive, rpm_latency_ms=300)
        self.assertEqual(report["sample_quality"]["late_or_slow_rpm_rows"], 1)

    def test_duplicate_or_reversed_clock_is_rejected(self):
        save(self.drive, HEADER, [self.rows[1], self.rows[0]])
        with self.assertRaisesRegex(ValueError, "elapsed_ms"):
            analyze(self.drive)

    def test_cli_json_is_machine_readable(self):
        tool = Path(__file__).resolve().parents[1] / "tools" / "analyze_drive.py"
        command = subprocess.run(
            [sys.executable, str(tool), str(self.drive), "--json"],
            capture_output=True, text=True, check=True,
        )
        self.assertEqual(json.loads(command.stdout)["sample_quality"]["rows"], 10)


if __name__ == "__main__":
    unittest.main()
