"""Analyze a TM Lab drive CSV offline using optional decoded RPM and gear reference data."""

import argparse
from bisect import bisect_left, bisect_right
from collections import defaultdict
import csv
from dataclasses import dataclass
import json
import math
from pathlib import Path
import re
from statistics import mean, median

TM_GEAR_COLUMN = "LVR11.CF_Lvr_GearInf"
TM_RPM_COLUMN = "TCU_DCT13.Cluster_Engine_RPM"
MIN_SPEED = 12
DEFAULT_GAP = 450
DEFAULT_RPM_LATENCY = 120
DEFAULT_SAMPLE_TOLERANCE = 150
DEFAULT_SHIFT_TOLERANCE = 600


@dataclass(frozen=True)
class DriveRow:
    ms: int
    speed: float | None
    gear: int | None
    raw: float | None
    delay: int
    call: int
    wall: int | None


@dataclass(frozen=True)
class Shift:
    before_ms: int
    ms: int
    old: int
    new: int


def csv_data(path):
    with Path(path).open(encoding="utf-8-sig", newline="") as stream:
        reader = csv.DictReader(stream, strict=True)
        header = reader.fieldnames or []
        if not header or len(set(header)) != len(header):
            raise ValueError(f"{path}: CSV 헤더가 없거나 열 이름이 중복됩니다")
        rows = []
        for row in reader:
            if None in row or None in row.values():
                raise ValueError(f"{path}:{reader.line_num}: CSV 열 개수가 다릅니다")
            rows.append(row)
    return header, rows


def number(text, minimum, maximum):
    try:
        value = float(text)
    except (ValueError, TypeError):
        return None
    return value if minimum <= value <= maximum else None


def gear(text, max_forward=20):
    value = number(text, 1, max_forward)
    return int(value) if value is not None and value.is_integer() else None


def ms_value(text, column, row, optional=False):
    if optional and not (text or "").strip():
        return None
    try:
        ms = int(text)
    except (ValueError, TypeError):
        raise ValueError(f"{row}행: {column}은 밀리초 정수여야 합니다") from None
    if ms < 0 or ms >= 10**15:
        raise ValueError(f"{row}행: {column}이 허용 범위를 벗어났습니다")
    return ms


def timestamps(rows, column):
    previous = -1
    for line, row in enumerate(rows, 2):
        ms = ms_value(row[column], column, line)
        if ms <= previous:
            raise ValueError(f"{line}행: {column} 시각이 중복 또는 역순입니다")
        previous = ms
        yield ms


def read_drive(path):
    header, rows = csv_data(path)
    if not {"elapsed_ms", "speed_kmh", "virtual_gear", "eng_speed_raw"}.issubset(header):
        raise ValueError("주행 CSV에 elapsed_ms, speed_kmh, virtual_gear, eng_speed_raw가 필요합니다")
    if not rows:
        raise ValueError("주행 CSV에 데이터가 없습니다")
    return [
        DriveRow(ms, number(row["speed_kmh"], 0, 500), gear(row["virtual_gear"]),
                 number(row["eng_speed_raw"], 1, 10_000_000),
                 ms_value(row.get("rpm_read_delay_ms"), "rpm_read_delay_ms", line, optional=True) or 0,
                 ms_value(row.get("rpm_call_ms"), "rpm_call_ms", line, optional=True) or 0,
                 ms_value(row.get("wall_ms"), "wall_ms", line, optional=True))
        for line, (ms, row) in enumerate(zip(timestamps(rows, "elapsed_ms"), rows), 2)
    ]


def read_reference(path, drive_path, drive, manual_epoch, offset, sample_tolerance):
    header, rows = csv_data(path)
    clock = "wall_ms" if "wall_ms" in header else "elapsed_ms"
    gear_key = next((name for name in ("gear", TM_GEAR_COLUMN, "TCU12.CUR_GR") if name in header), None)
    rpm_key = next((name for name in ("rpm", TM_RPM_COLUMN, "EMS11.N") if name in header), None)
    if clock not in header or not (gear_key or rpm_key) or not rows:
        raise ValueError("참조 CSV에 시각과 gear 또는 rpm 열이 필요합니다. 지원하는 CAN 열 이름은 README-ko.md에 있습니다.")

    epoch, alignment = 0, "shared_elapsed_ms"
    if clock == "wall_ms":
        offsets = [row.wall - row.ms for row in drive if row.wall is not None]
        filename = re.fullmatch(r"drive-(\d{13})", Path(drive_path).stem)
        if manual_epoch is not None:
            epoch, alignment = manual_epoch, "manual_epoch"
        elif offsets:
            if max(offsets) - min(offsets) > sample_tolerance:
                raise ValueError("주행 wall_ms 기준이 흔들립니다. 상대 시각 CSV 또는 --drive-start-wall-ms를 사용하세요")
            epoch, alignment = round(median(offsets)), "wall_ms"
        elif filename:
            epoch, alignment = int(filename[1]), "filename_epoch_approximate"
        else:
            raise ValueError("절대 시각을 맞출 주행 wall_ms, 원래 drive-<시각>.csv 이름 또는 --drive-start-wall-ms가 필요합니다")
    times = [ms - epoch + offset for ms in timestamps(rows, clock)]
    max_forward = 8 if gear_key == TM_GEAR_COLUMN else 20
    gear_series = [(ms, gear(row[gear_key], max_forward)) for ms, row in zip(times, rows)] if gear_key else None
    rpm_series = [(ms, number(row.get(rpm_key), 1, 100_000)) for ms, row in zip(times, rows)] if rpm_key else None
    return alignment, gear_series, rpm_series


def linear_fit(pairs):
    if len(pairs) < 3:
        return None
    xs, ys = zip(*pairs)
    x, y = mean(xs), mean(ys)
    xx = math.fsum((v - x) ** 2 for v in xs)
    yy = math.fsum((v - y) ** 2 for v in ys)
    if not xx or not yy:
        return None
    xy = math.fsum((a - x) * (b - y) for a, b in pairs)
    slope = xy / xx
    intercept = y - slope * x
    return {"slope": slope, "intercept": intercept, "r_squared": min(1.0, xy * xy / (xx * yy)),
            "mae": mean(abs(b - (intercept + slope * a)) for a, b in pairs)}


def timing_pairs(samples, reference, tolerance):
    # Missing reference rows break coverage around their own timestamp.
    times = [ms for ms, _ in reference]
    for ms, value in samples:
        if value is None or not times or not times[0] <= ms <= times[-1]:
            continue
        index = bisect_left(times, ms)
        indices = [i for i in (index - 1, index) if 0 <= i < len(times)]
        nearest = min(indices, key=lambda i: abs(times[i] - ms))
        target_ms, target = reference[nearest]
        if target is not None and abs(target_ms - ms) <= tolerance:
            yield ms, value, target


def shifts_and_spans(points, max_gap):
    shifts, spans = [], []
    start, previous_ms, previous = None, 0, None
    for ms, value in points:
        if value is None or previous is None or ms - previous_ms > max_gap:
            if start is not None:
                spans.append((start, previous_ms))
            start = ms if value is not None else None
        elif value != previous:
            shifts.append(Shift(previous_ms, ms, previous, value))
        previous_ms, previous = ms, value
    if start is not None:
        spans.append((start, previous_ms))
    return shifts, spans


def rpm_candidates_and_bands(drive, usable_rpm, max_gap):
    """Use stable speed and a sustained drop. A candidate never bridges missing RPM."""
    timed = []
    for row in drive:
        if row.ms not in usable_rpm or row.speed is None or row.speed < MIN_SPEED:
            timed.append(None)
        else:
            timed.append((row.ms + row.delay, row.speed, row.raw, row.raw / row.speed))

    def contiguous(a, b):
        return a is not None and b is not None and 0 < b[0] - a[0] <= max_gap

    def stable_ratio(a, b):
        return contiguous(a, b) and abs(a[3] - b[3]) <= a[3] * 0.05

    candidates, stable_values = [], []
    for i in range(1, len(timed)):
        before, after = timed[i - 1:i + 1]
        if not contiguous(before, after):
            continue
        if stable_ratio(before, after):
            stable_values.append(before)
            if i == len(timed) - 1 or not stable_ratio(after, timed[i + 1]):
                stable_values.append(after)
        if i < 2 or i + 1 >= len(timed):
            continue
        speed_delta = abs(after[1] - before[1])
        drop = (before[2] - after[2]) / before[2]
        if (speed_delta <= max(1.0, before[1] * 0.04) and 0.12 <= drop <= 0.45
                and after[3] <= before[3] * 0.9 and stable_ratio(timed[i - 2], before)
                and stable_ratio(after, timed[i + 1])):
            candidates.append({"before_ms": before[0], "elapsed_ms": after[0],
                               "raw_drop_pct": 100 * drop, "speed_kmh": after[1]})

    groups = []
    for sample in sorted(stable_values, key=lambda item: item[3]):
        if not groups or sample[3] > groups[-1][0][3] * 1.08:
            groups.append([])
        groups[-1].append(sample)
    bands = [group for group in reversed(groups) if len(group) >= 3]
    return candidates, bands


def common_spans(first, second):
    left = right = 0
    result = []
    while left < len(first) and right < len(second):
        a, b = first[left], second[right]
        start, end = max(a[0], b[0]), min(a[1], b[1])
        if start < end:
            result.append((start, end))
        left += a[1] <= b[1]
        right += b[1] <= a[1]
    return result


def compare_shifts(reference, predictions, prediction_spans, reference_spans, tolerance, key):
    spans = common_spans(reference_spans, prediction_spans)
    starts = [start for start, _ in spans]

    def within_track(events):
        for event in events:
            index = bisect_right(starts, event.before_ms) - 1
            if index >= 0 and event.ms <= spans[index][1]:
                yield (index, key(event)), event

    ref = list(within_track(reference))
    pred = list(within_track(predictions))

    def nearby(items, others):
        indexed = defaultdict(list)
        for index, (label, shift) in enumerate(others):
            indexed[label].append((shift.ms, index))
        result = []
        for label, shift in items:
            group = indexed[label]
            left = bisect_left(group, (shift.ms - tolerance, -1))
            right = bisect_right(group, (shift.ms + tolerance, len(others)))
            result.append((right - left, group[left][1] if right - left == 1 else None))
        return result

    ref_near = nearby(ref, pred)
    pred_near = nearby(pred, ref)
    matches = []
    for i, (count, j) in enumerate(ref_near):
        if count == 1 and pred_near[j] == (1, i):
            first, second = ref[i][1], pred[j][1]
            matches.append({"reference_window_ms": [first.before_ms, first.ms],
                            "prediction_window_ms": [second.before_ms, second.ms],
                            "reference_gear": [first.old, first.new], "delta_ms": second.ms - first.ms})
    deltas = [item["delta_ms"] for item in matches]
    return {
        "reference_events_in_coverage": len(ref), "prediction_events_in_coverage": len(pred),
        "reference_events_outside_coverage": len(reference) - len(ref),
        "prediction_events_outside_coverage": len(predictions) - len(pred),
        "unmatched_reference": len(ref) - len(matches), "unmatched_prediction": len(pred) - len(matches),
        "median_delta_ms": median(deltas) if deltas else None,
        "mae_ms": mean(abs(delta) for delta in deltas) if deltas else None,
        "matches": matches,
    }


def make_report(drive, reference, rpm_latency, max_gap, sample_tolerance, shift_tolerance, reference_offset):
    gaps = [b.ms - a.ms for a, b in zip(drive, drive[1:])]
    recent = [
        row for index, row in enumerate(drive)
        if row.raw is not None and row.delay + row.call <= rpm_latency
        and (index == len(gaps) or row.delay < gaps[index])
    ]
    usable_rpm = {row.ms for row in recent}
    speed_raw = [(row.speed, row.raw) for row in recent if row.speed is not None and row.speed >= MIN_SPEED]
    raw_drops, bands = rpm_candidates_and_bands(drive, usable_rpm, max_gap)
    model_points = [(row.ms, row.gear) for row in drive]
    virtual, virtual_spans = shifts_and_spans(model_points, max_gap)
    raw_events = [Shift(row["before_ms"], row["elapsed_ms"], 1, 2) for row in raw_drops]
    raw_points = [
        (row.ms + row.delay, 1) if row.ms in usable_rpm and row.speed is not None
        and row.speed >= MIN_SPEED else (row.ms, None)
        for row in drive
    ]
    _, raw_spans = shifts_and_spans(raw_points, max_gap)

    def upshift(event):
        return event.new > event.old

    report = {
        "schema_version": 1,
        "sample_quality": {
            "rows": len(drive), "duration_ms": drive[-1].ms - drive[0].ms,
            "median_interval_ms": median(gaps) if gaps else None,
            "long_gaps": sum(gap > max_gap for gap in gaps),
            "raw_rpm_rows": sum(row.raw is not None for row in drive),
            "late_or_slow_rpm_rows": sum(row.raw is not None for row in drive) - len(recent),
            "usable_rpm_rows": len(recent),
            "raw_value_changes": sum(a.raw is not None and b.raw is not None and a.raw != b.raw
                                     for a, b in zip(drive, drive[1:])),
        },
        "speed_vs_raw": {"paired_rows": len(speed_raw), "fit": linear_fit(speed_raw)},
        "ratio_bands": [],
        "rpm_drop_candidates": raw_drops,
        "virtual_shifts": [{"window_ms": [event.before_ms, event.ms], "gear": [event.old, event.new]}
                           for event in virtual],
        "virtual_vs_raw_candidates": compare_shifts(
            raw_events, [event for event in virtual if upshift(event)], virtual_spans, raw_spans,
            shift_tolerance, upshift),
        "reference": None,
    }
    for match in report["virtual_vs_raw_candidates"]["matches"]:
        match.pop("reference_gear")
    actual_gear = None if reference is None else reference[1]
    for rank, band in enumerate(bands, 1):
        item = {"band": rank, "samples": len(band), "median_raw_per_kmh": median(row[3] for row in band)}
        if actual_gear:
            labeled = [gear for _, _, gear in timing_pairs(((row[0], row[3]) for row in band),
                                                            actual_gear, sample_tolerance)]
            item["reference_gear_pairs"] = len(labeled)
            item["reference_gear_if_unanimous"] = labeled[0] if len(labeled) >= 3 and len(set(labeled)) == 1 else None
        report["ratio_bands"].append(item)
    if reference is None:
        return report

    alignment, actual_gear, actual_rpm = reference
    comparison = {"alignment": alignment, "offset_ms": reference_offset, "gear": None, "rpm": None,
                  "virtual_shift_timing": None, "raw_drop_timing": None}
    if actual_rpm is not None:
        pairs = [(raw, rpm) for _, raw, rpm in timing_pairs(
            ((row.ms + row.delay, row.raw) for row in recent), actual_rpm, sample_tolerance)]
        comparison["rpm"] = {"paired_rows": len(pairs), "fit": linear_fit(pairs),
                             "unscaled_mae": mean(abs(raw - rpm) for raw, rpm in pairs) if pairs else None}
    if actual_gear is not None:
        compared = [(model, actual) for _, model, actual in timing_pairs(model_points, actual_gear, sample_tolerance)]
        different = sum(model != actual for model, actual in compared)
        comparison["gear"] = {"compared_rows": len(compared), "mismatched_rows": different,
                              "mismatch_pct": 100 * different / len(compared) if compared else None}
        actual, actual_spans = shifts_and_spans(actual_gear, max_gap)
        steps = lambda e: (e.old, e.new)
        comparison["virtual_shift_timing"] = compare_shifts(
            actual, virtual, virtual_spans, actual_spans, shift_tolerance, steps)
        comparison["raw_drop_timing"] = compare_shifts(
            [event for event in actual if upshift(event)], raw_events, raw_spans, actual_spans,
            shift_tolerance, upshift)
    report["reference"] = comparison
    return report


def analyze(drive_path, reference_path=None, *, reference_offset_ms=0, drive_start_wall_ms=None,
            rpm_latency_ms=DEFAULT_RPM_LATENCY, max_gap_ms=DEFAULT_GAP,
            sample_tolerance_ms=DEFAULT_SAMPLE_TOLERANCE, shift_tolerance_ms=DEFAULT_SHIFT_TOLERANCE):
    if min(rpm_latency_ms, max_gap_ms, sample_tolerance_ms, shift_tolerance_ms) <= 0:
        raise ValueError("지연·간격·허용 오차는 양수여야 합니다")
    if drive_start_wall_ms is not None and drive_start_wall_ms < 0:
        raise ValueError("--drive-start-wall-ms는 UNIX 시각(밀리초)이어야 합니다")
    drive = read_drive(drive_path)
    reference = None if reference_path is None else read_reference(
        reference_path, drive_path, drive, drive_start_wall_ms, reference_offset_ms, sample_tolerance_ms)
    return make_report(drive, reference, rpm_latency_ms, max_gap_ms, sample_tolerance_ms,
                       shift_tolerance_ms, reference_offset_ms)


def display(value):
    return "비교 불가" if value is None else f"{value:.2f}"


def print_summary(report):
    quality = report["sample_quality"]
    print(f"주행 {quality['rows']}행, 대표 간격 {display(quality['median_interval_ms'])} ms, "
          f"사용 가능한 RPM 원시값 {quality['usable_rpm_rows']}행, 지연으로 제외 {quality['late_or_slow_rpm_rows']}행")
    fit = report["speed_vs_raw"]["fit"]
    print("차속과 원시값의 R²", display(fit["r_squared"] if fit else None), "· RPM 단위 판정에는 독립 RPM 기준이 필요합니다.")
    print(f"RPM 급락 후보 {len(report['rpm_drop_candidates'])}건, 가상 변속 {len(report['virtual_shifts'])}건")
    for row in report["rpm_drop_candidates"]:
        print(f"  {row['elapsed_ms']} ms | 원시값 {row['raw_drop_pct']:.1f}% 하락 | {row['speed_kmh']:.1f} km/h")
    for row in report["ratio_bands"]:
        print(f"  비율군 {row['band']} | 원시값÷km/h {row['median_raw_per_kmh']:.2f} | {row['samples']}행")
    proxy = report["virtual_vs_raw_candidates"]
    if proxy["matches"]:
        print(f"가상 상향과 RPM 급락 후보 {len(proxy['matches'])}건 대응 "
              f"· 후보 대비 편차 중앙값 {display(proxy['median_delta_ms'])} ms")
    ref = report["reference"]
    if ref is None:
        print("기준 단수·RPM CSV가 있어야 불일치율과 단위 추정치를 계산할 수 있습니다.")
        return
    print("참조 정렬", ref["alignment"], f"(참조에 {ref['offset_ms']:+d} ms)")
    if ref["alignment"] == "filename_epoch_approximate":
        print("파일명 시각을 사용했습니다. 두 기록 장치의 시계 차는 별도로 보정하세요.")
    if ref["gear"] is not None:
        print(f"가상 단수 불일치 {display(ref['gear']['mismatch_pct'])}% · 비교 {ref['gear']['compared_rows']}행")
        for name, key in (("가상 변속", "virtual_shift_timing"), ("RPM 급락 후보", "raw_drop_timing")):
            timing = ref[key]
            print(f"  {name} {len(timing['matches'])}건 대응 · 편차 중앙값 {display(timing['median_delta_ms'])} ms")
    if ref["rpm"] is not None:
        rpm = ref["rpm"]
        fit = rpm["fit"]
        print(f"참조 RPM {rpm['paired_rows']}행 · 배율 {display(fit['slope'] if fit else None)} · R² {display(fit['r_squared'] if fit else None)}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("drive_csv", type=Path, help="TM Lab에서 기록한 drive-*.csv")
    parser.add_argument("--reference", type=Path, help="독립적으로 수집해 디코딩한 단수 또는 RPM CSV")
    parser.add_argument("--reference-offset-ms", type=int, default=0, help="참조 시각에 더할 밀리초")
    parser.add_argument("--drive-start-wall-ms", type=int, help="주행 elapsed_ms=0의 UNIX 시각")
    parser.add_argument("--rpm-latency-ms", type=int, default=DEFAULT_RPM_LATENCY)
    parser.add_argument("--max-gap-ms", type=int, default=DEFAULT_GAP)
    parser.add_argument("--sample-tolerance-ms", type=int, default=DEFAULT_SAMPLE_TOLERANCE)
    parser.add_argument("--shift-tolerance-ms", type=int, default=DEFAULT_SHIFT_TOLERANCE)
    parser.add_argument("--json", action="store_true", help="전체 측정과 사건 목록을 JSON으로 출력")
    args = parser.parse_args()
    try:
        report = analyze(args.drive_csv, args.reference, reference_offset_ms=args.reference_offset_ms,
                         drive_start_wall_ms=args.drive_start_wall_ms, rpm_latency_ms=args.rpm_latency_ms,
                         max_gap_ms=args.max_gap_ms, sample_tolerance_ms=args.sample_tolerance_ms,
                         shift_tolerance_ms=args.shift_tolerance_ms)
    except (ValueError, OSError, csv.Error) as error:
        parser.exit(2, f"{error}\n")
    if args.json:
        print(json.dumps(report, ensure_ascii=False, allow_nan=False, indent=2))
    else:
        print_summary(report)


if __name__ == "__main__":
    main()
