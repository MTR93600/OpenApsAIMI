// Plugin ML AIMI - MTRDIAB
//! Known-answer tests of the small building blocks.

use aimi_ml_core::crc32c::crc32c;
use aimi_ml_core::norm::guard_normalization;
use aimi_ml_core::rng::SplitMix64;
use aimi_ml_core::{math, FormatError, ENGINE_VERSION_PACKED};

#[test]
fn crc32c_known_answers() {
    // Standard check value of CRC-32C (Castagnoli).
    assert_eq!(crc32c(b"123456789"), 0xE306_9283);
    assert_eq!(crc32c(b""), 0);
    // RFC 3720 (iSCSI) B.4: 32 bytes of zeros, and 32 bytes of 0xFF.
    assert_eq!(crc32c(&[0u8; 32]), 0x8A91_36AA);
    assert_eq!(crc32c(&[0xFFu8; 32]), 0x62A8_AB43);
}

#[test]
fn splitmix64_known_answers() {
    // Reference SplitMix64 with seed 0 (checked against an independent implementation).
    let mut r = SplitMix64::new(0);
    assert_eq!(r.next_u64(), 0xE220_A839_7B1D_CDAF);
    assert_eq!(r.next_u64(), 0x6E78_9E6A_A1B9_65F4);
    assert_eq!(r.next_u64(), 0x06C4_5D18_8009_454F);
}

#[test]
fn splitmix64_uniform_is_in_unit_interval_and_uses_53_bits() {
    let mut a = SplitMix64::new(20_260_822);
    let mut b = SplitMix64::new(20_260_822);
    for _ in 0..10_000 {
        let u = a.next_f64();
        assert!((0.0..1.0).contains(&u));
        assert_eq!(u, ((b.next_u64() >> 11) as f64) / 9_007_199_254_740_992.0);
    }
}

#[test]
fn approved_maths() {
    assert_eq!(math::sqrt(4.0), 2.0);
    assert_eq!(math::exp(0.0), 1.0);
}

#[test]
fn normalization_guard_of_the_producer() {
    assert_eq!(guard_normalization(5.0, 2.0), (5.0, 2.0));
    assert_eq!(guard_normalization(f32::NAN, 0.0), (0.0, 1.0));
    assert_eq!(guard_normalization(1.0, 1e-6), (1.0, 1.0));
    assert_eq!(guard_normalization(1.0, f32::INFINITY), (1.0, 1.0));
}

#[test]
fn error_codes_are_the_ones_of_spec_3() {
    assert_eq!(FormatError::Magic.code(), 0x01);
    assert_eq!(FormatError::CrcMismatch.code(), 0x0E);
    assert_eq!(FormatError::PrecisionNotSupported.code(), 0x1B);
    assert_eq!(FormatError::HostMismatch.code(), 0x1C);
    assert_eq!(FormatError::CrcMismatch.to_string(), "E_CRC_MISMATCH (0x0E)");
}

#[test]
fn engine_version_is_packed() {
    assert_eq!(ENGINE_VERSION_PACKED, 0x00_01_00); // 0.1.0
}
