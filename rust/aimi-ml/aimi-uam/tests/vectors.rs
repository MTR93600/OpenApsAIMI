// AIMI dose core - MTRDIAB
//! Bit checks of the pure UAM model.

use aimi_uam::{fma_f32, predict, INPUTS};

/// 67 lines: 18 input words then the TFLite 2.4.0 Android arm64-v8a output word. One copy in
/// git, in the Kotlin module (the same words as its `UamTfliteCorpus`).
const VECTORS: &str = include_str!("../../../../plugins/aps/src/tfliteParity/vectors.txt");

fn parse(text: &str) -> Vec<([f32; INPUTS], u32)> {
    text.lines()
        .filter(|line| !line.trim().is_empty())
        .map(|line| {
            let words: Vec<u32> = line.split_whitespace().map(|w| u32::from_str_radix(w, 16).unwrap()).collect();
            assert_eq!(words.len(), INPUTS + 1);
            let mut input = [0f32; INPUTS];
            for (slot, &w) in input.iter_mut().zip(&words) {
                *slot = f32::from_bits(w);
            }
            (input, words[INPUTS])
        })
        .collect()
}

fn count_same(rows: &[([f32; INPUTS], u32)]) -> usize {
    rows.iter()
        .enumerate()
        .filter(|(i, (input, expected))| {
            let got = predict(input).to_bits();
            if got != *expected {
                println!("vector {i}: got {got:08x} expected {expected:08x}");
            }
            got == *expected
        })
        .count()
}

#[test]
fn the_67_tflite_vectors_match_by_bits() {
    let rows = parse(VECTORS);
    assert_eq!(rows.len(), 67);
    let same = count_same(&rows);
    println!("TFLite arm64 vectors: {same} / 67 exact");
    assert_eq!(same, 67);
}

#[test]
fn all_zero_input_gives_the_known_word() {
    assert_eq!(predict(&[0f32; INPUTS]).to_bits(), 0x3f9e_ea89);
}

/// 8327 lines, no header: 18 input words then the output word of TensorFlow Lite 2.4.0 (the
/// library built for the arm64 iOS simulator, 2026-12-09). Synthetic inputs: the ranges the tick
/// gives, wide ranges, a grid, the limits and rows next to the zero of each hidden unit. One copy
/// in git, in the Kotlin module (its test `UamTruthVectorsTest` reads the same file).
const TRUTH_VECTORS: &str = include_str!("../../../../plugins/aps/src/tfliteParity/uam_truth_vectors.txt");

#[test]
fn the_8327_tflite_truth_lines_match_by_bits() {
    let rows = parse(TRUTH_VECTORS);
    assert_eq!(rows.len(), 8327);
    let same = count_same(&rows);
    println!("TFLite arm64 truth lines: {same} / 8327 exact");
    assert_eq!(same, 8327);
}

/// SplitMix64, only to make test inputs.
struct Rng(u64);

impl Rng {
    fn next(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9e37_79b9_7f4a_7c15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
        z ^ (z >> 31)
    }

    /// A finite float32 with an exponent between 2^-40 and 2^40, any sign.
    fn float(&mut self) -> f32 {
        let r = self.next();
        let exponent = 127 - 40 + (r >> 40) as u32 % 81;
        let mantissa = (r as u32) & 0x007f_ffff;
        let sign = ((r >> 63) as u32) << 31;
        f32::from_bits(sign | (exponent << 23) | mantissa)
    }
}

/// The software fma against `f32::mul_add` of std (the fmadd instruction on arm64, the
/// correctly rounded fmaf elsewhere). The test also counts how often the simple
/// `(a * b + c in f64) as f32` is wrong, to show that these inputs can tell the two apart.
#[test]
fn software_fma_matches_the_hardware_fma() {
    let mut rng = Rng(20261209);
    let mut naive_wrong = 0u32;
    let cases = 20_000_000u32;
    for k in 0..cases {
        let mut a = rng.float();
        let mut b = rng.float();
        let c = match k % 5 {
            // a * b = 1 + (i + j) * 2^-12 + i * j * 2^-24 with i and j odd: exactly half way
            // between two float32 values. A tiny c decides the side. The naive f64 way loses c.
            4 => {
                let i = (rng.next() as u32 & 0xfff) | 1;
                let j = (rng.next() as u32 & 0xfff) | 1;
                a = f32::from_bits(0x3f80_0000 | (i << 11));
                b = f32::from_bits(0x3f80_0000 | (j << 11));
                f32::from_bits(((127 - 60 - (rng.next() % 30) as u32) << 23) | (rng.next() as u32 & 0x8000_0000))
            }
            0 => rng.float(),
            // Close to -(a * b): heavy cancellation.
            1 => -(a * b),
            // Same size as a * b.
            2 => (a * b) * f32::from_bits(0x3f00_0000 | (rng.next() as u32 & 0x00ff_ffff)),
            // Far below a * b: this is where a tie in f64 can happen.
            _ => (a * b) * f32::from_bits(((127 - 24 - (rng.next() % 30) as u32) << 23) | (rng.next() as u32 & 0x8000_0000)),
        };
        let want = a.mul_add(b, c).to_bits();
        let got = fma_f32(a, b, c).to_bits();
        assert_eq!(got, want, "a={:08x} b={:08x} c={:08x}", a.to_bits(), b.to_bits(), c.to_bits());
        let naive = ((f64::from(a) * f64::from(b) + f64::from(c)) as f32).to_bits();
        if naive != want {
            naive_wrong += 1;
        }
    }
    println!("software fma: {cases} cases exact; the naive f64 way is wrong in {naive_wrong} of them");
    assert!(naive_wrong > 0, "the inputs never reach a double rounding case");
}

/// Subnormal results, zeros and signs.
#[test]
fn software_fma_edge_cases() {
    let tiny = f32::from_bits(1);
    let cases = [
        (0.0f32, 0.0f32, 0.0f32),
        (-0.0, 0.0, 0.0),
        (-0.0, 0.0, -0.0),
        (1.0, -0.0, 0.0),
        (tiny, 0.5, 0.0),
        (tiny, 0.5, tiny),
        (tiny, 1.5, -tiny),
        (f32::MIN_POSITIVE, 0.5, tiny),
        (f32::MAX, 2.0, -f32::MAX),
        (f32::MAX, f32::MAX, 0.0),
        (1.0 + f32::EPSILON, 1.0 + f32::EPSILON, -1.0),
        (3.0, f32::INFINITY, 1.0),
    ];
    for (a, b, c) in cases {
        assert_eq!(fma_f32(a, b, c).to_bits(), a.mul_add(b, c).to_bits(), "{a:e} {b:e} {c:e}");
    }
    assert!(fma_f32(0.0, f32::INFINITY, 1.0).is_nan());
}
