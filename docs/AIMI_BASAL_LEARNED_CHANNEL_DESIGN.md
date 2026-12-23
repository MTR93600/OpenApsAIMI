# A learned basal channel: design

**Status: draft for review. Nothing here is built.** This describes a redesign of the AIMI basal
channel. It changes how insulin is decided, so a qualified reviewer must read it before any of it
reaches a pump. It is not medical advice, and the numbers a person runs stay a matter for them and
their care team.

Written 2026-12-23. It replaces the "trim the settings" approach of
[AIMI_BASAL_SETTINGS_SIMPLIFICATION.md](AIMI_BASAL_SETTINGS_SIMPLIFICATION.md), which starts from
the settings that exist. This starts from the question instead: what should a learning basal do?

## 1. Why a redesign and not a trim

The "Universal Adaptive Basal" screen has 28 rows. That number is a symptom, not the illness.

The basal channel does two different jobs with one mechanism. It carries the background need -
endogenous glucose production, the sensitivity of the day. It is also used as a second correction
channel that reacts to glucose and to trend. The two jobs do not share a horizon, a source of truth,
or a risk. Mixing them produced the stack we have:

- a controller that can multiply the basal by up to 10 from glucose and trend alone;
- a learned multiplier that can only move the result by a few per cent, and that is applied **after**
  the safety ceiling, so a ceiling-bound tick erases it completely;
- a governance state machine with 16 preference keys to hold the result back.

Every time a layer was wrong, a knob was added instead of fixing the layer. The settings are the
scar tissue.

Three measurements from 2026-12-23 set the bar for any replacement. They are rates of algorithm
behaviour, not clinical results:

- the value the trainer anchors its label on differs from the multiplier the tick really applied on
  **54.8 %** of ticks, by a median of **0.066**, with a mean signed gap of **-0.104**;
- **35 %** of insulin is dosed with the rate sitting on a numeric ceiling;
- none of the system's prediction curves beats the trivial forecast "glucose will not move".

## 2. What the channel is

**One learned function. One output: a dimensionless multiplier on the profile basal.** It is
delivered as a temp basal. There is no second channel and no governance state machine.

Dimensionless, not U/h, on purpose. A model that learned "1.2 U/h" becomes wrong the day the profile
basal changes. A model that learned "1.3 times the profile" keeps its meaning.

Three things make it safe without 28 knobs, and all three are **computed, not configured**:

**A derived envelope.** The maximum is not a setting. It is what the person's own insulin on board
and sensitivity justify at that moment. Section 5.

**Invariants that can only lower.** Three clauses, and they already exist in
`BasalTerminalInvariants`: below target, post hypo, negative insulin on board. They are not settings.
They never argue upward.

**A reachable fallback.** Model absent, dead, or not yet qualified: the profile basal. "Reachable"
is load-bearing. Several current mechanisms enter a protective state and never leave it, and that is
the failure mode to design against, not an edge case.

**The tension, and how it resolves.** A single channel must react quickly when it has to. So:
**the speed of the reaction is learned; the bounds are not.** The model decides how fast to climb.
The envelope decides how far. They are never the same object and never learned by the same
mechanism.

## 3. What it learns

### The problem

A model trained to answer "what dose should I give" learns from a corpus where a third of the doses
were decided by a ceiling. It will learn the ceiling. More data does not help: the doses that were
never tried appear nowhere, and nothing in the corpus tells the model they existed.

### The split that saves it

The effect of insulin does not have to be learned. It is known: a unit removes a known amount of
glucose, spread over a known action curve, and the repo already learns the duration and the peak.

What is not known is the **disturbance**: the rate at which the person's glucose would move if
nothing changed. Endogenous production, the sensitivity of the moment, hormones, activity, sleep.

### The proposal

**The model estimates the disturbance. The rate follows by arithmetic.**

The label is

```
drift = observed glucose change  -  known effect of the insulin that was delivered
```

**This label does not depend on the dose that was chosen.** If the loop was stuck on its ceiling,
the effect of that dose is subtracted, and what is left is the disturbance - the same disturbance any
other dose would have faced. The model learns the environment, not the policy. A corpus produced by
a poor controller is still a valid corpus for learning the environment.

This is the only way found to use years of recorded data without inheriting its defects.

The channel stays unified: one learned object, one path to the pump. The arithmetic that turns a
drift into a rate is this channel's own calculation, not a second channel.

### A side effect worth checking

An earlier reading concluded the move to the Room table and a Rust head was blocked, because a
dimensionless multiplier fits neither `HeadMode.RESIDUAL` nor `HeadMode.VALUE`, so a third mode was
forced. A drift expressed in glucose units is a **residual** against a physiological prediction, and
`RESIDUAL` is the mode the SMB head already uses. **Verify this before relying on it.** If it holds,
this redesign unblocks the database head instead of complicating it.

## 4. The meal exception

A declared meal mode (lunch, FCL, and the others) holds the temp basal at its maximum. It is an
explicit exception, outside the learned channel. The model never has to know what a meal is.

That exception is now the most dangerous part of the design. Three rules.

### 4.1 The exclusion window must outlast the mode

During the meal mode the insulin effect is large and so is the meal rise. Both are excluded, which
is correct.

The trap is the end. When the mode closes, **the insulin from that maximum basal is still active**
and absorption is not finished. Learning that resumes at that instant sees a strongly negative drift
and concludes "this person's need is low". That is false: it is the tail of an exception.

**The exclusion window closes at the end of the mode plus the insulin action duration**, not at the
end of the mode. Without this, every meal writes a few hours into the corpus that teach the opposite
of the truth, and the rows look normal.

### 4.2 The exception needs a hard close that is not a setting

An exception that pins insulin at its maximum, outside the learning and outside the governance, must
end by construction.

This has already failed here. The meal memory was measured **active 98.6 % of the time, with
episodes reaching 113 hours**. A mechanism meant to last for a meal never closed. That figure has
not been re-checked for this document and must be, but the failure mode is documented and it strikes
exactly this shape of design.

So the close is an absolute time bound, checked every tick, written in code and not in preferences.
**An exception whose duration is configurable is an exception whose duration will one day be
infinite.**

### 4.3 "Maximum" means the computed envelope

If the meal mode pins the basal at a configured value, a knob is back - and the worst kind, because
it is the one that waives the safety limits. Today `bypassSafety` does exactly that: in a meal mode
the bound moves from the safety ceiling to the profile maximum.

In this design the exception climbs to the **same computed envelope** as the learned channel. It may
go to the top immediately, with no waiting and no learning, but no higher than the person's own
insulin on board and sensitivity justify. **The exception changes the speed, not the limit.**

### 4.4 The three paths

| Path | Who decides | Learns | Bounded by |
|---|---|---|---|
| Normal | the model | yes | the computed envelope |
| Declared meal | the person | no | the computed envelope |
| Invariants | three truths | no | can only lower |

## 5. The envelope

### The arithmetic

The envelope answers one question: **how much more insulin is justified, given what is already
acting?**

The first version of this section was wrong, and section 15 measures how wrong. It said:

```
headroom (units) = (glucose - target) / ISF  -  insulin on board        # REFUTED
```

Insulin on board acts over the whole insulin action duration - about seven hours here. Glucose minus
target is an instant. Subtracting one from the other assumes glucose stands still for those seven
hours. For a person whose glucose would rise without insulin, that assumption is wrong by an order
of magnitude, and the formula answers "no insulin is justified" while they are in fact running on a
continuous supply above their profile basal. **It treats maintenance insulin as excess.** Measured
on real data, it closed the envelope on 97 % of ticks and pinned the rate to its bound on 98.5 %.

The two sides must cover the same horizon. **And the comparison is a path, not an endpoint** - see
section 16, which measured what the endpoint form does:

```
for t in 5, 10, ... up to the insulin action duration:
    value(t) = glucose  -  insulin_effect_by(t)  +  drift_rate * t
path_min   = the smallest value(t)
headroom   = (path_min - target) / ISF
```

`drift_rate` is the last OBSERVED drift per minute. `insulin_effect_by(t)` is what the insulin
already on board will have removed by `t`.

**Do not evaluate this only at the end of the horizon.** The insulin effect saturates while the
drift keeps accumulating, so the endpoint is the most optimistic moment of the whole path and the
minimum is somewhere in the middle. Measured on real ticks, the endpoint form answers a predicted
*minimum* of 221 mg/dL at a median glucose of 122, which is not a bound at all. The step form
answers 116.

Headroom at or below zero: what is already on board covers the horizon, no supplement is justified,
and the channel may not exceed the profile basal. Above zero, it converts to a rate over the temp
basal duration.

Three properties fall out:

**It closes itself.** Delivering insulin raises the insulin on board, which shrinks the headroom on
the next cycle. The loop brakes without a rule telling it to. That is negative feedback, not an
added guard.

**It opens when it should.** Glucose high, or a drift that has been measured and is pushing up, with
little insulin on board: the headroom is wide and the model may react hard.

**It needs no setting.** It is computed from glucose, target, ISF, insulin on board and the drift
already measured - quantities the system holds.

**The horizon is the cost of this fix.** Scaling a 30-minute drift across seven hours assumes the
drift continues. A drift that stops - the end of a dawn rise, activity starting - leaves the envelope
too permissive exactly when it should not be. That needs a guard of its own, and it is open: see
section 15.

### The rule that makes the envelope credible

**The envelope must not use the model's drift estimate.**

If the bound took the predicted drift into account, the model could widen its own limit by predicting
a rise. **A bound the model can influence is not a bound.**

This is the same defect measured on the training anchor: the learned value contained the model's own
output. Here it is forbidden by construction. The model decides **inside** the envelope and never
touches it.

**The fix above does not break this rule, and the difference is the whole point.** The drift the
envelope uses is the last drift that was **observed** - computed after the fact from the glucose
trace and the insulin that was really delivered. The drift the model produces is a **prediction**,
and the envelope never reads it. One is a measurement of what happened; the other is an opinion
about what will happen. Only the first may set a bound.

The accepted cost: the envelope stays conservative when a rise starts and no rise has been measured
yet. It waits for one window before it opens. That is the price of an honest bound.

### One detail that is not a detail

**The ISF in this formula is the profile ISF** - one number, checkable by eye. Not the output of the
present cascade, which was measured to amplify by about four, with the ISF actually used sitting at
a median of 1.47 times the profile value. An envelope computed with an inflated ISF is wrong in the
dangerous direction: it permits more insulin than is justified.

### The one knob that remains

The envelope says how far. What is left to say is **how much of that headroom to spend in one
cycle**. A dimensionless fraction between 0 and 1:

- low: small steps, slow reaction, rare overshoot;
- high: spends the available headroom at once, fast reaction.

It can never make the system unsafe in the hypo sense, because it is bounded by the envelope. It
trades reaction speed against overshoot, inside a limit that does not move.

## 6. The two gates before it may dose

Both measured on data the model has not seen.

**Gate 1 - beat "the drift is zero".** The model predicts a drift; the question is whether it
predicts better than not predicting. Directly measurable, with no simulation and no counterfactual,
because the real drift can be computed afterwards.

This gate is known to be hard: **none of the system's current prediction curves passes it.** That is
why it is worth having. If the new model does not pass it either, it must not dose, and we will know
before the pump rather than after.

**Gate 2 - the rate must not live on its bound.** Replayed over history, the share of ticks where the
proposed rate touches the envelope must stay low. Today 35 % of insulin is dosed on a numeric
ceiling. A design that reproduces that figure has designed nothing; it has renamed the stop.

**Until a gate is passed: the profile basal.** No gradient, no half measure, no shadow switch. This
fallback is what makes half of the present switches unnecessary - they exist to distrust something
that was never measured.

## 7. The settings

**Two survive**: the on/off switch, and the strength fraction of section 5.

Everything else is computed, or deleted with the branch it guards. For the inventory of the 28 rows
that exist today, and the keep/freeze/delete call on each,
see [AIMI_BASAL_SETTINGS_SIMPLIFICATION.md](AIMI_BASAL_SETTINGS_SIMPLIFICATION.md) section 11.

**A warning that applies to any removal.** Freezing a key hard-codes its default. On the device this
was measured against, **five values are not at their default**, and four of them were missed by the
earlier narrow check because it only covered the eight `gov_hold` keys:

| Setting | Stored | Declared default |
|---|---|---|
| hypo rate to enter HOLD | 0.40 | 0.20 |
| hypo rate to exit HOLD | 0.20 | 0.12 |
| hypo BG threshold | 85 mg/dL | 80 |
| anticipation lookback | 12 | 18 |
| HOLD basal scaling floor (rate tier) | 0.80 | 0.85 |

A freeze must therefore carry **the person's value**, not the declared default, or it is a silent
change of their insulin. This is a migration requirement, not an implementation detail.

## 8. Dependencies that must be clean first

The arithmetic is only as good as three things, and none of them is clean today.

**One ISF.** The envelope and the drift subtraction must use the same ISF, and it must be the
profile value. See section 5.

**An honest action curve.** The learned peak is pinned at the profile bound. A wrong curve moves the
subtraction error straight into the label.

**Meal exclusion with its tail.** Section 4.1. Without it the corpus teaches the opposite of the
truth, invisibly.

Filed separately, found while reading and not part of this design: `BuildRbtExtendedSignals.kt:399`
and `BeliefLeafAdapterRegistry.kt:218-220` divide a multiplier in the range 0.80 to 0.95 by
`profile.max_basal` as if it were a rate in U/h. The units do not match.

## 9. What must be re-measured before any code

1. **The meal memory close rate.** The 98.6 % figure in section 4.2 is from an earlier reading.
   Re-measure it; the hard close of 4.2 is sized by the answer.
2. **Whether `HeadMode.RESIDUAL` really fits a drift label.** Section 3. It decides whether the
   database head is unblocked or still needs a third mode.
3. **Gate 1 against the current corpus.** Can a drift model beat "drift is zero" at all, on this
   data, out of sample? If it cannot, the whole design stops at section 3 and that is the finding.
4. **The remaining stored values.** Section 7 lists five that are off default. The check that
   produced that list covered one screen. Other screens were not checked.

## 10. What this design does not do

- **It does not cover meals.** Outside a declared meal mode the channel is alone; inside one it
  learns nothing and claims nothing. Meal coverage is not its job.
- **It does not replace SMB.** It is the basal channel only.
- **It does not improve prediction.** It makes the system honest about prediction by refusing to
  dose on a model that cannot beat a trivial forecast.
- **It is not yet costed.** No estimate of the work, and no migration plan for an existing user
  beyond the warning in section 7.

## 11. What a reviewer must check

- **Section 3 is the load-bearing claim.** If the drift label is in fact contaminated by the chosen
  dose - through a shared term, a smoothing step, or the insulin model itself being fitted on the
  same data - the argument that the rail problem disappears fails, and with it the case for using
  historical data at all.
- **The envelope formula is the standard correction arithmetic.** Check it against how this repo
  already computes a correction, and check what it does when ISF or the target changes mid-window.
- **The envelope ignores the drift on purpose** (section 5). Judge whether the resulting conservatism
  on a fast rise from near target is acceptable, because that is a real reduction in reaction speed
  compared with today.
- **Section 4.2 is a safety property.** An unlearned exception that pins insulin at a maximum needs a
  close that cannot be configured away. Check that the proposed bound is actually enforced on every
  tick and survives a restart.
- **The three invariants of section 2** are claimed to exist already. Confirm that they cover what
  this design leans on them for.
- **Section 7**: confirm that a freeze carrying the person's stored value, rather than the declared
  default, is what the migration will do.

## 12. Open questions

- What is the temp basal duration the envelope converts against, and does it match what the pump
  driver actually sets?
- How does the drift model express uncertainty, and does low confidence fall back to the profile
  basal or merely narrow the step?
- What happens on a sensor gap? The drift label needs a glucose trace; a gap is not a zero drift.
- Does the strength fraction belong to the person, or should it also be derived?

## 13. Gate 1, first attempt 2026-12-23: blocked on instrumentation

> **Superseded by section 14 the same day.** This section reads the delivered insulin out of the
> decision journal and concludes it cannot be done. That conclusion was right about the journal and
> wrong about the system: the treatment database holds the same ground truth, and it is retroactive.
> Kept because the three obstacles it measures are real and the first two still hold.

Gate 1 of section 6 was run against the recorded data. **It could not be evaluated.** The model was
never fitted, because no honest label could be built. The design is not refuted; it is not testable
with what the system records today.

### What was used

The live decision journal, 510 MB, 12 165 ticks in the current schema, 2026-11-10 to 2026-12-23,
one tick every five minutes. Older exports were discarded: 94.5 % of their lines predate the fields
this needs, and counting those absences as zeros produced a wrong meal rate on the first pass.

### Obstacle 1: there is no usable meal signal to exclude on

Over those 12 165 ticks:

| Flag | Share of ticks |
|---|---|
| declared meal mode | 8.9 % |
| inferred absorption episode | **85.5 %** |
| meal context | 55.9 % |
| any of them | 89.4 % |

Section 4.1 requires meal windows plus their insulin-action tail to be excluded. Applying it with
the inferred episode leaves **0 rows of 12 165**. The inferred detector is on almost always, so it
carries no information, and it cannot be used to protect a training set.

This also settles section 9 item 1 in the direction of the old measurement, not against it. An
earlier pass in this session reported 15 % and was wrong: it counted missing fields in the old
journals as "no meal".

### Obstacle 2: the tail rule alone removes more than half the data

Declared meals plus the effective insulin action duration after each one exclude **6 835 ticks,
56 %**, before any other filter. The rule is right - section 4.1 explains why - but it means a
corpus that is clean by construction is a small fraction of a day.

### Obstacle 3: delivered insulin cannot be reconstructed from the journal

The label needs the insulin effect subtracted, which needs the insulin that was really delivered.
Reconstructing it from `outcome.target_basal_rate_uph` and `outcome.amount` gives about **65 U per
day** (median over 42 full days: 28.5 U of SMB, 37.0 U of basal).

That is inconsistent with the journal's own insulin on board. At that delivery rate, with the
effective action duration this system uses, the steady-state insulin on board above profile would be
several units. The recorded value has a median of **1.0 U**. The reconstruction is out by roughly a
factor of four.

The cause is that the journal records the decision of each tick, not the command the pump
acknowledged. A rate that is re-stated every five minutes, or an SMB that a gate then refused, is
counted as delivered insulin.

The effect on the label is not noise, it is bias in the dangerous direction: the insulin term alone
had a median of **+26.8 mg/dL per 30 min** while the measured glucose change at night had a median
of **+1.6 mg/dL** and a mean of **+0.06**. The glucose trace is sound. The insulin term is not.

### What is left when nothing is reconstructed

Restricting to windows with nothing to reconstruct - no SMB, and the rate within 5 % of the profile
basal for the whole window, so that absorbed insulin is exactly the fall in insulin on board - leaves
**9 windows out of 12 165**.

### What this means

**The corpus is not instrumented for outcome learning.** This is upstream of the design in this
document, and upstream of the present learning too: no label that subtracts an insulin effect can be
trusted while delivered insulin is not recorded. It is a plausible part of why the existing basal
learning has so little to show.

### The next step this produces

Record the ground truth per tick, and nothing else changes:

- the insulin the pump **acknowledged** since the previous tick, in units, separated into basal and
  bolus, rather than the rate that was requested;
- or, equivalently and more directly, the insulin **activity** the engine itself used for the tick,
  in mg/dL per minute, which removes both the reconstruction and the ISF multiplication from the
  label.

`adjustments.control_barrier.insulin_term_mgdl_per_min` looks like the second of these but is a term
of a barrier inequality, not a physical rate, and it is present on a minority of ticks. It was not
used.

Gate 1 can be re-run once a few weeks of ticks carry one of those two fields. Nothing else in this
document needs to change for that.

### What was not done

No model was fitted. No conclusion is claimed about whether a drift model can beat "the drift is
zero". That question is still open, and it is still the question that decides whether this design
proceeds.

## 14. Gate 1, run 2026-12-23: **passed**

Section 13 stopped because the delivered insulin could not be read out of the decision journal. It
does not have to be: the **treatment database holds it**, every bolus and every temp basal with its
timestamp, and that record is retroactive. Nothing had to be waited for.

### Building the label

- **Deliveries** from the treatment database, `isValid = 1` **and `referenceId IS NULL`**. That
  second filter is not optional: a row with a `referenceId` is a superseded *version* of another
  row, not a second treatment. Without it the bolus count is 3212 instead of 1080 and the basal is
  counted many times over, because a new temp basal replaces the one still running rather than
  adding to it.
- **Absorbed insulin** computed from the dose history with the oref exponential model, each bolus
  using the peak and duration recorded on its own row.
- **Glucose** from `glucoseValues`, not from the journal.
- **ISF**: the static profile ISF of the nearest tick.
- **Exclusions**: declared meal modes plus the insulin action duration after each one.

### The check that made it trustworthy

The reconstructed insulin on board was compared against the value AAPS recorded at the same instants,
over 305 ticks: journal median 1.487 U, reconstruction median 1.119 U, median difference **-0.089 U**.
A first attempt that ignored `referenceId` and let temp basals overlap gave a median difference of
**+8.561 U**, six times the recorded value. The check is what caught it, not the reasoning.

A second check: with the label decomposed, the glucose change over 30 minutes has a **mean of +0.00**
and a median of -2.0 mg/dL. Glucose is stationary, as it must be. The whole of the drift is the
insulin term, which says this person's real insulin need sits far above their profile basal - a fact
about the therapy, not an artefact of the label.

### The result

4224 windows over 37 days, time-ordered split, 30-minute horizon.

| Predictor | MAE (mg/dL per 30 min) |
|---|---|
| drift = 0 | 47.75 |
| drift = mean of the training period | 26.67 |
| drift = the last fully observed drift | **20.69** |
| gradient boosting, with the last observed drift as a feature | **17.81** |

The gate in section 6 asks only for "beat drift = zero", which the model does by 63 %. It was held to
the hardest trivial predictor instead - persistence - and still passes, by **14 %** on this split.

**A leak was found and removed before this number was believed.** The first persistence baseline used
the drift of the window ending 25 minutes *after* the decision, which does not exist at decision time.
The honest version looks up, by timestamp, the most recent window that has fully closed.

### Robustness

Five time splits: gain **14.0 % to 21.4 %**, median 18.8 %.

Four insulin curves, forced on every dose (peak/duration in minutes): 35/420, 45/540, 55/300,
75/360. Gain holds in all four, minimum 14.6 %, medians 18.8 % to 25.5 %. The verdict does not
depend on the kinetics.

### What this does and does not say

In insulin terms, a mean absolute error of 17.81 mg/dL over 30 minutes is about **0.3 U** at this
person's profile ISF. That is the size of the error a dose built on this estimate would carry. It is
a measured error, not a safe one: whether 0.3 U per half hour is acceptable is a clinical judgement
for a qualified reviewer, not a conclusion of this document.

It is **one person over 37 days**. It says the design is worth continuing. It does not say the design
works.

Not tested: sensitivity to the ISF used in the label. ISF scales the insulin term directly, so a
systematically wrong ISF would scale the drift with it.

### What it unblocks, and what it does not

Gate 1 is passed, so section 6's first condition is met and gate 2 - the rate must not live on its
bound - is now the next measurement.

The recording added to the engine on the same day (`delivered_since_last_tick`) is still worth
keeping. The model's strongest feature is the last fully observed drift, and computing that on the
device needs the delivered insulin of each tick at hand rather than a database walk on the dosing
path.

## 15. Gate 2, run 2026-12-23: **failed as specified**, and section 5 is the reason

Gate 2 of section 6: replayed over history, the share of ticks where the proposed rate touches the
envelope must stay low, because a rate that lives on its bound is a stop, not a decision.

### What was measured

The same 37 days and the same label as section 14, test period only, 1343 ticks. The rate was built
the way this document describes it:

```
wanted    = 2 * predicted drift / ISF              # U/h above profile, to cancel the drift
allowed   = strength * envelope
delivered = min(wanted, allowed)
on the bound  <=>  wanted > allowed
```

### The result, with the envelope as section 5 first wrote it

| Strength | On the bound | Delivered, median |
|---|---|---|
| 0.25 | 99.3 % | 0.50 U/h |
| 0.50 | 98.8 % | 0.50 U/h |
| 0.75 | 98.7 % | 0.50 U/h |
| 1.00 | 98.5 % | 0.50 U/h |

The envelope was **closed on 97.1 %** of ticks, so the channel delivered the profile basal and
nothing else, whatever the strength. Today's system doses 35 % of its insulin on a ceiling; this
design would have done it on about 98 %. **Failed, and worse than what it replaces.**

### Why - and it is not the data

```
headroom = (116 - 110) / 60  -  1.0  =  0.1 - 1.0  =  -0.9 U
```

Near target with about one unit on board, the old formula says the insulin already given will reach
target by itself. That is only true if glucose stands still, and section 14 measured a drift of
+38 mg/dL per 30 minutes. **The formula treats maintenance insulin as excess.** The same mistake is
already on record in this project against the ISF floor.

### What was tried

| Envelope | Closed | On the bound | Delivered, median |
|---|---|---|---|
| section 5 as written | 97.1 % | 98.5 % | 0.50 U/h |
| plus the last observed 30-minute drift | 91.4 % | 96.9 % | 0.50 U/h |
| drift scaled to a 2-hour horizon | 48.3 % | 60.3 % | 0.60 U/h |
| **drift scaled to the 7-hour action duration** | **10.8 %** | **11.9 %** | **1.22 U/h** |
| a flat cap of 3x the profile basal | - | 12.8 % | 1.26 U/h |

Matching the horizons is what fixes it, and section 5 now says so.

### What is still not settled

**11.9 % is better, not good.** It is a third of today's 35 %, but it is not a rate that lives away
from its bound. And the comparison is not like for like: this measurement excludes meals, the 35 %
figure does not.

**The horizon is an extrapolation.** Scaling 30 minutes of drift across seven hours assumes the
drift continues. A drift that ends leaves the envelope open exactly when it should close. No guard
for that is designed yet, and it is the first thing to work on.

**A flat multiple of the profile basal does as well**, with a formula a person can check in their
head and no extrapolation at all. It costs a configured number, which is what this design set out to
remove. That trade is a decision, not a measurement, and it is open.

### What this does not say

It does not say the design fails. It says the envelope of section 5 failed, the cause is understood,
and two repairs measure about the same. Which to take, and whether 11.9 % is acceptable at all,
needs a qualified reviewer.

## 16. The same assumption, measured in the live engine (2026-12-23)

Sections 5 and 15 are about a channel that does not exist yet. The engine that **does** run carries
the same assumption, and this section measures it. 12 188 ticks over 43 days, from the decision
journal of one device.

### The numeric floor is not rare

The PK/PD curve clips every step into `[39, 401]`. That clip is an absorbing rail: once a step is
at 39 every later step is too.

| | share of ticks |
|---|---|
| the curve hit the floor | **44.0 %** |
| the dose-facing `dose_terminal.min_pred` sat at the floor | **27.9 %** |
| the dose-facing `dose_terminal.eventual` sat at the floor | 18.8 % |
| the tube advisor's `min_pred` sat at the floor | 30.2 % |

2944 of the 2954 dose-terminal floor ticks are ticks where the curve itself had hit the floor, so
the rail propagates almost one for one.

### What it does, and the direction is not the obvious one

The minimum predicted glucose feeds the hypo guards. A floor value therefore **withholds** insulin;
it does not release it. The one consumer that could cut a bolus for a PK/PD reason barely fires:
the SMB stage changed the dose on **74 ticks of 12 188 (0.6 %)**, 1.69 U over 43 days, and only 3 of
those were floor ticks.

So the cost of the floor is not a wrong dose on the floor tick. It is that on about a third of all
ticks the safety machinery is reading a predicted severe hypo that is an artefact of the clip.

### Why it saturates

Two gates can lift the curve off the floor, and in this person's glucose band neither opens:

- the legacy gate waits for the insulin impact per step to fall under 0.3 mg/dL. With a high insulin
  load and a learned duration near 6.7 h that never happens inside the 180-minute horizon. The code
  says so itself: *"with high IOB + long learned DIA that never happens inside the horizon"*.
- the hyper reversion opens only at **160 mg/dL**.

Between the two there is nothing. Logged reasons over the 5361 floor ticks:

| reason | ticks |
|---|---|
| `endo_suppressed_falling_trend` | **3872** |
| `egp_applied_on_insulin_curves` | 789 |
| `floor_but_insulin_still_active` | 661 |
| `floor_no_material_lift` | 39 |

The dominant cause is **Guard B**, which suspends the endogenous reversion whenever glucose is
falling - not the insulin-active gate. A first reading of a single evening concluded the opposite;
that reading generalised from the ticks it happened to look at.

### What the repair of section 5 would do here

Same arithmetic, applied to the curve: oppose the last **observed** drift over the same horizon as
the insulin, as a path minimum. On the 1049 floor ticks that have a recent measurable drift:

| | p05 | median | p95 | above the floor |
|---|---|---|---|---|
| without the drift (today) | -189 | **38** | 76 | 49.2 % |
| with the observed drift | -47 | **116** | 154 | **89.0 %** |

The median goes from the rail to 116 mg/dL, against a median current glucose of 122. The p05 stays
**negative**: the repair does not blind the curve, it only stops the saturation. Where insulin
really dominates, the path still dives - for a physiological reason instead of an arithmetic one.

### What this measurement is not

- **An approximation.** The insulin on board is decayed exponentially with a time constant of
  `DIA/3`; the real engine integrates step by step with absorption and modulation. The order of
  magnitude holds, the decimals do not.
- **A complete sample.** 1049 of 2954 floor ticks, because the others have no recent measurable
  drift - a declared meal, a sensor gap. It is biased toward quiet periods.
- **A reason to change dosing.** The repair would release insulin that is currently withheld, on
  about a third of ticks, for one person over 43 days. That is a clinical decision, and this is one
  measurement.
