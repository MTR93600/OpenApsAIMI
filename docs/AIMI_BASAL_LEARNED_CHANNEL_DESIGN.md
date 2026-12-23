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

```
headroom (units) = (glucose - target) / ISF  -  insulin on board
```

Headroom at or below zero: the insulin already on board is enough to bring glucose to target, no
supplement is justified, and the channel may not exceed the profile basal. Headroom above zero: it
converts to a rate over the temp basal duration.

Three properties fall out:

**It closes itself.** Delivering insulin raises the insulin on board, which shrinks the headroom on
the next cycle. The loop brakes without a rule telling it to. That is negative feedback, not an
added guard.

**It opens when it should.** Glucose high and little insulin on board: the headroom is wide and the
model may react hard.

**It needs no setting.** It is computed from glucose, target, ISF and insulin on board - four
quantities the system already holds.

### The rule that makes the envelope credible

**The envelope must not use the model's drift estimate.**

If the bound took the predicted drift into account, the model could widen its own limit by predicting
a rise. **A bound the model can influence is not a bound.**

This is the same defect measured on the training anchor: the learned value contained the model's own
output. Here it is forbidden by construction. The model decides **inside** the envelope and never
touches it.

The accepted cost: the envelope is conservative on a fast rise that starts from a glucose still near
target. It waits for glucose to rise before it opens. That is the price of an honest bound.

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
