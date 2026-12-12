// Medtrum patch emulator for tests - MTRDIAB
//! The packet frame, from the side of the patch: the packets of a command are joined, and an
//! answer is cut into packets.
//!
//! The driver core (`medtrum-core`) has the two other directions: it cuts a command
//! (`CommandPackets`) and joins an answer (`ReadData`). So the code here is a second writing of
//! the frame, by hand, in the opposite direction. Only the checksum function is shared.
//!
//! `ReadData` of the core is the reader of answers. The packets of a command are joined by the
//! code of this file.

use medtrum_core::{crc8, crc8_update};

/// The header of each packet: size, op code, sequence number, packet index.
const HEADER_LEN: usize = 4;

/// The most bytes in one packet after the header and before the checksum.
const CHUNK_LEN: usize = 15;

/// One command of a driver, joined and checked.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Joined {
    /// The op code: byte 1 of every packet.
    pub op_code: u8,
    /// The sequence number that the driver gave the command: byte 2 of every packet.
    pub sequence: u8,
    /// The bytes after the op code.
    pub parameters: Vec<u8>,
}

/// What one write packet did.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum JoinStep {
    /// The command is not complete yet.
    More,
    /// The command is complete and every checksum was right.
    Done(Joined),
    /// The packet was not a good part of a command. What was joined so far is dropped.
    Bad(BadPacket),
}

/// Why a write packet was not taken.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BadPacket {
    /// Fewer bytes than a header and a checksum, or fewer than its size byte tells.
    TooShort,
    /// The checksum of the packet is wrong.
    PacketChecksum,
    /// The checksum of the whole command (the last byte of a command of more than one packet)
    /// is wrong.
    CommandChecksum,
    /// The packet index is not the next one, or a first packet has an index above 1.
    WrongIndex,
    /// The size, the op code or the sequence number is not the one of the first packet.
    HeaderChanged,
}

/// The packets of one command while they come in.
#[derive(Debug, Default)]
pub struct CommandJoiner {
    partial: Option<Partial>,
}

#[derive(Debug)]
struct Partial {
    header: [u8; 3],
    next_index: u8,
    /// The parameters, then the checksum of the whole command.
    stream: Vec<u8>,
}

impl CommandJoiner {
    /// A joiner that holds nothing.
    pub fn new() -> Self {
        Self::default()
    }

    /// Drops what was joined so far. A new link starts with this.
    pub fn reset(&mut self) {
        self.partial = None;
    }

    /// True while a command of more than one packet is not complete.
    pub fn in_progress(&self) -> bool {
        self.partial.is_some()
    }

    /// Takes one write packet.
    ///
    /// DRIVER D01: the frame of a command is the one of Kotlin `WriteCommandPackets`: one packet
    /// `header (index 0) + parameters + checksum + one byte 0` for a command of at most 15
    /// bytes, or packets `header (index 1, 2, ...) + at most 15 bytes + checksum` over the
    /// parameters and a checksum of the whole command.
    pub fn push(&mut self, packet: &[u8]) -> JoinStep {
        let step = self.push_inner(packet);
        if matches!(step, JoinStep::Bad(_) | JoinStep::Done(_)) {
            self.partial = None;
        }
        step
    }

    fn push_inner(&mut self, packet: &[u8]) -> JoinStep {
        let Some((&[size, op_code, sequence, index], rest)) = packet.split_first_chunk::<HEADER_LEN>() else {
            return JoinStep::Bad(BadPacket::TooShort);
        };
        if rest.is_empty() {
            return JoinStep::Bad(BadPacket::TooShort);
        }
        if index <= 1 {
            // GUESS G50: a packet with the index 0 or 1 is the first packet of a command. It
            // starts a new command, and a command that was half joined is dropped. So a
            // command whose last packet was lost does not eat the next command.
            self.partial = None;
        }
        match self.partial.as_mut() {
            None if index == 0 => {
                // One packet: `size` bytes with the checksum as the last one, then a byte 0
                // that the patch does not need.
                let size = usize::from(size);
                let Some(framed) = packet.get(..size).filter(|framed| framed.len() > HEADER_LEN) else {
                    return JoinStep::Bad(BadPacket::TooShort);
                };
                let (checksum, body) = match framed.split_last() {
                    Some((checksum, body)) => (*checksum, body),
                    None => return JoinStep::Bad(BadPacket::TooShort),
                };
                if crc8(body) != checksum {
                    return JoinStep::Bad(BadPacket::PacketChecksum);
                }
                JoinStep::Done(Joined { op_code, sequence, parameters: body.get(HEADER_LEN..).unwrap_or(&[]).to_vec() })
            }
            None if index == 1 => {
                let Some(piece) = checked_piece(packet) else {
                    return JoinStep::Bad(BadPacket::PacketChecksum);
                };
                self.partial = Some(Partial { header: [size, op_code, sequence], next_index: 2, stream: piece.to_vec() });
                self.finish_if_complete()
            }
            None => JoinStep::Bad(BadPacket::WrongIndex),
            Some(partial) => {
                if partial.header != [size, op_code, sequence] {
                    return JoinStep::Bad(BadPacket::HeaderChanged);
                }
                if index != partial.next_index {
                    return JoinStep::Bad(BadPacket::WrongIndex);
                }
                let Some(piece) = checked_piece(packet) else {
                    return JoinStep::Bad(BadPacket::PacketChecksum);
                };
                partial.stream.extend_from_slice(piece);
                partial.next_index = partial.next_index.wrapping_add(1);
                self.finish_if_complete()
            }
        }
    }

    fn finish_if_complete(&mut self) -> JoinStep {
        let Some(partial) = self.partial.as_ref() else {
            return JoinStep::More;
        };
        let [size, op_code, sequence] = partial.header;
        // The size byte is the length of the command (op code and parameters) plus 4. The
        // stream is the parameters and one checksum, which is as long as the command.
        let wanted = usize::from(size).saturating_sub(HEADER_LEN);
        if partial.stream.len() < wanted {
            return JoinStep::More;
        }
        let Some((&checksum, parameters)) = partial.stream.get(..wanted).and_then(|stream| stream.split_last()) else {
            return JoinStep::Bad(BadPacket::TooShort);
        };
        if crc8_update(crc8(&[size, op_code, sequence, 0]), parameters) != checksum {
            return JoinStep::Bad(BadPacket::CommandChecksum);
        }
        JoinStep::Done(Joined { op_code, sequence, parameters: parameters.to_vec() })
    }
}

/// The bytes of a packet between its header and its checksum, when the checksum is right.
fn checked_piece(packet: &[u8]) -> Option<&[u8]> {
    let (&checksum, body) = packet.split_last()?;
    if crc8(body) != checksum {
        return None;
    }
    body.get(HEADER_LEN..)
}

/// The most bytes of the payload of one answer: the size byte is `payload + 5`.
pub const MAX_PAYLOAD_LEN: usize = 250;

/// Cuts one answer into the packets that the patch sends. `payload` is the response code (2
/// bytes) and the fields of the answer. `None` when the payload is longer than
/// [`MAX_PAYLOAD_LEN`].
///
/// SEEN S01: an answer of one packet is `size, op code, sequence, 0, payload, checksum, 0`, and
/// its size byte is `4 + payload + 1` (the one-packet vector of Kotlin `ReadDataPacketTest`
/// passes the Kotlin checksum test in this shape; the answers of `StopPatchPacketTest` and
/// `SetTimeZonePacketTest` have the same size rule and a checksum that fits).
///
/// SEEN S02: a longer answer comes in packets of `header (index 1, 2, ...) + at most 15 bytes +
/// checksum`, and its size byte is `4 + payload + 1`: one byte follows the fields (the
/// four-packet vector of `ReadDataPacketTest`, and the size bytes of the answers of
/// `GetRecordPacketTest`, `ActivatePacketTest` and `SynchronizePacketTest`).
///
/// FIELD F03: the one byte after the fields of a long answer is a checksum of the whole
/// answer: the CRC8 of this protocol over the size byte, the op code, the sequence byte, the
/// packet index TAKEN AS 0, and then all bytes of the answer [209/209]. An answer of one packet
/// ends with the checksum of its packet and one byte 0 [198]. This is the rule of a command.
/// The Kotlin driver and the driver core do not check the checksum of the whole answer.
pub fn cut_answer(op_code: u8, sequence: u8, payload: &[u8]) -> Option<Vec<Vec<u8>>> {
    if payload.len() > MAX_PAYLOAD_LEN {
        return None;
    }
    let size = (payload.len() + HEADER_LEN + 1) as u8;
    let whole = crc8_update(crc8(&[size, op_code, sequence, 0]), payload);
    if payload.len() < CHUNK_LEN {
        let mut packet = vec![size, op_code, sequence, 0];
        packet.extend_from_slice(payload);
        packet.push(whole);
        packet.push(0);
        return Some(vec![packet]);
    }
    let mut stream = payload.to_vec();
    stream.push(whole);
    let mut packets = Vec::new();
    for (number, piece) in stream.chunks(CHUNK_LEN).enumerate() {
        let mut packet = vec![size, op_code, sequence, (number + 1) as u8];
        packet.extend_from_slice(piece);
        packet.push(crc8(&packet));
        packets.push(packet);
    }
    Some(packets)
}

#[cfg(test)]
mod tests {
    use super::{cut_answer, BadPacket, CommandJoiner, JoinStep};
    use medtrum_core::{
        set_basal_profile, set_bolus, BasalEntry, BasalProfile, CommandPackets, Minutes, ReadData, Steps, StepsPerHour,
    };

    fn profile(entries: u16) -> BasalProfile {
        let list: Vec<BasalEntry> =
            (0..entries).map(|i| BasalEntry { rate: StepsPerHour::new(10 + i), start: Minutes::new(15 * i) }).collect();
        BasalProfile::from_entries(&list).unwrap()
    }

    /// The cutter of the driver core is proven against Kotlin by the vector file of slice P1.
    /// The cutter here must give the same packets for the same bytes. This is a check of this
    /// file against proven code; it is the only place where the two are compared packet by
    /// packet.
    #[test]
    fn the_answer_cutter_gives_the_packets_of_the_proven_command_cutter() {
        for entries in [1u16, 2, 4, 5, 9, 10, 24, 48, 82] {
            let (command, _) = set_basal_profile(&profile(entries)).unwrap().into_parts();
            let bytes = command.as_bytes().to_vec();
            let mut core = CommandPackets::new(command, 7);
            let mine = cut_answer(bytes[0], 7, &bytes[1..]).unwrap();
            let mut count = 0;
            while let Some(packet) = core.next_packet() {
                assert_eq!(packet.as_bytes(), mine[count], "{entries} entries, packet {count}");
                count += 1;
            }
            assert_eq!(count, mine.len(), "{entries} entries");
        }
        let (command, _) = set_bolus(Steps::new(20)).unwrap().into_parts();
        let bytes = command.as_bytes().to_vec();
        let mut core = CommandPackets::new(command, 200);
        assert_eq!(core.next_packet().unwrap().as_bytes(), cut_answer(bytes[0], 200, &bytes[1..]).unwrap()[0]);
    }

    #[test]
    fn a_command_of_every_length_is_joined_back() {
        for entries in [1u16, 2, 4, 5, 9, 10, 24, 36, 48, 82] {
            let (command, _) = set_basal_profile(&profile(entries)).unwrap().into_parts();
            let bytes = command.as_bytes().to_vec();
            let mut packets = CommandPackets::new(command, 3);
            let mut joiner = CommandJoiner::new();
            let mut done = None;
            while let Some(packet) = packets.next_packet() {
                assert!(done.is_none(), "a packet after the end");
                match joiner.push(packet.as_bytes()) {
                    JoinStep::More => {}
                    JoinStep::Done(joined) => done = Some(joined),
                    JoinStep::Bad(why) => panic!("{entries} entries: {why:?}"),
                }
            }
            let joined = done.expect("the command is complete");
            assert_eq!((joined.op_code, joined.sequence), (bytes[0], 3));
            assert_eq!(joined.parameters, &bytes[1..], "{entries} entries");
        }
    }

    #[test]
    fn a_packet_with_a_wrong_byte_is_refused() {
        let (command, _) = set_basal_profile(&profile(10)).unwrap().into_parts();
        let mut packets = CommandPackets::new(command, 0);
        let first = packets.next_packet().unwrap().as_bytes().to_vec();
        let second = packets.next_packet().unwrap().as_bytes().to_vec();
        for at in 0..first.len() {
            let mut wrong = first.clone();
            wrong[at] ^= 0x10;
            let mut joiner = CommandJoiner::new();
            let step = joiner.push(&wrong);
            assert!(matches!(step, JoinStep::Bad(_)), "byte {at}: {step:?}");
            assert!(!joiner.in_progress());
        }
        let mut joiner = CommandJoiner::new();
        assert_eq!(joiner.push(&first), JoinStep::More);
        let mut third = second.clone();
        third[3] = 3;
        assert_eq!(joiner.push(&third), JoinStep::Bad(BadPacket::WrongIndex));
        assert_eq!(joiner.push(&second), JoinStep::Bad(BadPacket::WrongIndex), "a next packet with no first one");
        assert_eq!(joiner.push(&[1, 2, 3]), JoinStep::Bad(BadPacket::TooShort));
        assert_eq!(joiner.push(&[]), JoinStep::Bad(BadPacket::TooShort));
    }

    #[test]
    fn a_new_first_packet_drops_a_command_that_was_half_joined() {
        let (command, _) = set_basal_profile(&profile(10)).unwrap().into_parts();
        let mut long = CommandPackets::new(command, 4);
        let first = long.next_packet().unwrap().as_bytes().to_vec();
        let second = long.next_packet().unwrap().as_bytes().to_vec();
        let (command, _) = set_bolus(Steps::new(7)).unwrap().into_parts();
        let short = CommandPackets::new(command, 5).next_packet().unwrap().as_bytes().to_vec();

        // The last packet of the long command never comes. A short command follows.
        let mut joiner = CommandJoiner::new();
        assert_eq!(joiner.push(&first), JoinStep::More);
        assert_eq!(joiner.push(&second), JoinStep::More);
        let JoinStep::Done(joined) = joiner.push(&short) else {
            panic!("the short command is taken");
        };
        assert_eq!((joined.op_code, joined.sequence), (19, 5));
        // And a long command that starts again is joined from its first packet.
        assert_eq!(joiner.push(&first), JoinStep::More);
        assert_eq!(joiner.push(&first), JoinStep::More);
        assert_eq!(joiner.push(&second), JoinStep::More);
        assert!(joiner.in_progress());
    }

    /// What the cutter gives goes through the reader of the driver core, with its checks.
    #[test]
    fn an_answer_of_every_length_is_read_by_the_driver_core() {
        for len in 2..=120usize {
            let payload: Vec<u8> = (0..len).map(|i| (i * 7 + len) as u8).collect();
            let packets = cut_answer(99, 5, &payload).unwrap();
            let mut data = ReadData::new(&packets[0]).unwrap();
            for packet in &packets[1..] {
                assert!(data.message().is_err(), "length {len}: complete too early");
                data.add_data(packet).unwrap();
            }
            let message = data.message().unwrap_or_else(|why| panic!("length {len}: {why:?}"));
            assert_eq!(&message.as_bytes()[4..4 + len], payload, "length {len}");
            assert_eq!(message.as_bytes().len(), len + 5, "length {len}");
            // The last byte is the checksum of the whole answer by the rule of the field logs:
            // over the joined bytes before it, with the packet index taken as 0.
            let mut whole = message.as_bytes().to_vec();
            let last = whole.pop();
            whole[3] = 0;
            assert_eq!(last, Some(medtrum_core::crc8(&whole)), "length {len}: the checksum of the whole answer");
        }
        assert!(cut_answer(1, 0, &[0; 251]).is_none());
    }
}
