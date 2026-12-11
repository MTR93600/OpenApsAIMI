// Medtrum driver core - MTRDIAB
//! The packets of one answer of the pump, joined and checked.
//! Kotlin: class `ReadDataPacket` in `comm/ReadDataPacket.kt`.
//!
//! Each packet is `header (4 bytes) + data + CRC8 of all bytes before`. The header is: size, op
//! code, sequence number, packet index. The joined message is the first packet without its
//! last byte, then the data of each next packet (without header and without last byte).
//!
//! As in Kotlin, a wrong checksum or a wrong packet index does not stop the joining: the message
//! is marked as failed and the next packets are still added.
//!
//! The only way from the joined bytes to a reader of an answer is [`ReadData::message`]. It gives
//! a [`Message`] only when the message is complete and no check failed. The `decode` functions
//! take a [`Message`] and nothing else, so an answer with a wrong checksum, or one that is not
//! all there yet, cannot be read by mistake.

use crate::crc::crc8;
use crate::write::HEADER_LEN;

/// The most bytes one joined message can hold in this crate.
///
/// 255 is the largest size one size byte can tell. Kotlin has no limit (its array grows). With
/// packets of at most 20 bytes, which is what the pump sends, the Kotlin rule for "all received"
/// stops a message at 141 bytes or less, so this limit is never reached and both sides give the
/// same bytes. A packet that would go over the limit is refused with [`ReadError::TooLong`].
pub const MAX_MESSAGE_LEN: usize = 255;

/// Why a packet was not taken. In each case Kotlin throws an exception at the same place.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ReadError {
    /// The first packet has fewer than 4 bytes: no full header. Kotlin throws (`data[3]`, or
    /// `copyOfRange(0, -1)` for no bytes).
    FirstPacketTooShort,
    /// A next packet has fewer than 5 bytes: no header plus checksum. Kotlin throws
    /// (`copyOfRange(4, size - 1)`). The message is not changed.
    PacketTooShort,
    /// The message would be longer than [`MAX_MESSAGE_LEN`]. Not a Kotlin case, see there. The
    /// message is not changed.
    TooLong,
}

/// Why [`ReadData::message`] gives no message.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum NotReady {
    /// A checksum or a packet index was wrong in a packet so far: [`ReadData::failed`] is true.
    /// These bytes must not be read as an answer. More packets do not make them good again.
    ///
    /// This comes first: a message that has failed and is not complete is told as failed,
    /// because its size byte may be one of the wrong bytes.
    Failed,
    /// No check failed so far, and the size byte tells that more bytes will come:
    /// [`ReadData::all_data_received`] is false.
    Incomplete,
}

/// The bytes of one answer that is complete and passed every check of [`ReadData`].
///
/// Only [`ReadData::message`] makes this value. It is what the `decode` function of an
/// [`crate::Expected`] value takes. There is no way to make one from any bytes.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Message<'a> {
    bytes: &'a [u8],
}

impl<'a> Message<'a> {
    /// The bytes of the message: the 4 header bytes, then the answer.
    #[must_use]
    pub fn as_bytes(&self) -> &'a [u8] {
        self.bytes
    }

    /// Any bytes as a message, for the unit tests of the readers only. This does not exist in
    /// the built crate: a message for a reader comes from [`ReadData::message`].
    #[cfg(test)]
    pub(crate) fn raw_for_tests(bytes: &'a [u8]) -> Self {
        Self { bytes }
    }
}

/// One answer of the pump while its packets come in.
#[must_use]
#[derive(Debug, Clone)]
pub struct ReadData {
    total: [u8; MAX_MESSAGE_LEN],
    len: usize,
    failed: bool,
    /// The first byte of the first packet. Kotlin: `dataSize`.
    data_size: u8,
    /// The packet index of the last packet taken. Kotlin: `sequenceNumber`.
    packet_index: u8,
}

impl ReadData {
    /// Starts a message with its first packet. Kotlin: the constructor `ReadDataPacket(data)`.
    pub fn new(first: &[u8]) -> Result<Self, ReadError> {
        let (header, _) = first.split_first_chunk::<HEADER_LEN>().ok_or(ReadError::FirstPacketTooShort)?;
        let [data_size, _, _, packet_index] = *header;
        // 4 bytes or more, so there is a last byte. Kotlin: `data.copyOfRange(0, data.size - 1)`.
        let (&crc, body) = first.split_last().ok_or(ReadError::FirstPacketTooShort)?;
        let mut total = [0u8; MAX_MESSAGE_LEN];
        total.get_mut(..body.len()).ok_or(ReadError::TooLong)?.copy_from_slice(body);
        Ok(Self { total, len: body.len(), failed: crc8(body) != crc, data_size, packet_index })
    }

    /// Adds a next packet. Kotlin: `addData(newData)`.
    ///
    /// On `Err` nothing is changed, as in Kotlin, where the exception comes before any change.
    pub fn add_data(&mut self, packet: &[u8]) -> Result<(), ReadError> {
        let (&crc, body) = packet.split_last().ok_or(ReadError::PacketTooShort)?;
        // Kotlin: `newData.copyOfRange(4, newData.size - 1)` throws when the size is under 5.
        let (header, data) = body.split_first_chunk::<HEADER_LEN>().ok_or(ReadError::PacketTooShort)?;
        let end = self.len.checked_add(data.len()).ok_or(ReadError::TooLong)?;
        self.total.get_mut(self.len..end).ok_or(ReadError::TooLong)?.copy_from_slice(data);
        self.len = end;
        // Kotlin sign: `sequenceNumber++` on a `Byte` goes from 127 to -128 and from -1 to 0.
        // As bits this is a wrapping add on `u8`: 255 is followed by 0.
        self.packet_index = self.packet_index.wrapping_add(1);
        if crc8(body) != crc {
            self.failed = true;
        }
        let [_, _, _, index] = *header;
        if index != self.packet_index {
            self.failed = true;
        }
        Ok(())
    }

    /// True when the message has as many bytes as its size byte tells, or more.
    /// Kotlin: `allDataReceived()`, which is `totalData.size >= dataSize`.
    ///
    /// Kotlin sign: `dataSize` is a signed `Byte`, and the comparison with an `Int` keeps its
    /// sign. A size byte of 0x80..=0xFF counts as -128..=-1, so this is true from the first
    /// packet on. The same is done here.
    #[must_use]
    pub fn all_data_received(&self) -> bool {
        // `len` is at most 255, so it fits in `i32`.
        self.len as i32 >= i32::from(self.data_size as i8)
    }

    /// The message, when it is complete and no check failed. This is the only way to a
    /// [`Message`], which is what the readers of an answer take.
    ///
    /// Kotlin has no such function: its transports call `allDataReceived()`, then `failed()`,
    /// then hand `getData()` on. Here the three are one call, so that none can be left out.
    ///
    /// [`NotReady::Failed`] is told before [`NotReady::Incomplete`]. A caller that wants the
    /// Kotlin order (wait until all data is received, then look at the failure) can ask
    /// [`ReadData::all_data_received`] first.
    pub fn message(&self) -> Result<Message<'_>, NotReady> {
        if self.failed {
            return Err(NotReady::Failed);
        }
        if !self.all_data_received() {
            return Err(NotReady::Incomplete);
        }
        Ok(Message { bytes: self.unchecked_data() })
    }

    /// The bytes joined so far, WITHOUT any check. Kotlin: `getData()`.
    ///
    /// These bytes may be a part of a message only, and they may hold a wrong byte. They are
    /// for logs and for the tests that compare the joining with the Kotlin code. To read an
    /// answer, use [`ReadData::message`]. Never give these bytes to [`crate::parse_status`] or
    /// [`crate::parse_notification`]: those are for notifications, which have no frame.
    #[must_use]
    pub fn unchecked_data(&self) -> &[u8] {
        self.total.get(..self.len).unwrap_or(&[])
    }

    /// True when a checksum or a packet index was wrong in any packet so far. Kotlin: `failed()`.
    #[must_use]
    pub fn failed(&self) -> bool {
        self.failed
    }
}
