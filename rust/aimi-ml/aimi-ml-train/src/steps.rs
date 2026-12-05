// Plugin ML AIMI - MTRDIAB
//! The two step rules of spec 7 for a VALUE head trained on `aimi-uam-v1`:
//!
//! - section 4.1, the adaptive STEPS block: when fewer than 30 % of the rows have a step
//!   source, the block (features 21 to 27) is masked, that is set to its neutral value on
//!   every row;
//! - section 7.1, "more steps, never more dose": a training penalty and a mandatory gate.
//!
//! **Sleeping is not missing data.** A night row has 0 measured steps and
//! `stepsAvailable = 1`: it is a normal, present row. "Missing" means `stepsAvailable = 0`,
//! no step source at all (spec 7 D7-11).
//!
//! Steps are always raised in RAW units (steps), bounded by the domain of each window, and
//! only then normalised with the run's normaliser. They are never raised in normalised space.

use aimi_ml_core::format::{block_mask, HeadMode};
use aimi_ml_core::schema::{KnownSchema, AIMI_UAM_SCHEMA_V1, AIMI_UAM_STEPS_BLOCK};
use aimi_ml_core::{KernelError, TeacherModel};

/// Index (0-based position) of the first step window, `steps5m` (feature id 21).
pub const FIRST_WINDOW: usize = 20;
/// The six step windows: `steps5m`, `steps10m`, `steps15m`, `steps30m`, `steps60m`,
/// `steps180m` (feature ids 21 to 26).
pub const WINDOW_COUNT: usize = 6;
/// Length of each window, minutes, in the same order.
pub const WINDOW_MINUTES: [f64; WINDOW_COUNT] = [5.0, 10.0, 15.0, 30.0, 60.0, 180.0];
/// Index of `stepsAvailable` (feature id 27).
pub const AVAILABLE: usize = 26;
/// The STEPS block of spec 7 section 4.1: features 21 to 27, positions 20 to 26.
pub const BLOCK: core::ops::RangeInclusive<usize> = AIMI_UAM_STEPS_BLOCK;

/// Spec 7 section 4.1: the block is masked when the presence is below 30 %. Kept as a
/// fraction of two integers so that the test "below 30 %" is exact.
pub const PRESENCE_MIN_NUM: usize = 3;
pub const PRESENCE_MIN_DEN: usize = 10;

/// Spec 7 section 7.1: largest rise of the dose tolerated by the gate, in U.
pub const GATE_MAX_RISE_U: f64 = 0.01;

/// The raises tried by the gate, in steps per minute: every window gets
/// `cadence x window minutes` more steps, bounded by its domain maximum. The four values go
/// from a slow stroll to a fast walk (about 100 steps per minute is a normal walk). The
/// largest one stays inside every domain even from 0 steps: 200 x 5 = 1 000 <= 2 000,
/// 200 x 180 = 36 000 <= 40 000.
pub const GATE_CADENCES_PER_MIN: [f64; 4] = [10.0, 50.0, 100.0, 200.0];

/// Weight `lambda` of the training penalty `lambda x max(0, f(x') - f(x) + margin)`, per row
/// with `stepsAvailable = 1` and per probe (the 28 probes of the gate, [gate_probes]). The
/// penalty is divided by the batch weight like the hybrid loss `0.3 |e| + 0.7 e^2` (U), so
/// one probe that rises by 0.01 U costs `20 x 0.0175 = 0.35`, more than an error of 1 U on the
/// MAE part: a rise is pushed down much harder than the fit is pulled.
///
/// Measured on the synthetic corpora, 22 runs (11 seeds, smooth and mostly-zero labels).
/// Steps carry no signal there, so any rise is learned noise, the hardest case for the gate:
///
/// | lambda | margin U | probes per row | runs refused by the gate |
/// |---|---|---|---|
/// | 5 | 0 | 2 or 7 | 2 of 2 |
/// | 20 | 0.005 | 28 | 1 of 22 |
/// | 50 | 0.005 | 28 | 1 of 22 |
/// | **20** | **0.0075** | **28** | **0 of 22** |
///
/// The chosen line costs some fit on these corpora: the sum of the validation MAE of the 22
/// runs went from 2.00 U to 2.28 U against margin 0.005 (about +0.013 U per run).
pub const PENALTY_LAMBDA: f64 = 20.0;

/// Margin of the penalty, in U: the training aims at "more steps, at least 0.0075 U less",
/// so that a model fit to the train rows still passes the 0.01 U gate on rows it has not
/// seen. It can only push the dose down when steps go up (the safe side), never up.
pub const PENALTY_MARGIN_U: f64 = 0.0075;

/// True when the row has a step source (`stepsAvailable = 1`), including a night with 0
/// steps. The corpus writes 0 or 1; anything from 0.5 up counts as present.
pub fn is_present(features: &[f32]) -> bool {
    features.get(AVAILABLE).is_some_and(|&v| v >= 0.5)
}

/// What the run decided for the STEPS block.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct BlockDecision {
    /// Share of rows with `stepsAvailable = 1` (0 to 1), or `None` when the rule does not
    /// apply (RESIDUAL head, or a schema without steps).
    pub presence: Option<f64>,
    pub masked: bool,
    /// `floor(1000 x missing rows / rows)` when the block is kept, 0 otherwise. Rounded down,
    /// so that the shell rule "below 50 per mille" means exactly "below 5 %" (49.5 per mille
    /// gives 49, and 49 is below 50 like 4.95 % is below 5 %).
    pub missing_permille: u16,
}

impl BlockDecision {
    /// The rule does not apply: nothing masked, missing rate 0 (behaviour before spec 7 4.1).
    pub const NOT_APPLICABLE: BlockDecision = BlockDecision { presence: None, masked: false, missing_permille: 0 };

    /// True when the STEPS block is kept and the monotonic rules of section 7.1 apply.
    pub fn monotonic_rules_apply(&self) -> bool {
        self.presence.is_some() && !self.masked
    }

    /// The block mask byte of TRAINING_META: `STEPS_BLOCK_MASKED` or `STEPS_BLOCK_KEPT_GATED`
    /// when the rule applies, 0 when it does not. "Kept" is written before the gate runs; the
    /// file is only given back when the gate passed, so a kept file always went through it.
    pub fn mask_byte(&self) -> u8 {
        match (self.presence, self.masked) {
            (None, _) => 0,
            (Some(_), true) => block_mask::STEPS_BLOCK_MASKED,
            (Some(_), false) => block_mask::STEPS_BLOCK_KEPT_GATED,
        }
    }
}

/// Spec 7 section 4.1 on the rows left after the filters. `present` rows out of `total`.
pub fn decide(present: usize, total: usize) -> BlockDecision {
    if total == 0 {
        // No row: the run stops later for lack of data. Mask, the safer reading.
        return BlockDecision { presence: Some(0.0), masked: true, missing_permille: 0 };
    }
    let presence = present as f64 / total as f64;
    if present * PRESENCE_MIN_DEN < total * PRESENCE_MIN_NUM {
        return BlockDecision { presence: Some(presence), masked: true, missing_permille: 0 };
    }
    // floor(1000 * missing / total), in integers.
    let missing = total - present;
    let permille = missing * 1000 / total;
    BlockDecision { presence: Some(presence), masked: false, missing_permille: permille.min(1000) as u16 }
}

/// True when the step rules apply to a run: VALUE head with the `aimi-uam-v1` schema.
pub fn rules_apply(value_head: bool, schema: KnownSchema) -> bool {
    value_head && schema == KnownSchema::AimiUamV1
}

/// The row with the STEPS block at its neutral value (`stepsAvailable = 0`).
pub fn neutralise(features: &[f32]) -> Vec<f32> {
    let mut out = features.to_vec();
    for i in BLOCK {
        if let (Some(v), Some(f)) = (out.get_mut(i), AIMI_UAM_SCHEMA_V1.get(i)) {
            *v = f.neutral;
        }
    }
    out
}

/// True when the row has no step source (`stepsAvailable < 0.5`) but its STEPS block is not
/// exactly at its neutral value: a step window other than 0, or `stepsAvailable` not exactly
/// 0. The corpus should never hold such a row; the training then neutralises the block
/// ([neutralise]) and counts it (journal `steps_rows_inconsistent_neutralised`).
pub fn is_inconsistent_missing(features: &[f32]) -> bool {
    !is_present(features)
        && BLOCK.into_iter().any(|i| match (features.get(i), AIMI_UAM_SCHEMA_V1.get(i)) {
            (Some(&v), Some(f)) => v != f.neutral,
            _ => false,
        })
}

/// The row with more steps, in raw units: window `w` gets `cadence x minutes(w)` more steps,
/// bounded by its domain maximum. `only = Some(w)` raises that window alone, `None` raises
/// the six windows together. `stepsAvailable` and every other feature are unchanged.
pub fn raise(features: &[f32], cadence_per_min: f64, only: Option<usize>) -> Vec<f32> {
    let mut out = features.to_vec();
    for w in 0..WINDOW_COUNT {
        if only.is_some_and(|o| o != w) {
            continue;
        }
        let i = FIRST_WINDOW + w;
        let (Some(v), Some(f)) = (out.get_mut(i), AIMI_UAM_SCHEMA_V1.get(i)) else { continue };
        let raised = (f64::from(*v) + cadence_per_min * WINDOW_MINUTES[w]).min(f.max);
        // Never lower a value, even one above the domain (it would have been excluded).
        *v = (raised as f32).max(*v);
    }
    out
}

/// Every probe of the gate for one row, in a fixed order: for each cadence of
/// [GATE_CADENCES_PER_MIN], the six windows together, then each window alone (28 probes).
/// The training penalty uses exactly the same probes (no random draw, so the trainer stream
/// is not touched).
pub fn gate_probes(features: &[f32]) -> Vec<Vec<f32>> {
    let mut out = Vec::with_capacity(GATE_CADENCES_PER_MIN.len() * (WINDOW_COUNT + 1));
    for &cadence in &GATE_CADENCES_PER_MIN {
        out.push(raise(features, cadence, None));
        for w in 0..WINDOW_COUNT {
            out.push(raise(features, cadence, Some(w)));
        }
    }
    out
}

/// What the gate measured.
#[derive(Debug, Clone, Copy, PartialEq, Default)]
pub struct GateReport {
    /// Rows with `stepsAvailable = 1` that were checked.
    pub rows_checked: usize,
    /// Model calls with raised steps.
    pub probes: usize,
    /// Largest `f(x') - f(x)`, in U (0 or less when the dose never rose).
    pub worst_rise_u: f64,
    /// Probes where the dose rose by more than [GATE_MAX_RISE_U].
    pub violations: usize,
}

impl GateReport {
    /// No violation, and at least one row was checked. A gate that checked nothing (no
    /// validation or held-out row with steps although the block is kept) proves nothing, so
    /// it does not pass: the model is refused rather than run on steps it was never tested on.
    pub fn passed(&self) -> bool {
        self.violations == 0 && self.rows_checked > 0
    }
}

/// The gate of spec 7 section 7.1 on `rows` (validation and held-out). For every row with
/// `stepsAvailable = 1`: for each cadence of [GATE_CADENCES_PER_MIN], the six windows raised
/// together, then each window alone. `predict` gives the dose in U from raw features (the run
/// normalises them itself). A failed call is a failure of the gate (`Err`).
pub fn gate<'a, E>(
    rows: impl Iterator<Item = &'a [f32]>,
    mut predict: impl FnMut(&[f32]) -> Result<f64, E>,
) -> Result<GateReport, E> {
    let mut report = GateReport { worst_rise_u: f64::NEG_INFINITY, ..GateReport::default() };
    for x in rows {
        if !is_present(x) {
            continue;
        }
        report.rows_checked += 1;
        let base = predict(x)?;
        for probe in gate_probes(x) {
            let rise = predict(&probe)? - base;
            report.probes += 1;
            // A NaN rise is a violation: never accept a model on an unknown answer.
            if rise.is_nan() || rise > GATE_MAX_RISE_U {
                report.violations += 1;
            }
            if rise.is_nan() || rise > report.worst_rise_u {
                report.worst_rise_u = if rise.is_nan() { f64::INFINITY } else { rise };
            }
        }
    }
    if report.probes == 0 {
        report.worst_rise_u = 0.0;
    }
    Ok(report)
}

/// The gate of spec 7 section 7.1 run on a written artifact, with its f32 forward.
///
/// A non-finite output (`KernelError::OutputNonFinite`) is not an error of the run: it is an
/// unknown answer of the model, so it counts as a violation (the rise is NaN), and the run
/// ends with `MONOTONIC_STEPS_VIOLATION`. Any other kernel error (bad input length, broken
/// artifact) is returned as it is: that is a bug, not a property of the model.
pub fn gate_artifact<'a>(
    teacher: &TeacherModel<'_>,
    mode: HeadMode,
    rows: impl Iterator<Item = &'a [f32]>,
) -> Result<GateReport, KernelError> {
    gate(rows, |x| match teacher.predict(mode, x) {
        Ok(y) => Ok(f64::from(y)),
        Err(KernelError::OutputNonFinite) => Ok(f64::NAN),
        Err(e) => Err(e),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn row(steps: [f32; 6], available: f32) -> Vec<f32> {
        let mut x: Vec<f32> = AIMI_UAM_SCHEMA_V1.iter().map(|f| f.neutral).collect();
        x[FIRST_WINDOW..FIRST_WINDOW + 6].copy_from_slice(&steps);
        x[AVAILABLE] = available;
        x
    }

    #[test]
    fn block_is_the_spec_7_features() {
        let names: Vec<&str> = BLOCK.map(|i| AIMI_UAM_SCHEMA_V1[i].name).collect();
        assert_eq!(names, ["steps5m", "steps10m", "steps15m", "steps30m", "steps60m", "steps180m", "stepsAvailable"]);
        for w in 0..WINDOW_COUNT {
            let f = AIMI_UAM_SCHEMA_V1[FIRST_WINDOW + w];
            // The largest gate raise stays inside the domain even from 0 steps.
            assert!(GATE_CADENCES_PER_MIN[3] * WINDOW_MINUTES[w] <= f.max, "{}", f.name);
        }
    }

    #[test]
    fn presence_just_below_30_percent_masks_and_at_30_keeps() {
        let below = decide(299, 1000);
        assert!(below.masked);
        assert_eq!(below.missing_permille, 0);
        assert_eq!(below.mask_byte(), block_mask::STEPS_BLOCK_MASKED);
        assert!(!below.monotonic_rules_apply());
        let at = decide(300, 1000);
        assert!(!at.masked);
        assert_eq!(at.missing_permille, 700);
        assert_eq!(at.mask_byte(), block_mask::STEPS_BLOCK_KEPT_GATED);
        assert_eq!(BlockDecision::NOT_APPLICABLE.mask_byte(), 0);
        assert!(at.monotonic_rules_apply());
        // Exact integer test: 3 of 10 is 30 %, kept; 2 999 of 10 000 is below.
        assert!(!decide(3, 10).masked);
        assert!(decide(2_999, 10_000).masked);
        // Rounded down, so that "below 50 per mille" is exactly "below 5 %".
        assert_eq!(decide(9_995, 10_000).missing_permille, 0); // 0.5 per mille -> 0
        assert_eq!(decide(9_990, 10_000).missing_permille, 1); // 1.0 per mille -> 1
        assert_eq!(decide(1_901, 2_000).missing_permille, 49); // 99 of 2 000 = 4.95 % -> 49
        assert_eq!(decide(1_900, 2_000).missing_permille, 50); // 100 of 2 000 = 5 % -> 50
        assert_eq!(decide(1_999, 3_000).missing_permille, 333); // 33.37 % -> 333
        assert_eq!(decide(1000, 1000).missing_permille, 0);
        assert!(decide(0, 0).masked);
    }

    #[test]
    fn a_night_with_zero_steps_is_present() {
        // Sleeping: a source answers and counts 0 steps.
        assert!(is_present(&row([0.0; 6], 1.0)));
        // No source at all.
        assert!(!is_present(&row([0.0; 6], 0.0)));
    }

    #[test]
    fn inconsistent_missing_rows_are_found() {
        // Missing source but a step value: inconsistent.
        assert!(is_inconsistent_missing(&row([0.0, 0.0, 0.0, 0.0, 120.0, 0.0], 0.0)));
        // Missing source with a value of stepsAvailable that is not exactly 0.
        assert!(is_inconsistent_missing(&row([0.0; 6], 0.3)));
        // Clean missing row, present rows (with or without steps): consistent.
        assert!(!is_inconsistent_missing(&row([0.0; 6], 0.0)));
        assert!(!is_inconsistent_missing(&row([10.0; 6], 1.0)));
        assert!(!is_inconsistent_missing(&row([0.0; 6], 1.0)));
        let fixed = neutralise(&row([5.0; 6], 0.2));
        assert!(!is_inconsistent_missing(&fixed));
        assert!(!is_present(&fixed));
    }

    #[test]
    fn neutralise_sets_the_block_to_neutral_only() {
        let mut x = row([100.0, 200.0, 300.0, 600.0, 1200.0, 3000.0], 1.0);
        x[0] = 180.0;
        x[27] = 15.0;
        let n = neutralise(&x);
        assert_eq!(&n[FIRST_WINDOW..=AVAILABLE], &[0.0; 7]);
        assert_eq!(n[0], 180.0);
        assert_eq!(n[27], 15.0);
    }

    #[test]
    fn raise_works_in_raw_units_and_stays_in_the_domain() {
        let x = row([0.0, 0.0, 0.0, 0.0, 0.0, 0.0], 1.0);
        let all = raise(&x, 100.0, None);
        assert_eq!(&all[FIRST_WINDOW..FIRST_WINDOW + 6], &[500.0, 1000.0, 1500.0, 3000.0, 6000.0, 18000.0]);
        assert_eq!(all[AVAILABLE], 1.0);
        let one = raise(&x, 100.0, Some(2));
        assert_eq!(&one[FIRST_WINDOW..FIRST_WINDOW + 6], &[0.0, 0.0, 1500.0, 0.0, 0.0, 0.0]);
        let near_max = row([1900.0, 3900.0, 5900.0, 11900.0, 19900.0, 39900.0], 1.0);
        let capped = raise(&near_max, 200.0, None);
        assert_eq!(&capped[FIRST_WINDOW..FIRST_WINDOW + 6], &[2000.0, 4000.0, 6000.0, 12000.0, 20000.0, 40000.0]);
    }

    #[test]
    fn gate_checks_present_rows_only_and_finds_the_worst_rise() {
        let rows = [row([0.0; 6], 1.0), row([0.0; 6], 0.0)];
        // A dose that rises with steps60m: 0.001 U per 100 steps.
        let rising = |x: &[f32]| -> Result<f64, ()> { Ok(f64::from(x[FIRST_WINDOW + 4]) * 1e-5) };
        let r = gate(rows.iter().map(|r| r.as_slice()), rising).unwrap();
        assert_eq!(r.rows_checked, 1);
        assert_eq!(r.probes, 4 * 7);
        assert!(!r.passed());
        assert!((r.worst_rise_u - 0.12).abs() < 1e-9, "{}", r.worst_rise_u); // 200 x 60 steps
        // A dose that falls with steps passes.
        let falling = |x: &[f32]| -> Result<f64, ()> { Ok(1.0 - f64::from(x[FIRST_WINDOW + 5]) * 1e-5) };
        let r = gate(rows.iter().map(|r| r.as_slice()), falling).unwrap();
        assert!(r.passed());
        assert!(r.worst_rise_u <= 0.0);
        // A gate that checked no row does not pass.
        let none = gate(core::iter::empty::<&[f32]>(), falling).unwrap();
        assert_eq!((none.rows_checked, none.probes, none.worst_rise_u), (0, 0, 0.0));
        assert!(!none.passed());
        let only_missing = [row([0.0; 6], 0.0)];
        assert!(!gate(only_missing.iter().map(|r| r.as_slice()), falling).unwrap().passed());
        // A NaN answer is a violation.
        let nan = |x: &[f32]| -> Result<f64, ()> { Ok(if x[FIRST_WINDOW] > 0.0 { f64::NAN } else { 0.0 }) };
        assert!(!gate(rows.iter().map(|r| r.as_slice()), nan).unwrap().passed());
    }
}
