// Medtrum driver core - MTRDIAB
//! One command cut into Bluetooth write packets.
//! Kotlin: class `WriteCommandPackets` in `comm/WriteCommandPackets.kt`.
//!
//! A command is the op code followed by its parameters. On the wire it becomes:
//!
//! ```text
//! header (4 bytes): size, op code, sequence number, packet index
//! size = command length + 4 = 4 header bytes + parameters + 1 checksum byte
//! ```
//!
//! - A command of at most 15 bytes goes in ONE packet:
//!   `header (index 0) + parameters + CRC8 of all bytes before + one byte 0`.
//! - A longer command first gets a "whole command" checksum: the CRC8 of
//!   `header (index 0) + parameters`. The bytes `parameters + that checksum` are then cut into
//!   pieces of 15. Each piece goes in one packet: `header (index 1, 2, ...) + piece + CRC8 of
//!   all bytes before`. The last piece has 1 to 15 bytes.

use crate::command::Command;
use crate::crc::{crc8, crc8_update};

/// The header of each packet: size, op code, sequence number, packet index.
pub const HEADER_LEN: usize = 4;

/// The most command bytes in one packet after the header. Kotlin: the two `15` of the class.
pub const CHUNK_LEN: usize = 15;

/// The longest packet: header, 15 bytes, checksum. It is also the most that fits in one write
/// with the default Bluetooth packet size (23 - 3).
pub const MAX_PACKET_LEN: usize = HEADER_LEN + CHUNK_LEN + 1;

/// The longest command (op code + parameters) this crate builds.
///
/// The size byte of the header is `length + 4`, and it must fit in one byte: 251 + 4 = 255.
/// Kotlin has no such check: it keeps the low 8 bits of the size. A [`Command`] is never longer
/// than this, and never empty. The commands of the Kotlin driver are far shorter.
pub const MAX_COMMAND_LEN: usize = 251;

/// One packet, ready to write to the pump.
///
/// It cannot be copied: one packet is written once.
#[must_use = "a packet that is not written is not sent"]
#[derive(Debug, PartialEq, Eq)]
pub struct Packet {
    bytes: [u8; MAX_PACKET_LEN],
    len: usize,
}

impl Packet {
    const fn empty() -> Self {
        Self { bytes: [0; MAX_PACKET_LEN], len: 0 }
    }

    /// The bytes to write: 6 to 20 bytes.
    #[must_use]
    pub fn as_bytes(&self) -> &[u8] {
        self.bytes.get(..self.len).unwrap_or(&[])
    }

    /// Adds one byte. Returns false, and adds nothing, when the packet is full.
    fn push(&mut self, byte: u8) -> bool {
        match self.bytes.get_mut(self.len) {
            Some(slot) => {
                *slot = byte;
                self.len += 1;
                true
            }
            None => false,
        }
    }

    /// Adds the CRC8 of all bytes so far.
    fn push_crc(&mut self) -> bool {
        self.push(crc8(self.as_bytes()))
    }
}

/// One command as packets, given one after the other.
///
/// It owns the command, so that the caller can keep it between two Bluetooth write events
/// without a borrow. It cannot be copied, and each packet is given once: one command is sent
/// once.
#[must_use = "the packets of a command must be written to the pump"]
#[derive(Debug)]
pub struct CommandPackets {
    command: Command,
    sequence: u8,
    /// CRC8 of `header (index 0) + parameters`.
    command_crc: u8,
    /// The number of packets given so far. Kotlin: `index`.
    next: usize,
}

impl CommandPackets {
    /// Takes a command that one of the command functions built. `sequence` is the sequence
    /// number of the write, which the caller counts (0, 1, ... 255, 0, ...).
    ///
    /// Kotlin: the constructor `WriteCommandPackets(data, sequenceNumber: Int)`, which writes
    /// `sequenceNumber.toByte()`: the low 8 bits. A caller that holds a wider number must do the
    /// same (`as u8`).
    ///
    /// This cannot fail: a [`Command`] has 1 to [`MAX_COMMAND_LEN`] bytes. There is no way to
    /// give other bytes here.
    ///
    /// A caller uses [`crate::Link::send`], which counts the sequence number and calls this.
    /// This function is the way around the link: it is kept for the tests, and it is hidden in
    /// the documentation.
    #[doc(hidden)]
    pub fn new(command: Command, sequence: u8) -> Self {
        let bytes = command.as_bytes();
        let parameters = bytes.get(1..).unwrap_or(&[]);
        let header = [size_byte(bytes.len()), command.op_code(), sequence, 0];
        let command_crc = crc8_update(crc8(&header), parameters);
        Self { command, sequence, command_crc, next: 0 }
    }

    /// The length of the command: 1 to 251.
    fn len(&self) -> usize {
        self.command.as_bytes().len()
    }

    /// The number of packets of this command: 1 to 17.
    #[must_use]
    pub fn packet_count(&self) -> usize {
        if self.len() <= CHUNK_LEN {
            1
        } else {
            // Kotlin: `while (remaining.size > 15)` gives full packets, then one last packet
            // with the 1 to 15 bytes that are left.
            self.len().div_ceil(CHUNK_LEN)
        }
    }

    /// The next packet, or `None` when all were given. Kotlin: `getNextPacket()`.
    #[must_use = "a packet that is not written is not sent"]
    pub fn next_packet(&mut self) -> Option<Packet> {
        let packet = self.packet(self.next)?;
        self.next += 1;
        Some(packet)
    }

    /// True when every packet was given. Kotlin: `allPacketsConsumed()`.
    #[must_use]
    pub fn all_packets_consumed(&self) -> bool {
        self.next >= self.packet_count()
    }

    /// Packet number `number` (from 0), or `None` when there is no such packet.
    fn packet(&self, number: usize) -> Option<Packet> {
        if number >= self.packet_count() {
            return None;
        }
        let len = self.len();
        let (&op_code, parameters) = self.command.as_bytes().split_first()?;
        let mut packet = Packet::empty();
        let mut complete = true;
        if len <= CHUNK_LEN {
            // Kotlin: `totalCommand + 0.toByte()`. Index 0, the command checksum, then one 0.
            for byte in [size_byte(len), op_code, self.sequence, 0] {
                complete &= packet.push(byte);
            }
            for &byte in parameters {
                complete &= packet.push(byte);
            }
            complete &= packet.push(self.command_crc);
            complete &= packet.push(0);
        } else {
            // Kotlin: `pkgIndex` starts at 1 and is `(pkgIndex + 1) % 256`. With at most 17
            // packets it never wraps, so `number + 1` always fits in a byte.
            let index = u8::try_from(number + 1).ok()?;
            for byte in [size_byte(len), op_code, self.sequence, index] {
                complete &= packet.push(byte);
            }
            // The bytes that are cut: the parameters, then the command checksum. That is
            // `len` bytes: one op code less, one checksum more.
            let start = number * CHUNK_LEN;
            let end = usize::min(start + CHUNK_LEN, len);
            for position in start..end {
                let byte = match parameters.get(position) {
                    Some(&byte) => byte,
                    None => self.command_crc,
                };
                complete &= packet.push(byte);
            }
            complete &= packet.push_crc();
        }
        // `complete` cannot be false: a packet holds at most 4 + 15 + 1 bytes. No panic if wrong.
        complete.then_some(packet)
    }
}

/// The first header byte. Kotlin: `(data.size + 4).toByte()`.
///
/// Kotlin sign: `toByte()` keeps the low 8 bits and the `Byte` is signed, but only its bits go
/// on the wire. `len` is at most 251 here, so `len + 4` is at most 255 and no bit is lost.
fn size_byte(len: usize) -> u8 {
    (len + HEADER_LEN) as u8
}

/// The tests of the packet cutter with any bytes as a command. They are inside the crate
/// because only here a command can be made from raw bytes ([`Command::raw_for_tests`]).
#[cfg(test)]
mod tests {
    use super::{CommandPackets, MAX_COMMAND_LEN};
    use crate::command::{Command, RawCommandError};
    use crate::crc::crc8;
    use std::format;
    use std::string::String;
    use std::vec;
    use std::vec::Vec;

    /// One copy in git, in the Kotlin module: the file of slice P1. `tests/vectors.rs` reads
    /// its other lines.
    const VECTORS: &str = include_str!("../../../../pump/medtrum/src/commonTest/vectors/medtrum_core_p1.txt");

    /// The number of `write` lines. The same number is in `MedtrumCoreVectorsTest` and in
    /// `tests/vectors.rs`.
    const WRITE_LINES: usize = 190;

    /// Hex to bytes. `-` is no bytes.
    fn bytes(hex: &str) -> Vec<u8> {
        if hex == "-" {
            return Vec::new();
        }
        assert!(hex.len() % 2 == 0 && hex.is_ascii(), "bad hex '{hex}'");
        (0..hex.len()).step_by(2).map(|i| u8::from_str_radix(&hex[i..i + 2], 16).unwrap()).collect()
    }

    fn packets(command: &[u8], sequence: u8) -> CommandPackets {
        CommandPackets::new(Command::raw_for_tests(command).unwrap(), sequence)
    }

    fn check_write(fields: &[&str]) -> Result<(), String> {
        let [sequence, command, wanted] = fields else { return Err("write needs 3 fields".into()) };
        // The Kotlin `Int`. Kotlin `toByte()` keeps the low 8 bits; `as u8` does the same.
        let sequence = sequence.parse::<i32>().unwrap() as u8;
        let want: Vec<Vec<u8>> = wanted.split(',').map(bytes).collect();
        let command = Command::raw_for_tests(&bytes(command)).map_err(|e| format!("{e:?}"))?;
        let mut writer = CommandPackets::new(command, sequence);
        if writer.packet_count() != want.len() {
            return Err(format!("packet_count is {}", writer.packet_count()));
        }
        for (number, want_packet) in want.iter().enumerate() {
            if writer.all_packets_consumed() {
                return Err(format!("all_packets_consumed is true before packet {number}"));
            }
            let got = writer.next_packet().ok_or(format!("no packet {number}"))?;
            if got.as_bytes() != want_packet {
                return Err(format!("packet {number} is {:02x?}", got.as_bytes()));
            }
        }
        if !writer.all_packets_consumed() || writer.next_packet().is_some() {
            return Err("more packets than Kotlin".into());
        }
        Ok(())
    }

    #[test]
    fn every_write_line_of_the_kotlin_vector_file_matches() {
        let mut count = 0usize;
        let mut wrong = 0usize;
        for (number, line) in VECTORS.lines().enumerate() {
            let fields: Vec<&str> = line.split(' ').collect();
            if fields[0] != "write" {
                continue;
            }
            count += 1;
            if let Err(why) = check_write(&fields[1..]) {
                wrong += 1;
                std::println!("line {}: {why}\n  {line}", number + 1);
            }
        }
        assert_eq!(wrong, 0, "{wrong} of {count} write lines differ from the Kotlin code");
        assert_eq!(count, WRITE_LINES, "the number of write lines");
    }

    #[test]
    fn a_raw_command_without_bytes_or_with_too_many_is_refused() {
        assert_eq!(Command::raw_for_tests(&[]).unwrap_err(), RawCommandError::Empty);
        assert_eq!(Command::raw_for_tests(&[0u8; MAX_COMMAND_LEN + 1]).unwrap_err(), RawCommandError::TooLong);
        assert_eq!(Command::raw_for_tests(&[0u8; 4096]).unwrap_err(), RawCommandError::TooLong);
        assert!(Command::raw_for_tests(&[0u8; MAX_COMMAND_LEN]).is_ok());
    }

    #[test]
    fn the_longest_command_gives_17_packets_and_the_size_byte_255() {
        let mut writer = packets(&[0x5au8; MAX_COMMAND_LEN], 7);
        assert_eq!(writer.packet_count(), 17);
        let mut given = 0;
        let mut bytes_after_headers = 0;
        while let Some(packet) = writer.next_packet() {
            given += 1;
            let bytes = packet.as_bytes();
            assert_eq!(&bytes[..4], &[255, 0x5a, 7, given as u8]);
            assert_eq!(crc8(&bytes[..bytes.len() - 1]), bytes[bytes.len() - 1]);
            bytes_after_headers += bytes.len() - 5;
        }
        assert_eq!(given, 17);
        // The parameters (250 bytes) and the command checksum.
        assert_eq!(bytes_after_headers, MAX_COMMAND_LEN);
        assert!(writer.all_packets_consumed());
        assert!(writer.next_packet().is_none());
    }

    #[test]
    fn packet_count_at_each_limit() {
        for (len, count) in [(1, 1), (15, 1), (16, 2), (30, 2), (31, 3), (45, 3), (46, 4), (251, 17)] {
            let mut writer = packets(&vec![1u8; len], 0);
            assert_eq!(writer.packet_count(), count, "length {len}");
            let mut given = 0;
            while writer.next_packet().is_some() {
                given += 1;
            }
            assert_eq!(given, count, "length {len}");
        }
    }

    /// The hand-written vector of the Kotlin test `WriteCommandPacketsTest` for a command of
    /// three packets, with the same numbers. Kotlin writes bytes as signed numbers.
    #[test]
    fn given_41_long_command_expect_three_packets() {
        let signed = |list: &[i8]| -> Vec<u8> { list.iter().map(|&b| b as u8).collect() };
        let input = signed(&[
            18, 0, 12, 0, 3, 0, 1, 30, 32, 3, 16, 14, 0, 0, 1, 7, 0, -96, 2, -16, 96, 2, 104, 33, 2, -32, -31, 1, -64, 3, 2, -20, 36, 2, 100, -123,
            2,
        ]);
        let expected1 = signed(&[41, 18, 0, 1, 0, 12, 0, 3, 0, 1, 30, 32, 3, 16, 14, 0, 0, 1, 7, -121]);
        let expected2 = signed(&[41, 18, 0, 2, 0, -96, 2, -16, 96, 2, 104, 33, 2, -32, -31, 1, -64, 3, 2, -3]);
        let expected3 = signed(&[41, 18, 0, 3, -20, 36, 2, 100, -123, 2, -125, -89]);

        let mut writer = packets(&input, 0);
        assert_eq!(writer.packet_count(), 3);
        assert!(!writer.all_packets_consumed());
        assert_eq!(writer.next_packet().unwrap().as_bytes(), expected1);
        assert_eq!(writer.next_packet().unwrap().as_bytes(), expected2);
        assert_eq!(writer.next_packet().unwrap().as_bytes(), expected3);
        assert!(writer.next_packet().is_none());
        assert!(writer.all_packets_consumed());
    }
}
