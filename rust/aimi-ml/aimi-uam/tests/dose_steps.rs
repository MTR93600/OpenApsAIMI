// AIMI dose core - MTRDIAB
//! The steps between the inputs of the UAM model and the dose, against the file that the Kotlin
//! code writes (`UamDoseStepsVectorsTest` in `plugins/aps`). Both languages must give the same
//! words, also for inputs that are huge, infinite or not a number.
//!
//! The model has no upper limit, so a huge finite input gives a raw output of thousands of units.
//! A raw output above 30 U is not believed: the dose is 0, as for a raw output that is not finite.
//! This bound is a plausibility check; the safety limits are still the caps of the tick of the
//! Kotlin code. An input that is infinite or not a number is still replaced by 0, and a row where
//! every input is replaced still gives about 1.24 U.

use aimi_uam::{
    dose_from_raw, is_plausible_answer, is_usable, predict, predict_dose, round4, sanitize_with_count, INPUTS,
    UAM_MAX_PLAUSIBLE_ANSWER_U,
};

/// One copy in git, in the Kotlin module. A line that starts with `#` is a comment.
/// - `tick <18 input words> <inputs replaced by 0> <raw model output> <dose>`
/// - `dose <raw model output> <round4> <dose>`
///
/// A word is the 8 hex digits of the bits of a float32; `nan` is a value that is not a number.
const DOSE_STEPS: &str = include_str!("../../../../plugins/aps/src/tfliteParity/uam_dose_steps.txt");

/// The same numbers are in the Kotlin `UamDoseStepsVectors.COUNTS`.
const TICK_LINES: usize = 561;
const DOSE_LINES: usize = 2935;

/// The `tick` lines where a sum inside the model goes past the largest float32: the raw output
/// is not finite and the dose is 0. The same number is in the Kotlin `UamDoseStepsVectorsTest`.
const TICK_ROWS_WITH_A_RAW_OUTPUT_THAT_IS_NOT_FINITE: usize = 64;

/// The `tick` lines where a large finite input gives a raw output above 30 U: it is not believed
/// and the dose is 0. The number is fixed so that a change is seen. The same number is in the
/// Kotlin `UamDoseStepsVectorsTest`.
const TICK_ROWS_WITH_A_RAW_OUTPUT_ABOVE_30_U: usize = 351;

fn word(text: &str) -> u32 {
    u32::from_str_radix(text, 16).unwrap()
}

/// True when `value` is what the file says: the same bits, or a NaN where the file says `nan`.
fn same(value: f32, expected: &str) -> bool {
    if expected == "nan" {
        value.is_nan()
    } else {
        value.to_bits() == word(expected)
    }
}

fn case_lines(kind: &str) -> Vec<Vec<&'static str>> {
    DOSE_STEPS
        .lines()
        .filter(|line| !line.trim().is_empty() && !line.starts_with('#'))
        .map(|line| line.split_whitespace().collect::<Vec<_>>())
        .filter(|parts| parts[0] == kind)
        .collect()
}

#[test]
fn the_file_holds_only_the_two_kinds_of_lines() {
    let all = DOSE_STEPS.lines().filter(|line| !line.trim().is_empty() && !line.starts_with('#')).count();
    assert_eq!(all, TICK_LINES + DOSE_LINES);
}

#[test]
fn the_tick_lines_match_the_kotlin_code() {
    let lines = case_lines("tick");
    assert_eq!(lines.len(), TICK_LINES);
    let mut not_finite = 0usize;
    let mut above_30_u = 0usize;
    let mut bounded = 0usize;
    for (index, parts) in lines.iter().enumerate() {
        assert_eq!(parts.len(), 1 + INPUTS + 3, "tick line {index}");
        let mut features = [0f32; INPUTS];
        for (slot, text) in features.iter_mut().zip(&parts[1..=INPUTS]) {
            *slot = f32::from_bits(word(text));
        }
        let (inputs, replaced) = sanitize_with_count(&features);
        assert_eq!(replaced, parts[INPUTS + 1].parse::<usize>().unwrap(), "tick line {index}: replaced inputs");
        assert!(inputs.iter().all(|v| v.is_finite()), "tick line {index}: an input is still not finite");

        let raw = predict(&inputs);
        assert!(same(raw, parts[INPUTS + 2]), "tick line {index}: raw {:08x}, file {}", raw.to_bits(), parts[INPUTS + 2]);

        let dose = dose_from_raw(raw);
        assert!(same(dose, parts[INPUTS + 3]), "tick line {index}: dose {:08x}, file {}", dose.to_bits(), parts[INPUTS + 3]);
        assert_eq!(predict_dose(&features).to_bits(), dose.to_bits(), "tick line {index}: predict_dose");

        // The dose is always a finite number from zero up to 30. A raw output that is not finite
        // gives 0, and so does a raw output above 30 U: it is not believed.
        assert!(dose.is_finite() && dose >= 0.0, "tick line {index}: dose {dose}");
        if !raw.is_finite() {
            not_finite += 1;
            assert_eq!(dose.to_bits(), 0, "tick line {index}: a raw output that is not finite gave insulin");
        }
        if raw.is_finite() && raw > 30.0 {
            bounded += 1;
            assert_eq!(dose.to_bits(), 0, "tick line {index}: a raw output above 30 U gave insulin");
        }
        if dose > 30.0 {
            above_30_u += 1;
        }
    }
    println!(
        "UAM dose steps: {} tick lines exact, {not_finite} with a raw output that is not finite, {bounded} with a raw output above 30 U, {above_30_u} with a dose above 30 U",
        lines.len()
    );
    assert_eq!(not_finite, TICK_ROWS_WITH_A_RAW_OUTPUT_THAT_IS_NOT_FINITE, "tick lines with a raw output that is not finite");
    assert_eq!(bounded, TICK_ROWS_WITH_A_RAW_OUTPUT_ABOVE_30_U, "tick lines with a raw output above 30 U");
    assert_eq!(above_30_u, 0, "tick lines with a dose above 30 U");
}

/// The last two `tick` lines are right at the bound: they differ by one float step in one input.
/// The first gives a dose just under 30 U, the second gives 0.
#[test]
fn the_tick_lines_at_the_edge_of_30_u_are_on_both_sides_of_the_bound() {
    let lines = case_lines("tick");
    let mut doses = [0f32; 2];
    let mut raws = [0f32; 2];
    for (slot, parts) in lines[lines.len() - 2..].iter().enumerate() {
        let mut features = [0f32; INPUTS];
        for (value, text) in features.iter_mut().zip(&parts[1..=INPUTS]) {
            *value = f32::from_bits(word(text));
        }
        raws[slot] = predict(&features);
        doses[slot] = predict_dose(&features);
    }
    assert!(raws[0] <= 30.0 && raws[0] > 29.9, "raw under the bound: {}", raws[0]);
    assert!(raws[1] > 30.0 && raws[1] < 30.1, "raw over the bound: {}", raws[1]);
    assert_eq!(doses[0].to_bits(), round4(raws[0]).to_bits());
    assert!(doses[0] > 29.9);
    assert_eq!(doses[1].to_bits(), 0);
}

/// The bound itself, on the raw output: exactly 30 U is still a dose, the next float is not.
#[test]
fn a_raw_output_above_30_u_gives_zero_and_30_u_itself_is_kept() {
    assert_eq!(UAM_MAX_PLAUSIBLE_ANSWER_U.to_bits(), 30f32.to_bits());
    let just_under = f32::from_bits(30f32.to_bits() - 1);
    let just_over = f32::from_bits(30f32.to_bits() + 1);

    assert!(is_plausible_answer(just_under) && is_plausible_answer(30.0));
    assert!(!is_plausible_answer(just_over) && !is_plausible_answer(f32::INFINITY) && !is_plausible_answer(f32::NAN));
    assert!(is_plausible_answer(-1e30));

    assert_eq!(dose_from_raw(30.0).to_bits(), 30f32.to_bits());
    assert_eq!(dose_from_raw(just_under).to_bits(), 29.9999f32.to_bits());
    assert_eq!(dose_from_raw(29.9999).to_bits(), 29.9999f32.to_bits());
    for raw in [just_over, 30.00005, 30.0001, 31.0, 12082.292, 214748.36, f32::MAX] {
        assert_eq!(dose_from_raw(raw).to_bits(), 0, "raw {raw}");
    }
}

#[test]
fn the_dose_lines_match_the_kotlin_code() {
    let lines = case_lines("dose");
    assert_eq!(lines.len(), DOSE_LINES);
    for (index, parts) in lines.iter().enumerate() {
        assert_eq!(parts.len(), 4, "dose line {index}");
        let raw = f32::from_bits(word(parts[1]));
        let cut = round4(raw);
        assert!(same(cut, parts[2]), "dose line {index}: round4 {:08x}, file {}", cut.to_bits(), parts[2]);
        let dose = dose_from_raw(raw);
        assert!(same(dose, parts[3]), "dose line {index}: dose {:08x}, file {}", dose.to_bits(), parts[3]);
    }
    println!("UAM dose steps: {} dose lines exact", lines.len());
}

/// The same hand cases as the Kotlin `AimiUamInferenceTest`.
#[test]
fn hand_cases_of_the_kotlin_test() {
    assert_eq!(dose_from_raw(0.12349), 0.1234);
    assert_eq!(dose_from_raw(1.00009), 1.0);
    assert_eq!(dose_from_raw(-0.5), 0.0);
    assert_eq!(dose_from_raw(f32::NAN), 0.0);
    assert_eq!(dose_from_raw(f32::INFINITY), 0.0);
    assert!(!is_usable(f32::NAN) && !is_usable(f32::NEG_INFINITY) && is_usable(0.0));

    let (out, replaced) = sanitize_with_count(&[1.0, f32::NAN, f32::NEG_INFINITY, 2.0]);
    assert_eq!(out, [1.0, 0.0, 0.0, 2.0]);
    assert_eq!(replaced, 2);
}

/// A sweep of ordinary raw outputs, checked against the rule itself and not against the file:
/// the dose is a whole number of 0.0001 U, the one the exact product `raw * 10000` cuts to, or
/// the next one when the float32 product rounds up onto it. A negative raw output gives 0.
#[test]
fn a_sweep_of_ordinary_values_is_cut_toward_zero() {
    let mut checked = 0u32;
    for step in 0..=2_500_000u32 {
        // From 0 U to 25 U in steps of 0.00001 U.
        let raw = step as f32 / 100_000.0;
        let dose = dose_from_raw(raw);
        let whole = (f64::from(raw) * 10000.0) as i64;
        let units = (f64::from(dose) * 10000.0).round() as i64;
        assert!(units == whole || units == whole + 1, "raw {raw}: dose {dose}");
        assert_eq!(dose.to_bits(), (units as f32 / 10000.0).to_bits(), "raw {raw}");
        assert_eq!(dose_from_raw(-raw).to_bits(), 0, "raw -{raw}");
        checked += 1;
    }
    println!("UAM dose steps: {checked} ordinary raw outputs checked against the rule");
}
