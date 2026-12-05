// Plugin ML AIMI - MTRDIAB
//! Spec 7 sections 4.1 and 7.1 on SYNTHETIC corpora only (see `synthetic.rs`): the adaptive
//! STEPS block and "more steps, never more dose". No value in this file comes from a person.
//!
//! Sleeping gives 0 measured steps with `stepsAvailable = 1`: a normal, present row.
//! "Missing" is `stepsAvailable = 0`, no step source at all.

use aimi_ml_core::format::{self, HeadMode};
use aimi_ml_core::rng::SplitMix64;
use aimi_ml_core::schema::KnownSchema;
use aimi_ml_core::writer::{encode_host_id, registry_features, HeaderOut, LayerOut, TeacherOut, TrainingMetaOut};
use aimi_ml_core::{read_teacher, validate_teacher};
use aimi_ml_train::corpus::{self, Corpus};
use aimi_ml_train::net::{self, AdamW, Net, Probe};
use aimi_ml_train::steps::{self, AVAILABLE, FIRST_WINDOW, WINDOW_COUNT};
use aimi_ml_train::synthetic::{self, TEST_MASTER_SEED};
use aimi_ml_train::{run, Outcome, RunControl, RunResult};

/// 15 days of 5-minute ticks, as in `tests/pipeline.rs`.
const ROWS: usize = 15 * 288;
const AIMI: &str = "AIMI";

fn train(c: &Corpus) -> RunResult {
    run(&corpus::encode(c), &synthetic::config(HeadMode::Value, TEST_MASTER_SEED), &RunControl::default())
}

fn field(journal: &str, key: &str) -> Option<f64> {
    let pattern = format!("\"{key}\":");
    let start = journal.find(&pattern)? + pattern.len();
    let rest = &journal[start..];
    let end = rest.find([',', '}']).unwrap_or(rest.len());
    rest[..end].parse().ok()
}

fn text_field<'a>(journal: &'a str, key: &str) -> Option<&'a str> {
    let pattern = format!("\"{key}\":\"");
    let start = journal.find(&pattern)? + pattern.len();
    let rest = &journal[start..];
    Some(&rest[..rest.find('"')?])
}

fn array_field(journal: &str, key: &str) -> Vec<f64> {
    let pattern = format!("\"{key}\":[");
    let start = journal.find(&pattern).unwrap() + pattern.len();
    let rest = &journal[start..];
    rest[..rest.find(']').unwrap()].split(',').map(|v| v.parse().unwrap()).collect()
}

/// What a row of the synthetic corpus gets.
#[derive(Clone, Copy, PartialEq)]
enum Steps {
    /// A step source answered and counted steps (random values of the corpus).
    Measured,
    /// A step source answered and counted 0 steps: a night.
    Night,
    /// No step source: neutral step values and `stepsAvailable = 0`.
    Missing,
}

/// Sets the step features of every row from `kind(k)`, k = row index.
fn set_steps(c: &mut Corpus, kind: impl Fn(usize) -> Steps) {
    for (k, r) in c.rows.iter_mut().enumerate() {
        match kind(k) {
            Steps::Measured => r.features[AVAILABLE] = 1.0,
            Steps::Night => {
                r.features[FIRST_WINDOW..FIRST_WINDOW + WINDOW_COUNT].fill(0.0);
                r.features[AVAILABLE] = 1.0;
            }
            Steps::Missing => {
                r.features[FIRST_WINDOW..FIRST_WINDOW + WINDOW_COUNT].fill(0.0);
                r.features[AVAILABLE] = 0.0;
            }
        }
    }
}

/// True for exactly `count` of `total` rows, spread evenly.
fn spread(k: usize, count: usize, total: usize) -> bool {
    (k + 1) * count / total > k * count / total
}

fn value_corpus(seed: u64) -> Corpus {
    synthetic::corpus(KnownSchema::AimiUamV1, HeadMode::Value, ROWS, seed, AIMI)
}

#[test]
fn presence_just_below_30_percent_masks_the_block() {
    // 1 295 of 4 320 rows = 29.98 %: below 30 %.
    let mut c = value_corpus(41);
    let present = ROWS * 3 / 10 - 1;
    set_steps(&mut c, |k| if spread(k, present, ROWS) { Steps::Measured } else { Steps::Missing });
    let r = train(&c);
    assert_eq!(r.outcome, Outcome::CandidateProduced, "journal: {}", r.journal);
    assert_eq!(field(&r.journal, "steps_block_presence"), Some(present as f64 / ROWS as f64));
    assert!(r.journal.contains("\"steps_block_masked\":true"));
    assert_eq!(field(&r.journal, "steps_missing_permille"), Some(0.0));
    // Masked block: no monotonic rule, the gate is skipped and says so.
    assert_eq!(text_field(&r.journal, "monotonic_steps_gate"), Some("SKIPPED_BLOCK_MASKED"));
    assert!(r.journal.contains("\"monotonic_steps_worst_rise_U\":null"));
    assert!(r.journal.contains("\"steps_penalty_last_epoch\":null"));
    let model = r.model.unwrap();
    let t = read_teacher(&model, HeadMode::Value).unwrap();
    assert!(t.steps_block_masked());
    assert_eq!(t.steps_missing_permille(), 0);
}

#[test]
fn a_masked_block_gives_neutral_inputs_on_every_row() {
    let mut c = value_corpus(42);
    set_steps(&mut c, |k| if k % 10 == 0 { Steps::Measured } else { Steps::Missing });
    let r = train(&c);
    assert_eq!(r.outcome, Outcome::CandidateProduced, "journal: {}", r.journal);
    assert!(r.journal.contains("\"steps_block_masked\":true"));
    // Training saw only the neutral value (0) in features 21 to 27, even on the 10 % of rows
    // that had steps: mean 0, and the zero spread is guarded to a scale of 1 (no NaN, no inf).
    let mean = array_field(&r.journal, "input_mean");
    let std = array_field(&r.journal, "input_std");
    for i in steps::BLOCK {
        assert_eq!(mean[i], 0.0, "mean of feature {i}");
        assert_eq!(std[i], 1.0, "std of feature {i}");
    }
    assert!(field(&r.journal, "norm_features_degenerate").unwrap() >= 7.0);
    // The written artifact holds the same safe constants.
    let model = r.model.unwrap();
    assert!(read_teacher(&model, HeadMode::Value).unwrap().steps_block_masked());
}

#[test]
fn presence_at_30_percent_keeps_the_block_and_runs_the_gate() {
    // 1 296 of 4 320 rows = exactly 30 %.
    let mut c = value_corpus(43);
    let present = ROWS * 3 / 10;
    set_steps(&mut c, |k| if spread(k, present, ROWS) { Steps::Measured } else { Steps::Missing });
    let r = train(&c);
    assert!(r.journal.contains("\"steps_block_masked\":false"));
    assert_eq!(field(&r.journal, "steps_missing_permille"), Some(700.0));
    let gate = text_field(&r.journal, "monotonic_steps_gate").unwrap();
    assert!(gate == "PASSED" || gate == "FAILED", "gate {gate}");
    assert!(field(&r.journal, "monotonic_steps_rows_checked").unwrap() > 0.0);
    assert_eq!(field(&r.journal, "monotonic_steps_probes"), Some(field(&r.journal, "monotonic_steps_rows_checked").unwrap() * 28.0));
    assert!(field(&r.journal, "steps_penalty_last_epoch").is_some());
    assert_eq!(r.outcome, Outcome::CandidateProduced, "journal: {}", r.journal);
    assert_eq!(gate, "PASSED");
    let t = read_teacher(r.model.as_ref().unwrap(), HeadMode::Value).unwrap();
    assert!(!t.steps_block_masked());
    assert_eq!(t.steps_missing_permille(), 700);
}

#[test]
fn night_rows_with_zero_steps_count_as_present() {
    // 20 % of rows with steps, 15 % of nights (0 steps, a source answered), 65 % missing.
    // Presence is 35 %: the block is kept. Read as missing, the nights would give 20 % and
    // mask the block.
    let mut c = value_corpus(44);
    set_steps(&mut c, |k| match k % 20 {
        0..=3 => Steps::Measured,
        4..=6 => Steps::Night,
        _ => Steps::Missing,
    });
    let r = train(&c);
    assert_eq!(field(&r.journal, "steps_block_presence"), Some(0.35));
    assert!(r.journal.contains("\"steps_block_masked\":false"));
    assert_eq!(field(&r.journal, "steps_missing_permille"), Some(650.0));
    // Night rows are present rows, so the gate checks them too.
    assert!(field(&r.journal, "monotonic_steps_rows_checked").unwrap() > 0.0);
}

#[test]
fn residual_head_has_no_block_rule() {
    let c = synthetic::corpus(KnownSchema::AimiUamV1, HeadMode::Residual, ROWS, 45, "OPENAPS_SMB");
    let r = run(&corpus::encode(&c), &synthetic::config(HeadMode::Residual, TEST_MASTER_SEED), &RunControl::default());
    assert_eq!(r.outcome, Outcome::CandidateProduced, "journal: {}", r.journal);
    assert!(r.journal.contains("\"steps_block_presence\":null"));
    assert!(r.journal.contains("\"steps_block_masked\":null"));
    assert_eq!(text_field(&r.journal, "monotonic_steps_gate"), Some("NOT_APPLICABLE"));
    let t = read_teacher(r.model.as_ref().unwrap(), HeadMode::Residual).unwrap();
    assert_eq!((t.block_mask(), t.steps_missing_permille()), (0, 0));
}

#[test]
fn inconsistent_missing_rows_are_neutralised_and_counted() {
    // 40 % measured rows, 60 % with no step source. Every 7th missing row also carries step
    // values (or a stepsAvailable that is not exactly 0): the shell should never write that.
    let mut c = value_corpus(50);
    set_steps(&mut c, |k| if k % 5 < 2 { Steps::Measured } else { Steps::Missing });
    let mut dirty = 0usize;
    for (k, r) in c.rows.iter_mut().enumerate() {
        if k % 5 >= 2 && k % 7 == 0 {
            if k % 2 == 0 {
                r.features[FIRST_WINDOW + 4] = 900.0;
                r.features[FIRST_WINDOW] = 80.0;
            } else {
                r.features[AVAILABLE] = 0.25;
            }
            dirty += 1;
        }
    }
    assert!(dirty > 100);
    let r = train(&c);
    // The filters may drop some rows before the count: at most the dirty rows, and some.
    let counted = field(&r.journal, "steps_rows_inconsistent_neutralised").unwrap() as usize;
    assert!(counted > 0 && counted <= dirty, "counted {counted} of {dirty}");
    // The presence is not changed by the fix (it reads stepsAvailable only).
    assert!(r.journal.contains("\"steps_block_masked\":false"));
    assert_eq!(r.outcome, Outcome::CandidateProduced, "journal: {}", r.journal);

    // The same corpus with the dirty rows cleaned by hand: nothing to fix.
    let mut clean = c.clone();
    for row in &mut clean.rows {
        if !steps::is_present(&row.features) {
            row.features[FIRST_WINDOW..=AVAILABLE].fill(0.0);
        }
    }
    let r2 = train(&clean);
    assert_eq!(field(&r2.journal, "steps_rows_inconsistent_neutralised"), Some(0.0));
    // Same rows, same presence: the fix does not change the block decision.
    assert_eq!(field(&r.journal, "steps_missing_permille"), field(&r2.journal, "steps_missing_permille"));

    // A RESIDUAL run has no step rules: the field is null.
    let c = synthetic::corpus(KnownSchema::AimiUamV1, HeadMode::Residual, ROWS, 45, "OPENAPS_SMB");
    let r = run(&corpus::encode(&c), &synthetic::config(HeadMode::Residual, TEST_MASTER_SEED), &RunControl::default());
    assert!(r.journal.contains("\"steps_rows_inconsistent_neutralised\":null"));
}

#[test]
fn a_masked_artifact_ignores_wild_steps_at_the_kernel() {
    let mut c = value_corpus(42);
    set_steps(&mut c, |k| if k % 10 == 0 { Steps::Measured } else { Steps::Missing });
    let r = train(&c);
    assert_eq!(r.outcome, Outcome::CandidateProduced, "journal: {}", r.journal);
    let model = r.model.unwrap();
    let t = validate_teacher(&model, AIMI.as_bytes(), HeadMode::Value).unwrap();
    assert!(t.steps_block_masked());
    for row in c.rows.iter().take(50) {
        let neutral = steps::neutralise(&row.features);
        let mut wild = row.features.clone();
        wild[FIRST_WINDOW..FIRST_WINDOW + WINDOW_COUNT].copy_from_slice(&[2_000.0, 4_000.0, 6_000.0, 12_000.0, 20_000.0, 40_000.0]);
        wild[AVAILABLE] = 1.0;
        let a = t.predict(HeadMode::Value, &neutral).unwrap();
        let b = t.predict(HeadMode::Value, &wild).unwrap();
        assert_eq!(a.to_bits(), b.to_bits());
    }
}

/// A VALUE teacher of `aimi-uam-v1` with one linear layer: `dose = 0.5 + slope x z(steps60m)`,
/// where `z = (steps60m - 0) / 1000`. `slope > 0` rises with steps, `slope < 0` falls.
fn linear_teacher(slope: f32) -> Vec<u8> {
    let n = KnownSchema::AimiUamV1.features().len();
    let mut weights = vec![0.0f32; n];
    weights[FIRST_WINDOW + 4] = slope;
    let mut normalization: Vec<(f32, f32)> =
        KnownSchema::AimiUamV1.features().iter().map(|f| (f.neutral, 1.0)).collect();
    normalization[FIRST_WINDOW + 4] = (0.0, 1000.0);
    TeacherOut {
        header: HeaderOut::teacher_v1(1, 1),
        features: registry_features(n),
        schema_payload_version: aimi_ml_core::schema::FEATURE_SCHEMA_VERSION,
        layers: vec![LayerOut {
            in_dim: n as u16,
            out_dim: 1,
            activation: format::ACTIVATION_LINEAR,
            weights,
            bias: vec![0.5],
            alphas: vec![],
        }],
        normalization,
        meta: TrainingMetaOut {
            host_id: encode_host_id(AIMI).unwrap(),
            head_mode: HeadMode::Value.code(),
            block_mask: format::block_mask::STEPS_BLOCK_KEPT_GATED,
            steps_missing_permille: 100,
            ..TrainingMetaOut::default()
        },
        extra_sections: vec![],
    }
    .encode()
}

#[test]
fn gate_refuses_a_model_that_rises_with_steps_and_accepts_one_that_does_not() {
    let rows: Vec<Vec<f32>> = value_corpus(46).rows.iter().take(200).map(|r| r.features.clone()).collect();
    let present = rows.iter().filter(|x| steps::is_present(x)).count();
    let check = |bytes: &[u8]| {
        let t = validate_teacher(bytes, AIMI.as_bytes(), HeadMode::Value).unwrap();
        steps::gate(rows.iter().map(|r| r.as_slice()), |x| t.predict(HeadMode::Value, x).map(f64::from)).unwrap()
    };
    // Rises: 0.001 U per normalised unit of steps60m, that is per 1 000 raw steps. The raise
    // is applied in raw steps then normalised by the model: 200 steps/min x 60 min =
    // 12 000 steps = 12 units = 0.012 U, above 0.01 U.
    let rising = check(&linear_teacher(0.001));
    assert!(!rising.passed());
    assert_eq!(rising.rows_checked, present);
    assert_eq!(rising.probes, present * 28);
    assert!((rising.worst_rise_u - 0.012).abs() < 1e-4, "worst {}", rising.worst_rise_u);
    // Only the largest cadence on steps60m (together and alone) goes above 0.01 U, on rows
    // that are not close to the domain maximum of 20 000 steps.
    assert!(rising.violations <= 2 * present && rising.violations > 0);
    // Half that slope: worst rise 0.006 U, tolerated.
    let small = check(&linear_teacher(0.0005));
    assert!(small.passed(), "worst {}", small.worst_rise_u);
    // Falls with steps: accepted.
    let falling = check(&linear_teacher(-0.01));
    assert!(falling.passed());
    assert!(falling.worst_rise_u <= 0.0);
}

#[test]
fn a_non_finite_output_in_the_gate_is_a_violation_not_an_internal_error() {
    // A slope so large that raised steps overflow f32: the kernel answers OutputNonFinite.
    // The gate counts it as a violation (the run would end MONOTONIC_STEPS_VIOLATION), and
    // does not return an error (which the run would turn into ERREUR_INTERNE).
    let bytes = linear_teacher(3.0e37);
    let t = validate_teacher(&bytes, AIMI.as_bytes(), HeadMode::Value).unwrap();
    let mut row: Vec<f32> = KnownSchema::AimiUamV1.features().iter().map(|f| f.neutral).collect();
    row[AVAILABLE] = 1.0;
    // The base row (0 steps) is finite; a raise of steps60m is not.
    assert!(t.predict(HeadMode::Value, &row).is_ok());
    assert_eq!(
        t.predict(HeadMode::Value, &steps::raise(&row, 200.0, None)),
        Err(aimi_ml_core::KernelError::OutputNonFinite)
    );
    let report = steps::gate_artifact(&t, HeadMode::Value, core::iter::once(row.as_slice())).unwrap();
    assert!(!report.passed());
    assert_eq!(report.rows_checked, 1);
    assert!(report.violations > 0);
    assert_eq!(report.worst_rise_u, f64::INFINITY);
    // Another kernel error (a row of the wrong length) is still an error: a bug, not a model.
    let mut long_row = row.clone();
    long_row.push(0.0);
    assert!(steps::gate_artifact(&t, HeadMode::Value, core::iter::once(long_row.as_slice())).is_err());
}

/// Labels that rise with steps: `value_label + slope x steps60m` on rows with a step source
/// (steps60m goes up to 5 000 in the synthetic corpus). A plain fit learns the rise.
fn rising_corpus(seed: u64, slope: f64) -> Corpus {
    let mut c = value_corpus(seed);
    for r in &mut c.rows {
        let lift = if steps::is_present(&r.features) { slope * f64::from(r.features[FIRST_WINDOW + 4]) } else { 0.0 };
        r.label = (synthetic::value_label(&r.features) + lift) as f32;
    }
    c
}

#[test]
fn penalty_holds_a_mild_rise_of_the_labels() {
    // The labels rise by up to 0.2 U with steps: the penalty wins, the model does not rise.
    let r = train(&rising_corpus(47, 0.00004));
    assert_eq!(r.outcome, Outcome::CandidateProduced, "journal: {}", r.journal);
    assert_eq!(text_field(&r.journal, "monotonic_steps_gate"), Some("PASSED"));
    assert!(field(&r.journal, "monotonic_steps_worst_rise_U").unwrap() <= steps::GATE_MAX_RISE_U);
    // Checked again from outside, on rows the run never saw.
    let model = r.model.unwrap();
    let t = validate_teacher(&model, AIMI.as_bytes(), HeadMode::Value).unwrap();
    let fresh = rising_corpus(470, 0.00004);
    let report =
        steps::gate(fresh.rows.iter().map(|r| r.features.as_slice()), |x| t.predict(HeadMode::Value, x).map(f64::from))
            .unwrap();
    assert!(report.passed(), "worst rise on fresh rows {}", report.worst_rise_u);
}

#[test]
fn a_strong_rise_of_the_labels_is_refused_and_no_model_is_given_back() {
    // The labels rise by up to 20 U with steps: the penalty cannot hold it, the gate refuses.
    let r = train(&rising_corpus(49, 0.004));
    assert_eq!(r.outcome, Outcome::MonotonicStepsViolation, "journal: {}", r.journal);
    assert_eq!(r.outcome.code(), 8);
    assert!(r.model.is_none());
    assert_eq!(text_field(&r.journal, "outcome"), Some("MONOTONIC_STEPS_VIOLATION"));
    assert_eq!(text_field(&r.journal, "monotonic_steps_gate"), Some("FAILED"));
    assert!(field(&r.journal, "monotonic_steps_worst_rise_U").unwrap() > steps::GATE_MAX_RISE_U);
    assert!(field(&r.journal, "monotonic_steps_violations").unwrap() > 0.0);
    assert!(r.journal.contains("\"candidate_model_id\":null"));
}

/// Counts the gate probes whose rise is above the gate limit, for a plain f64 net.
fn violations(model: &Net, rows: &[Vec<f32>], norm: &[(f64, f64)]) -> usize {
    let z = |x: &[f32]| -> Vec<f64> { x.iter().zip(norm).map(|(&v, &(m, s))| (f64::from(v) - m) / s).collect() };
    steps::gate(rows.iter().map(|r| r.as_slice()), |x| Ok::<f64, ()>(model.forward(&z(x)))).unwrap().violations
}

#[test]
fn penalty_reduces_violations_where_the_plain_fit_rises_with_steps() {
    // Train rows and fresh rows of the rising corpus, normalised by the train rows.
    let train_rows: Vec<(Vec<f32>, f64)> =
        rising_corpus(48, 0.00004).rows.iter().map(|r| (r.features.clone(), f64::from(r.label))).collect();
    let fresh: Vec<Vec<f32>> = rising_corpus(480, 0.00004).rows.iter().take(600).map(|r| r.features.clone()).collect();
    let n = train_rows[0].0.len();
    let mut norm = vec![(0.0, 1.0); n];
    for i in 0..n {
        let m = train_rows.iter().map(|(x, _)| f64::from(x[i])).sum::<f64>() / train_rows.len() as f64;
        let v = train_rows.iter().map(|(x, _)| (f64::from(x[i]) - m).powi(2)).sum::<f64>() / train_rows.len() as f64;
        norm[i] = (m, if v > 1e-12 { v.sqrt() } else { 1.0 });
    }
    let z = |x: &[f32]| -> Vec<f64> { x.iter().zip(&norm).map(|(&v, &(m, s))| (f64::from(v) - m) / s).collect() };
    let zs: Vec<Vec<f64>> = train_rows.iter().map(|(x, _)| z(x)).collect();
    let probes: Vec<Vec<(usize, Vec<f64>)>> = train_rows
        .iter()
        .map(|(x, _)| {
            if steps::is_present(x) {
                steps::gate_probes(x).iter().map(|p| (0usize, z(p))).collect()
            } else {
                Vec::new()
            }
        })
        .collect();
    let fit = |lambda: f64| -> Net {
        let mut rng = SplitMix64::new(3);
        let mean = train_rows.iter().map(|(_, y)| y).sum::<f64>() / train_rows.len() as f64;
        let mut model = Net::init(n, &mut rng, mean);
        let mut opt = AdamW::new(n);
        let order: Vec<usize> = (0..train_rows.len()).collect();
        for epoch in 0..40u32 {
            for batch in order.chunks(net::hp::BATCH_SIZE) {
                let inputs: Vec<&[f64]> = batch.iter().map(|&k| zs[k].as_slice()).collect();
                let labels: Vec<f64> = batch.iter().map(|&k| train_rows[k].1).collect();
                let weights = vec![1.0; batch.len()];
                let batch_probes: Vec<Probe> = if lambda > 0.0 {
                    batch
                        .iter()
                        .enumerate()
                        .flat_map(|(pos, &k)| probes[k].iter().map(move |(_, p)| Probe { base: pos, raised: p }))
                        .collect()
                } else {
                    Vec::new()
                };
                net::train_batch_penalised(
                    &mut model,
                    &mut opt,
                    &inputs,
                    &labels,
                    &weights,
                    &batch_probes,
                    lambda,
                    steps::PENALTY_MARGIN_U,
                    net::learning_rate(epoch),
                    &mut rng,
                );
            }
        }
        model
    };
    let plain = violations(&fit(0.0), &fresh, &norm);
    let penalised = violations(&fit(steps::PENALTY_LAMBDA), &fresh, &norm);
    // The plain fit learns the rise of the labels; the penalty removes almost all of it.
    assert!(plain > 1000, "plain fit violations {plain}");
    assert!(penalised * 20 < plain, "penalised {penalised} vs plain {plain}");
}
