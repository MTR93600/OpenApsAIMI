"""Builds the table and measures it. Python 3.9, standard library only."""

import bisect
import json
import re
from typing import Dict, List, Optional, Sequence, Tuple

# The two features. Adding insulin on board moved the realised coverage by 0.1 point on the
# corpus of 2026-12-20, so it is left out: a third feature splits the bins without paying for it.
BG_BIN_MGDL = 25.0
DELTA_BIN_MGDL_PER_5MIN = 4.0

# A bin with fewer samples than this answers with the whole corpus instead. Below it the quantile
# is the noise of a handful of readings, not a fact about that state.
MIN_SAMPLES_PER_BIN = 25

# Values the prediction engine writes when its computation left the representable range. They are
# markers, not glucose, and they must never enter a quantile.
RAIL_MGDL = (39.0, 401.0)

_PRED_LINE = re.compile(
    r"minPredBG (-?\d+), minGuardBG (-?\d+), IOBpredBG (-?\d+), UAMpredBG (-?\d+)"
)


class Tick:
    """One loop run, reduced to what the table needs."""

    __slots__ = ("at_ms", "bg", "delta", "min_pred")

    def __init__(self, at_ms: int, bg: float, delta: Optional[float], min_pred: Optional[float]):
        self.at_ms = at_ms
        self.bg = bg
        self.delta = delta
        self.min_pred = min_pred


def read_export(path: str) -> List[Tick]:
    """Reads ``AIMI_Decisions.jsonl``. Lines that are not a loop run are skipped in silence."""
    ticks: List[Tick] = []
    with open(path, "r", encoding="utf-8", errors="replace") as handle:
        for line in handle:
            line = line.strip()
            if not line:
                continue
            try:
                row = json.loads(line)
            except ValueError:
                continue
            baseline = row.get("baseline_state")
            if not isinstance(baseline, dict):
                continue
            bg = baseline.get("current_bg_mgdl")
            if not isinstance(bg, (int, float)):
                continue
            adjustments = row.get("adjustments") or {}
            binding = adjustments.get("smb_binding_trace") or {}
            delta = binding.get("short_avg_delta_mgdl_5m")
            narrative = (row.get("outcome") or {}).get("narrative") or ""
            found = _PRED_LINE.search(narrative)
            try:
                at_ms = int(row["timestamp"])
            except (KeyError, TypeError, ValueError):
                continue
            ticks.append(
                Tick(
                    at_ms=at_ms,
                    bg=float(bg),
                    delta=float(delta) if isinstance(delta, (int, float)) else None,
                    min_pred=float(found.group(1)) if found else None,
                )
            )
    ticks.sort(key=lambda t: t.at_ms)
    return ticks


def lowest_ahead(ticks: Sequence[Tick], index: int, horizon_min: int) -> Optional[float]:
    """The lowest glucose between this tick and ``horizon_min`` later.

    Returns ``None`` when the window holds too few readings to hold a minimum, so a gap in the
    data never answers "it stayed high".
    """
    stamps = [t.at_ms for t in ticks]
    start = bisect.bisect_right(stamps, ticks[index].at_ms)
    end = bisect.bisect_right(stamps, ticks[index].at_ms + horizon_min * 60_000)
    window = [ticks[i].bg for i in range(start, end)]
    if len(window) < horizon_min // 10:
        return None
    return min(window)


def bin_key(bg: float, delta: Optional[float]) -> str:
    """The bin of one tick, as the string the table is keyed by."""
    bounded_bg = min(400.0, max(40.0, bg))
    bg_bin = int(bounded_bg // BG_BIN_MGDL)
    raw = 0.0 if delta is None else delta
    delta_bin = max(-4, min(4, int(round(raw / DELTA_BIN_MGDL_PER_5MIN))))
    return "{}:{}".format(bg_bin, delta_bin)


def samples(ticks: Sequence[Tick], horizon_min: int) -> List[Tuple[Tick, float]]:
    """Every tick that has a usable feature set and a known outcome."""
    out: List[Tuple[Tick, float]] = []
    for index, tick in enumerate(ticks):
        if tick.delta is None:
            continue
        if tick.bg in RAIL_MGDL:
            continue
        low = lowest_ahead(ticks, index, horizon_min)
        if low is None:
            continue
        out.append((tick, low))
    return out


def build_table(train: Sequence[Tuple[Tick, float]], levels: Sequence[float]) -> Dict:
    """Groups the outcomes by bin and stores the asked quantiles of each."""
    grouped: Dict[str, List[float]] = {}
    for tick, low in train:
        grouped.setdefault(bin_key(tick.bg, tick.delta), []).append(low)
    everything = sorted(low for _, low in train)
    bins: Dict[str, Dict[str, float]] = {}
    for key, values in grouped.items():
        if len(values) < MIN_SAMPLES_PER_BIN:
            continue
        values.sort()
        bins[key] = {str(level): _quantile(values, level) for level in levels}
    return {
        "bg_bin_mgdl": BG_BIN_MGDL,
        "delta_bin_mgdl_per_5min": DELTA_BIN_MGDL_PER_5MIN,
        "min_samples_per_bin": MIN_SAMPLES_PER_BIN,
        "levels": [str(level) for level in levels],
        "fallback": {str(level): _quantile(everything, level) for level in levels},
        "bins": bins,
    }


def _quantile(sorted_values: Sequence[float], level: float) -> float:
    if not sorted_values:
        return float("nan")
    position = int(level * (len(sorted_values) - 1))
    return float(sorted_values[position])


def bound_from(table: Dict, bg: float, delta: Optional[float], level: float) -> float:
    """The table's answer for one tick: the bin's quantile, or the fallback."""
    key = bin_key(bg, delta)
    entry = table["bins"].get(key) or table["fallback"]
    return float(entry[str(level)])


def coverage(table: Dict, test: Sequence[Tuple[Tick, float]], level: float) -> Dict:
    """How often the truth really fell below the bound, against how often it should have."""
    if not test:
        return {"n": 0}
    below = 0
    bounds: List[float] = []
    from_fallback = 0
    for tick, low in test:
        bound = bound_from(table, tick.bg, tick.delta, level)
        bounds.append(bound)
        if bin_key(tick.bg, tick.delta) not in table["bins"]:
            from_fallback += 1
        if low < bound:
            below += 1
    bounds.sort()
    return {
        "n": len(test),
        "nominal": level,
        "realised": below / len(test),
        "median_bound_mgdl": _quantile(bounds, 0.5),
        "from_fallback": from_fallback / len(test),
    }


def today_for_comparison(test: Sequence[Tuple[Tick, float]]) -> Dict:
    """The same question asked of `minPredBG`, which is the number this would replace."""
    usable = [(t, low) for t, low in test if t.min_pred is not None]
    if not usable:
        return {"n": 0}
    below = sum(1 for t, low in usable if low < t.min_pred)
    on_rail = sum(1 for t, _ in usable if abs(t.min_pred - 39.0) < 0.6)
    bounds = sorted(t.min_pred for t, _ in usable)
    return {
        "n": len(usable),
        "realised": below / len(usable),
        "median_bound_mgdl": _quantile(bounds, 0.5),
        "on_the_39_rail": on_rail / len(usable),
    }
