// Medtrum driver core - MTRDIAB
//! The lowest layer of the Medtrum pump protocol, with the same bytes as the Kotlin driver.
//!
//! Four parts, each a port of one Kotlin file of `pump/medtrum` (commonMain):
//! - [`crc8`]: the checksum of every packet (`util/CrcUtil.kt`);
//! - [`key_gen`] and [`simple_decrypt`]: the key made from the pump serial number, and the
//!   decoding of a serial number (`encryption/Crypt.kt`);
//! - [`CommandPackets`]: one command cut into Bluetooth write packets
//!   (`comm/WriteCommandPackets.kt`);
//! - [`ReadData`]: the packets of one answer joined and checked (`comm/ReadDataPacket.kt`).
//!
//! Not here: the commands themselves, the pump state, the records, the session, Bluetooth.
//!
//! The proof is a vector file that the Kotlin code writes and that both sides read:
//! `pump/medtrum/src/commonTest/vectors/medtrum_core_p1.txt` (see `README.md`).
//!
//! No heap, no I/O, no clock. Every buffer has a fixed size. No function panics, whatever the
//! input is: every index is checked, and the arithmetic that could overflow is written with
//! wrapping operations, which is also what Kotlin does.

#![no_std]
#![forbid(unsafe_code)]
#![cfg_attr(
    not(test),
    deny(clippy::indexing_slicing, clippy::unwrap_used, clippy::expect_used, clippy::panic, clippy::todo, clippy::unimplemented)
)]

mod crc;
mod crypt;
mod read;
mod tables;
mod write;

pub use crc::{crc8, crc8_update};
pub use crypt::{key_gen, simple_decrypt};
pub use read::{ReadData, ReadError, MAX_MESSAGE_LEN};
pub use write::{CommandPackets, Packet, WriteError, CHUNK_LEN, HEADER_LEN, MAX_COMMAND_LEN, MAX_PACKET_LEN};

#[cfg(test)]
mod tests {
    use super::tables::{CRC8_TABLE, INVERSE_S_BOX, S_BOX};

    /// The CRC table is the table of the polynomial 0x9B (x^8 + x^7 + x^4 + x^3 + x + 1), high
    /// bit first, start value 0. This builds it bit by bit and compares all 256 entries.
    #[test]
    fn the_crc_table_is_the_table_of_polynomial_9b() {
        for (value, &entry) in CRC8_TABLE.iter().enumerate() {
            let mut crc = value as u8;
            for _ in 0..8 {
                crc = if crc & 0x80 != 0 { (crc << 1) ^ 0x9b } else { crc << 1 };
            }
            assert_eq!(entry, crc, "entry {value}");
        }
    }

    /// The two tables of `Crypt` undo each other, and each holds every byte value once.
    #[test]
    fn the_two_s_boxes_undo_each_other() {
        let mut seen = [false; 256];
        for value in 0..=255u8 {
            let through = S_BOX[usize::from(value)];
            assert_eq!(INVERSE_S_BOX[usize::from(through)], value, "value {value}");
            assert!(!seen[usize::from(through)], "{through} is twice in the table");
            seen[usize::from(through)] = true;
        }
    }

    /// Known entries of the Rijndael (AES) S-box, from FIPS 197.
    #[test]
    fn the_s_box_has_the_known_aes_entries() {
        assert_eq!(S_BOX[0x00], 0x63);
        assert_eq!(S_BOX[0x01], 0x7c);
        assert_eq!(S_BOX[0x53], 0xed);
        assert_eq!(S_BOX[0xff], 0x16);
        assert_eq!(INVERSE_S_BOX[0x00], 0x52);
        assert_eq!(INVERSE_S_BOX[0xff], 0x7d);
    }
}
