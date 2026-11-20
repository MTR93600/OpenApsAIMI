// Plugin ML AIMI - MTRDIAB
//! Checked little-endian reads from a byte slice.
//!
//! Every read checks its bounds and returns `None` when the bytes are not there. Nothing here
//! can panic, whatever the input. Multi-byte values are copied out of the slice, never read
//! through a cast pointer, so no alignment is needed (spec 3 (a)).

/// `n` bytes starting at `offset`, or `None` when the slice is too short.
#[inline]
pub fn slice(bytes: &[u8], offset: usize, n: usize) -> Option<&[u8]> {
    let end = offset.checked_add(n)?;
    bytes.get(offset..end)
}

#[inline]
fn array<const N: usize>(bytes: &[u8], offset: usize) -> Option<[u8; N]> {
    let s = slice(bytes, offset, N)?;
    let mut out = [0u8; N];
    out.copy_from_slice(s);
    Some(out)
}

#[inline]
pub fn u8_at(bytes: &[u8], offset: usize) -> Option<u8> {
    bytes.get(offset).copied()
}

#[inline]
pub fn u16_at(bytes: &[u8], offset: usize) -> Option<u16> {
    array::<2>(bytes, offset).map(u16::from_le_bytes)
}

#[inline]
pub fn u32_at(bytes: &[u8], offset: usize) -> Option<u32> {
    array::<4>(bytes, offset).map(u32::from_le_bytes)
}

#[inline]
pub fn u64_at(bytes: &[u8], offset: usize) -> Option<u64> {
    array::<8>(bytes, offset).map(u64::from_le_bytes)
}

#[inline]
pub fn i64_at(bytes: &[u8], offset: usize) -> Option<i64> {
    array::<8>(bytes, offset).map(i64::from_le_bytes)
}

#[inline]
pub fn f32_at(bytes: &[u8], offset: usize) -> Option<f32> {
    array::<4>(bytes, offset).map(f32::from_le_bytes)
}

/// `index`-th f32 of an array of f32 that starts at `base`.
#[inline]
pub fn f32_index(bytes: &[u8], base: usize, index: usize) -> Option<f32> {
    let offset = base.checked_add(index.checked_mul(4)?)?;
    f32_at(bytes, offset)
}

/// Rounds `n` up to the next multiple of 4 (spec 3 (a): every section is padded to 4).
#[inline]
pub fn align4(n: usize) -> Option<usize> {
    Some(n.checked_add(3)? & !3usize)
}
