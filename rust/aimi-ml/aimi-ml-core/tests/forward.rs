// Plugin ML AIMI - MTRDIAB
//! Conformance of the f32 forward pass (spec 3 (e)): hand-computed results, PReLU,
//! no FMA contraction, determinism.

mod common;

use aimi_ml_core::format::{self, HeadMode};
use aimi_ml_core::writer::{registry_features, HeaderOut, LayerOut, TeacherOut, TrainingMetaOut, encode_host_id};
use aimi_ml_core::{predict_residual, read_teacher, KernelError};
use common::{tiny, v1, HOST};

fn run(out: &TeacherOut, features: &[f32]) -> f32 {
    predict_residual(&out.encode(), HOST.as_bytes(), features).expect("prediction")
}

#[test]
fn relu_model_by_hand() {
    let m = tiny(format::ACTIVATION_RELU, vec![]);
    // x = (150, 3): z = (1, 1.5); h = relu(0.25 + 1 + 0.75, -0.5 - 1 + 3) = (2, 1.5);
    // y = 0.125 + 2 * 2 - 1 * 1.5 = 2.625.
    assert_eq!(run(&m, &[150.0, 3.0]), 2.625);
    // x = (50, -4): z = (-1, -2); h = relu(-1.75, -3.5) = (0, 0); y = 0.125.
    assert_eq!(run(&m, &[50.0, -4.0]), 0.125);
}

#[test]
fn prelu_with_one_alpha_per_output() {
    let m = tiny(format::ACTIVATION_PRELU, vec![0.25, 0.5]);
    // h = (-1.75 * 0.25, -3.5 * 0.5) = (-0.4375, -1.75); y = 0.125 - 0.875 + 1.75 = 1.0.
    assert_eq!(run(&m, &[50.0, -4.0]), 1.0);
    // Positive side is unchanged: same as RELU.
    assert_eq!(run(&m, &[150.0, 3.0]), 2.625);
}

#[test]
fn prelu_with_one_shared_alpha_on_a_wide_layer() {
    // H-B: prelu_alpha_count = 1 means one alpha shared by the whole layer, whatever its width.
    let m = tiny(format::ACTIVATION_PRELU, vec![0.5]);
    // h = (-0.875, -1.75); y = 0.125 - 1.75 + 1.75 = 0.125.
    assert_eq!(run(&m, &[50.0, -4.0]), 0.125);
}

#[test]
fn zscore_uses_a_division() {
    // std = 3: (x - mean) / std with x = 1 gives the f32 nearest to 1/3. A multiplication by
    // a precomputed 1/3 would give the same here, so use x = 7: 7/3 vs 7 * (1/3).
    let mut m = tiny(format::ACTIVATION_RELU, vec![]);
    m.normalization = vec![(0.0, 3.0), (0.0, 1.0)];
    m.layers[0].weights = vec![1.0, 0.0, 0.0, 0.0];
    m.layers[0].bias = vec![0.0, 0.0];
    m.layers[1].weights = vec![1.0, 0.0];
    m.layers[1].bias = vec![0.0];
    let y = run(&m, &[7.0, 0.0]);
    assert_eq!(y.to_bits(), (7.0f32 / 3.0f32).to_bits());
}

#[test]
fn no_fma_contraction() {
    // One LINEAR layer 1 -> 1: acc = bias, then acc = acc + w * z.
    // w = z = 1 + 2^-12; the exact product is 1 + 2^-11 + 2^-24, which f32 rounds (ties to
    // even) to 1 + 2^-11. With bias = -(1 + 2^-11) the conforming result is exactly 0.
    // A fused multiply-add would keep the 2^-24 and give 2^-24 instead.
    let a = 1.0f32 + f32::powi(2.0, -12);
    let bias = -(1.0f32 + f32::powi(2.0, -11));
    let m = TeacherOut {
        header: HeaderOut::teacher_v1(1, 1),
        features: registry_features(1),
        schema_payload_version: 1,
        layers: vec![LayerOut {
            in_dim: 1,
            out_dim: 1,
            activation: format::ACTIVATION_LINEAR,
            weights: vec![a],
            bias: vec![bias],
            alphas: vec![],
        }],
        normalization: vec![(0.0, 1.0)],
        meta: TrainingMetaOut { host_id: encode_host_id(HOST).unwrap(), ..TrainingMetaOut::default() },
        extra_sections: vec![],
    };
    let y = run(&m, &[a]);
    assert_eq!(y.to_bits(), 0.0f32.to_bits(), "the forward must not fuse multiply and add");
    assert_ne!(a.mul_add(a, bias), 0.0, "self-check of the test values");
}

#[test]
fn v1_forward_is_deterministic() {
    let bytes = v1().encode();
    let model = read_teacher(&bytes, HeadMode::Residual).unwrap();
    let mut rng = aimi_ml_core::rng::SplitMix64::new(99);
    for _ in 0..200 {
        let features: Vec<f32> = aimi_ml_core::schema::SMB_FEATURE_SCHEMA_V1
            .iter()
            .map(|f| f.neutral + ((rng.next_f64() - 0.5) * 40.0) as f32)
            .collect();
        let a = model.predict_residual(&features).unwrap();
        let b = model.predict_residual(&features).unwrap();
        let c = predict_residual(&bytes, HOST.as_bytes(), &features).unwrap();
        assert_eq!(a.to_bits(), b.to_bits());
        assert_eq!(a.to_bits(), c.to_bits());
    }
}

#[test]
fn v1_reference_output_is_stable() {
    // A frozen output of the sample teacher at the neutral vector. If the forward or the
    // sample model changes, this value changes: regenerate it only on purpose (spec 3 (e),
    // "Règle de bascule").
    let features: Vec<f32> = aimi_ml_core::schema::SMB_FEATURE_SCHEMA_V1.iter().map(|f| f.neutral).collect();
    let y = run(&v1(), &features);
    // At the neutral vector z = 0, so the output depends only on biases, weights and alphas.
    let reference = reference_forward_neutral(&v1());
    assert_eq!(y.to_bits(), reference.to_bits());
}

/// Straightforward second implementation of the forward at z = 0, written from spec 3 (e)
/// only, to cross-check the kernel.
fn reference_forward_neutral(m: &TeacherOut) -> f32 {
    let mut x: Vec<f32> = vec![0.0; m.features.len()];
    for l in &m.layers {
        let mut y = Vec::with_capacity(l.out_dim as usize);
        for o in 0..l.out_dim as usize {
            let mut acc = l.bias[o];
            for i in 0..l.in_dim as usize {
                let p = l.weights[o * l.in_dim as usize + i] * x[i];
                acc += p;
            }
            let v = match l.activation {
                format::ACTIVATION_LINEAR => acc,
                format::ACTIVATION_RELU => acc.max(0.0),
                _ => {
                    let alpha = if l.alphas.len() == 1 { l.alphas[0] } else { l.alphas[o] };
                    if acc >= 0.0 { acc } else { alpha * acc }
                }
            };
            y.push(v);
        }
        x = y;
    }
    x[0]
}

#[test]
fn input_errors() {
    let bytes = v1().encode();
    let host = HOST.as_bytes();
    assert_eq!(
        predict_residual(&bytes, host, &[0.0; 19]),
        Err(KernelError::InputLength { expected: 20, actual: 19 })
    );
    let mut features = vec![1.0f32; 20];
    features[7] = f32::NAN;
    assert_eq!(predict_residual(&bytes, host, &features), Err(KernelError::InputNonFinite { position: 7 }));
    features[7] = f32::INFINITY;
    assert_eq!(predict_residual(&bytes, host, &features), Err(KernelError::InputNonFinite { position: 7 }));
}

#[test]
fn v1_frozen_output_bits_are_the_same_on_every_target() {
    // Frozen once on aarch64-apple-darwin, checked again on x86_64-apple-darwin. Regenerate
    // only on purpose (spec 3 (e), "Règle de bascule").
    let features: Vec<f32> = aimi_ml_core::schema::SMB_FEATURE_SCHEMA_V1
        .iter()
        .enumerate()
        .map(|(i, f)| f.neutral + 0.5 * i as f32 - 3.0)
        .collect();
    let y = run(&v1(), &features);
    // -0.44418678 (sample model only, not a trained model).
    assert_eq!(y.to_bits(), 0xBEE3_6C73, "value {y}");
}

/// Second implementation of the whole forward of spec 3 (e), written from the spec only and
/// working on the writer's values (not on the file bytes): z = (x - mean) / std in f32, then
/// each layer by hand, multiplication and addition rounded one after the other.
fn reference_forward(m: &TeacherOut, features: &[f32]) -> f32 {
    let mut x: Vec<f32> = features
        .iter()
        .zip(m.normalization.iter())
        .map(|(&v, &(mean, std))| (v - mean) / std)
        .collect();
    for l in &m.layers {
        let (n_in, n_out) = (l.in_dim as usize, l.out_dim as usize);
        let mut y = vec![0f32; n_out];
        for (o, out) in y.iter_mut().enumerate() {
            let mut acc: f32 = l.bias[o];
            for (i, &z) in x.iter().enumerate().take(n_in) {
                let product: f32 = l.weights[o * n_in + i] * z;
                acc += product;
            }
            *out = match l.activation {
                format::ACTIVATION_LINEAR => acc,
                format::ACTIVATION_RELU => {
                    if acc < 0.0 {
                        0.0
                    } else {
                        acc
                    }
                }
                _ => {
                    let alpha = if l.alphas.len() == 1 { l.alphas[0] } else { l.alphas[o] };
                    if acc >= 0.0 {
                        acc
                    } else {
                        alpha * acc
                    }
                }
            };
        }
        x = y;
    }
    x[0]
}

#[test]
fn v1_forward_matches_an_independent_reference_on_non_zero_inputs() {
    // Review gap of L2: the earlier cross-check used z = 0 only, so it never tested the
    // z-score or the weights. Here the inputs are far from the means, on both sides, and the
    // normalisation is not the same for every feature.
    let mut m = v1();
    m.normalization = aimi_ml_core::schema::SMB_FEATURE_SCHEMA_V1
        .iter()
        .enumerate()
        .map(|(i, f)| (f.neutral + 0.25 * i as f32, 1.5 + 0.75 * i as f32))
        .collect();
    let bytes = m.encode();
    let model = read_teacher(&bytes, HeadMode::Residual).unwrap();
    let mut rng = aimi_ml_core::rng::SplitMix64::new(4242);
    let mut negatives = 0;
    for _ in 0..500 {
        let features: Vec<f32> = aimi_ml_core::schema::SMB_FEATURE_SCHEMA_V1
            .iter()
            .map(|f| f.neutral + ((rng.next_f64() - 0.5) * 60.0) as f32)
            .collect();
        assert!(features.iter().all(|&v| v != 0.0));
        let kernel = model.predict_residual(&features).unwrap();
        let reference = reference_forward(&m, &features);
        assert_eq!(kernel.to_bits(), reference.to_bits(), "kernel {kernel}, reference {reference}");
        if kernel < 0.0 {
            negatives += 1;
        }
    }
    // Self-check: the vectors reach both signs of the output.
    assert!(negatives > 0 && negatives < 500, "negatives = {negatives}");
}

#[test]
fn uam_forward_matches_the_reference_too() {
    let m = aimi_ml_core::writer::sample_teacher(
        HOST,
        77,
        aimi_ml_core::schema::KnownSchema::AimiUamV1,
        HeadMode::Value,
    );
    let bytes = m.encode();
    let model = read_teacher(&bytes, HeadMode::Value).unwrap();
    let mut rng = aimi_ml_core::rng::SplitMix64::new(5);
    for _ in 0..200 {
        let features: Vec<f32> = aimi_ml_core::schema::AIMI_UAM_SCHEMA_V1
            .iter()
            .map(|f| f.neutral + ((rng.next_f64() - 0.25) * 30.0) as f32)
            .collect();
        let kernel = model.predict_value(&features).unwrap();
        assert_eq!(kernel.to_bits(), reference_forward(&m, &features).to_bits());
    }
}

#[test]
fn non_finite_output_is_an_error() {
    let mut m = tiny(format::ACTIVATION_RELU, vec![]);
    m.layers[1].weights = vec![3.0e38, 3.0e38];
    let r = predict_residual(&m.encode(), HOST.as_bytes(), &[150.0, 3.0]);
    assert_eq!(r, Err(KernelError::OutputNonFinite));
}
