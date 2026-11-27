// AIMI dose core - MTRDIAB
//! Rounding to a pump step: `Round.roundTo`, `Round.floorTo` and `Round.ceilTo` of
//! `app.aaps.core.interfaces.utils.Round`.
//!
//! The Kotlin code multiplies with integers to get the nearest double to the decimal product
//! (`3 * 0.05` must be `0.15`, not `0.15000000000000002`). To do that it reads the decimal text
//! of the step, `step.toString()`. This file rebuilds the same text rule from the shortest
//! decimal digits of the step, so that the integer and the scale are the ones Kotlin gets.
//!
//! Known limit: Kotlin relies on `Double.toString` giving the shortest text. Old Java runtimes
//! do not always do that for unusual values. The pump steps in use (0.1, 0.05, 0.025, 0.01,
//! 0.001, 0.0001) have the same text everywhere.

use core::fmt::Write;

use crate::error::NumError;
use crate::math;
use crate::round::round_to_long;

/// 2^53: below it a double holds every whole number.
const MAX_EXACT: i64 = 1 << 53;

/// `Round.roundTo(x, step)`: the nearest multiple of `step`.
///
/// Errors where Kotlin throws: `x` is NaN, `x / step` is NaN, or the step has no decimal text.
pub fn round_to(x: f64, step: f64) -> Result<f64, NumError> {
    if x.is_nan() {
        return Err(NumError::NotANumber);
    }
    if x == 0.0 {
        return Ok(0.0);
    }
    let n = round_to_long(x / step)?;
    Ok(match exact_times(n, step)? {
        Some(product) => product,
        None => n as f64 * step,
    })
}

/// `Round.floorTo(x, step)`: the multiple of `step` at or below `x`. A quotient within 1e-9 of a
/// whole number is taken as that whole number.
pub fn floor_to(x: f64, step: f64) -> Result<f64, NumError> {
    if x == 0.0 {
        return Ok(0.0);
    }
    let q = x / step;
    let nearest = round_to_long(q)?;
    let n = if math::abs(q - nearest as f64) < 1e-9 { nearest } else { math::floor(q) as i64 };
    Ok(match exact_times(n, step)? {
        Some(product) => product,
        None => {
            let plain = n as f64 * step;
            if plain > x {
                x
            } else {
                plain
            }
        }
    })
}

/// `Round.ceilTo(x, step)`: the multiple of `step` at or above `x`. A quotient within 1e-9 of a
/// whole number is taken as that whole number.
pub fn ceil_to(x: f64, step: f64) -> Result<f64, NumError> {
    if x == 0.0 {
        return Ok(0.0);
    }
    let q = x / step;
    let nearest = round_to_long(q)?;
    let n = if math::abs(q - nearest as f64) < 1e-9 { nearest } else { math::ceil(q) as i64 };
    Ok(match exact_times(n, step)? {
        Some(product) => product,
        None => {
            let plain = n as f64 * step;
            if plain < x {
                x
            } else {
                plain
            }
        }
    })
}

/// `Round.exactTimes(x, step)`: `x * step` as the nearest double to the decimal product, or
/// `None` when the integer product would not be exact (the caller then uses the plain product).
fn exact_times(x: i64, step: f64) -> Result<Option<f64>, NumError> {
    let (unscaled, scale) = java_decimal(step)?;
    if unscaled != 0 && x.wrapping_abs() > MAX_EXACT / unscaled.wrapping_abs() {
        return Ok(None);
    }
    let product = x.wrapping_mul(unscaled);
    Ok(Some(if scale >= 0 {
        product as f64 / math::pow(10.0, f64::from(scale))
    } else {
        product as f64 * math::pow(10.0, f64::from(-scale))
    }))
}

/// The step as `unscaled / 10^scale`, read the way Kotlin reads `step.toString()`.
///
/// Java writes a double in plain form from 1e-3 up to 1e7, always with one digit or more after
/// the point (`0.05`, `100.0`), and in the form `d.ddE-n` outside (`1.0E-4`). The count of
/// digits after the point is part of the result: `1.0E-4` is `10 / 10^5`, not `1 / 10^4`. Both
/// are the same number, but the overflow test of `exactTimes` sees the larger integer.
fn java_decimal(step: f64) -> Result<(i64, i32), NumError> {
    if !step.is_finite() {
        return Err(NumError::BadStep);
    }
    let shortest = Shortest::of(step)?;
    let digits = shortest.digits;
    let count = shortest.count;
    let exponent = shortest.exponent;

    let scientific = !(-3..7).contains(&exponent);
    let (magnitude, scale) = if scientific {
        if count == 1 {
            (times_ten(digits, 1)?, 1 - exponent)
        } else {
            (digits, (count - 1) - exponent)
        }
    } else if exponent >= 0 {
        let whole_len = exponent + 1;
        if count <= whole_len {
            // No digit after the point: Java adds ".0".
            (times_ten(digits, (whole_len - count) + 1)?, 1)
        } else {
            (digits, count - whole_len)
        }
    } else {
        (digits, (-exponent - 1) + count)
    };
    Ok((if shortest.negative { magnitude.wrapping_neg() } else { magnitude }, scale))
}

fn times_ten(value: i64, times: i32) -> Result<i64, NumError> {
    let mut out = value;
    for _ in 0..times {
        out = out.checked_mul(10).ok_or(NumError::BadStep)?;
    }
    Ok(out)
}

/// The shortest decimal digits of a finite double: `digits` holds them as one integer (at most
/// 17 digits), the value is `d.ddd * 10^exponent`.
struct Shortest {
    negative: bool,
    digits: i64,
    count: i32,
    exponent: i32,
}

impl Shortest {
    fn of(value: f64) -> Result<Self, NumError> {
        // "{:e}" writes the shortest digits that read back as the same double, e.g. "5e-2",
        // "1.0000000000000002e-2", "-2.5e-1". The longest text is 24 bytes.
        let mut text = Text::new();
        write!(text, "{value:e}").map_err(|_| NumError::BadStep)?;

        let mut negative = false;
        let mut digits: i64 = 0;
        let mut count: i32 = 0;
        let mut exponent: i32 = 0;
        let mut exponent_negative = false;
        let mut in_exponent = false;
        for &byte in text.bytes() {
            match byte {
                b'-' if in_exponent => exponent_negative = true,
                b'-' => negative = true,
                b'.' => {}
                b'e' => in_exponent = true,
                b'0'..=b'9' if in_exponent => {
                    exponent = exponent.checked_mul(10).and_then(|e| e.checked_add(i32::from(byte - b'0'))).ok_or(NumError::BadStep)?;
                }
                b'0'..=b'9' => {
                    digits = digits.checked_mul(10).and_then(|d| d.checked_add(i64::from(byte - b'0'))).ok_or(NumError::BadStep)?;
                    count += 1;
                }
                _ => return Err(NumError::BadStep),
            }
        }
        if count == 0 {
            return Err(NumError::BadStep);
        }
        Ok(Shortest { negative, digits, count, exponent: if exponent_negative { -exponent } else { exponent } })
    }
}

/// A small fixed text buffer, so that formatting needs no heap.
struct Text {
    buffer: [u8; 32],
    len: usize,
}

impl Text {
    fn new() -> Self {
        Text { buffer: [0; 32], len: 0 }
    }

    fn bytes(&self) -> &[u8] {
        self.buffer.get(..self.len).unwrap_or(&[])
    }
}

impl Write for Text {
    fn write_str(&mut self, s: &str) -> core::fmt::Result {
        let end = self.len.checked_add(s.len()).ok_or(core::fmt::Error)?;
        let target = self.buffer.get_mut(self.len..end).ok_or(core::fmt::Error)?;
        target.copy_from_slice(s.as_bytes());
        self.len = end;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn java_decimal_reads_plain_steps() {
        assert_eq!(java_decimal(0.05), Ok((5, 2)));
        assert_eq!(java_decimal(0.1), Ok((1, 1)));
        assert_eq!(java_decimal(0.025), Ok((25, 3)));
        assert_eq!(java_decimal(0.001), Ok((1, 3)));
        // Java writes "1.0", "100.0" and "12.5".
        assert_eq!(java_decimal(1.0), Ok((10, 1)));
        assert_eq!(java_decimal(100.0), Ok((1000, 1)));
        assert_eq!(java_decimal(12.5), Ok((125, 1)));
        assert_eq!(java_decimal(0.0), Ok((0, 1)));
        assert_eq!(java_decimal(-0.05), Ok((-5, 2)));
    }

    #[test]
    fn java_decimal_reads_scientific_steps() {
        // Java writes "1.0E-4", "2.5E-5" and "1.0E7".
        assert_eq!(java_decimal(0.0001), Ok((10, 5)));
        assert_eq!(java_decimal(0.000025), Ok((25, 6)));
        assert_eq!(java_decimal(1e7), Ok((10, -6)));
    }

    #[test]
    fn java_decimal_refuses_non_finite_steps() {
        assert_eq!(java_decimal(f64::NAN), Err(NumError::BadStep));
        assert_eq!(java_decimal(f64::INFINITY), Err(NumError::BadStep));
    }

    #[test]
    fn round_to_gives_the_decimal_product() {
        // The plain products are 0.15000000000000002 and 0.6000000000000001.
        assert_eq!(round_to(0.15, 0.05), Ok(0.15));
        assert_eq!(round_to(0.6, 0.05), Ok(0.6));
        assert_eq!(round_to(0.149, 0.05), Ok(0.15));
        assert_eq!(round_to(0.124, 0.05), Ok(0.1));
        assert_eq!(round_to(0.0003, 0.0001), Ok(0.0003));
        assert_eq!(round_to(-0.33, 0.1), Ok(-0.3));
        assert_eq!(round_to(7.0, 1.0), Ok(7.0));
    }

    #[test]
    fn round_to_sends_a_half_toward_plus_infinity() {
        assert_eq!(round_to(0.125, 0.05), Ok(0.15));
        assert_eq!(round_to(-0.125, 0.05), Ok(-0.1));
    }

    #[test]
    fn round_to_edges() {
        assert_eq!(round_to(0.0, 0.05), Ok(0.0));
        assert_eq!(round_to(f64::NAN, 0.05), Err(NumError::NotANumber));
        assert_eq!(round_to(1.0, f64::NAN), Err(NumError::NotANumber));
        assert_eq!(round_to(1.0, f64::INFINITY), Err(NumError::BadStep));
    }

    #[test]
    fn floor_to_snaps_a_quotient_just_below_a_whole_number() {
        // 0.15 / 0.05 is 2.9999999999999996.
        assert_eq!(floor_to(0.15, 0.05), Ok(0.15));
        assert_eq!(floor_to(0.19, 0.05), Ok(0.15));
        assert_eq!(floor_to(0.2, 0.05), Ok(0.2));
        assert_eq!(floor_to(-0.12, 0.05), Ok(-0.15));
        assert_eq!(floor_to(0.0, 0.05), Ok(0.0));
    }

    #[test]
    fn ceil_to_snaps_a_quotient_just_above_a_whole_number() {
        // 0.07 / 0.01 is 7.000000000000001.
        assert_eq!(ceil_to(0.07, 0.01), Ok(0.07));
        assert_eq!(ceil_to(0.071, 0.01), Ok(0.08));
        assert_eq!(ceil_to(0.11, 0.05), Ok(0.15));
        assert_eq!(ceil_to(-0.12, 0.05), Ok(-0.1));
    }

    #[test]
    fn a_step_with_a_float_tail_falls_back_to_the_plain_product() {
        // 0.05 * 0.2 is 0.010000000000000002. Its integer is too large for an exact product.
        let step = 0.05 * 0.2;
        assert_eq!(step, 0.010000000000000002);
        assert_eq!(exact_times(1000, step), Ok(None));
        assert_eq!(round_to(10.0, step), Ok(1000.0 * step));
    }

    #[test]
    fn floor_and_ceil_never_cross_x_on_the_plain_product() {
        let step = 0.05 * 0.2;
        let x = 10.0;
        assert!(floor_to(x, step).is_ok_and(|v| v <= x));
        assert!(ceil_to(x, step).is_ok_and(|v| v >= x));
    }
}
