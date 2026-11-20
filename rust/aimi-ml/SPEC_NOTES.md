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
required zeros would then reject new files. `gate_passed = 0` does not make the reader reject a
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
