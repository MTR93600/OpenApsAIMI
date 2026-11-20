// Plugin ML AIMI - MTRDIAB
//! CRC-32C (Castagnoli), as spec 3 B.8 asks: reflected polynomial 0x82F63B78, initial value
//! 0xFFFFFFFF, final xor 0xFFFFFFFF. The 256-entry table is built at compile time (1 KB in
//! flash, no RAM).

const POLY: u32 = 0x82F6_3B78;

#[allow(clippy::indexing_slicing)] // compile-time table, n < 256: a bad index is a build error
const fn make_table() -> [u32; 256] {
    let mut table = [0u32; 256];
    let mut n = 0usize;
    while n < 256 {
        let mut c = n as u32;
        let mut k = 0;
        while k < 8 {
            c = if c & 1 != 0 { POLY ^ (c >> 1) } else { c >> 1 };
            k += 1;
        }
        table[n] = c;
        n += 1;
    }
    table
}

static TABLE: [u32; 256] = make_table();

/// CRC-32C of `data`.
pub fn crc32c(data: &[u8]) -> u32 {
    let mut crc = 0xFFFF_FFFFu32;
    for &b in data {
        let idx = ((crc ^ u32::from(b)) & 0xFF) as u8;
        // `idx` is a u8, so it is always a valid index of a 256-entry table.
        let entry = TABLE.get(usize::from(idx)).copied().unwrap_or(0);
        crc = entry ^ (crc >> 8);
    }
    crc ^ 0xFFFF_FFFF
}
