"""Command line entry point.

Run from the repository root:

    python3 -m tools.quantile_band --export FILE --out DIR

The table and the report are built from health data. ``--out`` must be a folder outside the
repository.

Python 3.9, standard library only.
"""

import argparse
import json
import os
import sys
from typing import List

from .fit import build_table, coverage, read_export, samples, today_for_comparison

DEFAULT_LEVELS = (0.02, 0.05, 0.10, 0.20)
DEFAULT_HORIZON_MIN = 120

# The share of the corpus used to fit. The rest is held back, in time order, so the measurement
# answers "does last week's table work this week" and not "does the table remember its own data".
TRAIN_SHARE = 0.6


def _repo_root() -> str:
    return os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def _is_inside(path: str, root: str) -> bool:
    return os.path.abspath(path).startswith(os.path.abspath(root) + os.sep)


def parse_levels(text: str) -> List[float]:
    out: List[float] = []
    for part in text.split(","):
        part = part.strip()
        if not part:
            continue
        value = float(part)
        if not 0.0 < value < 1.0:
            raise ValueError("a level must be between 0 and 1: {}".format(value))
        out.append(value)
    if not out:
        raise ValueError("give at least one level")
    return out


def main(argv: List[str]) -> int:
    parser = argparse.ArgumentParser(
        prog="python3 -m tools.quantile_band",
        description="Fit a calibrated low-glucose bound from an AIMI decision export.",
    )
    parser.add_argument("--export", required=True, help="AIMI_Decisions.jsonl")
    parser.add_argument("--out", required=True, help="folder for the table and the report, outside the repository")
    parser.add_argument("--levels", default=",".join(str(x) for x in DEFAULT_LEVELS))
    parser.add_argument("--horizon", type=int, default=DEFAULT_HORIZON_MIN, help="minutes ahead (default 120)")
    args = parser.parse_args(argv)

    if _is_inside(args.out, _repo_root()):
        parser.error("--out holds health data and must be outside the repository")
    try:
        levels = parse_levels(args.levels)
    except ValueError as error:
        parser.error(str(error))
        return 2

    ticks = read_export(args.export)
    if not ticks:
        print("no loop run found in {}".format(args.export), file=sys.stderr)
        return 1
    pairs = samples(ticks, args.horizon)
    if len(pairs) < 500:
        print("only {} usable ticks; the table needs about ten days".format(len(pairs)), file=sys.stderr)
        return 1

    cut = int(len(pairs) * TRAIN_SHARE)
    train, test = pairs[:cut], pairs[cut:]
    table = build_table(train, levels)
    table["horizon_min"] = args.horizon
    table["fitted_on_ticks"] = len(train)

    report = {
        "ticks_read": len(ticks),
        "usable_samples": len(pairs),
        "train": len(train),
        "test": len(test),
        "horizon_min": args.horizon,
        "bins_kept": len(table["bins"]),
        "fitted_bound": [coverage(table, test, level) for level in levels],
        "minPredBG_today": today_for_comparison(test),
    }

    os.makedirs(args.out, exist_ok=True)
    table_path = os.path.join(args.out, "quantile_band.json")
    report_path = os.path.join(args.out, "quantile_band_report.json")
    with open(table_path, "w", encoding="utf-8") as handle:
        json.dump(table, handle, indent=1, sort_keys=True)
    with open(report_path, "w", encoding="utf-8") as handle:
        json.dump(report, handle, indent=1, sort_keys=True)

    print("table  {}".format(table_path))
    print("report {}".format(report_path))
    print("")
    print("{} ticks, {} usable, {} bins kept, horizon {} min".format(
        len(ticks), len(pairs), len(table["bins"]), args.horizon))
    print("")
    print("  level   asked   realised   median bound   from fallback")
    for row in report["fitted_bound"]:
        print("  q{:<5.0f}  {:5.1f}%   {:6.1f}%   {:9.0f}      {:5.1f}%".format(
            100 * row["nominal"], 100 * row["nominal"], 100 * row["realised"],
            row["median_bound_mgdl"], 100 * row["from_fallback"]))
    today = report["minPredBG_today"]
    if today.get("n"):
        print("")
        print("  minPredBG today: truth below it {:.1f}% of the time, median {:.0f}, on the 39 rail {:.1f}%".format(
            100 * today["realised"], today["median_bound_mgdl"], 100 * today["on_the_39_rail"]))
    print("")
    print("A realised share far from the asked one means the table is stale: fit it again.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
