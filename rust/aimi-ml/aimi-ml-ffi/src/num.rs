// AIMI dose core - MTRDIAB
//! C exports of the maths functions of the dose path (`aimi_num::math`).
//!
//! Kotlin/Native calls the maths library of the operating system for `exp`, `ln`, `pow` and
//! `acos`, and that library does not give the same last bit as Java. The Kotlin dose path on iOS
//! calls these exports instead, so that iOS, Android and the watch compute with one code.
//!
//! These functions are pure: no state, no error code, no panic. So they have no `catch_unwind`.

/// `aimi_num::math::exp`.
#[no_mangle]
pub extern "C" fn aimi_num_exp(x: f64) -> f64 {
    aimi_num::math::exp(x)
}

/// `aimi_num::math::ln`.
#[no_mangle]
pub extern "C" fn aimi_num_ln(x: f64) -> f64 {
    aimi_num::math::ln(x)
}

/// `aimi_num::math::pow`, with the Java rule where Java and C differ.
#[no_mangle]
pub extern "C" fn aimi_num_pow(base: f64, exponent: f64) -> f64 {
    aimi_num::math::pow(base, exponent)
}

/// `aimi_num::math::acos`.
#[no_mangle]
pub extern "C" fn aimi_num_acos(x: f64) -> f64 {
    aimi_num::math::acos(x)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_exports_are_the_aimi_num_functions() {
        assert_eq!(aimi_num_exp(1.0).to_bits(), aimi_num::math::exp(1.0).to_bits());
        assert_eq!(aimi_num_ln(2.5).to_bits(), aimi_num::math::ln(2.5).to_bits());
        assert_eq!(aimi_num_pow(10.0, -5.0).to_bits(), aimi_num::math::pow(10.0, -5.0).to_bits());
        assert_eq!(aimi_num_acos(0.5).to_bits(), aimi_num::math::acos(0.5).to_bits());
        assert!(aimi_num_pow(1.0, f64::NAN).is_nan());
    }
}
