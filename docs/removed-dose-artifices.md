# Removed: two dose artifices (2026-12-22)

Two settings were taken out of the dose path on the same day and for the same reason: each one
compensated for a decision the engine did not make well, by adding a number nobody could justify.
Stacked on top of the model, they also make the loop impossible to measure — and they feed the
learner doses the model never asked for.

This note records what went, what it carried with it, and the numbers behind the decision.

## 1. The aggressive-rise SMB floor

Gone: `BooleanKey.OApsAIMIautodriveAggressiveSmbFloor`, `aggressiveRiseSmbFloorU`,
`noteRiseFloorContribution`, the `AimiAggressiveRiseFloor` and `AimiRiseFloorNote` ports, the
`AUTODRIVE_FLOOR` binding stage, and the floor reporting in `RunAutodriveV3`
(`v3FloorTier`, `autodriveFloorU`, `smallPrebolusPrefU`, `largePrebolusPrefU`, `iobHeadroomU`).

It was off by default and off on the phone that prompted this work. What it did when on: above
120 mg/dL and on a rise it guaranteed the user's Autodrive prebolus as a floor, applied as
`max(modelSmb, floor)`.

Why it went, from a measured episode:

```
BG 188, IOB 9.73, barrier fully suspended, safe_u = -1.79, model_output_u = 0

AUTODRIVE_FLOOR          0.0000 -> 1.5000   <- created from nothing
SAFETY_PRECAUTIONS_PKPD  1.5000 -> 1.2750
REFRACTORY_AND_THYROID   1.2750 -> 0.5460
PKPD_THROTTLE            0.5460 -> 0.4368
RED_CARPET               0.4368 -> 1.5000   <- every guard above undone
FINAL                             1.5000
```

Over 1460 ticks with the safety barrier closed the model asked for nothing on 1460 of them, and a
dose still went out on 841. 87 % of the units carried the floor's signature. The episode ended in
six lows.

A `max()` against the model's answer is not modulation: it makes a dose where the model wanted
none, and it ignores what the safety barrier just said. It also poisons the training corpus,
because the learner then sees a delivered dose with no request behind it.

## 2. The two HTR deviation overrides

Gone: `DoubleKey.OApsAIMIHyperEstablishedDevMgdl`, `DoubleKey.OApsAIMIHyperDeepDevMgdl`, their
fields in `HyperSeverityClassifier.Input` and `HyperTrajectoryReleasePreferences`, and the two
unused helpers `establishedDevOrAuto` / `deepDevOrAuto`.

The tiers themselves stay. They are now always scaled on the person's own TDD and high-BG band by
`HyperSeverityClassifier.establishedDevMgdl` and `deepDevMgdl`.

Why they went:

- A person could set both to the same number. The phone that prompted this had both at 5 mg/dL,
  which made the `ESTABLISHED`-by-deviation branch unreachable — the `DEEP` test above it caught
  everything from 5 mg/dL over target. Two tiers collapsed into one, silently.
- Measured over 331 replayed ticks from 2026-12-19 to 2026-12-22: every value at or above 40
  gave **identical** results, the effect above 180 mg/dL was **exactly zero**, and the only
  difference at all was 0.35 U over three days, all of it under 120 mg/dL.
- The screen text describes the behaviour of the default, not of an override.

## What the removal cost

`AimiDoseLockTest` moved on **282 lines, every one of them a `fileWrite`** of
`AIMI_Decisions.jsonl` — the export no longer carries the removed fields. **No dose number in any
locked scenario changed.** The lock was regenerated on that basis.

## How to bring either back

Both are in git. Read the numbers above first. In particular, the floor should not come back as a
`max()` against the model: if a guaranteed dose on a confirmed rise is wanted, it has to be a
request the model and the safety barrier can both see and refuse.
