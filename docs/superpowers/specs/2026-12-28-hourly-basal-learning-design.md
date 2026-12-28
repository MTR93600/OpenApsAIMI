# Hourly basal learning — design

**Status: draft for review. Nothing here is built.** It records what was measured, what is already
settled, and what must be decided before any code. A clinician or the person who runs the loop should
read it before it is relied upon.

## The problem

The basal decision today is a cascade of rules of about 470 lines (`BasalDecisionEngine`), with a
learned multiplier bolted on (`BasalLearner`, three arms: short, medium, long). Its settings screen
holds **1 switch, 1 simple value and 28 expert keys** — 9 rule switches and 19 hand-tuned numbers,
most of them hypo governance.

Two observations start this work:

- **The knobs are a symptom, not the disease.** Nine switches give 512 combinations of behaviour, and
  no combination has ever been measured. Removing them without replacing the cascade would only hide
  the disorder.
- **One of the three learned arms does nothing.** Read from a live install: the long arm sat at
  exactly 1.0 while weighing 25 % of the combined multiplier. A value learned from data lands on the
  neutral value only when its inputs cancel.

## What is already settled — do not redo this

| finding | consequence |
|---|---|
| No prediction curve beats "the glucose will not move", over 108 days of one person's ticks. The best shrink factor for two of them is 0.0. | "Anticipation" cannot be bought from the curves that exist. Either a new signal, or anticipation stays with the SMB path. |
| With the outcome label (realized glucose 45–120 min later), the model asks for MORE insulin on most rows, and on three quarters of the rising ones. | Undeclared meals read as a basal shortage. **Learn "more" only from slow drift.** |
| Restricting "more" to slow drift keeps 87 % of rows and cuts the MORE share to about one row in nine. | This is the label rule to carry forward. |
| An autotune-style deviation label fails for a user who rarely declares carbs: its meal filter rejects three quarters of the rows. | Not a candidate. |
| The basal neural net was once untrainable for four separate reasons (DI, a label built on a prediction, a WorkManager constraint, a preference gating training as well as use). All fixed. | The pipeline exists. The question is its shape, not whether it runs. |

The division of labour that follows: **basal handles slow drift, SMB handles rises.** A basal that
also chases rises doses the same event twice, which is the oscillator already described elsewhere.

## Measured on 2026-12-28 — why the learner today returns to neutral

Replayed from 18 hours of logs off a live install, 33 short-arm updates and 3 hypo events. The
replay reproduces **32 of 32 transitions to within 0.001**, so what follows is the rule, not a model
of it.

**The neutral pull overrules the learner.** `BasalLearner.converge` moves a multiplier 0.02 toward
1.0 on every update. The learner's own step from a value near 1.0 is at most about 0.0125. So below
1.0 the pull is larger than anything the learner can do: on 4 of 33 updates the learner asked to
lower the basal and the value **rose**, once on a weighted error of -3.55. The `oneSidedConverge`
key fixes this upward only; nobody had looked downward.

**Two repairs were measured and both fail:**

| option | contradictions | does a post-hypo cut still expire |
|---|---|---|
| today | 4 of 33 | yes |
| gate the pull on the size of the error | 0 at the only threshold that works | **no** |
| run the pull only for a window after a low | 1 to 4 | **no** |

Neither can give both, and the reason is structural: **the pull and the learner read the same
signal**, so gating one on the other puts them in direct opposition. After a low the error stays
large, so a gated pull never comes back.

**The root cause is that the safety cut and the learned value are the same number.** A low
multiplies the multiplier by 0.90 directly; any decay applied to that cut also erases learning, and
any protection of learning also freezes the cut.

**Separating them removes every contradiction (0 of 33)** - and exposes a second fact: with the pull
gone, the learned value drifts upward over the same 18 hours with nothing to stop it but the hard
clamp. The neutral pull was not only in the way, it was **the only regularisation the learner had**.

**The long arm is in a dead zone.** Its adjustment is the product of two buckets, and both have a
wide neutral band - a stable daily-dose ratio, and a fasting glucose that is elevated but not rising.
A single observed update had both in their neutral band, so the product was exactly 1.0, the EMA was
an algebraic no-op and the arm did nothing. A stably elevated fasting glucose - the case a long arm
exists for - is invisible to it.

## The proposed structure

Replace the multiplier with an **hourly insulin requirement**.

| | |
|---|---|
| learned state | **24 numbers** — the insulin an hour needs, in units |
| start value | the profile basal |
| update | slow, from the realized outcome, one cell at a time |
| delivery | a continuous temporary rate, cell ÷ 1 h |
| exception | **one** rule: hypo risk, which overrides everything |
| rises | stay with the SMB path |

Two requirements come from the measurement above and are not optional.

**The safety cut is a second number, never the learned one.** A low lowers an override that decays
on its own clock; the cell keeps what it learned. Today they are one variable, which is the root
cause of everything in the section above.

**The learned part needs a stated prior.** It has none today - its only regularisation is a side
effect of the neutral pull, and removing that pull lets it drift. For the cells this means the
profile is the declared anchor, with a weight that falls as a cell gathers observations. That is
also what makes a cell honest on screen: one with three samples must not read like one with two
hundred.

Twenty-four numbers a person can read, each with the count of samples behind it. That is what makes
it testable: the screen can show which cell has learned and which has seen nothing.

### Why an hour is a legitimate unit here

For a fast insulin with a peak at 45 minutes, one unit spreads like this, on the exponential curve
the loop already uses:

| | share of the effect | insulin still on board |
|---|---|---|
| hour of delivery | 39 % | 100 % |
| +1 h | 37 % | 61 % |
| +2 h | 16 % | 25 % |
| +3 h | 6 % | 8 % |

The effect peaks **in the hour of delivery**, and three quarters of it lands within two hours. So a
cell is responsible for a window shifted by about one hour — not three, as a slower insulin would
need. The end-of-action setting barely changes this; the peak dominates the shape.

**This must be read from the profile in force at the time, never assumed.** The database already
keeps `insulinLabel`, `insulinPeakTime` and `insulinEndTime` per profile switch, with history, so a
replay can attribute a cell correctly across a change of insulin or profile. The learned kinetics
governor accepts a peak from 30 to 240 minutes and an end from 4 to 24 hours, so a real deviation
from the profile is learnable.

## Phase 1 is answered — the credit vector

Measured on 2026-12-28 from 13 738 learned-kinetics rows covering 69 days, read off a live install.

The learned kinetics **move, and are not pinned to the profile**: the peak travels between about 45
and 55 minutes (only 0.4 % of rows sit on the profile value, which is the value before any
learning), and the end of action goes to both sides of the profile, above it on a little over half
the rows. So the curve a cell should be judged on is the learned one, not the configured one.

Across that whole range, one unit delivered in hour H lands like this:

| | H | H+1 | H+2 | H+3 | first two hours |
|---|---|---|---|---|---|
| at the configured curve | 38.9 % | 36.5 % | 16.2 % | 5.8 % | 75.4 % |
| at the learned curve today | 37.5 % | 36.4 % | 16.8 % | 6.3 % | 73.9 % |
| at the extreme of the learned range | 29.8 % | 34.9 % | 20.0 % | 9.3 % | 64.7 % |

**The answer: a cell is answerable for about two hours from delivery.** Turned round, which is the
form a learner needs, an outcome seen in hour T is credited to the cells that delivered into it:

```
T      37 %
T - 1  36 %
T - 2  17 %
T - 3   6 %
```

Two properties make this workable. The second term is almost constant - 2.1 points of spread across
every learned value seen in 69 days - so the bulk of the credit is stable. And the whole vector is a
closed form over the learned peak and end, which the loop already holds, so it should be **recomputed
per tick rather than frozen**: it costs nothing, and freezing it at the median would misplace up to
9 points of the first term when the peak drifts.

**What this does NOT give.** It says where the insulin from a cell acted. It says nothing about how
much of the glucose seen at T was insulin's doing rather than a meal or endogenous production. That
is phase 2, and it is the harder half.

## Phase 2 — measured, and it moves the design

Built from 927 complete hours over 39 days off a live database: insulin really delivered per hour
(temporary rates, falling back to the profile schedule, plus boluses), glucose, and the system's own
meal signal. Three results, in the order they appeared.

**Filtering on a rise biases the label, and the bias flips with the filter.** A label built on the
distance to target says "more insulin" on about three quarters of the cells however it is filtered,
because the glucose of someone who eats without declaring it sits above target for reasons basal must
not fix. Switch to a label built on the drift instead, and filter out the hours that held a rise, and
it says "less" on three quarters - because removing rises keeps falls. **A filter on the outcome
cannot produce an unbiased label.** The filter has to be on the cause.

**The cause signal exists and it is independent of the outcome.** The samples carry the loop's own
meal detection and the age of the last meal signal. One tick in five reports no meal within two
hours. That is the clean set, and it owes nothing to what the glucose then did.

**On the clean set the two labels contradict each other, and both are right.** During meal-free hours
the glucose is above target **and falling at the same time** - the correction is already under way.
The level label sees the gap and asks for more; the drift label sees the fall and asks for less.
Neither is usable alone, and combining them is a prediction, which the first table of this document
says has no skill here.

**The binding constraint is not the label, it is how little clean data exists.**

| cells | observations per cell in 39 days | cells with none | days to reach 20 per cell |
|---|---|---|---|
| 24, one hour | 3.0 | **3** | **256** |
| 12, two hours | 6.1 | 1 | 128 |
| 8, three hours | 9.1 | 0 | 85 |
| **6, four hours** | **12.2** | **0** | **64** |
| 4, six hours | 18.2 | 0 | 43 |

Meal-free hours arrive at under two a day, and they are not spread evenly: three of the twenty-four
hourly cells saw **none at all** in 39 days. **Twenty-four cells cannot be fed.** Eight months of
data would be needed before each one had seen twenty clean hours, by which time the person has
changed.

### Correction — the clean set was not clean

The filter used above is **not a cause filter**. `AimiMlTick.isUamDetection` fires on `rawFirstWave`,
the meal classifier reading the shape of a glucose RISE. So selecting hours with no meal signal
selects hours with no rise, which is the same outcome filter in a different coat, and it explains
why those hours came out "above target and falling": the falls are what is left once the rises are
removed.

**There is no cause-based meal signal in this data.** Carbs are entered about once a month and the
declared meal mode covers roughly one tick in seven. Everything else is inferred from the glucose
itself. So meals and basal need cannot be separated from what is recorded today.

### Does the hour of day predict anything at all

Tested out of sample: split the days in two, learn a mean drift per cell on one half, use it on the
other. If a resolution holds signal, the cell means of one half should beat a single flat mean on
the other.

| cells | gain over a flat mean, all hours | gain, "clean" subset |
|---|---|---|
| 24 | **+1.5 %** | -9.3 % |
| 12 | +1.0 % | -7.6 % |
| 8 | +0.5 % | -3.8 % |
| 6 | +0.2 % | -4.0 % |
| 4 | -0.1 % | -2.4 % |

**Knowing the hour buys almost nothing**, and on the small subset it costs. The reason is in the
spread: the drift varies about three times more **within** one hour of the day than **between** the
hours of the day.

There is a large apparent circadian pattern on all hours - peak to trough it is worth about twice
the amplitude of the basal schedule in force. But it correlates 0.55 with the share of ticks that
carry a meal signal, and its biggest hour is the evening meal. **It is largely the meal timetable,
not a basal need.** Learning from it would put insulin where the meals are, which is the SMB path's
job, and the two would dose the same event.

### What this changes

**The grid is not the question any more.** Six blocks rather than twenty-four cells remains the
right call on data volume, but the resolution test says the gain at ANY resolution is close to zero
on what is recorded. Choosing between six and twenty-four is choosing between two numbers that are
both about zero.

**The plan stops here until one of two things changes.**

- **A cause signal.** Meals declared often enough to mark them, even roughly. Without it, meal and
  basal cannot be separated, and every label measured so far is biased by the separation it assumes.
- **Or a different claim.** If the circadian dimension holds nothing, the gain the owner is after may
  be in the stability of the cascade rather than in a learned schedule - a question this document
  already raises at the end and which no measurement here contradicts.

Building the cells now would produce twenty-four numbers that move, look learned, and carry a signal
measured at about one and a half per cent.

### Side finding, outside this design

The meal detector fires **about eighteen times a day, four to five of them between one and five in
the morning**, counted as distinct onsets over 33 days. Those are not meals. The detector drives the
SMB path, so this belongs to whoever owns that path, not to this document.

## The three hard points, in order

1. ~~**The attribution window.**~~ **Answered above**, and it holds: about two hours from delivery,
   with a credit vector recomputed from the learned kinetics each tick.
2. **The label of a cell.** STILL OPEN, and now the blocking one. Measured above: a level label and
   a drift label contradict each other on the same clean hours, and a filter on the outcome biases
   whichever is chosen. What is settled is the filter - on the loop's meal signal, never on the
   observed rise - and the grid the data can feed.
3. **The hypo rule.** The single exception. It replaces 19 hand-tuned numbers on its own, so it has
   to be defined from a measurement rather than from a setting.

## Where the data comes from

**The database, not the CSV.**

- The CSV carries a bolus column about five times the real value, and its header has drifted before.
- The database carries `outcomeBg30Mgdl` already resolved, so the label is not recomputed.
- Since database version 39 it carries `tickOutcome`, which says **which path decided** each tick —
  without it a direct-trial tick cannot be told from an ordinary one.
- It already carries the insulin kinetics per profile switch, as above.

**Learned kinetics should get a small table of their own.** They live in a CSV today and there is no
table for them. A replay needs to ask "what did the system believe at this moment" — a few numbers a
day, timestamped and versioned, not the whole record stream. One small table, not a port of
everything: a migration that forgets `dropCustomIndexes` stops the app opening, which happened on
2026-12-27 and was caught by a test in an unrelated module.

## Measurability by construction

The hourly structure gives the measurement design for free. **Each hour is drawn at random between
the learned cell and the profile cell**, and which arm it fell in is written down. Over two weeks
each cell gets about seven draws per arm, and **each hour is its own control**.

This is not a nicety. A direct trial has been running since 2026-12-14 and **nothing can be said
about whether it helps**, because it was switched on once and never alternated. A before-and-after
design would need about seventy days per arm to see a difference of the size worth seeing; nine were
available. No amount of analysis recovers that.

Anything that cannot alternate cannot be judged, and should not be built.

## Phases

| phase | output |
|---|---|
| 0 | The share of time and of the error that slow drift explains, against rises. Decides whether this is worth doing at all. |
| 1 | The attribution window, from the learned kinetics. |
| 2 | The cell label, with the undeclared-meal check. |
| 3 | The hypo rule, from a measurement. |
| 4 | A replay rig, off the phone, on a database export, written in Rust from the start if a watch is a target. |
| 5 | The alternating runtime, and only then a comparison. |

The replay rig is the deliverable of phase 4, not the model. Without it every idea costs two weeks of
real data.

## What this removes

If it works, the 28 expert keys become **24 readable cells and one hypo rule**. Not a shorter list of
settings — nothing left to guess, and something to look at instead.

## Open questions for the reviewer

- Is the division of labour right? Basal on slow drift, SMB on rises, is a measured conclusion from
  one person's data, not a law.
- Should a cell be a clock hour, or a window anchored on the learned peak?
- Is one hypo rule enough, or does severity need its own?
- Does the instability of the current cascade (frequent large swings in the delivered rate, already
  recorded elsewhere) have more to give than a better model? It may be the larger win.
- What shape should the prior take - a fixed weight on the profile, or one that falls with the
  sample count? The second is more honest and harder to tune.
- Should the hypo override be a factor on the cell, or a floor under the delivered rate? A factor
  can be outrun by a cell that keeps learning upward; a floor cannot.
