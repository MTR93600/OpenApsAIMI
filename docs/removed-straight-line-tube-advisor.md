# Removed: the straight-line tube advisor (2026-12-22)

This note records a deletion. It exists so that nobody writes the same thing again without knowing
it was here, and so that the parts which were **not** about the tube are not lost by accident.

## What was removed

Code:

- `control/StraightLineTubeAdvisor.kt` (250 lines) — the advisor itself.
- `effects/DecideTubeAdvisor.kt` (208 lines) — the stage that called it.
- `safety/HyperClampTubeBound.kt` (139 lines) and its 124 lines of tests.
- `safety/TubeFloorArtefactRule.kt` (88 lines) and its 146 lines of tests.
- The shell parts in `DetermineBasalAIMI2`: `applyTubeAdvisorFromDoseSnapshot`,
  `noteTubeAdvisorTrace`, `TubeDoseBaseline`, `lastTubeAdvisorTrace`.
- `DecidePublishDoseTerminal.applyTube` and its call.
- `AimiDecisionContext.Adjustments.tube_advisor` and the line that wrote it to the export.
- `BeliefLeafId.TUBE_ADVISOR` and its adapter, plus `tubeAdvisorCapScale` through
  `RbtExtendedSignals`, `RecursiveBeliefTickContext` and `BuildRbtExtendedSignals`.
- The TPO path: `TpoLadderSupport.scaleTubeAggressiveness`, `TUBE_HYPO_FLOOR_LADDER`,
  `TpoDeltaBuilder.appendTubeProtection`, and the tube proposals in `TuningContextEngine`.

Settings: 3 boolean keys, 5 double keys, 18 English strings, the settings-page entries and the
preference-tree page.

## Why

The master switch `OApsAIMIStraightLineTubeAdvisorEnabled` shipped **off by default** when the
advisor landed on 2026-04-16, and it was still off eight months later. `DecideTubeAdvisor` returns
at its first line when that switch is off, so the whole feature — including the shadow recording the
two sub-switches promised — never ran. Device logs of 2026-12-22 hold **no tube marker at all**.

The one sub-rule that was ever measured came out against itself. Over one package the wide
floor-artefact rule fired **37 times** and the strict rule **0 times**. Of those 37 wide ticks, 19
were already falling and 10 were below 120 mg/dL, the lowest at 94 mg/dL with 1.7 U of insulin still
active. Arming the wide rule would have released insulin there. The strict rule needs BG >= 160,
which happened on 7.4 % of that day, so it had zero opportunities: it is **unmeasured**, not safe.

So: eight months, no evidence of benefit, and one measured reason not to arm half of it.

## What the deletion carries away

These are the parts worth knowing about. They were inside the tube advisor, but they are not about
tubes, and nothing else in the codebase does their job now.

1. **The only detector of the 39 mg/dL prediction floor artefact** (`TubeFloorArtefactRule`). The
   dose feasibility check refuses a bolus when the lowest predicted glucose sits under the hypo
   floor. That prediction cannot go below 39 mg/dL, so a curve that reached its own limit looks like
   a coming low. This rule was the only code that told the two cases apart. The artefact is real and
   still there; it is now undetected.
2. **The only replacement for the hyper-reversion clamp** (`HyperClampTubeBound`). Above 160 mg/dL
   the prediction is held at 80 mg/dL whatever insulin is on board. The bound `BG - IOB x ISF` was
   the alternative. It was on by default, but behind the master switch, so it never ran.
3. **A micro leaf of the recursive belief tree** (`BeliefLeafId.TUBE_ADVISOR`). It had no other
   producer, so it could only ever have read the tube's SMB cap scale.

## How to get it back

Everything is in git. The last commit that holds the whole feature is the parent of the commit that
carries this file. Read the measurement above before bringing any of it back: the wide
floor-artefact rule should not be armed, and the strict one needs several days of data with
BG >= 160 before anyone can say anything about it.
