// AIMI dose core - MTRDIAB
//! The rounding rules of the Kotlin dose path. There are several, and they do not agree on a
//! halfway value, so each one has its own function here. Rust `f64::round` (a half goes away
//! from zero) matches none of them and must not be used in the dose core.
//!
//! | Kotlin | Halfway value | NaN | Function |
//! |---|---|---|---|
//! | `AimiTickPolicyMath.aimiMathRoundToLong`, Java `Math.round` | toward +infinity | 0 | [java_round] |
//! | `kotlin.math.round` | to the even neighbour | NaN | [round_half_even] |
//! | `Double.roundToLong()` | toward +infinity | throws | [round_to_long] |
//! | `Double.roundToInt()` | toward +infinity | throws | [round_to_int] |

use crate::error::NumError;
use crate::math;

/// Java `Math.round(double)`, the bit algorithm of OpenJDK, as copied in Kotlin by
/// `AimiTickPolicyMath.aimiMathRoundToLong`.
///
/// A halfway value goes toward +infinity: `-1.5` gives `-1`, `2.5` gives `3`. NaN gives 0.
/// Infinity and values outside the range give the `i64` limit.
pub fn java_round(value: f64) -> i64 {
    const EXP_BIT_MASK: i64 = 0x7FF0_0000_0000_0000;
    const SIGNIF_BIT_MASK: i64 = 0x000F_FFFF_FFFF_FFFF;
    const SIGNIFICAND_WIDTH: i64 = 53;
    const EXP_BIAS: i64 = 1023;

    let bits = value.to_bits() as i64;
    let biased_exp = (bits & EXP_BIT_MASK) >> (SIGNIFICAND_WIDTH - 1);
    let shift = (SIGNIFICAND_WIDTH - 2 + EXP_BIAS) - biased_exp;
    if (shift & -64) == 0 {
        // shift is 0..=63 here.
        let mut magnitude = (bits & SIGNIF_BIT_MASK) | (SIGNIF_BIT_MASK + 1);
        if bits < 0 {
            magnitude = -magnitude;
        }
        ((magnitude >> (shift as u32)) + 1) >> 1
    } else {
        value as i64
    }
}

/// Java `Math.round(float)`: the same algorithm on 32 bits. NaN gives 0.
pub fn java_round_f32(value: f32) -> i32 {
    const EXP_BIT_MASK: i32 = 0x7F80_0000;
    const SIGNIF_BIT_MASK: i32 = 0x007F_FFFF;
    const SIGNIFICAND_WIDTH: i32 = 24;
    const EXP_BIAS: i32 = 127;

    let bits = value.to_bits() as i32;
    let biased_exp = (bits & EXP_BIT_MASK) >> (SIGNIFICAND_WIDTH - 1);
    let shift = (SIGNIFICAND_WIDTH - 2 + EXP_BIAS) - biased_exp;
    if (shift & -32) == 0 {
        // shift is 0..=31 here.
        let mut magnitude = (bits & SIGNIF_BIT_MASK) | (SIGNIF_BIT_MASK + 1);
        if bits < 0 {
            magnitude = -magnitude;
        }
        ((magnitude >> (shift as u32)) + 1) >> 1
    } else {
        value as i32
    }
}

/// `kotlin.math.round(Double)`: a halfway value goes to the even neighbour, so `2.5` gives `2.0`
/// and `-1.5` gives `-2.0`. NaN and infinity come back as they are.
#[inline]
pub fn round_half_even(value: f64) -> f64 {
    libm::rint(value)
}

/// `Double.roundToLong()`: [java_round], but Kotlin throws on NaN.
#[inline]
pub fn round_to_long(value: f64) -> Result<i64, NumError> {
    if value.is_nan() {
        return Err(NumError::NotANumber);
    }
    Ok(java_round(value))
}

/// `Double.roundToInt()`: Kotlin throws on NaN, and a value outside the `Int` range gives the
/// `Int` limit.
#[inline]
pub fn round_to_int(value: f64) -> Result<i32, NumError> {
    if value.is_nan() {
        return Err(NumError::NotANumber);
    }
    if value > f64::from(i32::MAX) {
        return Ok(i32::MAX);
    }
    if value < f64::from(i32::MIN) {
        return Ok(i32::MIN);
    }
    Ok(java_round(value) as i32)
}

/// `Float.roundToInt()`: [java_round_f32], but Kotlin throws on NaN.
#[inline]
pub fn f32_round_to_int(value: f32) -> Result<i32, NumError> {
    if value.is_nan() {
        return Err(NumError::NotANumber);
    }
    Ok(java_round_f32(value))
}

/// `AimiTickPolicyMath.round(value, digits)`: rounds to a number of decimal places with
/// [java_round]. NaN and infinity come back as they are.
pub fn round_digits(value: f64, digits: i32) -> f64 {
    if !value.is_finite() {
        return value;
    }
    let scale = math::pow(10.0, f64::from(digits));
    java_round(value * scale) as f64 / scale
}

/// `AimiTickPolicyMath.roundBasal(value)`: two decimal places, and a negative value gives 0.
/// NaN gives 0, as in Kotlin (`NaN < 0.0` is false, then [java_round] of NaN is 0).
pub fn round_basal(value: f64) -> f64 {
    let safe = if value < 0.0 { 0.0 } else { value };
    java_round(safe * 100.0) as f64 / 100.0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn java_round_sends_a_half_toward_plus_infinity() {
        assert_eq!(java_round(0.5), 1);
        assert_eq!(java_round(1.5), 2);
        assert_eq!(java_round(2.5), 3);
        assert_eq!(java_round(-0.5), 0);
        assert_eq!(java_round(-1.5), -1);
        assert_eq!(java_round(-2.5), -2);
    }

    #[test]
    fn java_round_ordinary_values() {
        assert_eq!(java_round(0.0), 0);
        assert_eq!(java_round(-0.0), 0);
        assert_eq!(java_round(1.4999999999999998), 1);
        assert_eq!(java_round(-1.5000000000000002), -2);
        assert_eq!(java_round(123456.7), 123457);
        // The largest double below 0.5 must not round up (the old "floor(x + 0.5)" bug).
        assert_eq!(java_round(0.49999999999999994), 0);
        // Above 2^52 every double is a whole number.
        assert_eq!(java_round(4503599627370497.0), 4503599627370497);
    }

    #[test]
    fn java_round_special_values() {
        assert_eq!(java_round(f64::NAN), 0);
        assert_eq!(java_round(f64::INFINITY), i64::MAX);
        assert_eq!(java_round(f64::NEG_INFINITY), i64::MIN);
        assert_eq!(java_round(1e19), i64::MAX);
        assert_eq!(java_round(-1e19), i64::MIN);
        assert_eq!(java_round(5e-324), 0);
    }

    #[test]
    fn java_round_f32_matches_the_double_rule() {
        assert_eq!(java_round_f32(2.5), 3);
        assert_eq!(java_round_f32(-2.5), -2);
        assert_eq!(java_round_f32(-1.5), -1);
        assert_eq!(java_round_f32(0.49999997), 0);
        assert_eq!(java_round_f32(f32::NAN), 0);
        assert_eq!(java_round_f32(f32::INFINITY), i32::MAX);
        assert_eq!(java_round_f32(-3e9), i32::MIN);
    }

    #[test]
    fn half_even_goes_to_the_even_neighbour() {
        assert_eq!(round_half_even(0.5), 0.0);
        assert_eq!(round_half_even(1.5), 2.0);
        assert_eq!(round_half_even(2.5), 2.0);
        assert_eq!(round_half_even(-1.5), -2.0);
        assert_eq!(round_half_even(-2.5), -2.0);
        assert_eq!(round_half_even(2.4), 2.0);
        assert!(round_half_even(f64::NAN).is_nan());
        assert_eq!(round_half_even(f64::INFINITY), f64::INFINITY);
    }

    #[test]
    fn the_two_rules_differ_on_a_negative_half() {
        assert_eq!(java_round(-1.5), -1);
        assert_eq!(round_half_even(-1.5), -2.0);
    }

    #[test]
    fn round_to_long_and_int_refuse_nan() {
        assert_eq!(round_to_long(f64::NAN), Err(NumError::NotANumber));
        assert_eq!(round_to_int(f64::NAN), Err(NumError::NotANumber));
        assert_eq!(f32_round_to_int(f32::NAN), Err(NumError::NotANumber));
        assert_eq!(round_to_long(-1.5), Ok(-1));
        assert_eq!(f32_round_to_int(2.5), Ok(3));
    }

    #[test]
    fn round_to_int_saturates() {
        assert_eq!(round_to_int(3e9), Ok(i32::MAX));
        assert_eq!(round_to_int(-3e9), Ok(i32::MIN));
        assert_eq!(round_to_int(f64::INFINITY), Ok(i32::MAX));
        assert_eq!(round_to_int(2147483647.4), Ok(i32::MAX));
        assert_eq!(round_to_int(-7.5), Ok(-7));
    }

    #[test]
    fn round_digits_uses_the_java_rule() {
        assert_eq!(round_digits(1.2345, 2), 1.23);
        assert_eq!(round_digits(-0.125, 2), -0.12);
        assert_eq!(round_digits(0.125, 2), 0.13);
        assert_eq!(round_digits(42.0, 0), 42.0);
        // 1.005 is stored a little below 1.005, so it rounds down.
        assert_eq!(round_digits(1.005, 2), 1.0);
    }

    #[test]
    fn round_digits_passes_non_finite_values_through() {
        assert!(round_digits(f64::NAN, 2).is_nan());
        assert_eq!(round_digits(f64::INFINITY, 2), f64::INFINITY);
        assert_eq!(round_digits(f64::NEG_INFINITY, 2), f64::NEG_INFINITY);
    }

    #[test]
    fn round_basal_floors_negative_values_at_zero() {
        assert_eq!(round_basal(-0.3), 0.0);
        assert_eq!(round_basal(0.456), 0.46);
        assert_eq!(round_basal(0.455), 0.46);
        assert_eq!(round_basal(f64::NAN), 0.0);
    }

    #[test]
    fn round_basal_keeps_the_kotlin_saturation_on_infinity() {
        // Kotlin gives Long.MAX_VALUE / 100.0 here. The copy keeps it; the caller must guard.
        assert_eq!(round_basal(f64::INFINITY), i64::MAX as f64 / 100.0);
    }
}
