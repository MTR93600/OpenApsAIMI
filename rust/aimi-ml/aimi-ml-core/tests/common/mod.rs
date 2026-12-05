// Plugin ML AIMI - MTRDIAB
//! Shared helpers of the conformance tests.
#![allow(dead_code)]

use aimi_ml_core::format::{self, HeadMode};
use aimi_ml_core::writer::{
    encode_host_id, registry_features, sample_teacher_v1, HeaderOut, LayerOut, TeacherOut, TrainingMetaOut,
};
use aimi_ml_core::{read_teacher, FormatError};

pub const HOST: &str = "OPENAPS_SMB";

/// The V1 reference teacher (20 -> 16 -> 8 -> 1).
pub fn v1() -> TeacherOut {
    sample_teacher_v1(HOST, 20_260_822)
}

/// A small model whose output can be computed by hand:
/// features bg and delta, mean (100, 0), std (50, 2),
/// layer 1: 2 -> 2, W = [[1, 0.5], [-1, 2]], b = [0.25, -0.5], `activation`, `alphas`,
/// layer 2: 2 -> 1 LINEAR, W = [[2, -1]], b = [0.125].
pub fn tiny(activation: u8, alphas: Vec<f32>) -> TeacherOut {
    TeacherOut {
        header: HeaderOut::teacher_v1(1, 42),
        features: registry_features(2),
        schema_payload_version: 1,
        layers: vec![
            LayerOut {
                in_dim: 2,
                out_dim: 2,
                activation,
                weights: vec![1.0, 0.5, -1.0, 2.0],
                bias: vec![0.25, -0.5],
                alphas,
            },
            LayerOut {
                in_dim: 2,
                out_dim: 1,
                activation: format::ACTIVATION_LINEAR,
                weights: vec![2.0, -1.0],
                bias: vec![0.125],
                alphas: vec![],
            },
        ],
        normalization: vec![(100.0, 50.0), (0.0, 2.0)],
        meta: TrainingMetaOut {
            gate_passed: 1,
            host_id: encode_host_id(HOST).unwrap(),
            ..TrainingMetaOut::default()
        },
        extra_sections: vec![],
    }
}

/// The format checks run before the head mode check, so a format error is the same whatever
/// mode is asked; RESIDUAL is used here.
pub fn assert_rejected(bytes: &[u8], expected: FormatError) {
    match read_teacher(bytes, HeadMode::Residual) {
        Ok(_) => panic!("artifact accepted, expected {expected}"),
        Err(e) => assert_eq!(e, expected, "wrong rejection code"),
    }
}

pub fn put_u16(bytes: &mut [u8], offset: usize, v: u16) {
    bytes[offset..offset + 2].copy_from_slice(&v.to_le_bytes());
}

pub fn put_u32(bytes: &mut [u8], offset: usize, v: u32) {
    bytes[offset..offset + 4].copy_from_slice(&v.to_le_bytes());
}
