// Medtrum driver core - MTRDIAB
//! The hand-written vectors of the Kotlin tests of `pump/medtrum`, with the same numbers:
//! `WriteCommandPacketsTest` and `ReadDataPacketTest`. Each test has the name of its Kotlin
//! test. Only the tests whose bytes hold no serial number and no key are copied. `key_gen`,
//! `simple_decrypt` and the joining of several packets are proven by the shared vector file,
//! which holds synthetic numbers only.

use medtrum_core::{CommandPackets, ReadData};

/// Kotlin writes bytes as signed numbers. This keeps the same numbers readable here.
fn bytes(signed: &[i8]) -> Vec<u8> {
    signed.iter().map(|&b| b as u8).collect()
}

// ---- WriteCommandPacketsTest ----

#[test]
fn given_41_long_command_expect_three_packets() {
    let input = bytes(&[
        18, 0, 12, 0, 3, 0, 1, 30, 32, 3, 16, 14, 0, 0, 1, 7, 0, -96, 2, -16, 96, 2, 104, 33, 2, -32, -31, 1, -64, 3, 2, -20, 36, 2, 100, -123, 2,
    ]);
    let expected1 = bytes(&[41, 18, 0, 1, 0, 12, 0, 3, 0, 1, 30, 32, 3, 16, 14, 0, 0, 1, 7, -121]);
    let expected2 = bytes(&[41, 18, 0, 2, 0, -96, 2, -16, 96, 2, 104, 33, 2, -32, -31, 1, -64, 3, 2, -3]);
    let expected3 = bytes(&[41, 18, 0, 3, -20, 36, 2, 100, -123, 2, -125, -89]);

    let mut packets = CommandPackets::new(&input, 0).unwrap();
    assert_eq!(packets.packet_count(), 3);
    assert!(!packets.all_packets_consumed());
    assert_eq!(packets.next_packet().unwrap().as_bytes(), expected1);
    assert_eq!(packets.next_packet().unwrap().as_bytes(), expected2);
    assert_eq!(packets.next_packet().unwrap().as_bytes(), expected3);
    assert!(packets.next_packet().is_none());
    assert!(packets.all_packets_consumed());
}

// ---- ReadDataPacketTest ----

#[test]
fn given_correct_bytes_one_chunk_expect_packet_not_failed() {
    let chunk1 = bytes(&[14, 5, 0, 0, 0, 0, 2, 80, 1, 74, 64, 4, 0, -16, 0]);
    let packet = ReadData::new(&chunk1).unwrap();
    assert!(packet.all_data_received());
    assert_eq!(packet.data(), bytes(&[14, 5, 0, 0, 0, 0, 2, 80, 1, 74, 64, 4, 0, -16]));
    assert!(!packet.failed());
}

#[test]
fn given_incorrect_bytes_one_chunk_expect_packet_failed() {
    let chunk1 = bytes(&[14, 5, 0, -1, -1, -1, 2, 80, 1, 74, 64, 4, 0, -16, 0]);
    let packet = ReadData::new(&chunk1).unwrap();
    assert!(packet.all_data_received());
    assert!(packet.failed());
}
