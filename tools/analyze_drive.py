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
from statistics import mean, median, pstdev

TM_GEAR_COLUMN = "LVR11.CF_Lvr_GearInf"
TM_RPM_COLUMN = "TCU_DCT13.Cluster_Engine_RPM"
MIN_SPEED = 12
DEFAULT_GAP = 450
DEFAULT_RPM_LATENCY = 120
DEFAULT_SAMPLE_TOLERANCE = 150
DEFAULT_SHIFT_TOLERANCE = 600
MAX_TRANSITION_MS = 900
SPEED_OFFSET_STEP_MS = 25
MIN_SPEED_GAIN, MAX_SPEED_GAIN = 0.9, 1.1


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


def reference_columns(path, relative_first=False):
    header, rows = csv_data(path)
    clock = "elapsed_ms" if "elapsed_ms" in header and relative_first else (
        "wall_ms" if "wall_ms" in header else "elapsed_ms"
    )
    gear_key = next((name for name in ("gear", TM_GEAR_COLUMN, "TCU12.CUR_GR") if name in header), None)
    rpm_key = next((name for name in ("rpm", TM_RPM_COLUMN, "EMS11.N") if name in header), None)
    if clock not in header or not (gear_key or rpm_key or "speed_kmh" in header) or not rows:
        raise ValueError("참조 CSV에 시각과 gear, rpm, speed_kmh 중 하나 이상이 필요합니다")
    max_forward = 8 if gear_key == TM_GEAR_COLUMN else 20
    gear_values = [gear(row[gear_key], max_forward) for row in rows] if gear_key else None
    rpm_values = [number(row[rpm_key], 1, 100_000) for row in rows] if rpm_key else None
    speeds = [number(row["speed_kmh"], 0, 500) for row in rows] if "speed_kmh" in header else None
    flags = defaultdict(int)
    for row in rows:
        flag = row.get("rpm_can_flag", row.get("TCU_DCT13.Cluster_Engine_RPM_Flag", "")).strip()
        if flag:
            flags[flag] += 1
    return clock, list(timestamps(rows, clock)), gear_values, rpm_values, speeds, dict(flags)


def read_reference(path, drive_path, drive, manual_epoch, offset, sample_tolerance):
    clock, times, gear_values, rpm_values, speeds, _ = reference_columns(path)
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
    times = [ms - epoch + offset for ms in times]
    return alignment, zip_series(times, gear_values), zip_series(times, rpm_values), zip_series(times, speeds)


def zip_series(times, values):
    return list(zip(times, values)) if values is not None else None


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


def contiguous(before, after, max_gap):
    return before is not None and after is not None and 0 < after[0] - before[0] <= max_gap


def stable_ratio(before, after, max_gap):
    return contiguous(before, after, max_gap) and abs(before[3] - after[3]) <= before[3] * 0.05


def ratio_transitions(timed, max_gap, *, allow_rise=False):
    """Bracket an RPM/road-speed change between stable samples without bridging a gap."""
    transitions = []
    last_end = -1
    for start in range(1, len(timed) - 2):
        before, following = timed[start:start + 2]
        if (start < last_end or not stable_ratio(timed[start - 1], before, max_gap)
                or not contiguous(before, following, max_gap)):
            continue
        direction = 1 if following[3] > before[3] else -1
        if direction == 1 and not allow_rise:
            continue
        if direction * (following[3] - before[3]) < before[3] * 0.02:
            continue

        for end in range(start + 1, len(timed) - 1):
            last, after = timed[end - 1:end + 1]
            if not contiguous(last, after, max_gap):
                break
            elapsed = after[0] - before[0]
            if elapsed > MAX_TRANSITION_MS:
                break
            # Limit the rate of road-speed change, including across a multi-sample shift.
            speed_tolerance = max(1.0, before[1] * 0.04) * elapsed / 200
            if abs(after[1] - before[1]) > speed_tolerance:
                break
            if direction * (after[3] - last[3]) < -last[3] * 0.015:
                break
            raw_change = direction * (after[2] - before[2]) / before[2]
            ratio_change = direction * (after[3] - before[3]) / before[3]
            if (0.03 <= raw_change <= 0.55 and ratio_change >= 0.12
                    and direction * (after[3] - last[3]) >= last[3] * 0.02
                    and stable_ratio(after, timed[end + 1], max_gap)):
                # A shallow final step can fit the plateau tolerance while the
                # ratio is still changing. Keep searching for the settled end.
                if direction * (timed[end + 1][3] - after[3]) >= after[3] * 0.03:
                    continue
                if direction == -1 and raw_change > 0.45:
                    break
                transitions.append((before, after, direction, raw_change))
                last_end = end
                break
    return transitions


def rpm_candidates_and_bands(drive, usable_rpm, max_gap):
    timed = [
        (row.ms + row.delay, row.speed, row.raw, row.raw / row.speed)
        if row.ms in usable_rpm and row.speed is not None and row.speed >= MIN_SPEED else None
        for row in drive
    ]
    candidates = [
        {"before_ms": before[0], "elapsed_ms": after[0], "raw_drop_pct": 100 * drop,
         "ratio_drop_pct": 100 * (1 - after[3] / before[3]), "speed_kmh": after[1]}
        for before, after, _, drop in ratio_transitions(timed, max_gap)
    ]
    stable_values = [
        value for index, value in enumerate(timed)
        if (index > 0 and stable_ratio(timed[index - 1], value, max_gap))
        or (index + 1 < len(timed) and stable_ratio(value, timed[index + 1], max_gap))
    ]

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

    alignment, actual_gear, actual_rpm, _ = reference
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


def reference_ratio_bands(times, gears, rpms, speeds, max_gap):
    readings = defaultdict(list)
    start = 0
    for end in range(1, len(times) + 1):
        if end < len(times) and gears[end] == gears[end - 1] and times[end] - times[end - 1] <= max_gap:
            continue
        step = gears[start]
        if step is not None and times[end - 1] - times[start] >= 800:
            for i in range(start, end):
                if (times[start] + 300 <= times[i] <= times[end - 1] - 300
                        and speeds[i] is not None and speeds[i] >= MIN_SPEED and rpms[i] is not None):
                    readings[step].append(rpms[i] / speeds[i])
        start = end

    return [
        {"gear": step, "rows": len(values), "median_rpm_per_kmh": median(values),
         "cv_pct": 100 * pstdev(values) / mean(values)}
        for step, values in sorted(readings.items()) if len(values) >= 5
    ]


def compare_reference_ratio_changes(times, gears, rpms, speeds, bands, max_gap, tolerance):
    gear_events, gear_spans = shifts_and_spans(zip(times, gears), max_gap)
    # A 100 Hz capture is often oversampled for this comparison. Keep the original
    # gear timing while sampling the ratio on a roughly 100 ms grid.
    ratios = []
    last_time = times[0] - 100
    for ms, rpm, speed in zip(times, rpms, speeds):
        if ms - last_time < 100:
            continue
        ratios.append((ms, speed, rpm, rpm / speed) if rpm is not None and speed is not None
                      and speed >= MIN_SPEED else None)
        last_time = ms
    changes = ratio_transitions(ratios, max_gap, allow_rise=True)
    steadies = {row["gear"]: row["median_rpm_per_kmh"] for row in bands if row["cv_pct"] <= 8}
    span_starts = [start for start, _ in gear_spans]
    candidates = []
    for step in gear_events:
        old, new = steadies.get(step.old), steadies.get(step.new)
        index = bisect_right(span_starts, step.before_ms) - 1
        eligible = []
        if old is not None and new is not None and abs(new - old) >= old * 0.1 and index >= 0:
            start, end = gear_spans[index]
            for i, (before, after, direction, _) in enumerate(changes):
                if (start <= before[0] <= after[0] <= end and abs(step.ms - after[0]) <= tolerance
                        and direction * (new - old) > 0
                        and abs(before[3] - old) <= old * 0.1
                        and abs(after[3] - new) <= new * 0.1):
                    eligible.append(i)
        candidates.append(eligible)

    uses = defaultdict(int)
    for eligible in candidates:
        for i in eligible:
            uses[i] += 1
    matches = []
    for step, eligible in zip(gear_events, candidates):
        if len(eligible) == 1 and uses[eligible[0]] == 1:
            before, after, _, _ = changes[eligible[0]]
            matches.append({"gear": [step.old, step.new], "gear_window_ms": [step.before_ms, step.ms],
                            "ratio_window_ms": [before[0], after[0]],
                            "gear_minus_ratio_ms": step.ms - after[0],
                            "difference_bounds_ms": [step.before_ms - after[0], step.ms - before[0]]})
    return {"gear_events": len(gear_events), "ratio_candidates": len(changes),
            "unresolved_events": len(gear_events) - len(matches), "matches": matches,
            "median_gear_minus_ratio_ms": median(m["gear_minus_ratio_ms"] for m in matches) if matches else None}


def analyze_reference(path, *, max_gap_ms=DEFAULT_GAP, shift_tolerance_ms=DEFAULT_SHIFT_TOLERANCE):
    if min(max_gap_ms, shift_tolerance_ms) <= 0:
        raise ValueError("간격과 허용 오차는 양수여야 합니다")
    clock, times, gears, rpms, speeds, flags = reference_columns(path, relative_first=True)
    if gears is None or rpms is None or speeds is None:
        raise ValueError("--reference-only에는 단수, RPM과 speed_kmh 열이 모두 필요합니다")
    first = times[0]
    times = [ms - first for ms in times]
    bands = reference_ratio_bands(times, gears, rpms, speeds, max_gap_ms)
    return {"schema_version": 1, "mode": "reference_only", "clock_column": clock, "rows": len(times),
            "rpm_rows": sum(rpm is not None for rpm in rpms), "ratio_sampling_target_ms": 100,
            "rpm_flag_counts": flags, "gear_ratios": bands,
            "ratio_vs_gear": compare_reference_ratio_changes(times, gears, rpms, speeds, bands,
                                                            max_gap_ms, shift_tolerance_ms)}


def interpolated_speed(points, times, ms, max_gap):
    i = bisect_left(times, ms)
    if i < len(times) and times[i] == ms:
        return points[i][1]
    if i == 0 or i == len(times):
        return None
    before, after = points[i - 1:i + 1]
    if before[1] is None or after[1] is None or after[0] - before[0] > max_gap:
        return None
    fraction = (ms - before[0]) / (after[0] - before[0])
    return before[1] + fraction * (after[1] - before[1])


def estimate_speed_offset(drive, reference_speed, radius, max_gap):
    if not reference_speed:
        return {"status": "missing_reference_speed"}
    ref_times = [ms for ms, _ in reference_speed]
    samples = [(row.ms, row.speed) for row in drive if row.speed is not None
               and ref_times[0] + radius <= row.ms <= ref_times[-1] - radius]
    if len(samples) < 12 or samples[-1][0] - samples[0][0] < 2000:
        return {"status": "insufficient_overlap"}
    samples = samples[::max(1, math.ceil(len(samples) / 300))]
    if max(speed for _, speed in samples) - min(speed for _, speed in samples) < 8:
        return {"status": "insufficient_variation"}

    offsets = sorted({-radius, 0, radius, *range(-radius, radius, SPEED_OFFSET_STEP_MS)})
    scores = []
    sufficient_pairs = False
    min_pairs = max(12, math.ceil(0.85 * len(samples)))
    for offset in offsets:
        pairs = []
        for ms, speed in samples:
            actual = interpolated_speed(reference_speed, ref_times, ms - offset, max_gap)
            if actual is not None:
                pairs.append((speed, actual))
        if len(pairs) < min_pairs:
            continue
        sufficient_pairs = True
        denominator = math.fsum(actual * actual for _, actual in pairs)
        if not denominator:
            continue
        # Fit a multiplicative scale through zero. An intercept would hide clock
        # offsets during constant acceleration.
        gain = math.fsum(speed * actual for speed, actual in pairs) / denominator
        if MIN_SPEED_GAIN <= gain <= MAX_SPEED_GAIN:
            error = mean(abs(speed - gain * actual) for speed, actual in pairs)
            scores.append((error, offset, len(pairs), gain))
    if not scores:
        return {"status": "gain_out_of_range" if sufficient_pairs else "insufficient_overlap"}
    error, offset, count, gain = min(scores, key=lambda row: (row[0], abs(row[1])))
    alternative = min((candidate for candidate, other, _, _ in scores if abs(other - offset) >= 150), default=None)
    result = {"candidate_ms": offset, "mae_kmh": error, "rows": count, "reference_speed_gain": gain,
              "alternative_mae_kmh": alternative, "step_ms": SPEED_OFFSET_STEP_MS}
    if abs(offset) >= radius - SPEED_OFFSET_STEP_MS:
        return {**result, "status": "search_boundary"}
    if error > 2.5:
        return {**result, "status": "poor_agreement"}
    if alternative is None or alternative - error < 0.2:
        return {**result, "status": "ambiguous"}
    return {**result, "status": "applied"}


def shift_reference(reference, offset):
    alignment, gears, rpms, speeds = reference

    def shift(series):
        return [(ms + offset, value) for ms, value in series] if series is not None else None

    return alignment, shift(gears), shift(rpms), shift(speeds)


def analyze(drive_path, reference_path=None, *, reference_offset_ms=0, drive_start_wall_ms=None,
            rpm_latency_ms=DEFAULT_RPM_LATENCY, max_gap_ms=DEFAULT_GAP,
            sample_tolerance_ms=DEFAULT_SAMPLE_TOLERANCE, shift_tolerance_ms=DEFAULT_SHIFT_TOLERANCE,
            auto_speed_offset_ms=None):
    if min(rpm_latency_ms, max_gap_ms, sample_tolerance_ms, shift_tolerance_ms) <= 0:
        raise ValueError("지연·간격·허용 오차는 양수여야 합니다")
    if drive_start_wall_ms is not None and drive_start_wall_ms < 0:
        raise ValueError("--drive-start-wall-ms는 UNIX 시각(밀리초)이어야 합니다")
    drive = read_drive(drive_path)
    reference = None if reference_path is None else read_reference(
        reference_path, drive_path, drive, drive_start_wall_ms, reference_offset_ms, sample_tolerance_ms)
    speed_alignment = None
    if auto_speed_offset_ms is not None:
        if reference is None or not 150 <= auto_speed_offset_ms <= 60_000:
            raise ValueError("자동 시각 보정에는 참조 CSV와 150~60000 ms 탐색 폭이 필요합니다")
        speed_alignment = estimate_speed_offset(drive, reference[3], auto_speed_offset_ms, max_gap_ms)
        if speed_alignment["status"] == "applied":
            correction = speed_alignment["candidate_ms"]
            reference = shift_reference(reference, correction)
            reference_offset_ms += correction
    report = make_report(drive, reference, rpm_latency_ms, max_gap_ms, sample_tolerance_ms,
                         shift_tolerance_ms, reference_offset_ms)
    if speed_alignment is not None:
        report["reference"]["speed_alignment"] = speed_alignment
    return report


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
        print(f"  {row['elapsed_ms']} ms | RPM÷차속 {row['ratio_drop_pct']:.1f}% 하락"
              f" | RPM 원시값 {row['raw_drop_pct']:.1f}% 하락 | {row['speed_kmh']:.1f} km/h")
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
    if "speed_alignment" in ref:
        trial = ref["speed_alignment"]
        gain = trial.get("reference_speed_gain")
        print(f"차속 자동 보정 {trial['status']} · 후보 오프셋 {display(trial.get('candidate_ms'))} ms"
              f" · 차속 평균 절대 오차 {display(trial.get('mae_kmh'))} km/h")
        if gain is not None:
            print(f"  참조 차속에 곱한 배율 {gain:.4f}")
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


def print_reference_summary(report):
    print(f"참조 CSV {report['rows']}행 · RPM {report['rpm_rows']}행"
          f" · 기록된 RPM 플래그 {report['rpm_flag_counts']}")
    for row in report["gear_ratios"]:
        print(f"  {row['gear']}단 | RPM÷km/h 중앙값 {row['median_rpm_per_kmh']:.2f}"
              f" | 변동계수 {row['cv_pct']:.2f}% | {row['rows']}행")
    timing = report["ratio_vs_gear"]
    print(f"단수 변화 {timing['gear_events']}건 중 비율 변화와 대응 {len(timing['matches'])}건"
          f" · 단수 신호−비율 변화 중앙값 {display(timing['median_gear_minus_ratio_ms'])} ms")
    for event in timing["matches"]:
        low, high = event["difference_bounds_ms"]
        print(f"  {event['gear'][0]}→{event['gear'][1]}단"
              f" | {event['gear_minus_ratio_ms']:+d} ms | 표본 구간 {low:+d}~{high:+d} ms")
    print("시차 기준은 RPM÷차속 변화입니다. 클러치 체결 시각은 직접 관측하지 않았습니다.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("drive_csv", type=Path, nargs="?", help="TM Lab에서 기록한 drive-*.csv")
    parser.add_argument("--reference-only", type=Path, metavar="CSV", help="comma 참조 CSV만 진단")
    parser.add_argument("--reference", type=Path, help="독립적으로 수집해 디코딩한 단수 또는 RPM CSV")
    parser.add_argument("--reference-offset-ms", type=int, default=0, help="참조 시각에 더할 밀리초")
    parser.add_argument("--drive-start-wall-ms", type=int, help="주행 elapsed_ms=0의 UNIX 시각")
    parser.add_argument("--auto-speed-offset-ms", type=int, metavar="RADIUS",
                        help="참조 시각에 더할 값을 차속으로 탐색하는 범위(±ms)")
    parser.add_argument("--rpm-latency-ms", type=int, default=DEFAULT_RPM_LATENCY)
    parser.add_argument("--max-gap-ms", type=int, default=DEFAULT_GAP)
    parser.add_argument("--sample-tolerance-ms", type=int, default=DEFAULT_SAMPLE_TOLERANCE)
    parser.add_argument("--shift-tolerance-ms", type=int, default=DEFAULT_SHIFT_TOLERANCE)
    parser.add_argument("--json", action="store_true", help="전체 측정과 사건 목록을 JSON으로 출력")
    args = parser.parse_args()
    if args.reference_only and (args.drive_csv or args.reference or args.auto_speed_offset_ms is not None
                                or args.reference_offset_ms or args.drive_start_wall_ms is not None):
        parser.error("--reference-only는 비교할 주행 CSV와 시각 보정 옵션 없이 사용하세요")
    if args.reference_only is None and args.drive_csv is None:
        parser.error("주행 CSV 또는 --reference-only CSV가 필요합니다")
    try:
        if args.reference_only:
            report = analyze_reference(args.reference_only, max_gap_ms=args.max_gap_ms,
                                       shift_tolerance_ms=args.shift_tolerance_ms)
        else:
            report = analyze(args.drive_csv, args.reference, reference_offset_ms=args.reference_offset_ms,
                             drive_start_wall_ms=args.drive_start_wall_ms, rpm_latency_ms=args.rpm_latency_ms,
                             max_gap_ms=args.max_gap_ms, sample_tolerance_ms=args.sample_tolerance_ms,
                             shift_tolerance_ms=args.shift_tolerance_ms, auto_speed_offset_ms=args.auto_speed_offset_ms)
    except (ValueError, OSError, csv.Error) as error:
        parser.exit(2, f"{error}\n")
    if args.json:
        print(json.dumps(report, ensure_ascii=False, allow_nan=False, indent=2))
    elif args.reference_only:
        print_reference_summary(report)
    else:
        print_summary(report)


if __name__ == "__main__":
    main()
