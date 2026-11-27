// AIMI dose core - MTRDIAB
//! Number conversions, with the Kotlin rule each one copies.
//!
//! The Rust `as` cast between a float and an integer has the same rule as Kotlin `toInt()` and
//! `toLong()`: it cuts toward zero, NaN gives 0, and a value outside the range gives the nearest
//! limit. The functions below exist so that the dose core names the rule it relies on.

/// `Double.toInt()`: cut toward zero, NaN is 0, out of range gives the `Int` limit.
#[inline]
pub fn to_int(value: f64) -> i32 {
    value as i32
}

/// `Double.toLong()`: cut toward zero, NaN is 0, out of range gives the `Long` limit.
#[inline]
pub fn to_long(value: f64) -> i64 {
    value as i64
}

/// `Float.toInt()`: cut toward zero, NaN is 0, out of range gives the `Int` limit.
#[inline]
pub fn f32_to_int(value: f32) -> i32 {
    value as i32
}

/// `Double.toFloat()`: the nearest `Float`, a half goes to the even one, too large gives infinity.
#[inline]
pub fn to_float(value: f64) -> f32 {
    value as f32
}

/// `Float.toDouble()`: always exact.
#[inline]
pub fn to_double(value: f32) -> f64 {
    f64::from(value)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn to_int_cuts_toward_zero_and_saturates() {
        assert_eq!(to_int(2.9), 2);
        assert_eq!(to_int(-2.9), -2);
        assert_eq!(to_int(f64::NAN), 0);
        assert_eq!(to_int(1e300), i32::MAX);
        assert_eq!(to_int(f64::NEG_INFINITY), i32::MIN);
    }

    #[test]
    fn to_long_saturates() {
        assert_eq!(to_long(f64::INFINITY), i64::MAX);
        assert_eq!(to_long(-1e300), i64::MIN);
        assert_eq!(to_long(f64::NAN), 0);
    }

    #[test]
    fn to_float_keeps_the_nearest_value() {
        assert_eq!(to_float(0.1).to_bits(), 0.1f32.to_bits());
        assert!(to_float(1e300).is_infinite());
        // 0.1f32 is a little above 0.1; widening keeps that exact value.
        assert_eq!(to_double(0.1f32).to_bits(), 0x3FB9_9999_A000_0000);
    }
}
