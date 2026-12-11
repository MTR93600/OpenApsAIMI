// Medtrum driver core - MTRDIAB
//! Two answers built by hand, cut into packets and joined again.
//!
//! These are SYNTHETIC messages. Every value in them was chosen for this file (the serial
//! number 0x0A0B0C0D, the patch id 0x1234, the time 2026-01-01 00:00 UTC, a bolus of 1 U), and
//! every checksum is computed here with `crc8`. Nothing was taken from a pump or from a person.
//!
//! They have the same shape as the two answers of the Kotlin test `ReadDataPacketTest` of
//! `pump/medtrum` (a get record answer in four packets and an authorize answer in one packet),
//! they are cut and joined the same way, and each test has the name of its Kotlin test. The
//! bytes are not the bytes of the Kotlin test, so this file is not a mirror of it. That the
//! joining gives the same result as the Kotlin code is shown by the `read` lines of the shared
//! vector file (`tests/vectors.rs`).
//!
//! The three-packet vector of `WriteCommandPacketsTest` is in the unit tests of `src/write.rs`,
//! because only inside the crate can a command be made from raw bytes. Its one-packet vector
//! is an authorize command, which holds the key of a serial number, and the two tests of
//! `CryptTest` take a serial number: these three are not copied. The shared vector file covers
//! their paths with synthetic numbers only.

use medtrum_core::{
    authorize, crc8, get_record, pump_seconds_from_unix_millis, BolusType, NotReady, ReadData, Record, RecordIndex,
};
use std::num::NonZeroU16;

/// 2026-01-01 00:00 UTC, in milliseconds since 1970.
const START_MILLIS: i64 = 1_767_225_600_000;
const SERIAL: u32 = 0x0a0b_0c0d;
const PATCH_ID: u16 = 0x1234;
const RECORD_SEQUENCE: u16 = 22;
const WRITE_SEQUENCE: u8 = 10;
const GET_RECORD: u8 = 99;
const AUTHORIZE: u8 = 5;

/// `bytes` followed by the CRC8 of all of them.
fn with_crc(mut bytes: Vec<u8>) -> Vec<u8> {
    bytes.push(crc8(&bytes));
    bytes
}

// ---- a get record answer in four packets ----

/// The joined message: 4 header bytes, the response code, the head of the record, a bolus
/// record of 28 bytes, then 4 bytes that no reader looks at. 50 bytes.
fn record_message() -> Vec<u8> {
    let start = pump_seconds_from_unix_millis(START_MILLIS).unwrap();
    // Size 50, op code, sequence number of the write, packet index 1 (a long message starts at 1).
    let mut message = vec![50, GET_RECORD, WRITE_SEQUENCE, 1];
    // Response code 0: good.
    message.extend_from_slice(&[0, 0]);
    // The head of the record: header 170, a byte that is not known, record type 1 (bolus),
    // a byte that is not known, the serial number, the patch id, the sequence number.
    message.extend_from_slice(&[170, 0, 1, 0]);
    message.extend_from_slice(&SERIAL.to_le_bytes());
    message.extend_from_slice(&PATCH_ID.to_le_bytes());
    message.extend_from_slice(&RECORD_SEQUENCE.to_le_bytes());
    // The bolus record. Byte 0: type 1 (normal), no wizard. Bytes 1 to 3 are not read.
    message.extend_from_slice(&[1, 0, 0, 0]);
    message.extend_from_slice(&start.to_le_bytes());
    // Asked 20 steps (1 U), given 20 steps; no extended part; no carbs, no glucose.
    message.extend_from_slice(&[20, 0, 20, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]);
    // The rest of the 28 bytes of the record is not read.
    message.extend_from_slice(&[0; 6]);
    // 4 bytes after the record that no reader looks at.
    message.extend_from_slice(&[0xa1, 0xa2, 0xa3, 0xa4]);
    assert_eq!(message.len(), 50);
    message
}

/// The four packets of [`record_message`]: the first holds the message from its start (19
/// bytes), each next one holds the header with the next packet index and at most 15 bytes.
/// Every packet ends with its CRC8.
fn record_chunks() -> [Vec<u8>; 4] {
    let message = record_message();
    let next = |index: u8, data: &[u8]| {
        let mut packet = vec![message[0], message[1], message[2], index];
        packet.extend_from_slice(data);
        with_crc(packet)
    };
    let chunks = [with_crc(message[..19].to_vec()), next(2, &message[19..34]), next(3, &message[34..49]), next(4, &message[49..])];
    assert_eq!(chunks.each_ref().map(Vec::len), [20, 20, 20, 6]);
    chunks
}

fn read_all(chunks: [&[u8]; 4]) -> ReadData {
    let mut packet = ReadData::new(chunks[0]).unwrap();
    for chunk in &chunks[1..] {
        packet.add_data(chunk).unwrap();
    }
    packet
}

/// `chunk` with one data byte changed and its old checksum.
fn broken(chunk: &[u8]) -> Vec<u8> {
    let mut changed = chunk.to_vec();
    changed[4] ^= 0xff;
    changed
}

/// A failed message is complete (all four packets came) and it gives no message.
fn assert_failed(packet: &ReadData) {
    assert!(packet.all_data_received());
    assert!(packet.failed());
    assert_eq!(packet.message(), Err(NotReady::Failed));
}

#[test]
fn given_correct_bytes_expect_packet_not_failed() {
    let [chunk1, chunk2, chunk3, chunk4] = record_chunks();
    let packet = read_all([&chunk1, &chunk2, &chunk3, &chunk4]);
    assert!(packet.all_data_received());
    assert!(!packet.failed());
    assert_eq!(packet.unchecked_data(), record_message());
    let message = packet.message().unwrap();
    assert_eq!(message.as_bytes(), record_message());
    // The joined message reads as the record that was built.
    let (_, expected) = get_record(RecordIndex::new(RECORD_SEQUENCE), NonZeroU16::new(PATCH_ID)).into_parts();
    let answer = expected.decode(message).unwrap();
    assert_eq!(
        (answer.header(), answer.record_type(), answer.serial(), answer.patch_id(), answer.sequence()),
        (170, 1, SERIAL, PATCH_ID, RECORD_SEQUENCE)
    );
    let Record::Bolus(bolus) = answer.record() else { panic!("not a bolus record: {:?}", answer.record()) };
    assert_eq!(bolus.start_unix_millis(), START_MILLIS);
    assert_eq!((bolus.normal_amount_steps(), bolus.normal_delivered_steps()), (20, 20));
    assert_eq!((bolus.extended_amount_steps(), bolus.extended_duration_minutes(), bolus.extended_delivered_steps()), (0, 0, 0));
    assert_eq!((bolus.carbs(), bolus.glucose(), bolus.bolus_type(), bolus.wizard()), (0, 0, BolusType::Normal, false));
}

#[test]
fn given_correct_bytes_the_message_is_ready_only_after_the_last_packet() {
    let [chunk1, chunk2, chunk3, chunk4] = record_chunks();
    let mut packet = ReadData::new(&chunk1).unwrap();
    assert_eq!(packet.message(), Err(NotReady::Incomplete));
    packet.add_data(&chunk2).unwrap();
    assert_eq!(packet.message(), Err(NotReady::Incomplete));
    packet.add_data(&chunk3).unwrap();
    assert_eq!(packet.message(), Err(NotReady::Incomplete));
    packet.add_data(&chunk4).unwrap();
    assert!(packet.message().is_ok());
}

#[test]
fn given_incorrect_crc_in_first_chunk_expect_packet_failed() {
    let [chunk1, chunk2, chunk3, chunk4] = record_chunks();
    assert_failed(&read_all([&broken(&chunk1), &chunk2, &chunk3, &chunk4]));
}

#[test]
fn given_incorrect_crc_in_second_chunk_expect_packet_failed() {
    let [chunk1, chunk2, chunk3, chunk4] = record_chunks();
    assert_failed(&read_all([&chunk1, &broken(&chunk2), &chunk3, &chunk4]));
}

#[test]
fn given_incorrect_crc_in_third_chunk_expect_packet_failed() {
    let [chunk1, chunk2, chunk3, chunk4] = record_chunks();
    assert_failed(&read_all([&chunk1, &chunk2, &broken(&chunk3), &chunk4]));
}

#[test]
fn given_incorrect_crc_in_last_chunk_expect_packet_failed() {
    let [chunk1, chunk2, chunk3, chunk4] = record_chunks();
    assert_failed(&read_all([&chunk1, &chunk2, &chunk3, &broken(&chunk4)]));
}

#[test]
fn given_incorrect_sequence_expect_packet_failed() {
    // The second and the third packet come in the wrong order. Each has a good checksum.
    let [chunk1, chunk2, chunk3, chunk4] = record_chunks();
    assert_failed(&read_all([&chunk1, &chunk3, &chunk2, &chunk4]));
}

// ---- an authorize answer in one packet ----

/// One packet, as the pump sends a short answer: the header (size 14, op code, sequence number,
/// packet index 0), the response code 0, a byte that is not read, the device type 80, the
/// software version 1.2.3, two bytes that are not read, the CRC8 of all bytes before, then one
/// byte 0. The joined message is the packet without its last byte: 14 bytes.
fn authorize_chunk() -> Vec<u8> {
    let mut packet = with_crc(vec![14, AUTHORIZE, WRITE_SEQUENCE, 0, 0, 0, 2, 80, 1, 2, 3, 0, 0]);
    packet.push(0);
    assert_eq!(packet.len(), 15);
    packet
}

#[test]
fn given_correct_bytes_one_chunk_expect_packet_not_failed() {
    let chunk = authorize_chunk();
    let packet = ReadData::new(&chunk).unwrap();
    assert!(packet.all_data_received());
    assert!(!packet.failed());
    assert_eq!(packet.unchecked_data(), &chunk[..14]);
    // Made-up numbers: the answer is read with the `Expected` value of any authorize request.
    let (_, expected) = authorize(1, 2).into_parts();
    let answer = expected.decode(packet.message().unwrap()).unwrap();
    assert_eq!((answer.device_type(), answer.version()), (80, [1, 2, 3]));
}

#[test]
fn given_incorrect_bytes_one_chunk_expect_packet_failed() {
    let packet = ReadData::new(&broken(&authorize_chunk())).unwrap();
    assert_failed(&packet);
}
