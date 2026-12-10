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

use crate::crc::{crc8, crc8_update};

/// The header of each packet: size, op code, sequence number, packet index.
pub const HEADER_LEN: usize = 4;

/// The most command bytes in one packet after the header. Kotlin: the two `15` of the class.
pub const CHUNK_LEN: usize = 15;

/// The longest packet: header, 15 bytes, checksum. It is also the most that fits in one write
/// with the default Bluetooth packet size (23 - 3).
pub const MAX_PACKET_LEN: usize = HEADER_LEN + CHUNK_LEN + 1;

/// The longest command (op code + parameters) this crate takes.
///
/// The size byte of the header is `length + 4`, and it must fit in one byte: 251 + 4 = 255.
/// Kotlin has no such check: it keeps the low 8 bits of the size. This crate refuses a longer
/// command with [`WriteError::TooLong`]. The commands of the Kotlin driver are far shorter.
pub const MAX_COMMAND_LEN: usize = 251;

/// Why a command cannot be cut into packets.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum WriteError {
    /// The command has no byte, so it has no op code. Kotlin throws here (`data[0]`).
    Empty,
    /// The command has more than [`MAX_COMMAND_LEN`] bytes.
    TooLong,
}

/// One packet, ready to write to the pump.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Packet {
    bytes: [u8; MAX_PACKET_LEN],
    len: usize,
}

impl Packet {
    const fn empty() -> Self {
        Self { bytes: [0; MAX_PACKET_LEN], len: 0 }
    }

    /// The bytes to write: 6 to 20 bytes.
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
/// It keeps its own copy of the command (251 bytes), so that the caller can keep it between two
/// Bluetooth write events without a borrow.
#[derive(Debug, Clone)]
pub struct CommandPackets {
    command: [u8; MAX_COMMAND_LEN],
    len: usize,
    sequence: u8,
    /// CRC8 of `header (index 0) + parameters`.
    command_crc: u8,
    /// The number of packets given so far. Kotlin: `index`.
    next: usize,
}

impl CommandPackets {
    /// `command` is the op code followed by its parameters. `sequence` is the sequence number of
    /// the write, which the caller counts (0, 1, ... 255, 0, ...).
    ///
    /// Kotlin: the constructor `WriteCommandPackets(data, sequenceNumber: Int)`, which writes
    /// `sequenceNumber.toByte()`: the low 8 bits. A caller that holds a wider number must do the
    /// same (`as u8`).
    pub fn new(command: &[u8], sequence: u8) -> Result<Self, WriteError> {
        let (&op_code, parameters) = command.split_first().ok_or(WriteError::Empty)?;
        let mut copy = [0u8; MAX_COMMAND_LEN];
        copy.get_mut(..command.len()).ok_or(WriteError::TooLong)?.copy_from_slice(command);
        let header = [size_byte(command.len()), op_code, sequence, 0];
        Ok(Self { command: copy, len: command.len(), sequence, command_crc: crc8_update(crc8(&header), parameters), next: 0 })
    }

    /// The number of packets of this command: 1 to 17.
    pub fn packet_count(&self) -> usize {
        if self.len <= CHUNK_LEN {
            1
        } else {
            // Kotlin: `while (remaining.size > 15)` gives full packets, then one last packet
            // with the 1 to 15 bytes that are left.
            self.len.div_ceil(CHUNK_LEN)
        }
    }

    /// The next packet, or `None` when all were given. Kotlin: `getNextPacket()`.
    pub fn next_packet(&mut self) -> Option<Packet> {
        let packet = self.packet(self.next)?;
        self.next += 1;
        Some(packet)
    }

    /// True when every packet was given. Kotlin: `allPacketsConsumed()`.
    pub fn all_packets_consumed(&self) -> bool {
        self.next >= self.packet_count()
    }

    /// Packet number `number` (from 0), or `None` when there is no such packet.
    fn packet(&self, number: usize) -> Option<Packet> {
        if number >= self.packet_count() {
            return None;
        }
        let (&op_code, parameters) = self.command.get(..self.len)?.split_first()?;
        let mut packet = Packet::empty();
        let mut complete = true;
        if self.len <= CHUNK_LEN {
            // Kotlin: `totalCommand + 0.toByte()`. Index 0, the command checksum, then one 0.
            for byte in [size_byte(self.len), op_code, self.sequence, 0] {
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
            for byte in [size_byte(self.len), op_code, self.sequence, index] {
                complete &= packet.push(byte);
            }
            // The bytes that are cut: the parameters, then the command checksum. That is
            // `self.len` bytes: one op code less, one checksum more.
            let start = number * CHUNK_LEN;
            let end = usize::min(start + CHUNK_LEN, self.len);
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
