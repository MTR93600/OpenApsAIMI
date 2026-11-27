// AIMI dose core - MTRDIAB
//! Builds the reference table that the Kotlin side checks itself against.
//!
//! For each number rule of `aimi-num` this test takes a fixed list of inputs, computes the Rust
//! result and writes both, as raw bits, into a Kotlin fixture. The Kotlin test
//! `RustMathReferenceTest` (commonTest of `:plugins:aps`, so it runs on the JVM and on the iOS
//! simulator) computes the same inputs with the Kotlin functions and compares the bits.
//!
//! This test fails when the fixture in the repo is not the one this code builds. To write it
//! again after a change: `AIMI_NUM_WRITE_FIXTURE=1 cargo test -p aimi-num --test kotlin_math_reference`.

use std::fmt::Write as _;
use std::path::PathBuf;

use aimi_num::{math, round, step};

const FIXTURE: &str = "../../../plugins/aps/src/commonTest/kotlin/app/aaps/plugins/aps/openAPSAIMI/math/RustMathReferenceFixture.kt";

/// Random inputs per rule, on top of the hand-picked ones.
const RANDOM_COUNT: usize = 96;

/// SplitMix64: small, fixed, the same list on every machine.
struct Rng(u64);

impl Rng {
    fn next(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }

    /// A double in `[low, high)`.
    fn range(&mut self, low: f64, high: f64) -> f64 {
        let unit = (self.next() >> 11) as f64 / (1u64 << 53) as f64;
        low + unit * (high - low)
    }

    fn pick<T: Copy>(&mut self, items: &[T]) -> T {
        items[(self.next() % items.len() as u64) as usize]
    }
}

/// One rule: its Kotlin name, the inputs and the Rust results, all as `Long` values.
struct Case {
    name: &'static str,
    first: Vec<i64>,
    second: Option<Vec<i64>>,
    out: Vec<i64>,
}

fn bits(value: f64) -> i64 {
    value.to_bits() as i64
}

fn bits32(value: f32) -> i64 {
    i64::from(value.to_bits())
}

fn one_input(name: &'static str, inputs: Vec<f64>, rule: impl Fn(f64) -> i64) -> Case {
    Case { name, first: inputs.iter().map(|&x| bits(x)).collect(), second: None, out: inputs.iter().map(|&x| rule(x)).collect() }
}

fn cases() -> Vec<Case> {
    let mut rng = Rng(0x41494D49_4E554D31); // "AIMINUM1"
    let mut out = Vec::new();

    // exp: the dose path uses it on insulin curves (-td/tau), on sigmoids and on exp(0.15 * |delta|).
    let mut xs = vec![0.0, -0.0, 1.0, -1.0, 0.5, -0.5, 0.15, 0.3, 1.5, 4.5, -5.0, -10.0, 20.0, 709.0, 710.0, -745.0, -746.0, 1e-10, f64::NAN, f64::INFINITY, f64::NEG_INFINITY];
    xs.extend((0..RANDOM_COUNT).map(|_| rng.range(-30.0, 10.0)));
    out.push(one_input("exp", xs, |x| bits(math::exp(x))));

    // ln: used on bg / 75 + 1 and bg / 55, so mostly 1..10, and on wider ranges.
    let mut xs = vec![1.0, 2.0, 10.0, 0.5, std::f64::consts::E, 1.0000000001, 0.9999999999, 0.0, -0.0, -1.0, 5e-324, 1e300, f64::NAN, f64::INFINITY];
    xs.extend((0..RANDOM_COUNT / 2).map(|_| rng.range(1.0, 10.0)));
    xs.extend((0..RANDOM_COUNT / 2).map(|_| rng.range(0.001, 1000.0)));
    out.push(one_input("ln", xs, |x| bits(math::ln(x))));

    // acos, used once (a trajectory angle).
    let mut xs = vec![1.0, -1.0, 0.0, -0.0, 0.5, -0.5, 0.9999999999999999, 1.0000000000000002, -1.0000000000000002, f64::NAN];
    xs.extend((0..RANDOM_COUNT).map(|_| rng.range(-1.0, 1.0)));
    out.push(one_input("acos", xs, |x| bits(math::acos(x))));

    // sqrt must be exact everywhere; it is here to prove it.
    let mut xs = vec![0.0, -0.0, 1.0, 2.0, 4.0, 0.25, 1e-300, 1e300, -1.0, f64::NAN, f64::INFINITY];
    xs.extend((0..RANDOM_COUNT).map(|_| rng.range(0.0, 1.0e6)));
    out.push(one_input("sqrt", xs, |x| bits(math::sqrt(x))));

    // pow: powers of ten (rounding scales), squares, and free pairs.
    let mut pairs: Vec<(f64, f64)> = (-8..=8).map(|k| (10.0, f64::from(k))).collect();
    pairs.extend([(2.0, 0.5), (0.0, 0.0), (0.0, 2.0), (-2.0, 2.0), (-2.0, 3.0), (-8.0, 1.0 / 3.0), (1.0, f64::NAN), (1.0, f64::INFINITY), (-1.0, f64::INFINITY), (-1.0, f64::NEG_INFINITY), (f64::NAN, 0.0), (2.0, 1024.0), (2.0, -1075.0), (f64::INFINITY, -1.0)]);
    pairs.extend((0..RANDOM_COUNT / 2).map(|_| (rng.range(0.0, 50.0), 2.0)));
    pairs.extend((0..RANDOM_COUNT / 2).map(|_| (rng.range(0.01, 100.0), rng.range(-3.0, 3.0))));
    out.push(Case {
        name: "pow",
        first: pairs.iter().map(|&(b, _)| bits(b)).collect(),
        second: Some(pairs.iter().map(|&(_, e)| bits(e)).collect()),
        out: pairs.iter().map(|&(b, e)| bits(math::pow(b, e))).collect(),
    });

    // Float exp: the JVM computes in double and narrows, Kotlin/Native calls expf.
    let mut fs: Vec<f32> = vec![0.0, 1.0, -1.0, 0.5, -0.5, 5.0, -5.0, 88.0, 89.0, -104.0, f32::NAN];
    fs.extend((0..RANDOM_COUNT).map(|_| rng.range(-10.0, 10.0) as f32));
    out.push(Case { name: "expFloat", first: fs.iter().map(|&x| bits32(x)).collect(), second: None, out: fs.iter().map(|&x| bits32(math::exp_f32(x))).collect() });

    // The rounding rules.
    let mut xs = vec![0.5, 1.5, 2.5, -0.5, -1.5, -2.5, 0.49999999999999994, 4503599627370497.0, 1e19, -1e19, f64::NAN, f64::INFINITY, f64::NEG_INFINITY, 0.0, -0.0];
    xs.extend((0..RANDOM_COUNT / 2).map(|_| rng.range(-1000.0, 1000.0)));
    xs.extend((0..RANDOM_COUNT / 2).map(|_| (rng.range(-1000.0, 1000.0) as i64) as f64 + 0.5));
    out.push(one_input("javaRound", xs.clone(), round::java_round));
    out.push(one_input("roundHalfEven", xs, |x| bits(round::round_half_even(x))));

    let mut pairs: Vec<(f64, i32)> = vec![(1.005, 2), (0.125, 2), (-0.125, 2), (2.675, 2), (1.2345, 3), (42.0, 0), (f64::NAN, 2), (f64::INFINITY, 1), (0.05, 1), (-0.05, 1)];
    pairs.extend((0..RANDOM_COUNT).map(|_| (rng.range(-500.0, 500.0), rng.pick(&[0, 1, 2, 3]))));
    out.push(Case {
        name: "roundDigits",
        first: pairs.iter().map(|&(v, _)| bits(v)).collect(),
        second: Some(pairs.iter().map(|&(_, d)| i64::from(d)).collect()),
        out: pairs.iter().map(|&(v, d)| bits(round::round_digits(v, d))).collect(),
    });

    let mut xs = vec![0.455, 0.456, -0.3, 0.0, 0.005, 0.015, 0.025, 12.345, f64::NAN];
    xs.extend((0..RANDOM_COUNT).map(|_| rng.range(-1.0, 20.0)));
    out.push(one_input("roundBasal", xs, |x| bits(round::round_basal(x))));

    // Rounding to a pump step. Only finite inputs: the error cases are unit tests on each side.
    let steps = [0.1, 0.05, 0.025, 0.01, 0.001, 0.0001];
    let mut pairs: Vec<(f64, f64)> = vec![(0.15, 0.05), (0.6, 0.05), (0.07, 0.01), (0.125, 0.05), (-0.125, 0.05), (0.0003, 0.0001), (0.0, 0.05), (7.0, 1.0), (10.0, 0.05 * 0.2), (1.0, 0.025)];
    pairs.extend((0..RANDOM_COUNT).map(|_| (rng.range(0.0, 30.0), rng.pick(&steps))));
    // Values that sit on the grid, where the quotient is a float hair away from a whole number.
    pairs.extend((0..RANDOM_COUNT).map(|_| {
        let s = rng.pick(&steps);
        (rng.range(0.0, 600.0).floor() * s, s)
    }));
    for (name, rule) in [("roundTo", step::round_to as fn(f64, f64) -> _), ("floorTo", step::floor_to), ("ceilTo", step::ceil_to)] {
        out.push(Case {
            name,
            first: pairs.iter().map(|&(x, _)| bits(x)).collect(),
            second: Some(pairs.iter().map(|&(_, s)| bits(s)).collect()),
            out: pairs.iter().map(|&(x, s)| bits(rule(x, s).expect("finite inputs give a value"))).collect(),
        });
    }

    out
}

fn kotlin_long(value: i64) -> String {
    // Kotlin has no literal for Long.MIN_VALUE (the bits of -0.0).
    if value == i64::MIN {
        "Long.MIN_VALUE".to_string()
    } else {
        format!("{value}L")
    }
}

fn kotlin_array(text: &mut String, name: &str, values: &[i64]) {
    writeln!(text, "    val {name}: LongArray = longArrayOf(").unwrap();
    for row in values.chunks(4) {
        let line: Vec<String> = row.iter().map(|&v| kotlin_long(v)).collect();
        writeln!(text, "        {},", line.join(", ")).unwrap();
    }
    writeln!(text, "    )").unwrap();
}

fn kotlin_fixture() -> String {
    let mut text = String::new();
    text.push_str(
        "package app.aaps.plugins.aps.openAPSAIMI.math\n\
         \n\
         /**\n\
         \x20* Results of the Rust number rules (crate `aimi-num`), for fixed inputs. All values are raw bits:\n\
         \x20* `Double.toRawBits()`, or `Float.toRawBits()` widened, or a plain `Long`.\n\
         \x20*\n\
         \x20* GENERATED by `rust/aimi-ml/aimi-num/tests/kotlin_math_reference.rs`. Do not edit by hand: that Rust\n\
         \x20* test fails when this file differs from what it builds. To write it again:\n\
         \x20* `AIMI_NUM_WRITE_FIXTURE=1 cargo test -p aimi-num --test kotlin_math_reference`.\n\
         \x20*/\n\
         internal object RustMathReferenceFixture {\n",
    );
    for case in cases() {
        text.push('\n');
        kotlin_array(&mut text, &format!("{}In", case.name), &case.first);
        if let Some(second) = &case.second {
            kotlin_array(&mut text, &format!("{}In2", case.name), second);
        }
        kotlin_array(&mut text, &format!("{}Out", case.name), &case.out);
    }
    text.push_str("}\n");
    text
}

#[test]
fn the_kotlin_fixture_is_the_one_this_code_builds() {
    let path = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join(FIXTURE);
    let built = kotlin_fixture();
    if std::env::var_os("AIMI_NUM_WRITE_FIXTURE").is_some() {
        std::fs::write(&path, &built).expect("the fixture can be written");
        return;
    }
    let stored = std::fs::read_to_string(&path).unwrap_or_default();
    assert!(
        stored == built,
        "{} is not the fixture this test builds. Run: AIMI_NUM_WRITE_FIXTURE=1 cargo test -p aimi-num --test kotlin_math_reference",
        path.display()
    );
}

#[test]
fn the_input_list_is_the_same_on_every_run() {
    let a: Vec<Vec<i64>> = cases().into_iter().map(|c| c.first).collect();
    let b: Vec<Vec<i64>> = cases().into_iter().map(|c| c.first).collect();
    assert_eq!(a, b);
}
