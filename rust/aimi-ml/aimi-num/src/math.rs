// AIMI dose core - MTRDIAB
//! The approved maths functions of the dose core. All come from the `libm` crate, so the result
//! is the same on every target. Rust `std` maths is not used: it calls the system library, and
//! the system library is not the same on Android, iOS and the watch.
//!
//! This list is the list the Kotlin dose path uses today: `exp`, `ln`, `pow`, `sqrt`, `acos`,
//! `floor`, `ceil`, `abs`. A new function needs a line here first.

/// `kotlin.math.exp(Double)`.
#[inline]
pub fn exp(x: f64) -> f64 {
    libm::exp(x)
}

/// `kotlin.math.ln(Double)`.
#[inline]
pub fn ln(x: f64) -> f64 {
    libm::log(x)
}

/// `Double.pow(Double)` and `kotlin.math.pow`, with the Java rule.
///
/// Java and C do not agree on two cases, and Android follows Java:
/// - a NaN exponent gives NaN (C gives 1 when the base is 1);
/// - a base of 1 or -1 with an infinite exponent gives NaN (C gives 1).
///
/// Kotlin/Native calls the C `pow`, so it gives the C answer there.
#[inline]
pub fn pow(base: f64, exponent: f64) -> f64 {
    if exponent.is_nan() {
        return f64::NAN;
    }
    if exponent.is_infinite() && libm::fabs(base) == 1.0 {
        return f64::NAN;
    }
    libm::pow(base, exponent)
}

/// `kotlin.math.sqrt(Double)`. Exact by the IEEE 754 rule on every target.
#[inline]
pub fn sqrt(x: f64) -> f64 {
    libm::sqrt(x)
}

/// `kotlin.math.acos(Double)`.
#[inline]
pub fn acos(x: f64) -> f64 {
    libm::acos(x)
}

/// `kotlin.math.floor(Double)`.
#[inline]
pub fn floor(x: f64) -> f64 {
    libm::floor(x)
}

/// `kotlin.math.ceil(Double)`.
#[inline]
pub fn ceil(x: f64) -> f64 {
    libm::ceil(x)
}

/// `kotlin.math.abs(Double)`.
#[inline]
pub fn abs(x: f64) -> f64 {
    libm::fabs(x)
}

/// `kotlin.math.exp(Float)` with the JVM rule: the value is computed as a `Double` and then
/// narrowed. Kotlin/Native calls the C `expf` here, which can differ in the last bit; the JVM
/// rule is the reference because it is what Android does today.
#[inline]
pub fn exp_f32(x: f32) -> f32 {
    libm::exp(f64::from(x)) as f32
}

/// `Float.pow(Float)` with the JVM rule: computed as a `Double`, then narrowed.
#[inline]
pub fn pow_f32(base: f32, exponent: f32) -> f32 {
    libm::pow(f64::from(base), f64::from(exponent)) as f32
}

/// `kotlin.math.sqrt(Float)`. Narrowing the `Double` root gives the exact `Float` root.
#[inline]
pub fn sqrt_f32(x: f32) -> f32 {
    libm::sqrtf(x)
}

/// `kotlin.math.ln(Float)` with the JVM rule: computed as a `Double`, then narrowed.
#[inline]
pub fn ln_f32(x: f32) -> f32 {
    libm::log(f64::from(x)) as f32
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pow_follows_java_where_java_and_c_differ() {
        assert!(pow(1.0, f64::NAN).is_nan());
        assert!(pow(1.0, f64::INFINITY).is_nan());
        assert!(pow(-1.0, f64::NEG_INFINITY).is_nan());
    }

    #[test]
    fn pow_ordinary_cases() {
        assert_eq!(pow(10.0, 2.0), 100.0);
        assert_eq!(pow(10.0, -2.0), 0.01);
        assert_eq!(pow(2.0, 0.5), sqrt(2.0));
        assert_eq!(pow(f64::NAN, 0.0), 1.0);
        assert_eq!(pow(2.0, f64::INFINITY), f64::INFINITY);
    }
}
