// AIMI dose core - MTRDIAB
//! The cases where the Kotlin number code throws.

/// A number operation that Kotlin refuses with an exception.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum NumError {
    /// The value is NaN where Kotlin throws (`roundToInt`, `roundToLong`, `Round.roundTo`).
    NotANumber,
    /// `coerceIn` was called with a minimum above the maximum.
    MinAboveMax,
    /// The step is NaN or infinite, so it has no decimal text.
    BadStep,
}
