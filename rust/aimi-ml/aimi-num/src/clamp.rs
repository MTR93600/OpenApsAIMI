// AIMI dose core - MTRDIAB
//! `coerceIn`, `coerceAtLeast` and `coerceAtMost`, with the Kotlin rule.
//!
//! Rust `f64::clamp` is not used: it panics when the minimum is above the maximum or when a
//! bound is NaN. Kotlin throws only in the first case, and a NaN value stays NaN.

use crate::error::NumError;

/// `value.coerceIn(minimum, maximum)`.
///
/// Kotlin throws when `minimum > maximum`; this returns [NumError::MinAboveMax]. A NaN value is
/// returned as it is. A NaN bound is not an error: the comparison with it is false.
#[inline]
pub fn coerce_in<T: PartialOrd + Copy>(value: T, minimum: T, maximum: T) -> Result<T, NumError> {
    if minimum > maximum {
        return Err(NumError::MinAboveMax);
    }
    if value < minimum {
        return Ok(minimum);
    }
    if value > maximum {
        return Ok(maximum);
    }
    Ok(value)
}

/// `value.coerceAtLeast(minimum)`. A NaN value stays NaN.
#[inline]
pub fn coerce_at_least<T: PartialOrd + Copy>(value: T, minimum: T) -> T {
    if value < minimum {
        minimum
    } else {
        value
    }
}

/// `value.coerceAtMost(maximum)`. A NaN value stays NaN.
#[inline]
pub fn coerce_at_most<T: PartialOrd + Copy>(value: T, maximum: T) -> T {
    if value > maximum {
        maximum
    } else {
        value
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn coerce_in_bounds_the_value() {
        assert_eq!(coerce_in(5.0, 0.0, 3.0), Ok(3.0));
        assert_eq!(coerce_in(-1.0, 0.0, 3.0), Ok(0.0));
        assert_eq!(coerce_in(2.0, 0.0, 3.0), Ok(2.0));
        assert_eq!(coerce_in(7, 1, 4), Ok(4));
    }

    #[test]
    fn coerce_in_refuses_a_minimum_above_the_maximum() {
        assert_eq!(coerce_in(1.0, 3.0, 0.0), Err(NumError::MinAboveMax));
    }

    #[test]
    fn a_nan_value_stays_nan() {
        assert!(coerce_in(f64::NAN, 0.0, 3.0).is_ok_and(f64::is_nan));
        assert!(coerce_at_least(f64::NAN, 0.0).is_nan());
        assert!(coerce_at_most(f64::NAN, 0.0).is_nan());
    }

    #[test]
    fn a_nan_bound_is_not_an_error() {
        assert_eq!(coerce_in(2.0, f64::NAN, 3.0), Ok(2.0));
        assert_eq!(coerce_in(5.0, f64::NAN, 3.0), Ok(3.0));
    }

    #[test]
    fn one_sided_bounds() {
        assert_eq!(coerce_at_least(-2.0, 0.0), 0.0);
        assert_eq!(coerce_at_least(2.0, 0.0), 2.0);
        assert_eq!(coerce_at_most(2.0, 0.5), 0.5);
    }
}
