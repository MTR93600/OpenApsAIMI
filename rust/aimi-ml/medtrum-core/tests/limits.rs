// Medtrum driver core - MTRDIAB
//! The limits of this crate, and the errors. The Kotlin code has no fixed buffers, so these
//! cases are not in the shared vector file (the "too short" ones are, as `T`).
//!
//! The limits of the packet cutter with any bytes as a command are in the unit tests of
//! `src/write.rs`: only inside the crate can a command be made from raw bytes.

use medtrum_core::{
    crc8, crc8_update, key_gen, simple_decrypt, ReadData, ReadError, CHUNK_LEN, HEADER_LEN, MAX_COMMAND_LEN, MAX_MESSAGE_LEN, MAX_PACKET_LEN,
};

#[test]
fn the_sizes_are_the_ones_of_the_protocol() {
    assert_eq!(HEADER_LEN, 4);
    assert_eq!(CHUNK_LEN, 15);
    assert_eq!(MAX_PACKET_LEN, 20);
    assert_eq!(MAX_COMMAND_LEN, 251);
    assert_eq!(MAX_MESSAGE_LEN, 255);
}

#[test]
fn crc8_in_two_steps_is_crc8_in_one_step() {
    let data: Vec<u8> = (0..=255u8).collect();
    for cut in 0..=data.len() {
        assert_eq!(crc8_update(crc8(&data[..cut]), &data[cut..]), crc8(&data));
    }
    assert_eq!(crc8(&[]), 0);
}

#[test]
fn a_first_packet_under_4_bytes_is_refused() {
    for len in 0..4 {
        assert_eq!(ReadData::new(&[9u8; 4][..len]).unwrap_err(), ReadError::FirstPacketTooShort, "length {len}");
    }
    assert!(ReadData::new(&[9u8; 4]).is_ok());
}

/// A packet as the pump sends it: 4 header bytes, data, then the CRC8 of all of them.
fn good_packet(size: u8, index: u8, data: &[u8]) -> Vec<u8> {
    let mut packet = vec![size, 1, 2, index];
    packet.extend_from_slice(data);
    packet.push(crc8(&packet));
    packet
}

#[test]
fn a_next_packet_under_5_bytes_is_refused_and_changes_nothing() {
    // A first packet with a good checksum, and a size byte of 100: not failed, not complete.
    let mut message = ReadData::new(&good_packet(100, 3, &[4, 5])).unwrap();
    assert!(!message.failed());
    assert!(!message.all_data_received());
    let before = message.unchecked_data().to_vec();
    for len in 0..5 {
        assert_eq!(message.add_data(&[7u8; 5][..len]).unwrap_err(), ReadError::PacketTooShort, "length {len}");
        assert_eq!(message.unchecked_data(), before, "length {len}");
        assert!(!message.failed(), "a refused packet must not mark the message as failed (length {len})");
        assert!(!message.all_data_received(), "length {len}");
    }
    // The packet index was not counted up by the refused packets: index 4 is still the next
    // one, so the right next packet leaves the message good.
    message.add_data(&good_packet(100, 4, &[6])).unwrap();
    assert!(!message.failed());
    assert_eq!(message.unchecked_data().len(), before.len() + 1);
    // And the one after that must be index 5: index 6 fails.
    message.add_data(&good_packet(100, 6, &[7])).unwrap();
    assert!(message.failed());
}

#[test]
fn a_message_over_255_bytes_is_refused_and_changes_nothing() {
    assert_eq!(ReadData::new(&[1u8; MAX_MESSAGE_LEN + 2]).unwrap_err(), ReadError::TooLong);
    // 255 bytes after the checksum is taken away: the most that fits. Good checksum, and a size
    // byte of 127, so the message is complete and not failed.
    let first = good_packet(127, 0, &[9u8; MAX_MESSAGE_LEN - 4]);
    assert_eq!(first.len(), MAX_MESSAGE_LEN + 1);
    let mut message = ReadData::new(&first).unwrap();
    assert_eq!(message.unchecked_data().len(), MAX_MESSAGE_LEN);
    assert!(!message.failed());
    assert!(message.all_data_received());
    let before = message.unchecked_data().to_vec();
    // One data byte more does not fit. The packet is good in itself (checksum and index).
    assert_eq!(message.add_data(&good_packet(127, 1, &[0])).unwrap_err(), ReadError::TooLong);
    assert_eq!(message.unchecked_data(), before);
    assert!(!message.failed(), "a refused packet must not mark the message as failed");
    assert!(message.all_data_received());
    // The refused packet did not count the index up: a packet with no data and index 1 still
    // fits and leaves the message good.
    assert!(message.add_data(&good_packet(127, 1, &[])).is_ok());
    assert!(!message.failed());
    assert_eq!(message.unchecked_data(), before);

    // The same for a message that grew packet by packet until the next packet does not fit.
    let mut waiting = ReadData::new(&good_packet(100, 0, &[9u8; 16])).unwrap();
    for index in 1..=u8::MAX {
        if waiting.add_data(&good_packet(100, index, &[9u8; 15])).is_err() {
            break;
        }
    }
    let (data, failed, complete) = (waiting.unchecked_data().to_vec(), waiting.failed(), waiting.all_data_received());
    assert!(!failed);
    assert_eq!(waiting.add_data(&good_packet(100, 0, &[9u8; 15])).unwrap_err(), ReadError::TooLong);
    assert_eq!((waiting.unchecked_data().to_vec(), waiting.failed(), waiting.all_data_received()), (data, failed, complete));
}

#[test]
fn any_packet_stream_is_taken_without_panic() {
    // A small fixed generator; the point is only that nothing panics and the limits hold.
    let mut state = 0x1234_5678_9abc_def0u64;
    let mut next = move || {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        state
    };
    for _ in 0..20_000 {
        let mut buffer = [0u8; 300];
        for slot in buffer.iter_mut() {
            *slot = next() as u8;
        }
        let len = (next() % 301) as usize;
        let Ok(mut message) = ReadData::new(&buffer[..len]) else { continue };
        for _ in 0..40 {
            for slot in buffer.iter_mut() {
                *slot = next() as u8;
            }
            let len = (next() % 40) as usize;
            let _ = message.add_data(&buffer[..len]);
            assert!(message.unchecked_data().len() <= MAX_MESSAGE_LEN);
            // The checked door gives a message only for "all received and not failed".
            assert_eq!(message.message().is_ok(), message.all_data_received() && !message.failed());
        }
    }
}

#[test]
fn the_key_functions_take_every_edge_of_i64() {
    for value in [i64::MIN, i64::MIN + 1, -1, 0, 1, i64::MAX - 1, i64::MAX] {
        let key = key_gen(value);
        assert!((0..=i64::from(u32::MAX)).contains(&key), "key_gen({value}) = {key}");
        let _ = simple_decrypt(value);
    }
}
