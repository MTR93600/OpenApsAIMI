// Medtrum driver core - MTRDIAB
//! Numbers in the byte order of the pump: the lowest byte first.
//! Kotlin: `extension/ByteArrayExtension.kt`.
//!
//! The other way (Kotlin `toByteArray(n)` of `LongExtension.kt` and `IntExtension.kt`) has no
//! function here: each command takes its numbers in a type of the right size and writes them with
//! `to_le_bytes`.

/// The number in `count` bytes of `data` from position `at`, lowest byte first.
/// Kotlin: `data.copyOfRange(at, at + count).toLong()`, and `toInt()` for up to 3 bytes.
///
/// `None` when the bytes are not all there, where Kotlin throws. `count` is at most 8, as in
/// Kotlin (`toLong` refuses more); a larger `count` gives `None`.
///
/// Kotlin sign: `toLong()` of 8 bytes and `toInt()` of 4 bytes can be negative in Kotlin. Here
/// the result has no sign. The packet code only uses `toInt()` for 1 to 3 bytes and `toLong()`
/// for up to 5 bytes, where both sides agree.
#[must_use]
pub fn le_uint(data: &[u8], at: usize, count: usize) -> Option<u64> {
    if count > 8 {
        return None;
    }
    let end = at.checked_add(count)?;
    let part = data.get(at..end)?;
    let mut value = 0u64;
    for (index, &byte) in part.iter().enumerate() {
        value |= u64::from(byte) << (8 * index);
    }
    Some(value)
}

pub(crate) fn u8_at(data: &[u8], at: usize) -> Option<u8> {
    data.get(at).copied()
}

pub(crate) fn u16_at(data: &[u8], at: usize) -> Option<u16> {
    // Two bytes always fit.
    le_uint(data, at, 2).map(|value| value as u16)
}

pub(crate) fn u32_at(data: &[u8], at: usize) -> Option<u32> {
    // Four bytes always fit.
    le_uint(data, at, 4).map(|value| value as u32)
}
