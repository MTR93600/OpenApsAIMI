// Plugin ML AIMI - MTRDIAB
//! SYNTHETIC corpora for tests only. Every value comes from SplitMix64 and a written formula;
//! nothing comes from a person. Never used on the phone.
//!
//! The labels are simple functions of bg, delta and iob, so a test can check that the
//! pipeline learns them. They are not a dosing rule and must never be read as one.

use aimi_ml_core::format::HeadMode;
use aimi_ml_core::rng::SplitMix64;
use aimi_ml_core::schema::KnownSchema;
use aimi_ml_core::writer::encode_host_id;

use crate::config::{Constants, RunConfig, PARENT_MODEL_ID_LEN};
use crate::corpus::{presence, Corpus, Provenance, Row};

/// Position of `steps5m` and of `stepsAvailable` in `aimi-uam-v1` (spec 7 section 4).
const FIRST_STEP_WINDOW: usize = 20;
const STEPS_AVAILABLE: usize = 26;

/// 5 minutes.
pub const TICK_MS: i64 = 300_000;
/// End of the window of the synthetic corpora (a fixed date, 2027-01-15).
pub const T_END_MS: i64 = 1_800_000_000_000;

/// The value-head test function: `clamp(0.012 (bg - 110) + 0.04 delta - 0.15 iob, 0, 3)`.
pub fn value_label(features: &[f32]) -> f64 {
    let (bg, delta, iob) = (f64::from(features[0]), f64::from(features[1]), f64::from(features[4]));
    (0.012 * (bg - 110.0) + 0.04 * delta - 0.15 * iob).clamp(0.0, 3.0)
}

/// The residual-head test function: `0.004 (bg - 160) + 0.02 delta - 0.05 (iob - 2)`.
pub fn residual_label(features: &[f32]) -> f64 {
    let (bg, delta, iob) = (f64::from(features[0]), f64::from(features[1]), f64::from(features[4]));
    0.004 * (bg - 160.0) + 0.02 * delta - 0.05 * (iob - 2.0)
}

/// Range of a synthetic feature, inside the domain of the schema.
fn range(id: u16) -> (f64, f64) {
    match id {
        1 => (70.0, 250.0),
        2 => (-8.0, 8.0),
        3 => (-6.0, 6.0),
        4 => (-4.0, 4.0),
        5 => (0.0, 4.0),
        6 => (0.0, 60.0),
        7 => (90.0, 110.0),
        8 | 17 => (30.0, 80.0),
        9 => (0.8, 1.2),
        10..=13 => (1.0, 2.0),
        16 => (0.0, 360.0),
        18 => (5.0, 15.0),
        19 => (0.5, 1.5),
        20 => (4.0, 6.0),
        21 => (0.0, 600.0),
        22 => (0.0, 1_200.0),
        23 => (0.0, 1_800.0),
        24 => (0.0, 3_000.0),
        25 => (0.0, 5_000.0),
        26 => (0.0, 12_000.0),
        28 => (0.0, 120.0),
        _ => (0.0, 1.0),
    }
}

/// The mostly-zero value test function, in two parts. `rng` gives the noise part.
///
/// - Zero or not: a row is non-zero when `0.02 (bg - 200) + 0.1 delta - 0.2 iob > 0`, except
///   that 10 % of these rows are zero anyway and 3 % of the other rows are non-zero anyway.
///   So the features tell most of the answer, and the rest is noise the model cannot learn.
/// - The non-zero value: `clamp(0.3 + 0.01 (bg - 150) + 0.03 delta, 0.05, 2)`.
///
/// About 80 % of the labels are zero. Like the other test functions, it is not a dosing rule.
pub fn sparse_value_label(features: &[f32], rng: &mut SplitMix64) -> f64 {
    let (bg, delta, iob) = (f64::from(features[0]), f64::from(features[1]), f64::from(features[4]));
    let score = 0.02 * (bg - 200.0) + 0.1 * delta - 0.2 * iob;
    let u = rng.next_f64();
    let non_zero = if score > 0.0 { u >= 0.10 } else { u < 0.03 };
    if non_zero {
        (0.3 + 0.01 * (bg - 150.0) + 0.03 * delta).clamp(0.05, 2.0)
    } else {
        0.0
    }
}

/// A synthetic corpus: `rows` ticks every 5 minutes ending at [T_END_MS], one regime, all
/// native, every field present.
pub fn corpus(schema: KnownSchema, mode: HeadMode, rows: usize, seed: u64, host: &str) -> Corpus {
    let label = |features: &[f32], _: &mut SplitMix64| match mode {
        HeadMode::Value => value_label(features),
        HeadMode::Residual => residual_label(features),
    };
    corpus_with_labels(schema, mode, rows, seed, host, label)
}

/// A VALUE corpus of the `aimi-uam-v1` schema whose labels come from [sparse_value_label]:
/// most labels are zero, as for a real AIMI history where most ticks give no SMB.
pub fn sparse_value_corpus(rows: usize, seed: u64, host: &str) -> Corpus {
    corpus_with_labels(KnownSchema::AimiUamV1, HeadMode::Value, rows, seed, host, sparse_value_label)
}

fn corpus_with_labels(
    schema: KnownSchema,
    mode: HeadMode,
    rows: usize,
    seed: u64,
    host: &str,
    mut label_of: impl FnMut(&[f32], &mut SplitMix64) -> f64,
) -> Corpus {
    let mut rng = SplitMix64::new(seed);
    let registry = schema.features();
    let mut out = Vec::with_capacity(rows);
    for k in 0..rows {
        let ts_ms = T_END_MS - (rows - 1 - k) as i64 * TICK_MS;
        let mut features: Vec<f32> = registry
            .iter()
            .map(|f| match f.id {
                14 => ((ts_ms / 3_600_000) % 24) as f32,
                15 => ((ts_ms / 86_400_000) % 7 >= 5) as u8 as f32,
                27 => (rng.next_f64() < 0.7) as u8 as f32,
                id => {
                    let (lo, hi) = range(id);
                    (lo + (hi - lo) * rng.next_f64()) as f32
                }
            })
            .collect();
        // Like the shell (spec 7 section 4): no step source means the step windows take their
        // neutral value (0), never random counts. The values are drawn first anyway, so the
        // random stream of every other feature stays the same.
        if let Some(&available) = features.get(STEPS_AVAILABLE) {
            if available < 0.5 {
                for v in features.iter_mut().take(STEPS_AVAILABLE).skip(FIRST_STEP_WINDOW) {
                    *v = 0.0;
                }
            }
        }
        let label = label_of(&features, &mut rng);
        let baseline = label + 0.2 * (rng.next_f64() - 0.5);
        out.push(Row {
            ts_ms,
            row_id: k as i64,
            features,
            label: label as f32,
            baseline: baseline as f32,
            presence: presence::LABEL | presence::BASELINE | presence::REQUIRED_FEATURES,
            regime_id: 1,
            markers: 0,
            baseline_formula_version: baseline_formula_version(mode),
            provenance: Provenance::Native,
        });
    }
    Corpus {
        schema,
        head_mode: mode,
        host_id: encode_host_id(host).unwrap_or([0u8; 16]),
        rows_in_table: rows as u32,
        rows: out,
    }
}

/// The `hostBaselineVersion` used by the synthetic corpora: 3 for AIMI (spec 7 section 2.1),
/// 1 for OpenAPS SMB (spec 6).
pub const fn baseline_formula_version(mode: HeadMode) -> u16 {
    match mode {
        HeadMode::Value => 3,
        HeadMode::Residual => 1,
    }
}

/// A run configuration with the test master seed of spec 2 (`20260822`, tests only).
pub fn config(mode: HeadMode, master_seed: u64) -> RunConfig {
    RunConfig {
        master_seed,
        t_end_ms: T_END_MS,
        teacher_model_version: 1,
        created_at_ms: T_END_MS + 60_000,
        parent_model_id: [0u8; PARENT_MODEL_ID_LEN],
        baseline_formula_version: baseline_formula_version(mode),
        constants: Constants::SPEC_V1,
    }
}

/// The test master seed (`DEFAULT_RANDOM_SEED` of `TrainingConfig.kt`, tests only).
pub const TEST_MASTER_SEED: u64 = 20_260_822;
