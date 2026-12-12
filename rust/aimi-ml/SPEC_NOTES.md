<!-- Plugin ML AIMI - MTRDIAB -->
# Spec notes for the Rust kernel (lot L2)

Where SPEC 3 was not clear, or did not agree with SPEC 2, 5 or 6, the kernel follows the
choice below. The rule used each time: take the reading that rejects more, never the one
that runs a model it is not sure about. Points marked **Question** need the author's decision.

## 1. "kernelMinVersion" is not a field of the artifact

SPEC 5 (`ModelRef.kernelMinVersion`, section 1.3.3) checks `kernelVersion >= kernelMinVersion`,
but the SPEC 3 header has no such field. The field that plays this role inside the artifact is
`inference_spec_version`: it says which forward rules the model needs. The kernel supports
version 1 and rejects a higher one with `E_INFERENCE_SPEC_TOO_NEW` (test
`kernel_min_version_too_high_is_rejected`). The `kernelMinVersion` of the registry stays a check
in the Kotlin shell, before the bytes reach the kernel.

**Question:** SPEC 5 names a function `aimi_kernel_version()`; SPEC 2 does not list it among the
exports. Only `aimi_ml_abi_version()` exists now. Should a `aimi_ml_kernel_version()` export be
added (it changes the V1 ABI list of SPEC 2)?

## 2. Where PReLU alphas are stored

SPEC 3 B.5 says "weights, then biases, per layer" and never says where PRELU alphas go. H-B
encodes the teacher's LeakyReLU(0.01) as PRELU with one shared alpha per layer, so the alphas
must be in the file. Choice: **after the biases of their layer**, as f32, and they are counted
in the layer's `param_count` and in `total_param_count`. `total_weight_count` and
`total_bias_count` of the WEIGHTS sub-header do not count them.

Effect: the V1 teacher (20 -> 16 -> 8 -> 1, two PRELU layers with one alpha each) has
`total_param_count = 483`, not 481, and the file is **3 216 bytes**, not 3 208 as in the SPEC 0
table (WEIGHTS section 1 956 bytes instead of 1 948). **Question:** confirm this layout, or say
where the alphas should go. It is a format decision: once a model is written, it cannot change
without a `format_version` bump.

## 3. Place of `host_id` in TRAINING_META (SPEC 6 section 5.3)

"In the reserved bytes, at the tail of the payload": the last field of B.6
(`teacher_model_version`) ends at byte 108 of the 128-byte payload. `host_id` is at bytes
**108 to 123**; bytes 124 to 127 stay reserved. The host id must be printable ASCII followed only
by 0x00 bytes, else `E_META_INCONSISTENT`. An artifact with an empty host id never matches any
host (`E_HOST_MISMATCH`): a model that does not say which host it was trained for is not run.

## 4. Signature of `aimi_ml_predict_residual`

SPEC 2 gives `(model_ptr, model_len, features_ptr /* N x f32 */, out_residual)`. Two arguments
were added:

- `host_ptr, host_len`: SPEC 6 requires the reader to reject a model of another host
  (`E_HOST_MISMATCH`), and the kernel cannot know the calling host otherwise.
- `features_len`: without it the kernel would read N floats from a pointer it cannot check.
  The call fails if `features_len` is not the model's feature count.

On any failure `out_residual` is set to NaN (the SPEC 5 JNI sketch also uses NaN for an error),
so a caller that ignores the return code still cannot use a number. The host barrier of SPEC 6
A7 rejects non-finite values anyway.

The kernel keeps no state: it validates the whole artifact (CRC included) at every call. For a
3 KB teacher this is a few microseconds. SPEC 5 section 1.3.1 imagines loading the model bytes
once; that would need a handle in the ABI. **Question:** keep the stateless call (simpler, no
stale model in native memory), or add a load/handle API later?

### Two more signature changes (questions for the author)

- `aimi_ml_simulate_int8` has an extra `out_metrics_len` argument after `out_metrics_ptr`. Without
  it the kernel cannot know how many bytes it may write. SPEC 2 signs this function in V1 so that
  the ABI is never reopened, so this must be approved before the JNI and cinterop are written.
- `aimi_ml_train_collect` takes `out_model_len` and `out_journal_len` as pointers (in/out), not as
  values. SPEC 2 asks for a size query (call with zero lengths, get the sizes back), and that
  needs a way to give the sizes back.

## 5. How a rejection reaches the shell

SPEC 2 return codes have no room for the 28 codes of SPEC 3. A rejected artifact returns
`INVALID_ARGUMENT` (1), and `aimi_ml_last_error` gives the text
`model rejected: E_<NAME> (0x<code>)`. The text is for logs and the status screen only, never for a
dose decision. A non-finite output returns `NUMERIC_FAILURE` (5); a panic returns `INTERNAL` (8).
The Kotlin read-only reader of SPEC 3 D.2 gets the exact code by parsing the file itself.

`aimi_ml_last_error(buf, len)` returns the full message length (0 = the last call did not fail)
and copies at most `len` bytes, with no terminating zero. The message is cleared at the start of
every other export, so it always describes the last call on this thread.

## 6. Version 0

The rule "F-2 <= v <= F" would accept `format_version = 0` and "S-1 <= v <= S" would accept
`inference_spec_version = 0`. Version 0 never existed, so both are rejected as `..._OBSOLETE`.
`feature_schema_version = 0` is rejected with `E_FEATURE_SCHEMA_VERSION`.

## 7. Order of the checks (which code wins)

1. magic (`E_MAGIC`; fewer than 8 bytes: `E_TRUNCATED`), then header length 48 bytes;
2. `format_version`, **before the CRC**, because a new format may change the CRC itself;
3. `header_len` = 48, `total_len` against the buffer (`E_TRUNCATED` / `E_TRAILING_BYTES`), size
   limit (65 536 teacher, 8 192 student);
4. walk of the section frames up to INTEGRITY (`E_TRUNCATED`, `E_TRAILING_BYTES`,
   `E_SECTION_MISSING` if there is no INTEGRITY), then the CRC (`E_CRC_MISMATCH`);
5. `inference_spec_version`, `feature_schema_version`, kind and precision, flags;
6. order of the sections, then the content of FEATURE_SCHEMA, ARCHITECTURE, NORMALIZATION,
   WEIGHTS, TRAINING_META, then the host.

## 8. Codes chosen where SPEC 3 names none

| Case | Code |
|---|---|
| `header_len` not 48; FEATURE_SCHEMA `descriptor_len` not 40 | `E_META_INCONSISTENT` |
| a payload shorter than its content needs | `E_TRUNCATED` |
| a payload longer than its content needs | the code of that section (`E_META_INCONSISTENT`, `E_ARCH_INCONSISTENT`, `E_NORM_INVALID`, `E_WEIGHTS_COUNT`) |
| `feature_count` 0 or above 64; layer wider than 128; more than 8 layers; more than 32 768 parameters | `E_SIZE_LIMIT` |
| 0 layers, a dimension 0, `has_bias` not 1, wrong `param_count` | `E_ARCH_INCONSISTENT` |
| INTEGRITY with a wrong length, an unknown algorithm or a wrong `covered_len` | `E_CRC_MISMATCH` |
| WEIGHTS `precision` byte not equal to the header | `E_META_INCONSISTENT` |
| a teacher with the `HAS_STUDENT_LINK` flag, `student_spec_version` not 0, or a STUDENT_LINK section | `E_META_INCONSISTENT` |
| an unknown section without the OPTIONAL bit (with or without the CRITICAL bit) | `E_SECTION_UNKNOWN_CRITICAL` |
| an unknown section with both the OPTIONAL and the CRITICAL bit (the safer reading) | `E_SECTION_UNKNOWN_CRITICAL` |
| an OPTIONAL unknown section before TRAINING_META, or a known section after an extension | `E_SECTION_ORDER` |
| `gate_passed` not 0 or 1; bad `host_id` bytes | `E_META_INCONSISTENT` |
| a student artifact (INT8): the int8 path is lot L9 | `E_PRECISION_NOT_SUPPORTED` |

## 9. Feature schema comparison (prefix rule)

Descriptor `i` of the artifact must be entry `i` of the reader's registry (the Rust copy of
`SmbFeatureSchemaV1`). Compared: `feature_id`, `position`, `group`, `unit_code`, `name`, the
REQUIRED flag and the bits of `neutral_value` (as f32). The WATCH_SUBSET flag is not compared:
it belongs to the model, not to the feature.

- an id that the registry does not have, or a same id with another unit, group, name or required
  flag: `E_FEATURE_UNKNOWN_ID` (SPEC 3 (f): such a change needs a new id);
- a known id at another position, a `position` that is not the index, or a repeated id:
  `E_FEATURE_ORDER`;
- a neutral value that differs, or is not finite: `E_FEATURE_NEUTRAL_INVALID`;
- group PHYSIO (3) or 4 to 255: `E_FEATURE_GROUP_UNKNOWN`. Groups 1 and 2 are known codes, but no
  V1 feature uses them, so they fail the registry comparison (`E_FEATURE_UNKNOWN_ID`).

An artifact with fewer features than the registry (a prefix) is accepted, but the caller must then
pass exactly that many features: the kernel never cuts an input vector by itself.

A test (`tests/kotlin_schema_parity.rs`) reads the Kotlin file and fails on any difference with
the Rust registry, including the unit codes 10 to 12 of SPEC 6.

## 10. What is not checked

Reserved bytes and padding bytes are not checked to be zero. The CRC covers them, and SPEC 3
allows reserved tails to be given a meaning later without a version bump: an old reader that
required zeros would then reject new files. (Since SPEC 7, bytes 124 to 127 of TRAINING_META
have a meaning and are checked: points 16 and 24. No reserved byte is left in that payload.) `gate_passed = 0` does not make the reader reject a
teacher: promotion is decided by the registry (SPEC 4), not by the file reader.

## 11. Determinism flags

SPEC 2 asks for `-C target-feature=-fma` "on targets that would enable it by default". Rust and
LLVM never fuse a separate `*` and `+` without fast-math flags, and on aarch64 there is no `fma`
feature to switch off (FMA is part of the base instruction set, it is only used when asked for).
So no flag is set. The test `no_fma_contraction` uses values where a fused result differs from
the conforming one; it passes in debug and release on aarch64-apple-darwin and on
x86_64-apple-darwin.

`panic = "unwind"` is set for the whole workspace, because Cargo cannot set `panic` for one crate
only. The core has no reachable panic anyway (clippy denies indexing, `unwrap`, `expect` and
`panic!` in its non-test code). A future Pebble build will have its own profile.

## 12. Library name

SPEC 2 names the crate `aimi-ml-ffi`; SPEC 5 loads `libaimi_kernel.so` and links
`AimiKernel.xcframework`. Both are kept: the crate is `aimi-ml-ffi`, its library is
`aimi_kernel`.

## 13. Conformance vectors of SPEC 3 (e) are not produced yet

SPEC 3 (e) wants `aimiModelVectorsV1.jsonl` with 128 teacher vectors next to frozen artifacts
`teacher_v1.aimi` and `student_v1.aimi`. This lot has hand-computed tests, a frozen output of a
sample model, and a no-FMA test, but no frozen trained artifact (there is none before lot L8) and
no student (lot L9).

**Question (data protection):** SPEC 3 (e) asks for "at least 57" vectors taken from **real
replays** of the training corpus, stored in the repository. These are CGM and insulin values of a
real person, and the repository is public. They must not be committed as they are. Options:
de-identified and shifted values reviewed by the author, or synthetic vectors only (zero, neutral,
unit, LCG), or a private test set outside the repository.

## 14. Note for lot L8 (training)

The producer guard (`std <= 1e-6 -> 1.0`, `norm::guard_normalization`) must be applied **after**
the f64 to f32 conversion: a f64 `std` just above 1e-6 can round to a f32 at or below 1e-6, and
the reader would then reject the artifact. The producer must also run `read_teacher` on the
bytes it wrote before saving them, because the writer does not validate.

Both are done by `aimi-ml-train` (lot L8): the guard runs on the f32 values, training uses the
guarded f32 constants (converted back to f64), and the artifact is read back with
`validate_teacher` (host and head mode of the run) before it leaves the run.

---

# Lot L8 and SPEC 7 (written 21 November 2026)

## 15. Two known feature schemas, one registry

The reader now knows `aimi-smb-core-v1` (F01 to F20) and `aimi-uam-v1` (F01 to F28, SPEC 7
section 4). The first is an exact prefix of the second, so the registry of the reader is
`AIMI_UAM_SCHEMA_V1` and the prefix rule of point 9 is kept. After the descriptors pass, the
feature count must name a known schema:

| Features in the artifact | Schema | Result |
|---|---|---|
| 1 to 20 | `aimi-smb-core-v1` (or a prefix, accepted before SPEC 7) | accepted |
| 21 to 27 | none: a cut inside `aimi-uam-v1` | `E_FEATURE_UNKNOWN_ID` |
| 28 | `aimi-uam-v1` | accepted |
| 29 or more | none | `E_FEATURE_UNKNOWN_ID` (no registry entry) |

`STEPS = 13` is a new unit code (SPEC 7, amendment of SPEC 3). The registry now also holds the
domain `[min, max]` of each feature (used by the training, step 4; never written in a file).
The domains of F01 to F20 come from `SmbFeatureSchemaV1.kt`; the parity test now compares them.
The parity test also accepts a Kotlin `FeatureUnit` list with a 14th entry, as long as it is
`STEPS(13)`.

**Questions:**
- `feature_schema_version` stays **1** for both schemas, and the 8 new features are group
  `CORE_V1`, as SPEC 7 writes. SPEC 3 (f) says the version goes up at each append-only
  addition. Keep 1, or write `aimi-uam-v1` as version 2? (An old reader rejects a 28-feature
  file either way: `E_FEATURE_UNKNOWN_ID` with version 1, `E_FEATURE_SCHEMA_VERSION` with 2.)
- Is the 21-to-27 rejection right? A strict prefix reading would accept them; no producer
  writes them.

## 16. Head mode in TRAINING_META

SPEC 7 section 3: one byte in the reserved tail. It is at **byte 124** of the 128-byte payload,
right after `host_id` (bytes 108 to 123); bytes 125 to 127 are used by point 24. `0 = RESIDUAL`,
`1 = VALUE`, any other value is `E_META_INCONSISTENT`. Files written before SPEC 7 have 0
there, which is what they are (residual). No `format_version` bump.

`TeacherModel::head_mode()` exposes it. Every public call that validates a model or gives its
output takes the expected mode and checks it:

- `predict_residual` (core and FFI) refuses a VALUE model;
- `predict_value` (core and the new FFI export) refuses a RESIDUAL model;
- `validate_teacher(bytes, host, mode)` (the dose-path validation) and
  `read_teacher(bytes, mode)` (diagnostics, no host check) refuse a model of the other mode;
- `TeacherModel::predict(mode, features)`, `predict_residual` and `predict_value` on a model
  that was already read check the mode again;
- the code is a **new** one, `E_HEAD_MODE_MISMATCH = 0x1D`, like `E_HOST_MISMATCH = 0x1C` of
  SPEC 6. The host is checked before the mode. The format checks come first, so a broken file
  gives its format code whatever mode is asked.

The raw network output with no mode check (`TeacherModel::forward`) is `pub(crate)`: no other
crate can run a model without naming its mode. The training f32 check uses
`TeacherModel::predict` with the mode of the run. (Before this change, `validate_teacher`,
`read_teacher` and a public `forward` gave the raw output of a model of any mode.)

**Questions:**
- A new code 0x1D, or reuse `E_META_INCONSISTENT`? The new code tells the status screen the
  real reason; the Kotlin read-only reader will need it in its list.
- The reader does not tie a schema to a mode (a RESIDUAL model with `aimi-uam-v1` is read).
  SPEC 7 pairs VALUE with AIMI and `aimi-uam-v1`, but does not forbid other pairs. Should the
  reader refuse them?

## 17. ABI changes of lot L8 (to be approved; the ABI is not approved yet)

1. **New export `aimi_ml_predict_value`**, same signature as `aimi_ml_predict_residual`
   (including the `host` and `features_len` arguments of point 4). SPEC 2 does not list it.
   The alternative is one export with a mode argument; two exports keep each call honest about
   what its number means.
2. `ABI_VERSION` stays **1** (the ABI was never released). It now comes from
   `aimi_ml_train::FFI_ABI_VERSION` so the journal and the FFI use one value. If the ABI V1 is
   considered frozen, this must become 2.
3. The four training exports are implemented with the signatures of the L2 stub (point 4:
   `train_collect` takes its lengths by pointer). Semantics chosen where SPEC 2 says nothing:
   - `train_start` copies the corpus (the caller may free it at once); largest corpus 64 MB
     (`MAX_CORPUS_LEN`); the configuration must be exactly 128 bytes.
   - a corpus that cannot be read is **not** refused by `train_start`: the run ends with
     `CORPUS_ILLISIBLE` and a journal (SPEC 2 section 4 wants a journal for that outcome). A
     bad configuration **is** refused (`INVALID_ARGUMENT`), and no run starts.
   - `train_collect`: both capacities 0 = size query (OK, run kept); capacities big enough =
     copy, run freed, return code of the outcome (table in point 22); a capacity not 0 but too
     small = `INVALID_ARGUMENT`, run kept; still running = `BUSY`.
   - a finished run that was never collected is dropped by the next `train_start` (otherwise
     a shell that crashed before collect would block training until the process restarts).
4. The C header `include/aimi_ml.h` is updated by hand.

## 18. Corpus buffer (Kotlin writes it, `aimi_ml_train_start` reads it)

Little-endian, no alignment needed. `N` = 20 (`aimi-smb-core-v1`) or 28 (`aimi-uam-v1`).
Reference writer: `aimi_ml_train::corpus::encode` (tests use it).

Header, 64 bytes:

| Offset | Type | Field | Value |
|---|---|---|---|
| 0 | 8 bytes | magic | `AIMICRP1` |
| 8 | u16 | corpus format version | 1 |
| 10 | u16 | header length | 64 |
| 12 | u16 | feature schema version | 1 |
| 14 | u8 | schema code | 1 = `aimi-smb-core-v1`, 2 = `aimi-uam-v1` |
| 15 | u8 | head mode | 0 = RESIDUAL, 1 = VALUE |
| 16 | u16 | feature count `N` | must be the count of the schema |
| 18 | u16 | row length | `40 + 4 N` (120 or 152) |
| 20 | u32 | row count | |
| 24 | 16 bytes | host id | ASCII, 0x00 padded, not empty (`AIMI`, `OPENAPS_SMB`) |
| 40 | u32 | `rows_in_table` | journal counter of step 1 (rows of the table, before the shell's own filter) |
| 44 | 20 bytes | reserved | 0x00, not checked |

Then `row count` rows of `40 + 4 N` bytes, in any order (the pipeline sorts by
`(timestamp, rowId)`):

| Offset in row | Type | Field |
|---|---|---|
| 0 | i64 | tick timestamp, ms since epoch |
| 8 | i64 | row id of the table (second sort key) |
| 16 | `N` x f32 | raw features in schema order. A missing optional feature is already its neutral value (for the steps: neutral and `stepsAvailable = 0`) |
| 16 + 4N | f32 | **label, computed by the shell** (SPEC 7 section 7). VALUE: the D7-3 value, bounded to `[0, maxSMB]`. RESIDUAL: the SPEC 6 section 4.3 label |
| 20 + 4N | f32 | host baseline, U (VALUE: the `modelUAM.tflite` output; RESIDUAL: `baselineSmbU`) |
| 24 + 4N | u32 | presence bits: 1 = label present, 2 = baseline present, 4 = every required feature had a real value |
| 28 + 4N | u32 | regime id (a change of id between two rows in time order is a regime event) |
| 32 + 4N | u32 | markers: 1 = interval shadow, 2 = ML influenced (`decisionOrigin = ML` and `|a(t)| > 0.005 U`) |
| 36 + 4N | u16 | `baselineFormulaVersion` (`hostBaselineVersion`) |
| 38 + 4N | u8 | provenance: 0 = NATIVE, 1 = RECONSTRUCTED_BDD, 2 = RECONSTRUCTED_TREATMENTS |
| 39 + 4N | u8 | reserved, 0x00 |

The whole buffer is unreadable (`CORPUS_ILLISIBLE`) if the magic, a version, a length, the
schema code, the head mode, the host id or a provenance byte is wrong. NaN or out-of-domain
values are **not** a structural error: each such row is excluded and counted (SPEC 2 step 4),
the rest of the corpus is used.

The corpus hash of the journal and of `TRAINING_META.dataset_fingerprint` is the SHA-256 of
this buffer exactly as given, so the Kotlin side must write the rows in a stable order (by
`timestamp`, then `rowId`) for a re-run to give the same hash.

**Kotlin writer and golden test.** The Kotlin writer is `CorpusEncoder` in `plugins/aimi-learning`
(package `corpus`); the AIMI rows are built by `corpus.residual.AimiResidualCorpusBuilder` (spec 7 D7-18). The test
`aimi-ml-train/tests/corpus_golden.rs` encodes three SYNTHETIC VALUE rows, compares them with
`tests/data/value_corpus_golden.bin` (written only with `AIMI_ML_UPDATE_GOLDEN=1`; a missing file fails) and with the hex
held between the `GOLDEN_HEX_BEGIN` / `GOLDEN_HEX_END` lines of the Kotlin `CorpusGoldenTest`,
which checks the same bytes from the Kotlin side. A change to this layout must update both.

## 19. Run configuration buffer, 128 bytes

Reference writer: `aimi_ml_train::config::RunConfig::encode`.

| Offset | Type | Field | V1 value |
|---|---|---|---|
| 0 | u16 | config version | 1 |
| 2 | u16 | config length | 128 |
| 4 | u16 | `baselineFormulaVersion` of the run (homogeneity, step 5) | 3 for AIMI (SPEC 7 2.1), 1 for OpenAPS SMB |
| 6 | u16 | reserved | 0 |
| 8 | u64 | master seed (SPEC 2 step 11; never written in the journal) | |
| 16 | i64 | `t_end`, ms since epoch, > 0 | |
| 24 | u64 | `teacher_model_version` written in the artifact header | registry counter |
| 32 | i64 | `created_at_ms` written in TRAINING_META | given by the shell, so the artifact does not depend on the clock |
| 40 | 32 bytes | parent model id, ASCII, 0x00 padded (all 0 at bootstrap) | |
| 72 | u16 | window, days | **90** |
| 74 | u16 | washout, hours | **6** |
| 76 | u16 | reconstructed cap, percent | **50** |
| 78 | u16 | held-out, days | **7** |
| 80 | u16 | purge, rows | **12** |
| 82 | u16 | block, rows | **12** |
| 84 | u16 | validation block modulo | **5** |
| 86 | u16 | reserved | 0 |
| 88 | u32 | min labelled rows | **2000** |
| 92 | u32 | min train rows | **1500** |
| 96 | u32 | min validation rows | **400** |
| 100 | u32 | label outlier, 1/1000 U (RESIDUAL only) | **1000** |
| 104 | u32 | native rows from which validation is native only | **500** |
| 108 | 20 bytes | reserved | 0 |

Any constant that is not the bold value makes `train_start` return `INVALID_ARGUMENT`. The
hyperparameters of SPEC 2 step 10 are not in the buffer: they are constants of the code and are
written in the journal.

## 20. Pipeline choices (lot L8)

- **Label from the shell, for both modes.** SPEC 7 section 7 says this for VALUE. For RESIDUAL,
  SPEC 6 section 5.2 says SPEC 2 computes the label from `outcomeBg30`, `predBg30` and
  `sensUsed`. One buffer layout for both modes was simpler, and it keeps one implementation of
  each formula (Kotlin). **Question:** confirm for RESIDUAL too.
- **Label checks in Rust:** RESIDUAL: `|y| > 1.0 U` is an outlier (excluded, counted).
  VALUE: no outlier rule; `y < 0` is excluded as `label_out_of_range_excluded` (the shell bounds
  to `[0, maxSMB]`). Rust cannot check the upper bound: `maxSMB` of the tick is not in the
  corpus. **Question:** add a `maxSmbU` column so the Rust side can check it too?
- **Zero balancing (SPEC 2 step 7) is for RESIDUAL only.** For RESIDUAL: zeros are
  `|y| < 0.005 U`, they are sub-sampled down to 60 % of the train set, and
  `w_NZ = min(Z kept / NZ, 3)`; when the train set has no zero row at all, `w_NZ = 1` (the
  formula would give 0 and remove the whole loss).
  For VALUE: **no sub-sampling and weight 1 for every row.** SPEC 2 wrote step 7 for a
  residual, a correction around the host that is often near zero. A VALUE label is an absolute
  dose, and most AIMI ticks give no SMB, so zero is a true and frequent answer. Dropping zeros
  and weighting the other rows up to 3 teaches the model that doses are given more often and
  bigger than in the history: an upward bias on the insulin dose. The test
  `value_head_is_not_balanced_and_keeps_the_mean_dose` trains on a synthetic VALUE corpus with
  about 80 % zeros and checks that the mean prediction on fresh rows stays within 0.02 U of the
  mean label (measured 0.178 against 0.190; with the RESIDUAL balancing it was 0.257). The
  journal fields `balance_*` are still written for VALUE (0 dropped, weight 1).
  **Question:** confirm that SPEC 2 step 7 does not apply to the VALUE head.
- **Learning rate:** cosine from 0.001 to 0.0001 over the **maximum** number of epochs (300).
  "Over the epochs actually run" (SPEC 2) cannot be known before early stopping ends the run.
  The cosine is computed with a fixed Taylor series in plain arithmetic (`net::cos_pi`):
  SPEC 2 approves only `sqrt` and `exp` from `libm`. **Question:** accept this, or approve
  `cos`?
- **Inter-decile spread:** `sorted[floor(q (n - 1))]` for q = 0.9 and 0.1, no interpolation.
- **Non-convergence:** the best validation loss must be strictly below the loss of the constant
  predictor "mean of the train labels"; otherwise `NON_CONVERGENCE`.
- **f32 check:** every validation row goes through the written artifact (core f32 forward) and
  the f64 network; the largest gap is `inference_f32_max_abs_diff_U`, and above 0.001 U
  `f32_check_failed = true` (the candidate is still produced, as SPEC 2 says).
- **VALUE extra metric:** `val_mae_host_baseline_U`, the error of the host baseline (TFLite)
  on the same validation rows, for the SPEC 7 promotion comparison. It is a journal field only.
- **TRAINING_META of a candidate:** `dataset_fingerprint` = corpus hash; window = the 90-day
  window; `training_journal_id` = run id; `training_seed` = `seed_trainer`; gate fields 0 and
  `gate_passed = 0` (they belong to a student, and promotion is SPEC 4); `artifact_id` = the
  first 8 bytes of the run id, little-endian.
- **Run id** = `SHA-256("aimi-ml-v1/run/" || corpus_hash || SHA-256(config))[0..16]`: the same
  inputs always give the same id.

## 21. Provenance and validation composition

- Step 3 (reconstructed rows at most 50 %) is applied after step 5, before the volume guard of
  step 6, which then counts the rows left after the cap. The oldest reconstructed rows go first.
- **With no native row at all, the cap is not applied.** Read literally it would remove 100 % of
  a bootstrap corpus, and SPEC 6 section 4.5 wants the first model built from the database copy.
  **Question:** confirm.
- `RECONSTRUCTED_TREATMENTS` rows are removed before cleaning (they have neither label nor
  baseline), counter `rows_reconstructed_treatments_excluded`.
- Validation stays made of whole blocks (step 8). When there are 500 native labelled rows or
  more, the reconstructed rows that fall in a validation block are dropped (not moved to train,
  which would put two neighbour rows on both sides), counter `validation_reconstructed_dropped`.

## 22. Run slot, status record and return codes

One run at a time per process (`Runner`, one static in the FFI). Status record, 16 bytes:

| Offset | Type | Field |
|---|---|---|
| 0 | u8 | state: 1 = running, 2 = finished |
| 1 | u8 | current step of SPEC 2 section 1 (1 to 12) |
| 2 | u8 | outcome code, 0 while running |
| 3 | u8 | reserved |
| 4 | u32 | epochs done |
| 8 | u32 | best epoch so far |
| 12 | u32 | maximum epochs (300) |

| Outcome (journal) | Status code | `train_collect` return |
|---|---|---|
| `CANDIDAT_PRODUIT` | 1 | OK (model and journal) |
| `DONNEES_INSUFFISANTES` | 2 | INSUFFICIENT_DATA |
| `CORPUS_ILLISIBLE` | 3 | INVALID_ARGUMENT |
| `NON_CONVERGENCE` | 4 | NUMERIC_FAILURE |
| `NAN_ENTRAINEMENT` | 5 | NUMERIC_FAILURE |
| `AVORTE_BUDGET` (cancel) | 6 | BUDGET_EXCEEDED |
| `ERREUR_INTERNE` (also a panic in the run) | 7 | INTERNAL |
| `MONOTONIC_STEPS_VIOLATION` (SPEC 7 section 7.1, point 26) | 8 | MODEL_REFUSED (9, new, point 25) |

The journal is copied for every outcome. A panic inside the run thread is caught there and
becomes `ERREUR_INTERNE` with a short journal.

Test hook: the cargo feature `test-hooks` of `aimi-ml-train` adds
`runner::test_hooks::HOLD_NEW_RUNS`. While it is set, a new run waits before step 1 until it
is cancelled. Only `aimi-ml-ffi` turns it on, as a dev-dependency, so the C ABI tests can check
`BUSY` and the cancel outcome without a race. Cargo resolver 2 does not add a dev-dependency
feature to a normal build: the shipped library does not contain the hook.

**CPU time is not measured** (`cpu_ms` is `null`): a thread CPU clock needs a platform call
(`unsafe`, or the `libc` crate), and this workspace allows neither in `aimi-ml-train`. The wall
time is in the journal (`wall_ms`). **Question:** the SPEC 2 budget of 240 s CPU must then be
enforced by the shell (wall clock 10 min, `aimi_ml_train_cancel`), or a small `unsafe` CPU-clock
call must be allowed in `aimi-ml-ffi`.

Journal details: canonical JSON, keys sorted, Rust float printing (never an exponent). The three
seeds are written as **decimal strings** (a JSON number above 2^53 would lose digits in the
shell's parser). The master seed is never written, only `master_seed_fingerprint`.

## 23. Determinism of the training

Same corpus buffer + same configuration buffer = byte-identical artifact (test
`same_corpus_and_seed_give_byte_identical_artifacts`). The artifact holds no clock value
(`created_at_ms` comes from the configuration). The journal is not byte-identical (it holds
`wall_ms`).

All training maths is f64, sequential, in a fixed order.

The same artifact (same SHA-256) was produced on aarch64-apple-darwin (debug and release) and
on x86_64-apple-darwin; the test `trained_artifact_is_the_same_on_every_target` freezes it. The
Android targets are not checked yet (no device run in this lot).

One SplitMix64 stream from
`seed_trainer` is used, in this order, for the He initialisation, then per epoch the Fisher-Yates
shuffle and the dropout masks of each sample (16 draws, then 8). `seed_balance` drives only the
zero sub-sampling, so it is not used by a VALUE run (point 20). `seed_split` is derived and
journalled but not used (SPEC 2).

The workspace `Cargo.toml` builds `aimi-ml-core` and `aimi-ml-train` with `opt-level = 3` in the
dev profile, so that the training tests run in about a second. Speed only: no fast-math flag,
and Rust does not fuse multiply and add by itself.

---

# SPEC 7 sections 4.1 and 7.1: steps (written 21 November 2026)

Rule of the author: **sleeping is 0 measured steps** (`stepsAvailable = 1`), a normal row. Only
`stepsAvailable = 0` (no step source at all) is "missing". Everything below follows this rule.

## 24. Block mask and missing rate in TRAINING_META

Two fields in the reserved tail, the same "extensibility without bump" rule as the head mode
(point 16). After them the 128-byte payload has no reserved byte left.

| Offset in the payload | Type | Field | Values |
|---|---|---|---|
| 124 | u8 | head mode (point 16) | 0 RESIDUAL, 1 VALUE |
| **125** | u8 | block mask | bit 0 `STEPS_BLOCK_MASKED`, bit 1 `STEPS_BLOCK_KEPT_GATED`; other bits must be 0 |
| **126** | u16 LE | `stepsMissingPermille` | share of training rows with `stepsAvailable = 0`, in 1/1000 rounded down, 0 to 1000 |

Bit 0: the STEPS block (features 21 to 27) was masked. Bit 1: the block was kept, and the
training only gives the file back if the monotonic gate of point 26 passed on it (the bit is
written before the gate runs; a refused file is never given back). The missing rate is rounded
**down** (`missing x 1000 / rows`), so that the shell rule "below 5 % (50 per mille)" is exact:
99 missing rows of 2 000 (4.95 %) give 49, 100 of 2 000 (5 %) give 50.

`TeacherModel::block_mask()`, `steps_block_masked()`, `steps_block_kept_gated()` and
`steps_missing_permille()` expose them. The reader refuses, with `E_META_INCONSISTENT`:

- a mask bit it does not know (it cannot tell the shell what to do with a block it does not
  know);
- a missing rate above 1000;
- for a **VALUE head on `aimi-uam-v1`**: anything but exactly one of bit 0 and bit 1. So a zero
  byte is refused, and both bits are refused;
- a masked block with a missing rate other than 0 (a masked model never saw steps);
- for a **RESIDUAL head** (any schema) and for **`aimi-smb-core-v1`**: a mask or a missing rate
  other than 0.

**No old VALUE file is accepted.** A VALUE file of `aimi-uam-v1` written before this point has 0
in the byte and is refused. No such file can be on a phone: the VALUE head has no binding yet.
Refusing it is safer than reading 0 as a default, because such a file never went through the
monotonic gate. Old RESIDUAL files (0 in both fields) read as before.

**Defence in depth in the kernel.** For a VALUE artifact of `aimi-uam-v1` with bit 0 set, the
f32 forward sets features 21 to 27 to their neutral value before the normalisation, whatever
the caller gives (the shell rule of SPEC 7 section 4.1 says the same; the kernel does not trust
it). A non-finite input is still refused first, also inside the block. Tests:
`a_masked_value_model_ignores_the_step_inputs` (core) and
`a_masked_artifact_ignores_wild_steps_at_the_kernel` (training).

RESIDUAL heads, and any run on `aimi-smb-core-v1`, write 0 in both fields: same bytes as before.

## 25. New return code `MODEL_REFUSED = 9` (ABI, to be approved)

SPEC 2 lists the return codes 0 to 8. None of them says "the run trained a model but a
mandatory gate refused it", and reusing one would mislead the shell (`INSUFFICIENT_DATA`
would make it wait for more data; `NUMERIC_FAILURE` would look like a bug). So
`aimi_ml_train_collect` returns a new code `9 MODEL_REFUSED` for `MONOTONIC_STEPS_VIOLATION`,
with no model (size 0) and the journal. No function signature changes; the C header has the
new code and, for the status record, the list of outcome codes (`AIMI_ML_OUTCOME_*`).
`catch_unwind` is unchanged. **Question:** accept code 9 (and then the ABI list of SPEC 2 grows
by one), or map the refusal to an existing code?

## 26. The step rules in the training (`aimi-ml-train/src/steps.rs`)

They apply only to a VALUE head on `aimi-uam-v1`. A RESIDUAL head, or `aimi-smb-core-v1`, is
unchanged (journal `monotonic_steps_gate = NOT_APPLICABLE`, artifact bytes as before).

**Adaptive block (section 4.1).** On the labelled rows left after every filter (after the
provenance cap of step 3, before the volume guard of step 6): presence = rows with
`stepsAvailable = 1` / rows. A night row (0 steps, `stepsAvailable = 1`) is present. "Below
30 %" is tested in integers (`present x 10 < rows x 3`), so 30 % exactly keeps the block.
Before the count, a row with no step source (`stepsAvailable < 0.5`) whose STEPS block is not
exactly neutral (a step window other than 0, or `stepsAvailable` not exactly 0) is
**inconsistent**: the shell should never write it. Its block is set to neutral and the row is
counted in the journal (`steps_rows_inconsistent_neutralised`; `null` when the rules do not
apply). This does not change the presence, which reads `stepsAvailable` only. Test:
`inconsistent_missing_rows_are_neutralised_and_counted`. The synthetic test corpus used to write
random step counts on rows with no source; it now writes neutral windows there, like the shell.
Masked: features 21 to 27 take their neutral value (all 0, `stepsAvailable = 0`) on every row,
train, validation and held-out alike, before the normalisation. These columns are then
constant: the producer guard gives them mean 0, scale 1 (finite, no division by zero; test
`a_constant_column_gets_a_safe_scale`). Kept: `missingPermille = floor(1000 x missing / rows)`,
in integers (point 24 says why it is rounded down). A value `>= 0.5` in `stepsAvailable` counts as present (the shell writes
0 or 1).

**Raising steps.** Always in RAW steps, then normalised with the constants of the run. A window
`w` gets `cadence x minutes(w)` more steps, bounded by its domain maximum, and never lowered.
Cadences: **10, 50, 100 and 200 steps per minute** (slow stroll to fast walk). 200 x 180 =
36 000 stays inside the 40 000 domain of `steps180m`, and so on for every window. One "probe"
is one raise: for each cadence, the six windows together, then each window alone, so **28
probes per row**. `stepsAvailable` is not changed.

**Penalty (section 7.1 a).** For every train row with `stepsAvailable = 1` and each of its 28
probes: `lambda x max(0, f(x') - f(x) + margin)`, added to the batch loss and divided by the
batch weight like the hybrid loss. **lambda = 20**, **margin = 0.0075 U**. `f` is the forward
with no dropout (the model that will be written); its gradient goes through the existing
manual backward (`net::train_batch_penalised`, test `penalty_gradient_matches_finite_differences`).
It draws nothing from the trainer stream. With no probe the numbers are exactly those of
before (RESIDUAL artifacts are byte-identical).

Why these values, measured on 22 synthetic runs where steps carry no signal (the hardest case:
any rise is learned noise):

| lambda | margin U | probes per row | runs refused by the gate |
|---|---|---|---|
| 5 | 0 | 2 or 7 | 2 of 2 |
| 20 | 0.005 | 28 | 1 of 22 |
| 50 | 0.005 | 28 | 1 of 22 |
| **20** | **0.0075** | **28** | **0 of 22** |

The margin makes the training aim at "more steps, at least 0.0075 U less", so a model fit to
the train rows still passes the 0.01 U gate on rows it has not seen. It can only push the dose
down when steps go up. Cost on these corpora: the sum of the validation MAE went from 2.00 U
to 2.28 U against margin 0.005 (about +0.013 U per run).

**Early stopping.** With the penalty on, the epoch kept is the one with the lowest
`val loss + lambda x val penalty` (the same 28 probes on the validation rows), not the lowest
validation loss alone. `val_loss_best` in the journal is still the plain validation loss of the
epoch kept, and the non-convergence test still uses it.

**Gate (section 7.1 b), mandatory.** After the artifact is written and read back, every
validation and held-out row with `stepsAvailable = 1` is run through the **written artifact**
(the f32 forward of the phone) for the 28 probes. A rise above **0.01 U** on one probe, or a
non-finite answer, refuses the run: outcome `MONOTONIC_STEPS_VIOLATION`, no model. A non-finite
output of the kernel (`KernelError::OutputNonFinite`) is counted as a violation by
`steps::gate_artifact` (the rise is NaN), not turned into `ERREUR_INTERNE`; only another kernel
error (wrong input length, broken artifact: a bug) is internal. Test:
`a_non_finite_output_in_the_gate_is_a_violation_not_an_internal_error`, on the gate function
(a whole run that gives a non-finite output was not built). A gate that
found no such row at all (block kept, but no step source in the validation and held-out rows)
proves nothing and also refuses the run (`outcome_detail` says which case it was). Masked block:
the gate is skipped, journal `monotonic_steps_gate = SKIPPED_BLOCK_MASKED`.

**Journal fields.** `steps_block_presence`, `steps_block_masked`, `steps_missing_permille`,
`steps_penalty_last_epoch`, `val_steps_penalty_best`, `monotonic_steps_gate` (`PASSED`,
`FAILED`, `SKIPPED_BLOCK_MASKED`, `NOT_APPLICABLE`), `monotonic_steps_rows_checked`,
`monotonic_steps_probes`, `monotonic_steps_violations`, `monotonic_steps_worst_rise_U`,
`steps_rows_inconsistent_neutralised`; fixed: `steps_presence_min_percent` (30),
`monotonic_steps_max_rise_U` (0.01), `monotonic_steps_cadences_per_min`,
`hyperparameters.steps_penalty_lambda` (20) and `hyperparameters.steps_penalty_margin_U`
(0.0075). The top-level fields are in the "never absent" list of the journal; the
`hyperparameters` object is written whole on every run. A worst rise that is not finite is
written `null`.

**Cost.** Each present train row now runs 1 + 28 forwards and up to 57 backward passes per
epoch instead of 1 and 1. Measured on the 15-day synthetic corpus (debug build, opt-level 3,
this Mac): 11.6 ms per epoch with the penalty (70 % present rows, 101 epochs, 1.17 s) against
4.4 ms per epoch for the same corpus with the block masked (66 epochs, 0.29 s): about 2.6 times
the time per epoch, and early stopping may run more epochs. For 90 days of 1-minute ticks this
may not fit the 240 s CPU budget of SPEC 2 on a phone; it was not measured on a phone. **Question:** if it does not, the cheaper choice is to cycle the probes
(one cadence per row and epoch, 7 probes); measured: 3 of 8 mostly-zero runs were then refused
by the gate.

**Questions:**
- The margin is a choice of this lot, not written in SPEC 7: confirm it.
- `MONOTONIC_STEPS_VIOLATION` is written in English like the task asked; the other outcome
  names are French. Rename it (`REFUS_MONOTONIE_PAS`?) before the Kotlin side reads it?

---

# Lot L2b: the Kotlin binding (written 21 November 2026)

## 27. What the author accepted, and how the binding is built

**The ABI below was accepted by the author on 21 November 2026 (go-ahead after the stateless design was explained):**
- the stateless kernel (point 4): the model bytes are given at each call; the Kotlin side keeps
  the verified `ByteArray` in memory. No load/handle API.
- the four signature changes: `host_ptr/host_len` and `features_len` on the predict calls
  (point 4), `out_metrics_len` on `aimi_ml_simulate_int8` (point 4), the in/out lengths of
  `aimi_ml_train_collect` (point 4), and the new export `aimi_ml_predict_value` (point 17.1);
- the return code `9 MODEL_REFUSED` (point 25);
- the native libraries belong to `:plugins:ml`, not to `:plugins:aimi-learning` (which stays pure).

`ABI_VERSION` is now **2** (point 17.2 is replaced): the signatures above changed, and lot L2b
also changed one rule of `aimi_ml_train_collect` (below). The Kotlin side checks the version
(`KernelAbi.VERSION`) and gives an unavailable kernel for any other one.

**Collect never hands back a journal that was not written.** On every failure where nothing is
copied (null or unknown run id, still running, the run went away), the C function sets **both
lengths to 0**. Only a size query and a "buffer too small" answer write the sizes, and neither
copies. The JNI glue uses the same Rust body (`collect_into`) and copies to the Java arrays only
when the run was really taken. The Kotlin side accepts a result only when the code comes with a
journal, the lengths are the sizes of the query, and the journal buffer was written (a JSON
journal never starts with a zero byte); in every other case it returns `KernelResult.Failed`.

**No exception and no stale message reach the dose path.** Every call of `JniAimiMlNative` is in
`try/catch(Throwable)`: an `UnsatisfiedLinkError` or any JNI exception gives `INTERNAL` with a
message of the glue. A failure made by the glue itself (JNI in Rust, cinterop in Kotlin), before
the C function runs, sets its own last error, so an old message of an earlier call is never
attached to it.

**Android JNI.** The cargo feature `jni` of `aimi-ml-ffi` adds `src/jni.rs`: one
`Java_app_aaps_plugins_ml_kernel_AimiMlJni_<name>` function per C export. No outside crate: the
seven JNI functions used are read from the `JNIEnv` table by their index in jni.h (171, 200, 203,
205, 208, 211, 213, 228; counted in the NDK r28 header). Java arrays are copied in and out with
`Get/Set<Type>ArrayRegion`, never pinned. Every export is inside `catch_unwind`; a null array or a
JNI exception gives `INVALID_ARGUMENT`. `trainCollect` takes the two lengths as an `IntArray(2)`,
in/out like the C pointers. Tests with a fake `JNIEnv` (`cargo test -p aimi-ml-ffi --features jni`).
The feature is off for iOS and for the host tests, so the shipped iOS library has no JNI symbol.

**Kotlin side.** `AimiMlNative` (one function per C export, raw codes) has two implementations,
JNI and cinterop. `NativeAimiMlKernel` holds every rule once: code to `KernelFailure`, a value only
when the code is 0 and the value is finite, collect in two calls (size query, then exact copy).
`readModelInfo` reads the registry fields of the file in Kotlin, then asks the kernel to validate
the whole file (a predict call on zero inputs, output not used): without the library no file is
accepted.

**Cross-language golden.** `aimi-ml-ffi/tests/kotlin_kernel_golden.rs` checks that
`plugins/ml/src/commonTest/.../kernel/KernelGoldenFixture.kt` holds the bytes of
`sample_teacher("AIMI", 2026, aimi-uam-v1, VALUE)` (SYNTHETIC, random weights) and the bits of
`aimi_ml_predict_value` on its fixed input. The iOS simulator test calls the real kernel through
cinterop and must get the same bits.
