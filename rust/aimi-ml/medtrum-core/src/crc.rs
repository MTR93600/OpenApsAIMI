// Medtrum driver core - MTRDIAB
//! The checksum of a Medtrum packet. Kotlin: `CrcUtils.calcCrc8` in `util/CrcUtil.kt`.

use crate::tables::CRC8_TABLE;

/// The CRC8 of `data`. The start value is 0, and the CRC8 of no bytes is 0.
///
/// Kotlin: `calcCrc8(value, size)`. Every Kotlin caller gives the full array, so this function
/// takes the slice only.
#[must_use]
pub fn crc8(data: &[u8]) -> u8 {
    crc8_update(0, data)
}

/// Goes on with a checksum: `crc` is the value so far, `data` the next bytes.
///
/// `crc8_update(crc8(a), b)` is the CRC8 of `a` followed by `b`. With this, a caller can check
/// bytes that are not in one slice, without a copy.
#[must_use]
pub fn crc8_update(crc: u8, data: &[u8]) -> u8 {
    let mut crc = crc;
    for &byte in data {
        crc = table_entry(byte ^ crc);
    }
    crc
}

/// Kotlin reads the signed `Byte` as `UByte` before the xor (`value[i].toUByte() xor crc8`), so
/// the index is 0..=255. In Rust the bytes are `u8` from the start: the same index.
// A `u8` index into a table of 256 entries cannot be out of range, and the compiler knows it.
#[allow(clippy::indexing_slicing)]
#[inline]
fn table_entry(index: u8) -> u8 {
    CRC8_TABLE[usize::from(index)]
}
