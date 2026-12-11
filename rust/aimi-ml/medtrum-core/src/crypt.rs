// Medtrum driver core - MTRDIAB
//! The key made from the pump serial number, and the decoding of a serial number.
//! Kotlin: class `Crypt` in `encryption/Crypt.kt`.
//!
//! Kotlin does all of this with `Long` (64 bits, signed), and a serial number is a `Long` there.
//! This file uses `i64` in the same places, so that the result is the same for EVERY 64-bit
//! input, not only for the 32-bit values a real pump gives. `Crypt.generateRandomToken` is not
//! here: it needs a random source, it is not a pure function.

use crate::tables::{INVERSE_S_BOX, S_BOX};

/// Kotlin: `MED_CIPHER`.
const MED_CIPHER: i64 = 1_344_751_489;

/// The key that the authorize command sends, made from the pump serial number.
///
/// Kotlin: `Crypt.keyGen(input: Long): Long`. The result is always in `0..=u32::MAX`, because
/// the last step builds it from 4 bytes without a sign.
#[must_use]
pub fn key_gen(serial: i64) -> i64 {
    let key = random_gen(random_gen(MED_CIPHER ^ serial));
    simple_crypt(key)
}

/// Decodes a serial number to the number that tells the pump model.
///
/// Kotlin: `Crypt.simpleDecrypt(inputData: Long): Long`. Only the low 32 bits of the input are
/// used. The result CAN BE NEGATIVE: see the comment in the loop.
#[must_use]
pub fn simple_decrypt(input: i64) -> i64 {
    let mut temp = input;
    for _ in 0..32 {
        let changed = change_by_table(temp, &INVERSE_S_BOX);
        // Kotlin: `rotatoRight(x, 32, 1) = (x ushr 1 or (x shl 31)).toInt()`. `x` is 0..2^32-1
        // here, so the low 32 bits of that `Long` are a 32-bit rotation to the right by 1.
        let rotated = changed.rotate_right(1);
        // Kotlin sign: the rotation result is an `Int`, and `.toLong()` EXTENDS ITS SIGN. When
        // bit 31 is set, `temp` is a negative `Long`. The next round reads only the low 4 bytes,
        // so the sign changes nothing inside the loop, but it stays in the value that is returned.
        temp = i64::from(rotated as i32);
    }
    // MED_CIPHER has bit 31 clear, so a negative `temp` gives a negative result.
    temp ^ MED_CIPHER
}

/// Kotlin: `simpleCrypt`.
fn simple_crypt(input: i64) -> i64 {
    let mut temp = input ^ MED_CIPHER;
    for _ in 0..32 {
        temp = i64::from(change_by_table(rotate_left_1_of_long(temp), &S_BOX));
    }
    temp
}

/// Kotlin: `randomGen`. The Lehmer generator step (16807, Schrage's method), in 64-bit signed
/// arithmetic and with no reduction of the input first.
fn random_gen(input: i64) -> i64 {
    const A: i64 = 16807;
    const Q: i64 = 127_773;
    const R: i64 = 2836;
    // Kotlin sign: `Long / Int` rounds toward zero, also for a negative input. Rust `/` on
    // `i64` does the same. The divisor is a positive constant, so this cannot panic.
    let tmp1 = input / Q;
    // `input - tmp1 * Q` is the remainder, between -Q and Q, so nothing overflows here for any
    // input. The wrapping operations are what Kotlin `Long` does anyway, and they cannot panic.
    let mut ret = input.wrapping_sub(tmp1.wrapping_mul(Q)).wrapping_mul(A).wrapping_sub(tmp1.wrapping_mul(R));
    // Kotlin sign: one addition only. For an input far outside 0..2^31 the result can stay
    // negative; it is kept as it is.
    if ret < 0 {
        ret = ret.wrapping_add(2_147_483_647);
    }
    ret
}

/// Kotlin: `rotatoLeft(x, 32, 1) = (x shl 1) or (x ushr 31)` on a 64-bit `Long`.
///
/// Kotlin sign: this is NOT a 32-bit rotation when `x` has bits above bit 31 (a first value
/// that is negative or larger than 2^32). `ushr` is the shift without sign, so bits 32..62 of
/// `x` come down into bits 1..31 of the result. The caller keeps the low 32 bits. From the
/// second round on `x` is 0..2^32-1, and then this is the plain 32-bit rotation.
fn rotate_left_1_of_long(x: i64) -> i64 {
    let bits = x as u64;
    ((bits << 1) | (bits >> 31)) as i64
}

/// Kotlin: `changeByTable`. Each of the low 4 bytes of `input` is replaced by its table entry.
///
/// Kotlin sign: `inputData.toByteArray(4)` keeps the low 4 bytes, low byte first; each `Byte` is
/// signed and gets `+ 256` when negative, to make an index 0..=255; `results.toLong()` joins the
/// 4 new bytes with `and 0xFF`, so the result has no sign: 0..2^32-1. Here: `u32` all the way.
fn change_by_table(input: i64, table: &[u8; 256]) -> u32 {
    // `as u32` keeps the low 32 bits, also for a negative value.
    let bytes = (input as u32).to_le_bytes();
    u32::from_le_bytes(bytes.map(|byte| table_entry(table, byte)))
}

// A `u8` index into a table of 256 entries cannot be out of range, and the compiler knows it.
#[allow(clippy::indexing_slicing)]
#[inline]
fn table_entry(table: &[u8; 256], index: u8) -> u8 {
    table[usize::from(index)]
}
