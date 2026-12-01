"""Synthetic traces for the format emitted by TM Lab 1.33.0-tm.3 and later."""
import csv
import json
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest

from tools.analyze_drive import DriveRow, Shift, analyze, compare_shifts, estimate_speed_offset
from tools import analyze_drive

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

    def test_two_interval_rpm_drop_is_counted_once_and_keeps_the_bracket(self):
        for reduction in (0.14, 0.17, 0.20, 0.27, 0.33, 0.39):
            factors = [1, 1, 1, 1, 1 - reduction / 2, *([1 - reduction] * 5)]
            rows = [(*row[:5], round(6400 * factor), *row[6:])
                    for row, factor in zip(self.rows, factors)]
            save(self.drive, HEADER, rows)
            with self.subTest(reduction=reduction):
                drop, = analyze(self.drive)["rpm_drop_candidates"]
                self.assertEqual((drop["before_ms"], drop["elapsed_ms"]), (615, 1015))

    def test_gradual_rpm_drops_during_steady_acceleration(self):
        # 0.9 km/h per 200 ms corresponds to 4.5 km/h/s.
        noise = (0.005, -0.01, 0.01, -0.003, 0.014, -0.014, 0.003, -0.011, 0.01, 0)
        for intervals in (2, 3, 4):
            for with_noise in (False, True):
                for reduction in (0.24, 0.30, 0.36):
                    rows = []
                    for i, row in enumerate(self.rows):
                        speed = 22.3 + i * 0.9
                        phase = min(1, max(0, i - 3) / intervals)
                        rpm = 85 * speed * (1 - reduction * phase) * (1 + (noise[i] if with_noise else 0))
                        rows.append((row[0], speed, *row[2:5], rpm, *row[6:]))
                    save(self.drive, HEADER, rows)
                    with self.subTest(intervals=intervals, reduction=reduction, noisy=with_noise):
                        drop, = analyze(self.drive)["rpm_drop_candidates"]
                        self.assertEqual(drop["before_ms"], 615)
                        self.assertEqual(drop["elapsed_ms"], 615 + intervals * 200)

    def test_four_interval_drop_inside_time_limit(self):
        factors = [1, 1, 1, 1, .925, .85, .775, .7, .7, .7]
        save(self.drive, HEADER, [(*r[:5], 6400 * factor, *r[6:]) for r, factor in zip(self.rows, factors)])
        drop, = analyze(self.drive)["rpm_drop_candidates"]
        self.assertEqual((drop["before_ms"], drop["elapsed_ms"]), (615, 1415))

    def test_small_high_gear_ratio_drops_during_acceleration(self):
        noise = (0.005, -0.01, 0.01, -0.003, 0.014, -0.014, 0.003, -0.011, 0.01, 0)
        for strength in (0.16, 0.164, 0.168, 0.17, 0.175, 0.18):
            for noisy in (False, True):
                rows = []
                for i, row in enumerate(self.rows):
                    speed = 24.3 + 0.45 * i
                    phase = min(1, max(0, i - 3) / 4)
                    rpm = 68 * speed * (1 - strength * phase) * (1 + (noise[i] if noisy else 0))
                    rows.append((row[0], speed, *row[2:5], rpm, *row[6:]))
                save(self.drive, HEADER, rows)
                with self.subTest(strength=strength, noisy=noisy):
                    shift, = analyze(self.drive)["rpm_drop_candidates"]
                    self.assertEqual((shift["before_ms"], shift["elapsed_ms"]), (615, 1415))
                    self.assertGreater(shift["ratio_drop_pct"], 14)
                    self.assertLess(shift["raw_drop_pct"], shift["ratio_drop_pct"])

    def test_speed_change_alone_does_not_create_an_rpm_candidate(self):
        rows = [(r[0], 13 + min(4, max(0, i - 3)) * .65, *r[2:5], 1800, *r[6:])
                for i, r in enumerate(self.rows)]
        save(self.drive, HEADER, rows)
        self.assertEqual(analyze(self.drive)["rpm_drop_candidates"], [])

    def test_transient_rpm_spike_and_missing_sample_are_rejected(self):
        for factors in ([1, 1, 1, 1, 0.82, 1.02, 1, 1, 1, 1],
                        [1, 1, 1, 1, None, 0.78, 0.78, 0.78, 0.78, 0.78]):
            save(self.drive, HEADER, [(*r[:5], None if factor is None else 6400 * factor, *r[6:])
                                      for r, factor in zip(self.rows, factors)])
            self.assertEqual(analyze(self.drive)["rpm_drop_candidates"], [])

    def test_reference_only_measures_ratio_step_relative_to_lvr(self):
        rows = [(i * 100, 6 if i < 21 else 7, 1750 if i < 19 else 1400, 70, i % 2)
                for i in range(42)]
        save(self.reference, ("elapsed_ms", "LVR11.CF_Lvr_GearInf",
                              "TCU_DCT13.Cluster_Engine_RPM", "speed_kmh", "rpm_can_flag"), rows)
        report = analyze_drive.analyze_reference(self.reference)
        self.assertEqual([r["gear"] for r in report["gear_ratios"]], [6, 7])
        self.assertEqual([r["median_rpm_per_kmh"] for r in report["gear_ratios"]], [25, 20])
        transition, = report["ratio_vs_gear"]["matches"]
        self.assertEqual(transition["gear_minus_ratio_ms"], 200)
        self.assertEqual(transition["ratio_window_ms"], [1800, 1900])
        self.assertEqual(report["rpm_flag_counts"], {"0": 21, "1": 21})

    def test_reference_only_sparse_rpm_does_not_invent_a_delay(self):
        save(self.reference, ("elapsed_ms", "gear", "rpm", "speed_kmh"),
             [(i * 100, 6 if i < 20 else 7, 1600 if i in (4, 38) else "", 70) for i in range(42)])
        report = analyze_drive.analyze_reference(self.reference)
        self.assertEqual(report["gear_ratios"], [])
        self.assertEqual(report["ratio_vs_gear"]["matches"], [])
        self.assertEqual(report["ratio_vs_gear"]["unresolved_events"], 1)

    def test_speed_alignment_finds_signed_offset(self):
        def speed(i):
            return 24 + (i % 17) ** 1.55 / 2 + min(i, 73) / 3

        trace = [(i * 1000, speed(i), .2, 1800, 4, 4000, 0, 0) for i in range(45)]
        save(self.drive, HEADER, trace)
        save(self.reference, ("elapsed_ms", "gear", "speed_kmh"),
             [(r[0] + 350, 4, r[1]) for r in trace])
        report = analyze(self.drive, self.reference, max_gap_ms=1100, auto_speed_offset_ms=1000)
        self.assertEqual(report["reference"]["speed_alignment"]["status"], "applied")
        self.assertEqual(report["reference"]["offset_ms"], -350)

    def test_speed_alignment_accounts_for_scale_as_well_as_offset(self):
        # Non-repeating acceleration and braking give observable timing markers.
        states = (26, 35, 50, 67, 55, 39, 47, 70, 65, 48, 54)
        trace = []
        for i in range((len(states) - 1) * 20):
            segment, within = divmod(i, 20)
            speed = states[segment] + (states[segment + 1] - states[segment]) * within / 20
            trace.append((i * 200, speed, .2, 1800, 4, 4000, 0, 0))
        save(self.drive, HEADER, trace)
        for delay, scale in ((400, 1.02), (400, 1.04), (-700, 0.97), (-700, 1.04)):
            # Use UNIX milliseconds so reference samples can precede drive elapsed=0.
            save(self.reference, ("wall_ms", "gear", "speed_kmh"),
                 [(EPOCH + row[0] + delay, 4, row[1] * scale) for row in trace])
            with self.subTest(delay=delay, scale=scale):
                reference = analyze(self.drive, self.reference, auto_speed_offset_ms=1200)["reference"]
                self.assertEqual(reference["speed_alignment"]["status"], "applied")
                self.assertEqual(reference["offset_ms"], -delay)
                self.assertAlmostEqual(reference["speed_alignment"]["reference_speed_gain"], 1 / scale, places=6)

        save(self.reference, ("wall_ms", "gear", "speed_kmh"),
             [(EPOCH + row[0] + 400, 4, row[1] * 1.30) for row in trace])
        report = analyze(self.drive, self.reference, reference_offset_ms=25, auto_speed_offset_ms=1200)
        self.assertEqual(report["reference"]["speed_alignment"]["status"], "gain_out_of_range")
        self.assertEqual(report["reference"]["offset_ms"], 25)

    def test_weak_ramp_does_not_apply_the_scale_induced_wrong_offset(self):
        rows = [DriveRow(i * 200, 22 + 0.4 * i, 4, 4000, 0, 0, None) for i in range(34)]
        speeds = [(row.ms + 400, row.speed * 1.02) for row in rows]
        result = estimate_speed_offset(rows, speeds, 1200, 450)
        # The old unscaled comparison applied -100 ms on this trace.
        self.assertEqual(result["candidate_ms"], -400)
        self.assertEqual(result["status"], "ambiguous")

    def test_periodic_speed_does_not_choose_between_tied_offsets(self):
        trace = [(i * 200, 30 + abs((i % 20) - 10) * 3, .2, 1800, 4, 4000, 0, 0)
                 for i in range(120)]
        save(self.drive, HEADER, trace)
        save(self.reference, ("elapsed_ms", "gear", "speed_kmh"),
             [(r[0], 4, r[1]) for r in trace])
        comparison = analyze(self.drive, self.reference, auto_speed_offset_ms=6000)["reference"]
        self.assertEqual(comparison["speed_alignment"]["status"], "ambiguous")
        self.assertEqual(comparison["offset_ms"], 0)

    def test_flat_speed_does_not_change_manual_offset(self):
        trace = [(i * 200, 60, .2, 1800, 4, 4000, 0, 0) for i in range(60)]
        save(self.drive, HEADER, trace)
        save(self.reference, ("elapsed_ms", "gear", "speed_kmh"),
             [(r[0] + 300, 4, 60) for r in trace])
        report = analyze(self.drive, self.reference, reference_offset_ms=75, auto_speed_offset_ms=800)
        self.assertEqual(report["reference"]["speed_alignment"]["status"], "insufficient_variation")
        self.assertEqual(report["reference"]["offset_ms"], 75)

    def test_duplicate_or_reversed_clock_is_rejected(self):
        save(self.drive, HEADER, [self.rows[1], self.rows[0]])
        with self.assertRaisesRegex(ValueError, "elapsed_ms"):
            analyze(self.drive)

    def test_reference_only_cli_runs_without_a_drive_csv(self):
        save(self.reference, ("elapsed_ms", "gear", "rpm", "speed_kmh"),
             [(i * 100, 6, 1750, 70) for i in range(21)])
        tool = Path(__file__).resolve().parents[1] / "tools" / "analyze_drive.py"
        command = subprocess.run([sys.executable, str(tool), "--reference-only", str(self.reference), "--json"],
                                 capture_output=True, text=True, check=True)
        self.assertEqual(json.loads(command.stdout)["gear_ratios"][0]["median_rpm_per_kmh"], 25)

    def test_cli_json_is_machine_readable(self):
        tool = Path(__file__).resolve().parents[1] / "tools" / "analyze_drive.py"
        command = subprocess.run(
            [sys.executable, str(tool), str(self.drive), "--json"],
            capture_output=True, text=True, check=True,
        )
        self.assertEqual(json.loads(command.stdout)["sample_quality"]["rows"], 10)


if __name__ == "__main__":
    unittest.main()
