// Medtrum driver core - MTRDIAB
//! What the vector tests of slices P2 to P5 share: the text forms of the vector files, and the
//! loop that checks every line and the number of lines of each kind.

// Each test file uses a part of this module.
#![allow(dead_code)]

use medtrum_core::{crc8, AnswerError, KotlinOutcome, Message, ReadData};
use std::collections::BTreeMap;

/// The shortest joined message that [`ReadData`] can give: a first packet has 4 bytes or more,
/// and its last byte is the checksum.
pub const MIN_FRAMED_LEN: usize = 3;

/// `message` with a size byte that lets it count as complete. The second value is true when the
/// size byte was changed.
///
/// A vector line holds a joined message whose first byte is any byte. [`ReadData`] reads that
/// byte as the size (with a sign, as Kotlin does) and waits for more bytes when it is larger
/// than the message. No reader of an answer looks at the size byte, so where it would stop the
/// message it is set to the true length. Every other byte stays as it is in the file.
pub fn with_true_size(message: &[u8]) -> (Vec<u8>, bool) {
    let mut fixed = message.to_vec();
    let mut changed = false;
    if let Some(size) = fixed.first_mut() {
        if (message.len() as i32) < i32::from(*size as i8) {
            // Only a length under 127 comes here, so it fits.
            *size = message.len() as u8;
            changed = true;
        }
    }
    (fixed, changed)
}

/// The packets that carry `message`, cut the way the pump cuts an answer: a first packet of at
/// most 20 bytes (the message from its start, then the CRC8), then packets of `header + at most
/// 15 bytes + CRC8`, with the packet index counted up from the one of the first packet.
///
/// `None` for a message that no packets can carry: fewer than 3 bytes or more than 255.
pub fn packets_of(message: &[u8]) -> Option<Vec<Vec<u8>>> {
    if message.len() < MIN_FRAMED_LEN || message.len() > 255 {
        return None;
    }
    let with_crc = |mut packet: Vec<u8>| {
        packet.push(crc8(&packet));
        packet
    };
    let first_len = message.len().min(19);
    let mut packets = vec![with_crc(message[..first_len].to_vec())];
    // The index byte of a message of 3 bytes is the checksum of its packet.
    let mut index = packets[0][3];
    for chunk in message[first_len..].chunks(15) {
        index = index.wrapping_add(1);
        let mut packet = vec![message[0], message[1], message[2], index];
        packet.extend_from_slice(chunk);
        packets.push(with_crc(packet));
    }
    Some(packets)
}

/// Gives `message` to `read` the way a caller gets an answer: as packets with good checksums
/// that go through [`ReadData`], and then through its checked door, [`ReadData::message`].
/// There is no other way to a [`Message`] from outside the crate.
///
/// `None` for a message that no packets can carry (see [`packets_of`]). Such a message cannot
/// reach a reader of this crate at all.
pub fn through_read_data<R>(message: &[u8], read: impl FnOnce(Message<'_>) -> R) -> Option<R> {
    let (message, _) = with_true_size(message);
    let packets = packets_of(&message)?;
    let mut data = ReadData::new(&packets[0]).expect("the first packet is taken");
    for packet in &packets[1..] {
        data.add_data(packet).expect("a next packet is taken");
    }
    assert_eq!(data.unchecked_data(), message, "the joined bytes are the message");
    Some(read(data.message().expect("a message with good checksums and a true size is ready")))
}

/// Hex to bytes. `-` is no bytes.
pub fn bytes(hex: &str) -> Vec<u8> {
    if hex == "-" {
        return Vec::new();
    }
    assert!(hex.len() % 2 == 0 && hex.is_ascii(), "bad hex '{hex}'");
    (0..hex.len()).step_by(2).map(|i| u8::from_str_radix(&hex[i..i + 2], 16).unwrap()).collect()
}

/// Bytes to hex, as the Kotlin generator writes them.
pub fn hex(bytes: &[u8]) -> String {
    if bytes.is_empty() {
        return "-".into();
    }
    bytes.iter().map(|byte| format!("{byte:02x}")).collect()
}

/// A Double of the file: 16 hex digits of its bits, or `nan`.
pub fn double(text: &str) -> f64 {
    if text == "nan" {
        f64::NAN
    } else {
        assert_eq!(text.len(), 16, "bad double '{text}'");
        f64::from_bits(u64::from_str_radix(text, 16).unwrap())
    }
}

/// A Double as the file writes it.
pub fn bits(value: f64) -> String {
    if value.is_nan() {
        "nan".into()
    } else {
        format!("{:016x}", value.to_bits())
    }
}

/// A Float as the file writes it.
pub fn bits32(value: f32) -> String {
    if value.is_nan() {
        "nan".into()
    } else {
        format!("{:08x}", value.to_bits())
    }
}

/// The word of the file for what the Kotlin code does where this crate gives `error`.
pub fn outcome_word(error: AnswerError) -> &'static str {
    match error.kotlin_outcome() {
        KotlinOutcome::Failed => "fail",
        KotlinOutcome::Waiting => "wait",
        KotlinOutcome::Throws => "throw",
    }
}

/// Runs `check` over every case line of `vectors`. `check` gets the words of the line and gives
/// an error text when this crate does not give what the line says. The kind of a line is its
/// first two words. Fails when a line is wrong or when the number of lines of a kind is not the
/// expected one.
pub fn check_file(name: &str, vectors: &str, expected_counts: &[(&str, usize)], check: impl Fn(&[&str]) -> Result<(), String>) {
    let mut counts: BTreeMap<String, usize> = BTreeMap::new();
    let mut wrong = 0usize;
    for (number, line) in vectors.lines().enumerate() {
        if line.trim().is_empty() || line.starts_with('#') {
            continue;
        }
        let words: Vec<&str> = line.split(' ').collect();
        assert!(words.len() >= 2, "line {}: too few words", number + 1);
        *counts.entry(format!("{} {}", words[0], words[1])).or_default() += 1;
        if let Err(why) = check(&words) {
            wrong += 1;
            if wrong <= 10 {
                println!("line {}: {why}\n  {line}", number + 1);
            }
        }
    }
    let total: usize = counts.values().sum();
    println!("Medtrum core vectors {name}: {} of {total} case lines match, {counts:?}", total - wrong);
    assert_eq!(wrong, 0, "{wrong} of {total} lines of {name} differ from the Kotlin code");
    let expected: BTreeMap<String, usize> = expected_counts.iter().map(|&(kind, count)| (kind.to_string(), count)).collect();
    assert_eq!(counts, expected, "the number of case lines of each kind in {name}");
}

/// `Ok` when both texts are the same, or else an error that shows what this crate gives.
pub fn same(got: &str, want: &str) -> Result<(), String> {
    if got == want {
        Ok(())
    } else {
        Err(format!("this crate gives '{got}'"))
    }
}
