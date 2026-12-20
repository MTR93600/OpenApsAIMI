# quantile_band

Fits a **calibrated low-glucose bound** from one person's own decision export, and measures it
against the number AIMI uses today.

For **contributors**. It is not a user feature, and it is not medical advice. The table it writes
is built from health data and is not committed.

Python 3.9 or later, standard library only. No install step.

## The question it answers

Before it doses, the loop wants to know "how low could I go in the next two hours". Today it reads
`minPredBG` (and `scenario_projection.floor_path_min_mgdl`). Measured on one person over
2026-11-11 to 2026-12-20, on a held-out half of the corpus:

| | the truth fell below it | median | sitting on the 39 rail |
|---|---|---|---|
| `minPredBG` | **17.6 %** | 56 mg/dL | **43.2 %** |

It behaves like a 17 % quantile that nobody declared, and on nearly half the ticks it is the
numeric floor rather than a reading. A bound that looks like a hard floor and is wrong one time in
six is the shape that sends a person to the kitchen.

A table fitted from the same data, on two features, on the same held-out half:

| asked | realised | median bound |
|---|---|---|
| 2 % | 3.3 % | 60 mg/dL |
| 5 % | 6.2 % | 65 |
| 10 % | 11.5 % | 71 |
| 20 % | 22.7 % | 80 |

Slightly optimistic, monotone, and it says what it is. **The point is not a lower number, it is a
known one.**

## What it does NOT do

- It is **not a gate**. Blocking a dose when the fitted bound falls under 70 catches 94 % of the
  real lows and removes 95 % of the insulin, and is right 14 % of the time. No threshold on it is
  usable as a refusal. It replaces a dishonest number with an honest one; it does not decide.
- It does not fix dosing. The sensitivity the dose really reads is a median of 1.47 times the
  profile ISF on this corpus, which is upstream of any bound and weighs far more.
- A constant 120 mg/dL still beats every curve, this one included, against the glucose that
  arrived. That comparison is closed loop and flatters flat baselines, so it rules out promoting
  any curve rather than condemning them.

## Running it

    python3 -m tools.quantile_band --export /path/AIMI_Decisions.jsonl --out /path/outside/repo

`--out` must be outside the repository: the table and the report hold health data. Add the
repository root to `PYTHONPATH` if Python does not find `tools`.

Options: `--levels 0.02,0.05,0.10,0.20`, `--horizon 120` (minutes).

It writes `quantile_band.json` (the table) and `quantile_band_report.json` (the measurement), and
prints the coverage table above. **Read the realised column before trusting the table.** A realised
share far from the asked one means the table no longer describes this person, and it must be fitted
again.

## How it works

- **Target**: the *minimum* glucose reached between the tick and the horizon, not the glucose at
  the horizon. A rescue carb answers a minimum, not an endpoint.
- **Features**: current glucose in 25 mg/dL bins, and the 15 minute average delta in 4 mg/dL per
  5 min bins. Insulin on board was tried and moved the realised coverage by 0.1 point, so it is
  left out: a third feature splits the bins without paying for it.
- **Fit**: the empirical quantiles of each bin. A bin with fewer than 25 samples answers with the
  whole corpus instead, and the report says how often that happened.
- **Rails are dropped.** 39 and 401 mean "the computation left the range". They are markers, never
  glucose, and they must not enter a quantile.
- **The split is chronological**, 60 % to fit and 40 % held back, so the measurement answers "does
  last week's table work this week" rather than "does the table remember its own data".

About ten days of export is the minimum. The tool refuses under 500 usable ticks.
