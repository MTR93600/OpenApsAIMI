# AIMI basal settings: cut the surface before the Rust move

**Status: DRAFT. It needs review before any of it is applied.**
It changes what a user may move on a dosing path, so a clinician must look at the parts that
change behaviour before they reach a phone. Nothing here is medical advice.

This document holds no patient data. Where a measurement is named, only the mechanism is given,
never a recorded value.

## 1. Why this comes first

The long-term goal is to move the basal decision to the Rust kernel that already serves the SMB
path (`rust/aimi-ml` and `:plugins:ml`). That move is blocked by the size of the input it would
need. A basal producer in Rust would have to receive about 32 preference values across a
hand-written C ABI, on two platforms, or leave half the decision in Kotlin and accept a split
decision path.

So the settings are not a clean-up to do afterwards. **Deciding which settings are real is the
same work as writing the Rust input contract.** Every key removed is one value that never has to
cross the boundary.

There is a second reason. A replay study of the basal channel found three settings groups that
cannot change the delivered rate at all, and one that advertises a range of which half does
nothing. A user asked to choose among those is being asked a question with no answer.

## 2. The inventory

Keys whose enum name starts with `OApsAIMI` and contains `Basal`. Seventeen of them.
Level is from `AimiSettingsManifest.kt`.

| key | default | range | level | class |
|---|---|---|---|---|
| `key_use_aimi_t3c_adaptive_basal` | true | — | ADVANCED | USER_CHOICE |
| `key_aimi_anticip_basal_floor` | false | — | ADVANCED | USER_CHOICE |
| `key_aimi_t3c_hyper_basal_floor` | true | — | ADVANCED | USER_CHOICE |
| `key_aimi_activity_basal_cap_factor` | 1.3 | 0.5–3.0 | ADVANCED | SAFETY_BOUND |
| `key_aimi_adaptive_basal_max_scaling` | 1.3 | 0.5–2.0 | EXPERT | SAFETY_BOUND |
| `key_aimi_basal_slew_limit` | true | — | EXPERT | INTERNAL (guard) |
| `key_aimi_basal_channel_safety_guards` | true | — | EXPERT | INTERNAL (guard) |
| `key_aimi_dynamic_basal_stack_cap` | true | — | EXPERT | INTERNAL (guard) |
| `key_aimi_basal_terminal_invariants` | true | — | EXPERT | INTERNAL (guard) |
| `key_aimi_basal_stack_terminal_cap` | **false** | — | EXPERT | INTERNAL (guard, shadow) |
| `key_aimi_traj_bridge_basal_survives` | **false** | — | EXPERT | INTERNAL (guard, shadow) |
| `key_aimi_engine_hyper_rate_bound` | **false** | — | EXPERT | INTERNAL (guard, shadow) |
| `key_aimi_basal_projected_error` | true | — | EXPERT | INTERNAL (shape) |
| `key_aimi_t3c_autodrive_basal_authority` | true | — | EXPERT | INTERNAL (routing) |
| `key_aimi_gov_hold_basal_floor_rate` | 0.85 | 0.80–0.95 | EXPERT | INTERNAL (dead) |
| `key_aimi_gov_hold_basal_decay_rate` | 0.98 | 0.90–0.999 | EXPERT | INTERNAL (dead) |
| `key_aimi_gov_hold_basal_floor_severe` | 0.88 | 0.80–0.95 | EXPERT | INTERNAL (dead) |
| `key_aimi_gov_hold_basal_decay_severe` | 0.975 | 0.90–0.999 | EXPERT | INTERNAL (dead) |

Three real user choices. Two safety bounds. Thirteen internal values.
Thirteen of the seventeen are already EXPERT. None is SIMPLE.

Add the governance siblings, the three real ceilings (`autodriveMaxBasal`, `meal_modes_MaxBasal`,
`ApsMaxBasal`) and the T3C shape keys and the surface reaches about 32, of which about 24 are
developer tuning.

## 3. The eight governance keys: measured, not assumed

There are eight, not four. Beside the `gov_hold_basal_*` four there are four `gov_hold_agg_*`
twins (`floor_rate` 0.70, `decay_rate` 0.97, `floor_severe` 0.72, `decay_severe` 0.965). They feed
the same governor and belong in the same decision.

All eight are hysteresis constants of the learning-rate governor inside `BasalNeuralLearner`. The
governor chooses one of four actions and writes `internalBasalScalingFactor` and
`internalAggressivenessFactor`.

**An earlier draft of this document claimed these keys cannot change the delivered rate**, on the
grounds that the runtime reads `neuralFactor ?: internalBasalScalingFactor` and so skips the
heuristic whenever a model is loaded. **A replay measurement refuted that claim.** With all eight
keys set to the bottom of their declared ranges, and then to the top, the delivered basal rate
differed on 3 of 56 ticks, by 0.02 to 0.09 U/h, which is under 1.6 %. The three ticks were the ones
where no other guard was binding.

The path has since been traced in the code, and it is **not** the one guessed above. Two things
were wrong in that guess and both matter.

**H is not the heuristic fallback.** In `bootstrapPhysiologyAfterEarlyTick`, H is
`basalLearner.getMultiplier()` — class `BasalLearner`, a 40/35/25 blend of three time scales with
its own state file, which reads **no preference at all**. The eight keys cannot move H by any path.

**The combination is not a plain minimum.** `BasalAdaptiveMultiplier.combine` is:

```kotlin
if (hMult < 0.99 || nMult < 0.99) min(hMult, nMult)
else (hMult * 0.55 + nMult * 0.45).coerceAtLeast(1.0)
```

H floors at 0.70, N at 0.80, so on a defensive tick the deeper cut can come from H alone. The boost
branch means the applied multiplier is **not** bounded at 1.0: it can raise a rate, up to the
`OApsAIMIMaxMultiplier` ceiling, on any tick that is not already on `maxSafe`.

**The eight keys split 4 and 4.** This is the result that decides the lot.

- The **four decay keys** are read only inside the `HOLD_CONSERVATIVE` branch of
  `applyGovernanceGuardrails`, where they move `internalBasalScalingFactor` and
  `internalAggressivenessFactor`. Those are the `neuralFactor ?: internalBasalScalingFactor`
  fallback, which a loaded model bypasses. For this tick's dose they are inert while a model is
  loaded.
- The **four floor keys** are read a second time, filling `GovernanceSnapshot.activeBasalFloor`.
  That value becomes the belief leaf `T3C_GOVERNANCE_FLOOR`, of weight 0.35/0.14, in the RBT
  extended signals. That leaf is their one numeric use, and it exists only while the governor is in
  `HOLD_CONSERVATIVE`, which a hypoglycaemia episode turns on.

A low-weight leaf, live only during a hypo episode, is exactly the signature the replay measured:
3 ticks of 56, under 1.6 %. The mechanism is identified.

Two carries that look like paths and are not: `governanceBasalFloorUph` is passed into
`T3cBasalFirstResolution` but neither `resolveT3cBasalFirst` nor `decideT3cBasalFirstProduction`
reads it, and `activeBasalFloor` is otherwise only a telemetry field, a log line and a reason code.

## 4. `key_aimi_adaptive_basal_max_scaling` advertises a range of which half is dead

The key is declared with `min = 0.5, max = 2.0`. The code reads it as `max(1.0, pref)`.

A user who lowers it to 0.7, meaning to be more careful, gets 1.0 and is never told.
The setting does not merely confuse: it answers a different question from the one it asks.

Two ways out, and they are not equivalent:

- **Narrow the declared range to 1.0–2.0.** Honest, no behaviour change, small.
- **Honour the lower half.** This gives the learned channel the room to cut that it does not have
  today, and it is a dosing change. It needs replay evidence first.

The second is tempting because the same study found that the protective side of this channel is
bounded three times over: by this read, by a hard-coded runtime floor with no key, and by a clamp
on the training label itself. Widening one of the three alone changes little. That work belongs in
its own document, not in a settings clean-up.

## 5. The seven reduce-only guards need seven decisions, not one

These guards can only lower a rate. That makes them good candidates to become fixed behaviour with
no switch at all. But they do not all start from the same place:

- **Four default to on** (`basal_slew_limit`, `basal_channel_safety_guards`,
  `dynamic_basal_stack_cap`, `basal_terminal_invariants`). Freezing them on is a no-op for anyone
  who never touched them, and it removes the chance of a user turning a protection off by accident.
- **Three default to off** (`basal_stack_terminal_cap`, `traj_bridge_basal_survives`,
  `engine_hyper_rate_bound`). These are deliberate shadows: they compute their verdict on every
  tick and record it without acting. Freezing them **on** would arm behaviour that has never
  dosed. Freezing them **off** would delete a protection that was written for a reason and would
  throw away the shadow record with it.

So: the four on-by-default guards can be frozen in one lot. Each of the three shadows needs its own
decision, backed by its own replay numbers — how often it would have bound, and by how much.

## 6. Hiding is not removing

This distinction decides the risk of every lot below.

- **Changing a level in `AimiSettingsManifest.kt` changes nothing about dosing.** The default keeps
  acting. The key is only off the screen.
- **Freezing a value changes dosing** for every user who had moved it, and only for them.
- **Deleting a key** changes dosing for everyone whose stored value differed from the default.

`AimiSettingsManifest.kt` is the single source of levels and has a reachability guarantee over
AIMI-scoped keys, so removing or re-levelling an entry will break its own tests until the entry is
removed too. `app/src/testFull/resources/prefs-schema.txt` holds the preference schema as a golden
list and will fail rather than fail to compile.

## 7. The lots

Each lot is separately reviewable and separately revertible. No lot starts before the one before it
is measured.

**Lot 1 — the eight `gov_hold_*` keys. The stated proof FAILED; a narrower one passed.**

The gate written for this lot was: *replay the corpus with the keys at both range ends and show no
tick differs*. That gate did **not** pass. At the range ends, 3 of 56 ticks differ, by up to
0.09 U/h.

A narrower question was then measured: what the deletion would actually do, which is to replace
each stored value with the declared default. On the corpus, exactly one key was stored off its
default (`gov_hold_basal_floor_rate` at 0.80 against a default of 0.85). Replacing the stored values
with the defaults changed **0 of 56 ticks**, total rate difference 0.0000 U/h.

So the deletion is safe on this corpus, but not for the reason first given. It is safe because the
stored value happens to sit close enough to the default never to bind, not because the value is
dead. Two limits follow and both must be stated to whoever approves this lot:

- One corpus, 56 ticks, one hypoglycaemia episode. The governor's hold floors are exactly what a
  longer hypo-governed stretch would exercise, and this corpus barely does.
- Anyone whose stored value sits further from the default than this one does may see a change. The
  measurement above does not cover them.

That reading has now been done, and section 3 records it. The result splits the lot:

- **The four decay keys can go.** Their only reach is a fallback a loaded model bypasses. The one
  thing they still shape is the `basalScale` column of the training CSV, which is a slow,
  corpus-mediated effect, not this tick's dose.
- **The four floor keys cannot go on this evidence.** They have a live numeric path to the rate
  through a belief leaf, and that path is only awake during a hypoglycaemia episode. The corpus has
  one such episode. Removing them is a dosing change in exactly the condition the corpus covers
  worst.

**A larger finding displaces this lot.** While tracing the keys, the CSV write was read:

```kotlin
return "$nowMs,$bg,$eventualBg,$basal,$target,$accel,$duraMin,$duraAvg,$iob," +
    "$internalAggressivenessFactor,$internalBasalScalingFactor,${physio.joinToString(",")}," +
    "$bolusInsulinU,$cobGrams\n"
```

The `basalScale` column holds the raw `internalBasalScalingFactor`. That is **not the multiplier the
tick applied**, for three independent reasons: it is the heuristic fallback, which a loaded model
bypasses; it is unclamped, while the applied value is `coerceIn(0.80, ceiling)`; and it is written at
the end of the tick, after the governor may have moved it, while the applied value was computed at
the start.

`BasalMlTrainingCoordinator` reads that column back as the anchor the label is built around. So
every basal model trained so far has been fitted around a number no tick ever applied. Cutting
settings on a learner whose corpus anchor is wrong is the wrong order of work: **this should be
lot 1, and the settings lots should follow it.**

**Lot 2 — stop the range that lies.** Narrow `adaptive_basal_max_scaling` to 1.0–2.0, matching what
the code does. Risk: none; it is a declaration change. It also makes the lie visible to whoever
later decides whether to honour the lower half.

**Lot 3 — freeze the four on-by-default guards.** Remove their switches, keep the behaviour.
Proof needed: replay with each switch off, and record what each guard binds and how often, so the
removed choice is documented rather than merely removed.

**Lot 4 — one decision per shadow guard.** Three separate studies, three separate verdicts. Output
is a number for each: how often it would bind and by how much. Then arm, drop, or leave as shadow.

**Lot 5 — the user-facing screen.** With the internal keys gone, the basal screen holds three
choices and two bounds. That is the screen a non-technical person can be asked to use, and it is
also the shape of the Rust input contract.

## 8. What this buys the Rust move

After lot 5 the basal decision depends on three user choices, two bounds and the three real
ceilings. That is eight values, not thirty-two.

Eight values fit in one flat C struct. Thirty-two do not, not without hand-written marshalling in
four places per call, on a boundary where both ends compare an ABI version and refuse on a
mismatch.

Two constraints found during the feasibility study belong here, because they shape what comes after:

- There is no JVM native build, so the replay bench, which runs as an Android host test, can never
  call the Rust kernel. Validation of anything written in Rust has to go through the parity-twin
  pattern that `aimi-uam` already demonstrates: the Kotlin twin stays testable on the bench, the
  Rust side is tested in Rust, and a parity test proves the two agree.
- A build without Rust still succeeds and the kernel reports that it is not available. That is
  acceptable for a model that adjusts an SMB. For a basal rate it is not: the Kotlin fallback must
  be a real, safe rate, and on a target that cannot carry the kernel the feature must be visibly
  absent rather than silently inert.
- **The outcome horizons do not match, and not only in length.** The basal label in the CSV is a
  *mean over the window 45 to 120 minutes* after the tick, refused below six readings, with a
  separate minimum-over-window test and a fifteen-minute rise scan. The database row carries *one
  reading at +30 minutes*, and the capture closes the row at +45. Porting the basal label is
  therefore not a matter of widening a constant: the table has no shape for a windowed outcome.
  Decide this before the migration is written, not during it.
- **Rust does no I/O.** `aimi-ml-core` is `no_std` plus `alloc`, and the training entry point is
  `aimi_ml_train_start(const uint8_t *corpus_ptr, size_t corpus_len, ...)` — a pointer and a
  length. Rust will never read the CSV or the database. The real question is which Kotlin module
  fills that buffer, and only `:plugins:ml` calls that function. It does not depend on
  `:plugins:aps`, where the CSV reader is `internal`. That single fact, not preference, is why the
  corpus has to become the database.

## 10. Status

**Done.** The training row now also records the scaling decision: four columns appended last,
`appliedBasalMultiplier`, `hMult`, `nMult` and `nSource`. `basalScale`, the label and the trainer
are untouched, so no model and no dose changes; the corpus simply starts carrying the truth beside
the old anchor, in the names and units the database table will use.

Measured: the replay bench shows 0 of 56 ticks changed. The dose lock showed 790 differing lines of
31507, and every one of them is a write to `basal_adaptive_records.csv` — no dose, effect or command
line moved. The lock was then regenerated and the full CI suite ran green over 3376 result files.

**Not done, and deliberately so.** The anchor has not moved. Moving it needs the label window to
move with it, because the applied multiplier can sit at 0.70 while the label floor is 0.85, and
`clampedBasalLabel` drops a row whose clamp would flip it — which would silently censor exactly the
protective rows. It also needs the self-reference to be handled: the applied value contains the
model's own output, so anchoring on it trains the model on itself. The SMB side solved that by
splitting the fields, which is what the four new columns now make possible.

## 9. What the reviewer should check

- The classification in section 2. It is a judgement, and three of the calls are arguable:
  `t3c_autodrive_basal_authority` (routing, but it changes which producer wins),
  `basal_projected_error` (shape, not a guard), and `anticip_basal_floor` (a floor, so it can raise
  a rate, unlike the seven reduce-only guards).
- That the four `gov_hold_basal_*` keys really are inert. The claim rests on
  `neuralFactor ?: internalBasalScalingFactor` and on a model being loaded. If a user runs without
  a model, the fallback is live and these keys act.
- Whether freezing a guard that defaults to on is acceptable for someone who had turned it off on
  purpose. Their rate will change.
- The lot order. Lot 4 is the slowest and could be split out entirely if the settings screen is
  wanted sooner.

## 11. Four candidates, read again on 2026-12-23

Eight readings, four of them adversarial, against the four things that could come next. The order
below is what they produced, and it is not the order this note had.

### 11.1 A new candidate, created by the column change itself

`BasalAdaptiveRecordsCsv.ensureCsvSchema` had three defects, and the commit that added the four
columns is what made them fire:

- `AimiStorage.readLines` answers an **empty list when the file is unreadable**, and
  `readFirstLine` answers `null` both for an empty file and for an unreadable one. The code wrote
  the header alone in both cases, so one failed read replaced the whole training corpus with a
  single line, with nothing logged.
- `writeText` truncates before it writes. A crash during the rewrite lost everything.
- It is not a one-shot. A failed write leaves the header stale, so the whole-file rewrite is retried
  on every tick, for ever.

Fixed: the empty-list case is now read as a failure and the file is left alone, the size separates a
truly empty file from an unreadable one, and the swap goes through `AimiStorage.rewriteLines`, which
builds a scratch sibling and renames it into place. Six tests in
`BasalAdaptiveRecordsCsvSchemaTest` pin it; one of the six fails on the old code, and that one is
the erasure.

**Still open.** The rows are still held as a `List<String>` during the rewrite, so the peak memory
is about twice the file size, and this file has no retention rule. Removing that needs a line
*sequence* from the storage layer: `AimiStreamingLines` walks a file with bounded memory but calls
back rather than yielding, and a sequence built on it would leak the open file if the consumer
stopped early. That is a change of its own, and it is the reason the retention question should be
answered at the same time.

### 11.2 The anchor gap is now measured, not argued

The claim that the move could not be measured before weeks of new rows was **wrong**.
`AIMI_Decisions.jsonl` has always carried `adjustments.adaptive_basal` with `h_mult`, `n_mult`,
`combined` and `n_source`, per tick, with a timestamp, and it is archived for twelve months. Joining
it to the corpus rebuilds the applied multiplier over history.

Measured on 1707 joined ticks. The two files are written about half a second apart, and the result
is flat from a 5-second join window to a 300-second one, so the join is not an artefact:

| | |
|---|---|
| median \|applied − anchor\| | 0.066 |
| ticks differing by more than 0.05 | 54.8 % |
| ticks differing by more than 0.10 | 36.1 % |
| mean signed difference | **−0.104** |

The anchor the trainer uses is, on average, 0.10 of multiplier **above** what the tick really
applied, and it is wrong by more than 0.05 on over half the ticks. That is the number that decides
whether the move is worth its risk.

Coverage caveat: 1707 of about 17 000 corpus rows, limited to the days the journal exports cover.
It is a sample, not the whole history.

### 11.3 Two traps that must be handled when the anchor moves

- **Never add the new column to `required`.** `BasalMlTrainingCoordinator.readRaw` builds
  `requiredMaxIdx = required.max()` and skips any row shorter than it. `appliedBasalMultiplier` sits
  in the last block, so putting it in `required` would drop every row written before the column
  existed — the whole history, on the day the anchor moves. It must be read like the optional
  columns, with a fall back to `basalScale`.
- **The label window cuts both ways.** The known half is that a row recorded at an applied 0.70 with
  a label asking for less is dropped, which censors the protective rows. The half this note missed:
  a row at 0.70 asking for a little more, say 0.72, is **kept and relabelled 0.85**, because neither
  flip guard fires. The head is then taught a forced +21 % on exactly the ticks where the H channel
  was defending. Any decision on `BASAL_MIN` must cover that case, not only the dropped rows.

### 11.4 The decay keys need one fact nobody here can read

Cutting them is safe only if the stored values already equal the defaults, because with adaptive
basal on and no model loaded the decay is live and reaches the pump rate. On iOS the settings live
in an encrypted store, and the exported preference file is encrypted too, so the values can only be
read from the settings screen by the person who owns the device. That is the blocker, and it is not
a code question.

A second finding reorders this lot: the decay keys still shape `basalScale`, which is still the
training anchor. Cutting them before the anchor moves would change the corpus under the very
measurement that justifies moving it. The anchor work goes first.

### 11.5 The database head stays blocked, and nothing is lost by waiting

`HeadMode` has exactly two values, both written as a byte into the model file, and the whole Rust
training pipeline is denominated in insulin units. A basal multiplier is dimensionless, so a basal
head is a third `HeadMode` plus a third label definition — a change of the model file format, not a
column. A third `schema_code` is **not** forced: `KnownSchema::for_feature_count` already maps 28
features to the AIMI UAM schema, so a basal head that reuses those features needs no new schema.

Until the format question is decided, any column added to the table is a guess. Nothing is lost by
waiting, because the CSV already records the four fields with a timestamp — provided 11.1 keeps it
alive.
