// Medtrum driver core - MTRDIAB
//! The number rules of the Kotlin driver, written out by hand.
//!
//! The pump counts insulin in steps of 0.05 U (and 0.05 U/h for a rate). The Kotlin code goes
//! from units to steps with `round(units / 0.05).toInt()` and back with `steps * 0.05`, both in
//! 64-bit floating point. This module does the same operations in the same order and width, so
//! that every result has the same bits.
//!
//! Only `+ - * /`, comparisons and casts are used. There is no maths library here.
//!
//! The checked way from units to steps is in [`crate::Units::to_steps`].

/// One step of the pump in units of insulin. Kotlin: the literal `0.05` of the packet classes.
pub const UNITS_PER_STEP: f64 = 0.05;

/// 2^52. A `f64` of this size or more has no digits after the point.
const TWO_POW_52: f64 = 4_503_599_627_370_496.0;

/// Kotlin `x.toInt()` for a `Double`: the digits after the point are cut, a value outside
/// `Int` becomes the nearest end of `Int`, and NaN becomes 0.
///
/// A Rust `as` cast from `f64` to `i32` has the same three rules.
#[must_use]
pub fn kotlin_to_int(x: f64) -> i32 {
    x as i32
}

/// Kotlin `round(x).toInt()`, with `round` of `kotlin.math`.
///
/// `kotlin.math.round` goes to the nearest whole number, and a value exactly in the middle goes
/// to the EVEN one: 0.5 gives 0, 1.5 gives 2, 2.5 gives 2, -0.5 gives 0, -1.5 gives -2. This is
/// not the school rule (half up). Then `toInt()` as in [`kotlin_to_int`].
#[must_use]
pub fn kotlin_round_to_int(x: f64) -> i32 {
    if x.is_nan() {
        return 0;
    }
    if x >= TWO_POW_52 || x <= -TWO_POW_52 {
        // Already a whole number, or infinite. `round` gives it back and `toInt` cuts it.
        return x as i32;
    }
    // Under 2^52 the cast is exact, and so is the subtraction: `rest` is the part after the
    // point, with the sign of `x`.
    let whole = x as i64;
    let rest = x - whole as f64;
    let even = whole & 1 == 0;
    let rounded = if rest > 0.5 {
        whole + 1
    } else if rest < -0.5 {
        whole - 1
    } else if rest == 0.5 {
        if even {
            whole
        } else {
            whole + 1
        }
    } else if rest == -0.5 {
        if even {
            whole
        } else {
            whole - 1
        }
    } else {
        whole
    };
    match i32::try_from(rounded) {
        Ok(value) => value,
        Err(_) if rounded < 0 => i32::MIN,
        Err(_) => i32::MAX,
    }
}

/// Pump steps to units of insulin (or units per hour). Kotlin: `steps * 0.05` with an `Int`.
#[must_use]
pub fn steps_to_units(steps: u32) -> f64 {
    f64::from(steps) * UNITS_PER_STEP
}
