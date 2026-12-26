// Plugin ML AIMI - MTRDIAB
//! The training pipeline of spec 2 section 1 (steps 1 to 12), for both head modes of spec 7.
//!
//! - Input: the corpus buffer (labels computed by the shell, spec 7 section 7) and the run
//!   configuration.
//! - Output: a run result with exactly one outcome of spec 2 section 4, the journal (always),
//!   and, for `CANDIDAT_PRODUIT` only, a `.aimi` teacher written with the core writer and read
//!   back with the core reader before it is returned.
//!
//! All training maths is f64 and sequential. Same corpus and same configuration give the same
//! artifact bytes (the clock is never written in the artifact).
//!
//! This code produces candidates only. It never promotes and never touches an active model
//! (spec 4 decides). It is not on the dose path.

use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU8, Ordering};
use std::time::Instant;

use aimi_ml_core::format::{self, HeadMode};
use aimi_ml_core::math::sqrt;
use aimi_ml_core::norm::guard_normalization;
use aimi_ml_core::rng::SplitMix64;
use aimi_ml_core::schema::KnownSchema;
use aimi_ml_core::writer::{registry_features, HeaderOut, LayerOut, TeacherOut, TrainingMetaOut};
use aimi_ml_core::{read_teacher, validate_teacher, ENGINE_VERSION_PACKED};

use crate::config::RunConfig;
use crate::corpus::{self, marker, presence, Provenance, Row};
use crate::journal::{Json, Journal};
use crate::net::{self, hp, hybrid_loss, AdamW, Net};
use crate::seeds::{self, Seeds};
use crate::sha256::{hex, sha256};
use crate::steps::{self, BlockDecision, GateReport};

const MS_PER_HOUR: i64 = 3_600_000;
const MS_PER_DAY: i64 = 24 * MS_PER_HOUR;
/// Spec 2 step 7: class Z when `|y| < 0.005 U`.
const ZERO_LABEL_U: f64 = 0.005;
/// Spec 2 step 7: at most 60 % of zeros in the train set (RESIDUAL head only, SPEC_NOTES.md
/// point 20).
const MAX_ZERO_SHARE_NUM: usize = 3;
const MAX_ZERO_SHARE_DEN: usize = 5;
/// Spec 2 step 7: cap of the non-zero class weight (RESIDUAL head only).
const MAX_NONZERO_WEIGHT: f64 = 3.0;
/// Spec 2 section 2: largest gap tolerated between the f64 and the f32 forward.
const F32_CHECK_MAX_U: f64 = 0.001;
/// Spec 2 step 12: fraction of the inter-decile spread.
const SPREAD_FRACTION: f64 = 0.10;
/// Spec 7 D7-17: rows of an older coherent regime make at most this share of the train set.
const OLD_REGIME_CAP_PERCENT: usize = 50;
/// Spec 7 D7-17: when the current regime gives too few validation rows and older rows are in
/// train, every 4th, then every 3rd block of the current regime is validation, not fewer.
const MIN_VALIDATION_BLOCK_MODULO: usize = 3;
/// Rows of an older *coherent* regime may also be validation, not training only.
///
/// D7-17 already judges those rows good enough to learn from: coherent means the 24 h means of ISF,
/// IC and basal are within half and twice the current ones. Letting them train but not validate made
/// a profile change restart the validation set from nothing, and the current regime needs about
/// 2 044 rows before the held-out cut to fill it - at the observed rate, weeks. Measured on a real
/// phone on 2026-12-26: a change of +9 % ISF and -8 % basal on 2026-12-20 left 6 252 coherent rows
/// unusable and the next training a fortnight away, with 0 rows available.
///
/// The promotion check is NOT loosened: the held-out days stay the current regime only, so a model
/// is still judged, before it is promoted, on the regime it will run in. This only widens the set
/// used to pick the model during training.
const OLD_REGIME_VALIDATION: bool = true;

/// The closed list of run outcomes (spec 2 section 4). `REJETE_PAR_LES_PORTES` is not here:
/// it is a registry verdict (spec 4), never a training outcome.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Outcome {
    CandidateProduced,
    InsufficientData,
    UnreadableCorpus,
    NonConvergence,
    NanTraining,
    /// `BUDGET_DEPASSE`, written `AVORTE_BUDGET` in the journal: budget reached or cancelled.
    BudgetAborted,
    InternalError,
    /// Spec 7 section 7.1: with more steps, the dose of the trained model rose by more than
    /// 0.01 U on at least one validation or held-out row. No model is given back.
    MonotonicStepsViolation,
}

impl Outcome {
    /// The name written in the journal.
    pub const fn name(self) -> &'static str {
        match self {
            Outcome::CandidateProduced => "CANDIDAT_PRODUIT",
            Outcome::InsufficientData => "DONNEES_INSUFFISANTES",
            Outcome::UnreadableCorpus => "CORPUS_ILLISIBLE",
            Outcome::NonConvergence => "NON_CONVERGENCE",
            Outcome::NanTraining => "NAN_ENTRAINEMENT",
            Outcome::BudgetAborted => "AVORTE_BUDGET",
            Outcome::InternalError => "ERREUR_INTERNE",
            Outcome::MonotonicStepsViolation => "MONOTONIC_STEPS_VIOLATION",
        }
    }

    /// The byte of the status record (0 means "no outcome yet").
    pub const fn code(self) -> u8 {
        match self {
            Outcome::CandidateProduced => 1,
            Outcome::InsufficientData => 2,
            Outcome::UnreadableCorpus => 3,
            Outcome::NonConvergence => 4,
            Outcome::NanTraining => 5,
            Outcome::BudgetAborted => 6,
            Outcome::InternalError => 7,
            Outcome::MonotonicStepsViolation => 8,
        }
    }
}

/// Shared between the run thread and the caller: cancel flag and progress.
#[derive(Debug, Default)]
pub struct RunControl {
    pub cancel: AtomicBool,
    /// Current step of spec 2 section 1 (1 to 12).
    pub step: AtomicU8,
    pub epochs_done: AtomicU32,
    pub epochs_best: AtomicU32,
}

impl RunControl {
    fn at_step(&self, step: u8) {
        self.step.store(step, Ordering::Relaxed);
    }
    fn cancelled(&self) -> bool {
        self.cancel.load(Ordering::Relaxed)
    }
}

/// What a run gives back.
#[derive(Debug, Clone, PartialEq)]
pub struct RunResult {
    pub run_id: [u8; 16],
    pub outcome: Outcome,
    /// The candidate artifact (format of spec 3), only for `CANDIDAT_PRODUIT`.
    pub model: Option<Vec<u8>>,
    /// The journal, canonical JSON, for every outcome.
    pub journal: String,
}

/// The run id: `SHA-256("aimi-ml-v1/run/" || corpus_hash || SHA-256(config))[0..16]`.
/// The same corpus and configuration always give the same id.
pub fn run_id(corpus_hash: &[u8; 32], config: &RunConfig) -> [u8; 16] {
    let mut data = b"aimi-ml-v1/run/".to_vec();
    data.extend_from_slice(corpus_hash);
    data.extend_from_slice(&sha256(&config.encode()));
    let h = sha256(&data);
    let mut id = [0u8; 16];
    id.copy_from_slice(&h[..16]);
    id
}

/// The label definition written in the journal, per head mode.
pub const fn label_definition(mode: HeadMode) -> &'static str {
    match mode {
        // Spec 6 section 4.3.
        HeadMode::Residual => "pred_error_eventual_curve_30min_U_v1",
        // Spec 7, D7-3.
        HeadMode::Value => "delivered_plus_bg30_error_over_isf_bounded_U_v1",
    }
}

struct Stop {
    outcome: Outcome,
    detail: &'static str,
}

fn stop(outcome: Outcome, detail: &'static str) -> Stop {
    Stop { outcome, detail }
}

/// One labelled row.
#[derive(Clone, Copy)]
struct Lab<'a> {
    ts_ms: i64,
    features: &'a [f32],
    y: f64,
    baseline: Option<f64>,
    native: bool,
    /// The row belongs to the current regime. A row of an older coherent regime is only trained on.
    current: bool,
}

/// Every field of the journal that may stay `null` (spec 2 section 4, "jamais absents").
const JOURNAL_FIELDS: &[&str] = &[
    "balance_weight_nonzero",
    "balance_zero_share_after",
    "balance_zeros_after",
    "balance_zeros_before",
    "balance_zeros_dropped",
    "baseline_formula_version",
    "blocks_total",
    "blocks_val",
    "candidate_model_id",
    "clean_incomplete_excluded",
    "clean_nan_inf_excluded",
    "clean_out_of_domain_excluded",
    "const_val_loss",
    "corpus_rows",
    "cpu_ms",
    "epochs_best",
    "epochs_run",
    "f32_check_failed",
    "feature_names",
    "head_mode",
    "heldout_native_lines",
    "heldout_reconstructed_lines",
    "host_id",
    "inference_f32_max_abs_diff_U",
    "input_dim",
    "input_mean",
    "input_std",
    "label_definition",
    "label_missing_excluded",
    "label_ml_influenced_excluded",
    "label_out_of_range_excluded",
    "label_outlier_excluded",
    "label_outlier_threshold_U",
    "label_shadow_excluded",
    "label_zero_share",
    "layers",
    "monotonic_steps_gate",
    "monotonic_steps_probes",
    "monotonic_steps_rows_checked",
    "monotonic_steps_violations",
    "monotonic_steps_worst_rise_U",
    "norm_features_degenerate",
    "param_count",
    "parent_corpus_hash",
    "regime_events_in_window",
    "regime_id_current",
    "rows_clean",
    "rows_heldout_promotion",
    "rows_in_table",
    "rows_labelled",
    "rows_native_kept",
    "rows_old_regime_capped_excluded",
    "rows_old_regime_heldout_window_excluded",
    "rows_old_regime_train",
    "rows_provenance_kept",
    "rows_purge_excluded",
    "rows_reconstructed_capped_excluded",
    "rows_reconstructed_kept",
    "rows_reconstructed_treatments_excluded",
    "rows_regime_excluded",
    "rows_regime_kept",
    "rows_regime_old_kept",
    "rows_regime_washout_excluded",
    "rows_train_pre_balance",
    "rows_val",
    "rows_window",
    "run_homogeneity_excluded",
    "schema_id",
    "schema_version",
    "seed_balance",
    "seed_split",
    "seed_trainer",
    "steps_block_masked",
    "steps_block_presence",
    "steps_missing_permille",
    "steps_penalty_last_epoch",
    "steps_rows_inconsistent_neutralised",
    "stopped_early",
    "train_loss_best",
    "val_host_baseline_rows",
    "val_loss_best",
    "val_mae_U",
    "val_mae_host_baseline_U",
    "val_rmse_U",
    "val_rmse_ratio_vs_mean",
    "val_spread_heldout",
    "val_steps_penalty_best",
    "validation_block_modulo_used",
    "validation_native_lines",
    "validation_reconstructed_dropped",
    "validation_reconstructed_lines",
    "window_end_ms",
    "window_start_ms",
];

/// Runs the whole pipeline. Never panics on any input: a broken corpus is an outcome.
pub fn run(corpus_bytes: &[u8], config: &RunConfig, control: &RunControl) -> RunResult {
    let started = Instant::now();
    let corpus_hash = sha256(corpus_bytes);
    let id = run_id(&corpus_hash, config);
    let mut j = Journal::with_null_fields(JOURNAL_FIELDS);
    let seeds = seeds::derive(config.master_seed, &corpus_hash, config.parent_model_id());
    write_fixed_fields(&mut j, config, &corpus_hash, &id, &seeds);

    let (outcome, model) = match pipeline(corpus_bytes, config, control, &mut j, &corpus_hash, &id, &seeds) {
        Ok(bytes) => (Outcome::CandidateProduced, Some(bytes)),
        Err(s) => {
            j.set("outcome_detail", s.detail);
            (s.outcome, None)
        }
    };
    j.set("outcome", outcome.name());
    j.set("wall_ms", started.elapsed().as_millis() as u64);
    if model.is_some() {
        j.set("candidate_model_id", hex(&id));
    }
    RunResult { run_id: id, outcome, model, journal: j.to_json() }
}

fn write_fixed_fields(j: &mut Journal, config: &RunConfig, corpus_hash: &[u8; 32], id: &[u8; 16], seeds: &Seeds) {
    let c = &config.constants;
    j.set("run_id", hex(id));
    j.set("corpus_hash", hex(corpus_hash));
    j.set("corpus_format_version", u32::from(corpus::CORPUS_FORMAT_VERSION));
    j.set("t_end_ms", config.t_end_ms);
    j.set("created_at_ms", config.created_at_ms);
    j.set("teacher_model_version", config.teacher_model_version);
    j.set("window_start_ms", config.t_end_ms - i64::from(c.window_days) * MS_PER_DAY);
    j.set("window_end_ms", config.t_end_ms);
    j.set("baseline_formula_version", u32::from(config.baseline_formula_version));
    let parent = config.parent_model_id();
    j.set("parent_model_id", if parent.is_empty() { None } else { Some(String::from_utf8_lossy(parent).into_owned()) });
    // Seeds as decimal strings: a JSON number above 2^53 would lose digits in the shell.
    j.set("seed_trainer", seeds.trainer.to_string());
    j.set("seed_split", seeds.split.to_string());
    j.set("seed_balance", seeds.balance.to_string());
    j.set("master_seed_fingerprint", hex(&seeds::master_seed_fingerprint(config.master_seed)));
    j.set("seed_derivation", seeds::DERIVATION_VERSION);
    j.set("label_computed_by", "shell");
    j.set("own_output_subtracted", Json::Null);
    j.set("cap_U", 0.05f64);
    j.set("cap_fraction", 0.25f64);
    j.set("cap_applied_to_labels", false);
    let mut hyper = std::collections::BTreeMap::new();
    hyper.insert("epochs_max".to_string(), Json::from(hp::MAX_EPOCHS));
    hyper.insert("batch_size".to_string(), Json::from(hp::BATCH_SIZE));
    hyper.insert("optimizer".to_string(), Json::from("adamw"));
    hyper.insert("beta1".to_string(), Json::from(hp::BETA1));
    hyper.insert("beta2".to_string(), Json::from(hp::BETA2));
    hyper.insert("epsilon".to_string(), Json::from(hp::EPSILON));
    hyper.insert("learning_rate_start".to_string(), Json::from(hp::LR_START));
    hyper.insert("learning_rate_end".to_string(), Json::from(hp::LR_END));
    hyper.insert("learning_rate_schedule".to_string(), Json::from("cosine_over_epochs_max_no_restart"));
    hyper.insert("loss".to_string(), Json::from("hybrid_mae_mse"));
    hyper.insert("mae_weight".to_string(), Json::from(hp::MAE_WEIGHT));
    hyper.insert("mse_weight".to_string(), Json::from(hp::MSE_WEIGHT));
    hyper.insert("early_stopping_patience".to_string(), Json::from(hp::PATIENCE));
    hyper.insert("weight_decay".to_string(), Json::from(hp::WEIGHT_DECAY));
    hyper.insert("dropout".to_string(), Json::from(net::DROPOUT));
    hyper.insert("grad_clip_global_norm".to_string(), Json::from(hp::GRAD_CLIP_NORM));
    hyper.insert("leaky_relu_alpha".to_string(), Json::from(net::LEAKY_ALPHA));
    hyper.insert("init".to_string(), Json::from("he_uniform"));
    hyper.insert("initial_bias".to_string(), Json::from(net::INITIAL_BIAS));
    hyper.insert("steps_penalty_lambda".to_string(), Json::from(steps::PENALTY_LAMBDA));
    hyper.insert("steps_penalty_margin_U".to_string(), Json::from(steps::PENALTY_MARGIN_U));
    j.set("hyperparameters", Json::Obj(hyper));
    j.set("window_days", u32::from(c.window_days));
    j.set("washout_hours", u32::from(c.washout_hours));
    j.set("reconstructed_cap_percent", u32::from(c.reconstructed_cap_percent));
    j.set("heldout_days", u32::from(c.heldout_days));
    j.set("purge_rows", u32::from(c.purge_rows));
    j.set("block_rows", u32::from(c.block_rows));
    j.set("min_labelled_rows", c.min_labelled_rows);
    j.set("min_train_rows", c.min_train_rows);
    j.set("min_validation_rows", c.min_validation_rows);
    // Spec 7 sections 4.1 and 7.1 (VALUE head, aimi-uam-v1 only).
    j.set("steps_presence_min_percent", (steps::PRESENCE_MIN_NUM * 100 / steps::PRESENCE_MIN_DEN) as u64);
    j.set("monotonic_steps_max_rise_U", steps::GATE_MAX_RISE_U);
    j.set("monotonic_steps_cadences_per_min", steps::GATE_CADENCES_PER_MIN.to_vec());
    let version = env!("CARGO_PKG_VERSION");
    let mut crates = std::collections::BTreeMap::new();
    // The three crates share the workspace version.
    crates.insert("aimi-ml-core".to_string(), Json::from(version));
    crates.insert("aimi-ml-train".to_string(), Json::from(version));
    crates.insert("aimi-ml-ffi".to_string(), Json::from(version));
    j.set("crate_versions", Json::Obj(crates));
    j.set("rust_engine_version", ENGINE_VERSION_PACKED);
    j.set("ffi_abi_version", crate::FFI_ABI_VERSION);
    j.set("libm_version", crate::LIBM_VERSION);
    j.set("platform", std::env::consts::OS);
    j.set("spec_version", "SPEC2-v1+SPEC6+SPEC7-draft");
}

#[allow(clippy::too_many_arguments)]
fn pipeline(
    bytes: &[u8],
    config: &RunConfig,
    control: &RunControl,
    j: &mut Journal,
    corpus_hash: &[u8; 32],
    id: &[u8; 16],
    seeds: &Seeds,
) -> Result<Vec<u8>, Stop> {
    let c = config.constants;

    // ---------------------------------------------------------------- step 1: load, window
    control.at_step(1);
    let corpus = corpus::parse(bytes).map_err(|d| stop(Outcome::UnreadableCorpus, d))?;
    let mode = corpus.head_mode;
    let schema = corpus.schema;
    let registry = schema.features();
    let n = registry.len();
    j.set("head_mode", mode.name());
    j.set("host_id", corpus.host());
    j.set("schema_id", schema.id());
    j.set("schema_version", u32::from(aimi_ml_core::schema::FEATURE_SCHEMA_VERSION));
    j.set("input_dim", n);
    j.set("feature_names", Json::Arr(registry.iter().map(|f| Json::from(f.name)).collect()));
    j.set("label_definition", label_definition(mode));
    j.set(
        "label_outlier_threshold_U",
        match mode {
            HeadMode::Residual => Some(f64::from(c.label_outlier_milli_units) / 1000.0),
            HeadMode::Value => None,
        },
    );
    j.set("rows_in_table", corpus.rows_in_table);
    j.set("corpus_rows", corpus.rows.len());
    for f in registry {
        j.set(&format!("clean_out_of_domain__{}", f.name), 0u64);
    }

    let window_start = config.t_end_ms - i64::from(c.window_days) * MS_PER_DAY;
    let mut rows: Vec<&Row> = corpus.rows.iter().filter(|r| r.ts_ms >= window_start && r.ts_ms <= config.t_end_ms).collect();
    rows.sort_by_key(|r| (r.ts_ms, r.row_id));
    j.set("rows_window", rows.len());
    let Some(last) = rows.last() else {
        return Err(stop(Outcome::InsufficientData, "no row in the window"));
    };

    // ---------------------------------------------------------------- step 2: regime
    control.at_step(2);
    let current = last.regime_id;
    let events: Vec<i64> =
        rows.windows(2).filter(|w| w[0].regime_id != w[1].regime_id).map(|w| w[1].ts_ms).collect();
    // Spec 7 D7-17: a row of an older regime is kept for training when the shell found its
    // profile coherent with the current one; else it carries `REGIME_INCOHERENT` and is left
    // out. The regime events are read on every row, marked or not, so the washout after a
    // change always applies.
    let washout = i64::from(c.washout_hours) * MS_PER_HOUR;
    let (mut regime_excluded, mut washout_excluded, mut old_kept) = (0usize, 0usize, 0usize);
    let mut next_event = 0usize;
    let mut kept: Vec<(&Row, bool)> = Vec::with_capacity(rows.len());
    for r in rows {
        while next_event < events.len() && events[next_event] <= r.ts_ms {
            next_event += 1;
        }
        let last_event = next_event.checked_sub(1).map(|k| events[k]);
        if r.marked(marker::REGIME_INCOHERENT) {
            regime_excluded += 1;
        } else if last_event.is_some_and(|e| r.ts_ms < e + washout) {
            washout_excluded += 1;
        } else {
            let is_current = r.regime_id == current;
            if !is_current {
                old_kept += 1;
            }
            kept.push((r, is_current));
        }
    }
    j.set("regime_id_current", current);
    j.set("regime_events_in_window", events.len());
    j.set("rows_regime_excluded", regime_excluded);
    j.set("rows_regime_washout_excluded", washout_excluded);
    j.set("rows_regime_old_kept", old_kept);
    j.set("rows_regime_kept", kept.len());

    // Rows rebuilt from treatments have neither label nor baseline (spec 1): never used.
    let before = kept.len();
    kept.retain(|(r, _)| r.provenance != Provenance::ReconstructedTreatments);
    j.set("rows_reconstructed_treatments_excluded", before - kept.len());

    // ---------------------------------------------------------------- step 4: cleaning
    control.at_step(4);
    let (mut nan_inf, mut out_of_domain, mut incomplete) = (0usize, 0usize, 0usize);
    let mut domain_counts = vec![0u64; n];
    let mut clean = Vec::with_capacity(kept.len());
    for (r, is_current) in kept {
        let non_finite = r.features.iter().any(|v| !v.is_finite())
            || (r.has(presence::LABEL) && !r.label.is_finite())
            || (r.has(presence::BASELINE) && !r.baseline.is_finite());
        if non_finite {
            nan_inf += 1;
            continue;
        }
        let bad = r.features.iter().zip(registry.iter()).position(|(&v, f)| {
            let v = f64::from(v);
            v < f.min || v > f.max
        });
        if let Some(k) = bad {
            out_of_domain += 1;
            domain_counts[k] += 1;
            continue;
        }
        if !r.has(presence::REQUIRED_FEATURES) {
            incomplete += 1;
            continue;
        }
        clean.push((r, is_current));
    }
    j.set("clean_nan_inf_excluded", nan_inf);
    j.set("clean_out_of_domain_excluded", out_of_domain);
    for (f, count) in registry.iter().zip(domain_counts) {
        j.set(&format!("clean_out_of_domain__{}", f.name), count);
    }
    j.set("clean_incomplete_excluded", incomplete);
    j.set("rows_clean", clean.len());

    // ---------------------------------------------------------------- step 5: labels
    control.at_step(5);
    let outlier = f64::from(c.label_outlier_milli_units) / 1000.0;
    let (mut homogeneity, mut missing, mut shadow, mut ml_influenced, mut outliers, mut out_of_range) =
        (0usize, 0usize, 0usize, 0usize, 0usize, 0usize);
    let mut labelled: Vec<Lab> = Vec::with_capacity(clean.len());
    for (r, is_current) in clean {
        let y = f64::from(r.label);
        if r.baseline_formula_version != config.baseline_formula_version {
            homogeneity += 1;
        } else if !r.has(presence::LABEL) {
            missing += 1;
        } else if r.marked(marker::SHADOW) {
            shadow += 1;
        } else if r.marked(marker::ML_INFLUENCED) {
            ml_influenced += 1;
        } else if mode == HeadMode::Residual && y.abs() > outlier {
            outliers += 1;
        } else if mode == HeadMode::Value && y < 0.0 {
            // The shell bounds the value label to [0, maxSMB]; a negative one is a shell bug.
            out_of_range += 1;
        } else {
            labelled.push(Lab {
                ts_ms: r.ts_ms,
                features: &r.features,
                y,
                baseline: if r.has(presence::BASELINE) { Some(f64::from(r.baseline)) } else { None },
                native: r.provenance == Provenance::Native,
                current: is_current,
            });
        }
    }
    let zeros = labelled.iter().filter(|l| l.y.abs() < ZERO_LABEL_U).count();
    j.set("run_homogeneity_excluded", homogeneity);
    j.set("label_missing_excluded", missing);
    j.set("label_shadow_excluded", shadow);
    j.set("label_ml_influenced_excluded", ml_influenced);
    j.set("label_outlier_excluded", outliers);
    j.set("label_out_of_range_excluded", out_of_range);
    j.set("rows_labelled", labelled.len());
    j.set("label_zero_share", if labelled.is_empty() { None } else { Some(zeros as f64 / labelled.len() as f64) });

    // ---------------------------------------------------------------- step 3: provenance cap
    control.at_step(3);
    let native = labelled.iter().filter(|l| l.native).count();
    let reconstructed = labelled.len() - native;
    let cap = usize::from(c.reconstructed_cap_percent);
    // With no native row at all (bootstrap), the cap would remove the whole corpus: it only
    // applies once native rows exist (SPEC_NOTES.md, point 21).
    let mut capped = 0usize;
    if native > 0 && cap < 100 && reconstructed * 100 > (native + reconstructed) * cap {
        let allowed = native * cap / (100 - cap);
        capped = reconstructed - allowed;
        let mut to_drop = capped;
        // The oldest reconstructed rows go first (canonical order = oldest first).
        labelled.retain(|l| {
            if !l.native && to_drop > 0 {
                to_drop -= 1;
                false
            } else {
                true
            }
        });
    }
    j.set("rows_native_kept", native);
    j.set("rows_reconstructed_kept", reconstructed - capped);
    j.set("rows_reconstructed_capped_excluded", capped);
    j.set("rows_provenance_kept", labelled.len());

    // ---------------------------------------------------------------- spec 7 section 4.1
    // The adaptive STEPS block, on the rows left after the filters. Sleeping (0 steps with
    // stepsAvailable = 1) is a present row; only stepsAvailable = 0 is missing.
    let step_rules = steps::rules_apply(mode == HeadMode::Value, schema);
    // A row with no step source (stepsAvailable < 0.5) but a STEPS block not at its neutral
    // value is inconsistent: the shell should never write it. Its block is set to neutral
    // (a missing row, like the shell means it) and the row is counted. Done before the
    // presence count, which it does not change (presence reads stepsAvailable only).
    let inconsistent: Vec<(usize, Vec<f32>)> = if step_rules {
        labelled
            .iter()
            .enumerate()
            .filter(|(_, l)| steps::is_inconsistent_missing(l.features))
            .map(|(k, l)| (k, steps::neutralise(l.features)))
            .collect()
    } else {
        Vec::new()
    };
    j.set("steps_rows_inconsistent_neutralised", step_rules.then_some(inconsistent.len()));
    let mut labelled: Vec<Lab> = labelled;
    for (k, f) in &inconsistent {
        labelled[*k].features = f.as_slice();
    }
    let steps_block = if step_rules {
        let present = labelled.iter().filter(|l| steps::is_present(l.features)).count();
        steps::decide(present, labelled.len())
    } else {
        BlockDecision::NOT_APPLICABLE
    };
    j.set("steps_block_presence", steps_block.presence);
    j.set("steps_block_masked", steps_block.presence.map(|_| steps_block.masked));
    j.set("steps_missing_permille", steps_block.presence.map(|_| u64::from(steps_block.missing_permille)));
    // A masked block: features 21 to 27 at their neutral value on every row (train,
    // validation and held-out alike), so the model never sees a step value.
    let masked_rows: Vec<Vec<f32>> =
        if steps_block.masked { labelled.iter().map(|l| steps::neutralise(l.features)).collect() } else { Vec::new() };
    let labelled: Vec<Lab> = if steps_block.masked {
        labelled.iter().zip(masked_rows.iter()).map(|(l, f)| Lab { features: f.as_slice(), ..*l }).collect()
    } else {
        labelled
    };

    // ---------------------------------------------------------------- step 6: volume guard
    control.at_step(6);
    if labelled.len() < c.min_labelled_rows as usize {
        return Err(stop(Outcome::InsufficientData, "fewer labelled rows than the minimum"));
    }

    // ---------------------------------------------------------------- step 8: split
    control.at_step(8);
    let heldout_start = config.t_end_ms - i64::from(c.heldout_days) * MS_PER_DAY;
    let first_heldout = labelled.partition_point(|l| l.ts_ms <= heldout_start);
    let (before_heldout, heldout_all) = labelled.split_at(first_heldout);
    // Spec 7 D7-17: the promotion check is on the current regime only. A row of an older
    // regime inside the held-out days is neither held out nor trained on.
    let heldout: Vec<Lab> = heldout_all.iter().filter(|l| l.current).copied().collect();
    j.set("rows_old_regime_heldout_window_excluded", heldout_all.len() - heldout.len());
    j.set("rows_heldout_promotion", heldout.len());
    j.set("heldout_native_lines", heldout.iter().filter(|l| l.native).count());
    j.set("heldout_reconstructed_lines", heldout.iter().filter(|l| !l.native).count());
    let purge = before_heldout.len().min(usize::from(c.purge_rows));
    let rest = &before_heldout[..before_heldout.len() - purge];
    j.set("rows_purge_excluded", purge);
    // Older regimes come first in time (regime ids grow with time): the rows of older regimes
    // are a prefix of `rest`. They are only trained on; the blocks cut the current regime only.
    let first_current = rest.partition_point(|l| !l.current);
    let (old_rows, current_rows) = rest.split_at(first_current);
    let native_validation = native >= c.min_native_for_native_validation as usize;
    let block = usize::from(c.block_rows).max(1);
    let configured = usize::from(c.validation_block_modulo);
    let min_train = c.min_train_rows as usize;
    let min_val = c.min_validation_rows as usize;
    let mut chosen = split_blocks(current_rows, old_rows, block, configured, native_validation, min_train);
    if !old_rows.is_empty() && !chosen.enough(min_train, min_val) && configured > MIN_VALIDATION_BLOCK_MODULO {
        // Too few validation rows from the current regime alone: more of its blocks go to
        // validation, while the older rows keep the train set large enough.
        for modulo in (MIN_VALIDATION_BLOCK_MODULO..configured).rev() {
            let candidate = split_blocks(current_rows, old_rows, block, modulo, native_validation, min_train);
            if candidate.enough(min_train, min_val) {
                chosen = candidate;
                break;
            }
        }
    }
    let Split { train, val, blocks_total, blocks_val, val_dropped, modulo, old_train, old_capped } = chosen;
    j.set("validation_block_modulo_used", modulo);
    j.set("rows_old_regime_train", old_train);
    j.set("rows_old_regime_capped_excluded", old_capped);
    j.set("blocks_total", blocks_total);
    j.set("blocks_val", blocks_val);
    j.set("rows_train_pre_balance", train.len());
    j.set("rows_val", val.len());
    j.set("validation_native_lines", val.iter().filter(|l| l.native).count());
    j.set("validation_reconstructed_lines", val.iter().filter(|l| !l.native).count());
    j.set("validation_reconstructed_dropped", val_dropped);
    if train.len() < c.min_train_rows as usize || val.len() < c.min_validation_rows as usize || blocks_val == 0 {
        return Err(stop(Outcome::InsufficientData, "train or validation set below the minimum"));
    }

    // ---------------------------------------------------------------- step 7: balance
    // RESIDUAL only. A VALUE label is an absolute dose: dropping zeros and weighting the
    // non-zero rows would move the learned dose up, so a VALUE run keeps every row with
    // weight 1 (SPEC_NOTES.md, point 20).
    control.at_step(7);
    let balance = mode == HeadMode::Residual;
    let is_zero = |l: &Lab| l.y.abs() < ZERO_LABEL_U;
    let zero_idx: Vec<usize> = (0..train.len()).filter(|&k| is_zero(&train[k])).collect();
    let z_before = zero_idx.len();
    let nz = train.len() - z_before;
    let mut drop_mask = vec![false; train.len()];
    let mut dropped = 0usize;
    if balance && z_before * MAX_ZERO_SHARE_DEN > train.len() * MAX_ZERO_SHARE_NUM {
        // Keep at most 1.5 x NZ zeros: 60 % of the train set.
        let z_keep = nz * MAX_ZERO_SHARE_NUM / (MAX_ZERO_SHARE_DEN - MAX_ZERO_SHARE_NUM);
        dropped = z_before - z_keep.min(z_before);
        let mut order = zero_idx.clone();
        let mut rng = SplitMix64::new(seeds.balance);
        net::shuffle(&mut order, &mut rng);
        for &k in order.iter().take(dropped) {
            drop_mask[k] = true;
        }
    }
    let train: Vec<Lab> = train.iter().zip(drop_mask.iter()).filter(|(_, &d)| !d).map(|(l, _)| *l).collect();
    let z_after = z_before - dropped;
    let w_nonzero =
        if !balance || nz == 0 || z_after == 0 { 1.0 } else { (z_after as f64 / nz as f64).min(MAX_NONZERO_WEIGHT) };
    j.set("balance_zeros_before", z_before);
    j.set("balance_zeros_dropped", dropped);
    j.set("balance_zeros_after", z_after);
    j.set("balance_zero_share_after", if train.is_empty() { None } else { Some(z_after as f64 / train.len() as f64) });
    j.set("balance_weight_nonzero", w_nonzero);
    if train.is_empty() {
        return Err(stop(Outcome::InsufficientData, "empty train set after balancing"));
    }

    // ---------------------------------------------------------------- step 9: normalisation
    control.at_step(9);
    let mut mean64 = vec![0.0f64; n];
    let mut m2 = vec![0.0f64; n];
    for (count, l) in train.iter().enumerate() {
        let k = (count + 1) as f64;
        for i in 0..n {
            let x = f64::from(l.features[i]);
            let delta = x - mean64[i];
            mean64[i] += delta / k;
            m2[i] += delta * (x - mean64[i]);
        }
    }
    let mut norm32 = Vec::with_capacity(n);
    let mut degenerate = 0usize;
    for i in 0..n {
        let std = sqrt(m2[i] / train.len() as f64);
        // The guard runs after the f64 -> f32 conversion (SPEC_NOTES.md, point 14).
        let raw = (mean64[i] as f32, std as f32);
        let guarded = guard_normalization(raw.0, raw.1);
        if guarded.0.to_bits() != raw.0.to_bits() || guarded.1.to_bits() != raw.1.to_bits() {
            degenerate += 1;
        }
        norm32.push(guarded);
    }
    // Training uses exactly the constants written in the artifact.
    let norm: Vec<(f64, f64)> = norm32.iter().map(|&(m, s)| (f64::from(m), f64::from(s))).collect();
    j.set("input_mean", norm.iter().map(|p| p.0).collect::<Vec<f64>>());
    j.set("input_std", norm.iter().map(|p| p.1).collect::<Vec<f64>>());
    j.set("norm_features_degenerate", degenerate);
    let normalise_raw = |x: &[f32]| -> Vec<f64> {
        x.iter().zip(norm.iter()).map(|(&x, &(m, s))| (f64::from(x) - m) / s).collect()
    };
    let normalise = |l: &Lab| -> Vec<f64> { normalise_raw(l.features) };
    let train_z: Vec<Vec<f64>> = train.iter().map(normalise).collect();
    let val_z: Vec<Vec<f64>> = val.iter().map(normalise).collect();
    let train_y: Vec<f64> = train.iter().map(|l| l.y).collect();
    let train_w: Vec<f64> = train.iter().map(|l| if is_zero(l) { 1.0 } else { w_nonzero }).collect();

    // ---------------------------------------------------------------- step 10: training
    control.at_step(10);
    j.set("layers", Json::Arr(vec![Json::from(n), Json::from(net::HIDDEN_1), Json::from(net::HIDDEN_2), Json::from(1u64)]));
    j.set("param_count", net::param_count(n));
    let train_mean = train_y.iter().sum::<f64>() / train_y.len() as f64;
    let const_val_loss = val.iter().map(|l| hybrid_loss(train_mean, l.y)).sum::<f64>() / val.len() as f64;
    j.set("const_val_loss", const_val_loss);
    let mut rng = SplitMix64::new(seeds.trainer);
    let mut model = Net::init(n, &mut rng, train_mean);
    let mut opt = AdamW::new(n);
    let mut best: Option<(u32, f64, f64, Net, f64)> = None;
    let mut since_best = 0u32;
    let mut epochs_run = 0u32;
    let mut stopped_early = false;
    let mut order: Vec<usize> = (0..train.len()).collect();
    // Spec 7 section 7.1: the step penalty, only when the STEPS block is kept.
    let penalise = steps_block.monotonic_rules_apply();
    let mut penalty_epoch = 0.0f64;
    // The same probes as the gate, on the validation rows (raw units, then normalised). The
    // epoch kept is the one with the lowest `val loss + lambda x val step penalty`, so early
    // stopping does not keep an epoch that the gate would refuse when a close one is fine.
    let val_probes: Vec<(usize, Vec<f64>)> = if penalise {
        let mut out = Vec::new();
        for (k, l) in val.iter().enumerate() {
            if !steps::is_present(l.features) {
                continue;
            }
            for x in steps::gate_probes(l.features) {
                out.push((k, normalise_raw(&x)));
            }
        }
        out
    } else {
        Vec::new()
    };
    let mut best_val_penalty = 0.0f64;
    for epoch in 0..hp::MAX_EPOCHS {
        if control.cancelled() {
            j.set("epochs_run", epochs_run);
            return Err(stop(Outcome::BudgetAborted, "cancelled by the shell"));
        }
        net::shuffle(&mut order, &mut rng);
        let lr = net::learning_rate(epoch);
        let (mut loss_sum, mut weight_sum) = (0.0, 0.0);
        penalty_epoch = 0.0;
        for batch in order.chunks(hp::BATCH_SIZE) {
            let inputs: Vec<&[f64]> = batch.iter().map(|&k| train_z[k].as_slice()).collect();
            let labels: Vec<f64> = batch.iter().map(|&k| train_y[k]).collect();
            let weights: Vec<f64> = batch.iter().map(|&k| train_w[k]).collect();
            // Steps raised in raw units, then normalised with the run's normaliser.
            let mut raised: Vec<(usize, Vec<f64>)> = Vec::new();
            if penalise {
                for (pos, &k) in batch.iter().enumerate() {
                    if steps::is_present(train[k].features) {
                        for x in steps::gate_probes(train[k].features) {
                            raised.push((pos, normalise_raw(&x)));
                        }
                    }
                }
            }
            let probes: Vec<net::Probe> = raised.iter().map(|(pos, z)| net::Probe { base: *pos, raised: z }).collect();
            let (l, w, pen) = net::train_batch_penalised(
                &mut model,
                &mut opt,
                &inputs,
                &labels,
                &weights,
                &probes,
                steps::PENALTY_LAMBDA,
                steps::PENALTY_MARGIN_U,
                lr,
                &mut rng,
            );
            loss_sum += l;
            weight_sum += w;
            penalty_epoch += pen;
        }
        let train_loss = loss_sum / weight_sum;
        let val_out: Vec<f64> = val_z.iter().map(|z| model.forward(z)).collect();
        let val_loss = val_out.iter().zip(val.iter()).map(|(&y, l)| hybrid_loss(y, l.y)).sum::<f64>() / val.len() as f64;
        let val_penalty = val_probes
            .iter()
            .map(|(k, z)| (model.forward(z) - val_out[*k] + steps::PENALTY_MARGIN_U).max(0.0))
            .sum::<f64>()
            / val.len() as f64;
        // With no probe (RESIDUAL, masked block) the score is the validation loss, as before.
        let score = if penalise { val_loss + steps::PENALTY_LAMBDA * val_penalty } else { val_loss };
        epochs_run = epoch + 1;
        control.epochs_done.store(epochs_run, Ordering::Relaxed);
        if !train_loss.is_finite() || !val_loss.is_finite() || !model.all_finite() {
            j.set("epochs_run", epochs_run);
            return Err(stop(Outcome::NanTraining, "non-finite loss or weight"));
        }
        if !score.is_finite() {
            j.set("epochs_run", epochs_run);
            return Err(stop(Outcome::NanTraining, "non-finite validation score"));
        }
        if best.as_ref().is_none_or(|b| score < b.4) {
            best = Some((epochs_run, val_loss, train_loss, model.clone(), score));
            best_val_penalty = val_penalty;
            control.epochs_best.store(epochs_run, Ordering::Relaxed);
            since_best = 0;
        } else {
            since_best += 1;
            if since_best >= hp::PATIENCE {
                stopped_early = true;
                break;
            }
        }
    }
    j.set("epochs_run", epochs_run);
    j.set("stopped_early", stopped_early);
    if penalise {
        j.set("steps_penalty_last_epoch", penalty_epoch / train.len() as f64);
        j.set("val_steps_penalty_best", best_val_penalty);
    }
    let Some((epochs_best, val_loss_best, train_loss_best, model, _)) = best else {
        return Err(stop(Outcome::NonConvergence, "no epoch was measured"));
    };
    j.set("epochs_best", epochs_best);
    j.set("val_loss_best", val_loss_best);
    j.set("train_loss_best", train_loss_best);
    if val_loss_best >= const_val_loss {
        return Err(stop(Outcome::NonConvergence, "validation loss never below the constant predictor"));
    }

    // ---------------------------------------------------------------- step 12: metrics, artifact
    control.at_step(12);
    let predictions: Vec<f64> = val_z.iter().map(|z| model.forward(z)).collect();
    let count = val.len() as f64;
    let mae = predictions.iter().zip(val.iter()).map(|(p, l)| (p - l.y).abs()).sum::<f64>() / count;
    let rmse = sqrt(predictions.iter().zip(val.iter()).map(|(p, l)| (p - l.y) * (p - l.y)).sum::<f64>() / count);
    let rmse_const = sqrt(val.iter().map(|l| (train_mean - l.y) * (train_mean - l.y)).sum::<f64>() / count);
    j.set("val_mae_U", mae);
    j.set("val_rmse_U", rmse);
    j.set("val_rmse_ratio_vs_mean", if rmse_const > 0.0 { Some(rmse / rmse_const) } else { None });
    j.set("val_spread_heldout", inter_decile_spread(&predictions));
    if mode == HeadMode::Value {
        let with_baseline: Vec<(f64, f64)> = val.iter().filter_map(|l| l.baseline.map(|b| (b, l.y))).collect();
        j.set("val_host_baseline_rows", with_baseline.len());
        if !with_baseline.is_empty() {
            let e = with_baseline.iter().map(|(b, y)| (b - y).abs()).sum::<f64>() / with_baseline.len() as f64;
            j.set("val_mae_host_baseline_U", e);
        }
    }

    let artifact = build_artifact(&model, &norm32, schema, mode, config, corpus_hash, id, seeds, corpus.host_id, &steps_block);
    // The writer does not validate: read the bytes back before they leave (SPEC_NOTES.md, 14).
    let teacher = match validate_teacher(&artifact, corpus.host().as_bytes(), mode) {
        Ok(t) => t,
        Err(_) => return Err(stop(Outcome::InternalError, "the written model is rejected by the reader")),
    };
    if teacher.schema() != schema || read_teacher(&artifact, mode).is_err() {
        return Err(stop(Outcome::InternalError, "the written model does not read back the same"));
    }
    let mut max_diff = 0.0f64;
    for (l, p) in val.iter().zip(predictions.iter()) {
        let y32 = teacher
            .predict(mode, l.features)
            .map_err(|_| stop(Outcome::InternalError, "the f32 forward failed on a validation row"))?;
        max_diff = max_diff.max((f64::from(y32) - p).abs());
    }
    j.set("inference_f32_max_abs_diff_U", max_diff);
    j.set("f32_check_failed", max_diff > F32_CHECK_MAX_U);

    // ---------------------------------------------------------------- spec 7 section 7.1
    // Mandatory gate: more steps never give more dose. It runs on the written artifact (the
    // f32 forward that the phone runs), on validation and held-out rows. The steps are raised
    // in raw units; the artifact normalises them with the constants of this run.
    if steps_block.presence.is_none() {
        j.set("monotonic_steps_gate", "NOT_APPLICABLE");
    } else if steps_block.masked {
        j.set("monotonic_steps_gate", "SKIPPED_BLOCK_MASKED");
    } else {
        let rows = val.iter().chain(heldout.iter()).map(|l| l.features);
        // A non-finite output counts as a violation inside `gate_artifact` (the run then ends
        // with MONOTONIC_STEPS_VIOLATION). Only another kernel error (a bug) is internal.
        let report: GateReport = steps::gate_artifact(&teacher, mode, rows)
            .map_err(|_| stop(Outcome::InternalError, "the f32 forward failed in the monotonic steps gate"))?;
        j.set("monotonic_steps_rows_checked", report.rows_checked);
        j.set("monotonic_steps_probes", report.probes);
        j.set("monotonic_steps_violations", report.violations);
        j.set("monotonic_steps_worst_rise_U", report.worst_rise_u);
        if !report.passed() {
            j.set("monotonic_steps_gate", "FAILED");
            let detail = if report.rows_checked == 0 {
                "no validation or held-out row with steps to check"
            } else {
                "more steps raised the dose by more than 0.01 U"
            };
            return Err(stop(Outcome::MonotonicStepsViolation, detail));
        }
        j.set("monotonic_steps_gate", "PASSED");
    }
    Ok(artifact)
}

/// P90 - P10 of the predictions, with the quantile `sorted[floor(q (n - 1))]`.
/// One way to cut the rows before the held-out days (spec 2 step 8, spec 7 D7-17).
struct Split<'a> {
    train: Vec<Lab<'a>>,
    val: Vec<Lab<'a>>,
    blocks_total: usize,
    blocks_val: usize,
    val_dropped: usize,
    modulo: usize,
    old_train: usize,
    old_capped: usize,
}

impl Split<'_> {
    fn enough(&self, min_train: usize, min_val: usize) -> bool {
        self.train.len() >= min_train && self.val.len() >= min_val && self.blocks_val > 0
    }
}

/// Cuts [current] in blocks: every [modulo]th block is validation (live rows only when
/// [native_validation]), the others are train. The rows of older regimes ([old], oldest first)
/// are added to train in front, at most [OLD_REGIME_CAP_PERCENT] of the train set: the oldest go
/// first. With no older row this is exactly the split of spec 2 step 8.
fn split_blocks<'a>(current: &[Lab<'a>], old: &[Lab<'a>], block: usize, modulo: usize, native_validation: bool, min_train: usize) -> Split<'a> {
    let (mut current_train, mut val): (Vec<Lab>, Vec<Lab>) = (Vec::new(), Vec::new());
    let (mut blocks_total, mut blocks_val, mut val_dropped) = (0usize, 0usize, 0usize);
    let take = |chunk: &[Lab<'a>],
                    k: usize,
                    train: &mut Vec<Lab<'a>>,
                    val: &mut Vec<Lab<'a>>,
                    blocks_total: &mut usize,
                    blocks_val: &mut usize,
                    val_dropped: &mut usize| {
        *blocks_total += 1;
        if modulo > 0 && k % modulo == modulo - 1 {
            *blocks_val += 1;
            for l in chunk {
                if native_validation && !l.native {
                    *val_dropped += 1;
                } else {
                    val.push(*l);
                }
            }
        } else {
            train.extend_from_slice(chunk);
        }
    };
    // The older rows are blocked the same way, so a validation row of an older regime is still
    // separated from the train rows around it by a whole block. See OLD_REGIME_VALIDATION.
    let mut old_train_pool: Vec<Lab> = Vec::new();
    if OLD_REGIME_VALIDATION {
        for (k, chunk) in old.chunks(block).enumerate() {
            take(chunk, k, &mut old_train_pool, &mut val, &mut blocks_total, &mut blocks_val, &mut val_dropped);
        }
    } else {
        old_train_pool.extend_from_slice(old);
    }
    for (k, chunk) in current.chunks(block).enumerate() {
        take(chunk, k, &mut current_train, &mut val, &mut blocks_total, &mut blocks_val, &mut val_dropped);
    }
    // old / (old + current_train) <= cap  <=>  old <= current_train * cap / (100 - cap).
    //
    // With a floor at `min_train_rows`: the share rule is a MIXING rule, written for when both sides
    // exist. Right after a profile change the current regime has no train row at all before the
    // held-out cut, the share collapses to zero, and the rule stops being a cap and becomes a ban on
    // training. The floor lets the older coherent rows carry the bare minimum on their own, and
    // nothing more: above `min_train_rows` of current train rows the two are identical and the 50 %
    // share is back in charge.
    //
    // This does allow a model trained, and on such a tick validated, entirely on an older regime.
    // The promotion check does not move: the held-out days stay the current regime only, so the
    // model still has to prove itself on the regime it will run in before it is promoted.
    let share = current_train.len() * OLD_REGIME_CAP_PERCENT / (100 - OLD_REGIME_CAP_PERCENT);
    let allowed = share.max(min_train);
    let old_train = old_train_pool.len().min(allowed);
    let old_capped = old_train_pool.len() - old_train;
    let mut train = Vec::with_capacity(old_train + current_train.len());
    train.extend_from_slice(&old_train_pool[old_capped..]);
    train.extend(current_train);
    Split { train, val, blocks_total, blocks_val, val_dropped, modulo, old_train, old_capped }
}

fn inter_decile_spread(predictions: &[f64]) -> Option<f64> {
    if predictions.is_empty() {
        return None;
    }
    let mut sorted = predictions.to_vec();
    sorted.sort_by(f64::total_cmp);
    let at = |q: f64| sorted[((q * (sorted.len() - 1) as f64) as usize).min(sorted.len() - 1)];
    Some(at(1.0 - SPREAD_FRACTION) - at(SPREAD_FRACTION))
}

#[allow(clippy::too_many_arguments)]
fn build_artifact(
    model: &Net,
    norm32: &[(f32, f32)],
    schema: KnownSchema,
    mode: HeadMode,
    config: &RunConfig,
    corpus_hash: &[u8; 32],
    id: &[u8; 16],
    seeds: &Seeds,
    host_id: [u8; format::HOST_ID_LEN],
    block: &BlockDecision,
) -> Vec<u8> {
    let n = schema.features().len();
    let p = &model.params;
    let dims = [(n, net::HIDDEN_1, format::ACTIVATION_PRELU), (net::HIDDEN_1, net::HIDDEN_2, format::ACTIVATION_PRELU), (net::HIDDEN_2, 1, format::ACTIVATION_LINEAR)];
    let mut offset = 0usize;
    let mut layers = Vec::with_capacity(3);
    for (in_dim, out_dim, activation) in dims {
        let weights: Vec<f32> = p[offset..offset + in_dim * out_dim].iter().map(|&v| v as f32).collect();
        offset += in_dim * out_dim;
        let bias: Vec<f32> = p[offset..offset + out_dim].iter().map(|&v| v as f32).collect();
        offset += out_dim;
        let alphas = if activation == format::ACTIVATION_PRELU { vec![net::LEAKY_ALPHA as f32] } else { Vec::new() };
        layers.push(LayerOut { in_dim: in_dim as u16, out_dim: out_dim as u16, activation, weights, bias, alphas });
    }
    let mut artifact_id = [0u8; 8];
    artifact_id.copy_from_slice(&id[..8]);
    let c = &config.constants;
    TeacherOut {
        header: HeaderOut::teacher_v1(config.teacher_model_version, u64::from_le_bytes(artifact_id)),
        features: registry_features(n),
        schema_payload_version: aimi_ml_core::schema::FEATURE_SCHEMA_VERSION,
        layers,
        normalization: norm32.to_vec(),
        meta: TrainingMetaOut {
            dataset_fingerprint: *corpus_hash,
            train_window_start_ms: config.t_end_ms - i64::from(c.window_days) * MS_PER_DAY,
            train_window_end_ms: config.t_end_ms,
            training_journal_id: *id,
            // Distillation gates belong to a student (spec 3 B.6); a teacher writes 0.
            gate_p99_error: 0.0,
            gate_max_error: 0.0,
            gate_passed: 0,
            training_seed: seeds.trainer,
            rust_engine_version: ENGINE_VERSION_PACKED,
            rust_engine_build: 0,
            created_at_ms: config.created_at_ms,
            host_id,
            head_mode: mode.code(),
            // Spec 7 section 4.1. Both 0 when the rule does not apply (RESIDUAL head or a
            // schema without steps): the same bytes as before.
            block_mask: block.mask_byte(),
            steps_missing_permille: block.missing_permille,
            teacher_model_version_override: None,
        },
        extra_sections: Vec::new(),
    }
    .encode()
}
