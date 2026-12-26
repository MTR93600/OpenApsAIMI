// Plugin ML AIMI - MTRDIAB
//! Lot L8: the training pipeline on SYNTHETIC corpora only (see `synthetic.rs`). No value in
//! this file comes from a person.

use std::sync::atomic::Ordering;
use std::time::{Duration, Instant};

use aimi_ml_core::format::HeadMode;
use aimi_ml_core::schema::KnownSchema;
use aimi_ml_core::{predict_residual, predict_value, read_teacher, FormatError, KernelError};
use aimi_ml_train::corpus::{self, marker, presence, Corpus, Provenance};
use aimi_ml_train::synthetic::{self, TEST_MASTER_SEED};
use aimi_ml_train::{run, Outcome, RunControl, RunError, RunResult, Runner, StartError};

/// 15 days of 5-minute ticks: 7 days of held-out, about 1 840 train rows, 456 validation rows.
const ROWS: usize = 15 * 288;
const AIMI: &str = "AIMI";
const SMB: &str = "OPENAPS_SMB";

fn value_corpus() -> Corpus {
    synthetic::corpus(KnownSchema::AimiUamV1, HeadMode::Value, ROWS, 11, AIMI)
}

fn residual_corpus() -> Corpus {
    synthetic::corpus(KnownSchema::SmbCoreV1, HeadMode::Residual, ROWS, 12, SMB)
}

fn train(c: &Corpus) -> RunResult {
    run(&corpus::encode(c), &synthetic::config(c.head_mode, TEST_MASTER_SEED), &RunControl::default())
}

/// The value of a numeric journal field, read from the canonical JSON.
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

/// Mean absolute error of the trained model against the synthetic function, on fresh rows.
fn error_on_fresh_rows(model: &[u8], c: &Corpus, host: &str) -> f64 {
    let fresh = synthetic::corpus(c.schema, c.head_mode, 500, 999, host);
    let mut sum = 0.0;
    for r in &fresh.rows {
        let (p, truth) = match c.head_mode {
            HeadMode::Value => (predict_value(model, host.as_bytes(), &r.features).unwrap(), synthetic::value_label(&r.features)),
            HeadMode::Residual => {
                (predict_residual(model, host.as_bytes(), &r.features).unwrap(), synthetic::residual_label(&r.features))
            }
        };
        sum += (f64::from(p) - truth).abs();
    }
    sum / fresh.rows.len() as f64
}

#[test]
fn value_head_learns_a_synthetic_function() {
    let c = value_corpus();
    let r = train(&c);
    assert_eq!(r.outcome, Outcome::CandidateProduced, "journal: {}", r.journal);
    let model = r.model.expect("model");
    let teacher = read_teacher(&model, HeadMode::Value).unwrap();
    assert_eq!(teacher.head_mode(), HeadMode::Value);
    assert_eq!(teacher.schema(), KnownSchema::AimiUamV1);
    assert_eq!(teacher.host_id(), AIMI.as_bytes());
    assert_eq!(teacher.feature_count(), 28);
    // The labels go from 0 to about 2 U; the constant predictor is far worse than this bound.
    let mae = error_on_fresh_rows(&model, &c, AIMI);
    assert!(mae < 0.08, "MAE on fresh rows {mae}");
    let ratio = field(&r.journal, "val_rmse_ratio_vs_mean").unwrap();
    assert!(ratio < 0.2, "rmse ratio {ratio}");
    assert_eq!(text_field(&r.journal, "outcome"), Some("CANDIDAT_PRODUIT"));
    assert_eq!(text_field(&r.journal, "head_mode"), Some("VALUE"));
    assert_eq!(text_field(&r.journal, "schema_id"), Some("aimi-uam-v1"));
    assert_eq!(field(&r.journal, "param_count"), Some(609.0));
    assert!(field(&r.journal, "inference_f32_max_abs_diff_U").unwrap() < 0.001);
    assert!(r.journal.contains("\"f32_check_failed\":false"));
    assert!(field(&r.journal, "val_mae_host_baseline_U").is_some());
    assert_eq!(field(&r.journal, "rows_heldout_promotion"), Some(7.0 * 288.0));
    // Every mandatory field is there; no master seed in clear.
    assert!(!r.journal.contains(&TEST_MASTER_SEED.to_string()));
    assert!(r.journal.contains("\"cpu_ms\":null"));
}

#[test]
fn residual_head_learns_a_synthetic_function() {
    let c = residual_corpus();
    let r = train(&c);
    assert_eq!(r.outcome, Outcome::CandidateProduced, "journal: {}", r.journal);
    let model = r.model.expect("model");
    let teacher = read_teacher(&model, HeadMode::Residual).unwrap();
    assert_eq!(teacher.head_mode(), HeadMode::Residual);
    assert_eq!(teacher.schema(), KnownSchema::SmbCoreV1);
    assert_eq!(model.len(), 3216, "same size as the V1 teacher of SPEC_NOTES.md point 2");
    let mae = error_on_fresh_rows(&model, &c, SMB);
    assert!(mae < 0.04, "MAE on fresh rows {mae}");
    assert_eq!(text_field(&r.journal, "label_definition"), Some("pred_error_eventual_curve_30min_U_v1"));
}

#[test]
fn same_corpus_and_seed_give_byte_identical_artifacts() {
    let c = residual_corpus();
    let a = train(&c);
    let b = train(&c);
    assert_eq!(a.outcome, Outcome::CandidateProduced);
    assert_eq!(a.model, b.model, "the artifact must be byte for byte the same");
    assert_eq!(a.run_id, b.run_id);
    // Another master seed gives other seeds, so another model.
    let other = run(&corpus::encode(&c), &synthetic::config(HeadMode::Residual, TEST_MASTER_SEED + 1), &RunControl::default());
    assert_eq!(other.outcome, Outcome::CandidateProduced);
    assert_ne!(other.model, a.model);
}

#[test]
fn trained_artifact_is_the_same_on_every_target() {
    // Frozen on aarch64-apple-darwin (debug and release) and checked on x86_64-apple-darwin.
    // It changes when the pipeline, the synthetic corpus or the format changes: regenerate it
    // only on purpose, and check it again on both targets.
    // Regenerated on 21 November 2026 for spec 7 sections 4.1 and 7.1 (step penalty, block
    // fields of TRAINING_META), checked on aarch64-apple-darwin debug and release and on
    // x86_64-apple-darwin. Regenerated again the same day, for two reasons: the block mask
    // byte of a kept block is now STEPS_BLOCK_KEPT_GATED (2) instead of 0, and the synthetic
    // corpus now writes neutral step windows on rows with no step source (it used to write
    // random counts there, which the run now neutralises as inconsistent rows). Checked again
    // on aarch64-apple-darwin debug and release and on x86_64-apple-darwin.
    let r = train(&value_corpus());
    let model = r.model.unwrap();
    let digest = aimi_ml_train::sha256::hex(&aimi_ml_train::sha256::sha256(&model));
    assert_eq!(digest, "55505b87db1b4af5cd82d069fdf50972d476cfd24cf634ee269d660ab09b0198");
    // About 70 % of the synthetic rows have a step source: the block is kept (289 per mille
    // of the rows left after the filters are missing).
    let t = read_teacher(&model, HeadMode::Value).unwrap();
    assert!(!t.steps_block_masked());
    assert_eq!(t.steps_missing_permille(), 289);
}

#[test]
fn a_trained_model_is_refused_in_the_other_mode() {
    let value = train(&value_corpus()).model.unwrap();
    let uam_in: Vec<f32> = KnownSchema::AimiUamV1.features().iter().map(|f| f.neutral).collect();
    assert_eq!(
        predict_residual(&value, AIMI.as_bytes(), &uam_in),
        Err(KernelError::Format(FormatError::HeadModeMismatch))
    );
    assert!(predict_value(&value, AIMI.as_bytes(), &uam_in).is_ok());
    // And for another host.
    assert_eq!(predict_value(&value, SMB.as_bytes(), &uam_in), Err(KernelError::Format(FormatError::HostMismatch)));
}

#[test]
fn cancel_gives_avorte_budget_and_no_model() {
    let c = residual_corpus();
    let control = RunControl::default();
    control.cancel.store(true, Ordering::Relaxed);
    let r = run(&corpus::encode(&c), &synthetic::config(HeadMode::Residual, TEST_MASTER_SEED), &control);
    assert_eq!(r.outcome, Outcome::BudgetAborted);
    assert!(r.model.is_none());
    assert_eq!(text_field(&r.journal, "outcome"), Some("AVORTE_BUDGET"));
    assert_eq!(field(&r.journal, "epochs_run"), Some(0.0));
}

#[test]
fn too_few_rows_is_insufficient_data_with_a_journal() {
    let c = synthetic::corpus(KnownSchema::SmbCoreV1, HeadMode::Residual, 1_500, 3, SMB);
    let r = train(&c);
    assert_eq!(r.outcome, Outcome::InsufficientData);
    assert!(r.model.is_none());
    assert_eq!(text_field(&r.journal, "outcome"), Some("DONNEES_INSUFFISANTES"));
    assert_eq!(field(&r.journal, "rows_labelled"), Some(1_500.0));
    // Fields of later steps are null, not missing.
    assert!(r.journal.contains("\"val_loss_best\":null"));
    assert!(r.journal.contains("\"input_mean\":null"));

    // Enough labelled rows, but most of them in the held-out: the split guard stops the run.
    let c = synthetic::corpus(KnownSchema::SmbCoreV1, HeadMode::Residual, 9 * 288, 3, SMB);
    let r = train(&c);
    assert_eq!(r.outcome, Outcome::InsufficientData);
    assert!(field(&r.journal, "rows_train_pre_balance").unwrap() < 1_500.0);
}

#[test]
fn nan_rows_are_excluded_and_counted() {
    let mut c = residual_corpus();
    for k in 0..30 {
        c.rows[100 + k].features[3] = f32::NAN;
    }
    for k in 0..10 {
        c.rows[300 + k].label = f32::INFINITY;
    }
    // A NaN baseline only counts when the baseline is said to be there.
    c.rows[500].baseline = f32::NAN;
    c.rows[501].baseline = f32::NAN;
    c.rows[501].presence &= !presence::BASELINE;
    let r = train(&c);
    assert_eq!(r.outcome, Outcome::CandidateProduced, "journal: {}", r.journal);
    assert_eq!(field(&r.journal, "clean_nan_inf_excluded"), Some(41.0));
    assert_eq!(field(&r.journal, "rows_clean"), Some((ROWS - 41) as f64));
}

#[test]
fn nan_everywhere_leaves_no_data() {
    let mut c = synthetic::corpus(KnownSchema::SmbCoreV1, HeadMode::Residual, ROWS, 5, SMB);
    for r in c.rows.iter_mut().step_by(2) {
        r.features[0] = f32::NAN;
    }
    let r = train(&c);
    assert_eq!(r.outcome, Outcome::InsufficientData);
    assert_eq!(field(&r.journal, "clean_nan_inf_excluded"), Some((ROWS / 2) as f64));
}

#[test]
fn closed_cleaning_and_label_rules_are_counted() {
    let mut c = value_corpus();
    c.rows[10].features[0] = 500.0; // bg above its domain
    c.rows[11].features[20] = 2_500.0; // steps5m above its domain
    c.rows[12].presence &= !presence::REQUIRED_FEATURES;
    c.rows[13].presence &= !presence::LABEL;
    c.rows[14].markers = marker::SHADOW;
    c.rows[15].markers = marker::ML_INFLUENCED;
    c.rows[16].label = -0.1; // a value label below 0
    c.rows[17].baseline_formula_version = 2;
    c.rows[18].provenance = Provenance::ReconstructedTreatments;
    let r = train(&c);
    assert_eq!(r.outcome, Outcome::CandidateProduced, "journal: {}", r.journal);
    for (key, value) in [
        ("clean_out_of_domain_excluded", 2.0),
        ("clean_out_of_domain__bg", 1.0),
        ("clean_out_of_domain__steps5m", 1.0),
        ("clean_out_of_domain__iob", 0.0),
        ("clean_incomplete_excluded", 1.0),
        ("label_missing_excluded", 1.0),
        ("label_shadow_excluded", 1.0),
        ("label_ml_influenced_excluded", 1.0),
        ("label_out_of_range_excluded", 1.0),
        ("run_homogeneity_excluded", 1.0),
        ("rows_reconstructed_treatments_excluded", 1.0),
        ("rows_labelled", (ROWS - 9) as f64),
    ] {
        assert_eq!(field(&r.journal, key), Some(value), "{key}");
    }
}

#[test]
fn residual_outliers_are_excluded() {
    let mut c = residual_corpus();
    c.rows[20].label = 1.5;
    c.rows[21].label = -1.01;
    c.rows[22].label = 1.0; // exactly the threshold stays
    let r = train(&c);
    assert_eq!(field(&r.journal, "label_outlier_excluded"), Some(2.0));
}

#[test]
fn an_older_coherent_regime_is_trained_on_after_a_washout() {
    let mut c = residual_corpus();
    // The first 1 000 rows belong to an older regime whose profile is coherent (no marker).
    for r in c.rows.iter_mut().take(1_000) {
        r.regime_id = 7;
    }
    let r = train(&c);
    assert_eq!(field(&r.journal, "rows_regime_excluded"), Some(0.0));
    assert_eq!(field(&r.journal, "rows_regime_old_kept"), Some(1_000.0));
    // 6 hours of 5-minute ticks after the event.
    assert_eq!(field(&r.journal, "rows_regime_washout_excluded"), Some(72.0));
    assert_eq!(field(&r.journal, "regime_events_in_window"), Some(1.0));
    assert_eq!(field(&r.journal, "regime_id_current"), Some(1.0));
    // 2 304 rows before the held-out days: 1 000 older, 72 washout, 12 purge, 1 220 current.
    // Since OLD_REGIME_VALIDATION the older blocks give validation rows too, so every 5th block is
    // enough and the fallback to every 3rd is not needed: 432 validation rows, and the current
    // regime keeps the blocks it used to give up. The older rows left after their own validation
    // blocks are 808, under the cap of 980 current train rows.
    assert_eq!(field(&r.journal, "validation_block_modulo_used"), Some(5.0));
    assert_eq!(field(&r.journal, "rows_val"), Some(432.0));
    assert_eq!(field(&r.journal, "rows_old_regime_train"), Some(808.0));
    assert_eq!(field(&r.journal, "rows_old_regime_capped_excluded"), Some(0.0));
    assert_eq!(field(&r.journal, "rows_train_pre_balance"), Some(1_788.0));
    assert_eq!(field(&r.journal, "rows_old_regime_heldout_window_excluded"), Some(0.0));
}

#[test]
fn an_incoherent_regime_is_left_out_and_still_gives_a_washout() {
    let mut c = residual_corpus();
    for r in c.rows.iter_mut().take(1_000) {
        r.regime_id = 7;
        r.markers |= marker::REGIME_INCOHERENT;
    }
    let r = train(&c);
    assert_eq!(field(&r.journal, "rows_regime_excluded"), Some(1_000.0));
    assert_eq!(field(&r.journal, "rows_regime_old_kept"), Some(0.0));
    assert_eq!(field(&r.journal, "rows_regime_washout_excluded"), Some(72.0));
    assert_eq!(field(&r.journal, "regime_events_in_window"), Some(1.0));
    assert_eq!(field(&r.journal, "rows_old_regime_train"), Some(0.0));
    assert_eq!(field(&r.journal, "validation_block_modulo_used"), Some(5.0));
}

#[test]
fn validation_takes_more_current_blocks_when_older_rows_fill_train() {
    let mut c = residual_corpus();
    for r in c.rows.iter_mut().take(800) {
        r.regime_id = 7;
    }
    let r = train(&c);
    // The fallback to every 4th then every 3rd block exists because the current regime alone could
    // not fill the validation set. Since OLD_REGIME_VALIDATION the older blocks fill it, so the
    // fallback no longer fires and the current regime keeps those blocks for training.
    assert_eq!(field(&r.journal, "validation_block_modulo_used"), Some(5.0));
    assert!(field(&r.journal, "rows_val").unwrap() >= 400.0);
    assert!(field(&r.journal, "rows_train_pre_balance").unwrap() >= 1_500.0);
    assert_eq!(field(&r.journal, "rows_old_regime_train"), Some(644.0));
    assert_eq!(r.outcome, Outcome::CandidateProduced, "journal: {}", r.journal);
}

#[test]
fn older_rows_are_capped_at_the_current_train_rows_or_the_minimum() {
    let mut c = residual_corpus();
    for r in c.rows.iter_mut().take(1_500) {
        r.regime_id = 7;
    }
    let r = train(&c);
    let old = field(&r.journal, "rows_old_regime_train").unwrap();
    let train_rows = field(&r.journal, "rows_train_pre_balance").unwrap();
    let current_train = train_rows - old;
    assert!(old > 0.0);
    // The share rule is `old <= current_train`, with a floor at min_train_rows so that a current
    // regime too young to carry the minimum does not ban training altogether. Here the current
    // regime gives 576 train rows, under the 1 500 minimum, so the floor is what binds and the
    // older rows are more than half. Above 1 500 current train rows the share is back in charge.
    assert!(current_train < 1_500.0, "this corpus exercises the floor, not the share");
    assert!(old <= 1_500.0, "the floor is the minimum train rows, never more");
    assert!(old > current_train, "the floor lets the older rows carry what the young regime cannot");
}

#[test]
fn a_profile_change_no_longer_stops_training_and_the_promotion_check_stays_current() {
    let mut c = residual_corpus();
    // The profile changed 3 days before the end: the older regime reaches into the held-out days.
    let older = ROWS - 3 * 288;
    for r in c.rows.iter_mut().take(older) {
        r.regime_id = 7;
    }
    let r = train(&c);
    let in_window = field(&r.journal, "rows_old_regime_heldout_window_excluded").unwrap();
    assert!(in_window > 0.0);
    // The held-out days stay the current regime only: the promotion check is not loosened, so the
    // model is still judged on the regime it will run in before it can be promoted.
    assert!(field(&r.journal, "rows_heldout_promotion").unwrap() > 0.0);
    // This is the shape a profile change leaves behind: not one current row before the held-out cut.
    // It used to give no validation set, no train set and no model, for as long as it took the new
    // regime to grow past the cut - weeks on a real phone. The older coherent rows now carry both.
    assert!(field(&r.journal, "rows_val").unwrap() >= 400.0);
    assert_eq!(field(&r.journal, "rows_train_pre_balance"), Some(1_500.0));
    assert_eq!(r.outcome, Outcome::CandidateProduced, "journal: {}", r.journal);
}

#[test]
fn rows_outside_the_window_are_not_loaded() {
    let mut c = residual_corpus();
    c.rows[0].ts_ms = synthetic::T_END_MS - 91 * 86_400_000;
    c.rows[1].ts_ms = synthetic::T_END_MS + 1;
    let r = train(&c);
    assert_eq!(field(&r.journal, "rows_window"), Some((ROWS - 2) as f64));
}

#[test]
fn reconstructed_rows_are_capped_at_half_when_native_rows_exist() {
    let mut c = residual_corpus();
    // 3 000 oldest rows rebuilt from the database, the rest native.
    for r in c.rows.iter_mut().take(3_000) {
        r.provenance = Provenance::ReconstructedBdd;
    }
    let r = train(&c);
    let native = (ROWS - 3_000) as f64;
    assert_eq!(field(&r.journal, "rows_native_kept"), Some(native));
    assert_eq!(field(&r.journal, "rows_reconstructed_kept"), Some(native));
    assert_eq!(field(&r.journal, "rows_reconstructed_capped_excluded"), Some(3_000.0 - native));
}

#[test]
fn zeros_above_60_percent_are_sub_sampled_in_train() {
    let mut c = residual_corpus();
    for r in c.rows.iter_mut() {
        if r.row_id % 10 < 8 {
            r.label = 0.0;
        }
    }
    let r = train(&c);
    let share = field(&r.journal, "balance_zero_share_after").unwrap();
    assert!(share <= 0.6 && share > 0.59, "share {share}");
    assert!(field(&r.journal, "balance_zeros_dropped").unwrap() > 0.0);
    // w_NZ = Z kept / NZ, just below 1.5 because the zeros kept are rounded down.
    let w = field(&r.journal, "balance_weight_nonzero").unwrap();
    assert!(w > 1.49 && w <= 1.5, "weight {w}");
}

#[test]
fn value_head_is_not_balanced_and_keeps_the_mean_dose() {
    // Spec 2 step 7 (zero balancing) is for RESIDUAL only. On a VALUE label it would drop zero
    // rows and weight the others, and the model would learn a larger dose than the labels.
    let c = synthetic::sparse_value_corpus(ROWS, 13, AIMI);
    let zeros = c.rows.iter().filter(|r| r.label == 0.0).count();
    let share = zeros as f64 / c.rows.len() as f64;
    assert!(share >= 0.75, "zero share of the corpus {share}");
    let r = train(&c);
    assert_eq!(r.outcome, Outcome::CandidateProduced, "journal: {}", r.journal);
    assert_eq!(field(&r.journal, "balance_zeros_dropped"), Some(0.0));
    assert_eq!(field(&r.journal, "balance_weight_nonzero"), Some(1.0));
    assert_eq!(field(&r.journal, "balance_zeros_after"), field(&r.journal, "balance_zeros_before"));
    let model = r.model.expect("model");

    // On fresh rows, the mean predicted dose must match the mean label.
    let fresh = synthetic::sparse_value_corpus(4_000, 998, AIMI);
    let n = fresh.rows.len() as f64;
    let mut sum_prediction = 0.0;
    let mut sum_label = 0.0;
    for row in &fresh.rows {
        sum_prediction += f64::from(predict_value(&model, AIMI.as_bytes(), &row.features).unwrap());
        sum_label += f64::from(row.label);
    }
    let (mean_prediction, mean_label) = (sum_prediction / n, sum_label / n);
    // Measured: 0.178 against 0.190 (the MAE part of the loss pulls a little towards the
    // median, 0). With the RESIDUAL balancing applied to this corpus the mean prediction was
    // 0.257: 0.066 U too high, more than three times this bound.
    assert!((mean_prediction - mean_label).abs() < 0.02, "mean prediction {mean_prediction}, mean label {mean_label}");
}

#[test]
fn unreadable_corpus_gives_a_journal() {
    let r = run(b"not a corpus", &synthetic::config(HeadMode::Value, TEST_MASTER_SEED), &RunControl::default());
    assert_eq!(r.outcome, Outcome::UnreadableCorpus);
    assert!(r.model.is_none());
    assert_eq!(text_field(&r.journal, "outcome"), Some("CORPUS_ILLISIBLE"));
    assert!(text_field(&r.journal, "corpus_hash").is_some());
}

fn wait_finished(runner: &Runner, id: &[u8; 16]) {
    let start = Instant::now();
    while runner.status(id).unwrap()[0] != aimi_ml_train::runner::state::FINISHED {
        assert!(start.elapsed() < Duration::from_secs(120), "run did not finish");
        std::thread::sleep(Duration::from_millis(5));
    }
}

#[test]
fn runner_is_busy_during_a_run_and_cancel_stops_it() {
    let runner = Runner::new();
    let bytes = corpus::encode(&residual_corpus());
    let config = synthetic::config(HeadMode::Residual, TEST_MASTER_SEED).encode();
    let id = runner.start(bytes.clone(), &config).unwrap();
    assert_eq!(runner.start(bytes.clone(), &config), Err(StartError::Busy));
    runner.cancel(&id).unwrap();
    wait_finished(&runner, &id);
    let status = runner.status(&id).unwrap();
    assert_eq!(status[2], Outcome::BudgetAborted.code());
    let (model_len, journal_len) = runner.sizes(&id).unwrap();
    assert_eq!(model_len, 0);
    let r = runner.take(&id).unwrap();
    assert_eq!(r.outcome, Outcome::BudgetAborted);
    assert_eq!(r.journal.len(), journal_len);
    assert_eq!(runner.take(&id), Err(RunError::UnknownRun));
    assert_eq!(runner.status(&id), Err(RunError::UnknownRun));
}

#[test]
fn runner_runs_to_the_end_and_a_bad_config_is_refused() {
    let runner = Runner::new();
    let c = residual_corpus();
    let mut config = synthetic::config(HeadMode::Residual, TEST_MASTER_SEED);
    let mut bad = config.clone();
    bad.constants.min_labelled_rows = 100;
    assert!(matches!(runner.start(corpus::encode(&c), &bad.encode()), Err(StartError::InvalidConfig(_))));
    let id = runner.start(corpus::encode(&c), &config.encode()).unwrap();
    // While it runs, nothing can be taken (or it has already finished).
    assert!(matches!(runner.sizes(&id), Ok(_) | Err(RunError::NotFinished)));
    wait_finished(&runner, &id);
    let status = runner.status(&id).unwrap();
    assert_eq!(status[2], Outcome::CandidateProduced.code());
    assert_eq!(status[1], 12);
    assert!(u32::from_le_bytes(status[4..8].try_into().unwrap()) >= 1);
    let r = runner.take(&id).unwrap();
    assert_eq!(r.model, train(&c).model, "same artifact as a direct run");
    // A finished run that is never collected does not block the next start.
    config.teacher_model_version = 2;
    let id2 = runner.start(corpus::encode(&c), &config.encode()).unwrap();
    runner.cancel(&id2).unwrap();
    wait_finished(&runner, &id2);
    config.teacher_model_version = 3; // another config, so another run id
    let id3 = runner.start(corpus::encode(&c), &config.encode()).unwrap();
    assert_ne!(id2, id3);
    assert_eq!(runner.status(&id2), Err(RunError::UnknownRun));
    runner.cancel(&id3).unwrap();
    wait_finished(&runner, &id3);
}
