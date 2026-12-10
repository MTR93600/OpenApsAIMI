// Medtrum driver core - MTRDIAB
//! The limits of this crate, and the errors. The Kotlin code has no fixed buffers, so these
//! cases are not in the shared vector file (the "too short" ones are, as `T`).

use medtrum_core::{
    crc8, crc8_update, key_gen, simple_decrypt, CommandPackets, ReadData, ReadError, WriteError, CHUNK_LEN, HEADER_LEN, MAX_COMMAND_LEN,
    MAX_MESSAGE_LEN, MAX_PACKET_LEN,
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
fn an_empty_command_is_refused() {
    assert_eq!(CommandPackets::new(&[], 0).unwrap_err(), WriteError::Empty);
}

#[test]
fn a_command_longer_than_251_bytes_is_refused() {
    assert_eq!(CommandPackets::new(&[0u8; MAX_COMMAND_LEN + 1], 0).unwrap_err(), WriteError::TooLong);
    assert_eq!(CommandPackets::new(&[0u8; 4096], 0).unwrap_err(), WriteError::TooLong);
}

#[test]
fn the_longest_command_gives_17_packets_and_the_size_byte_255() {
    let command = [0x5au8; MAX_COMMAND_LEN];
    let mut packets = CommandPackets::new(&command, 7).unwrap();
    assert_eq!(packets.packet_count(), 17);
    let mut given = 0;
    let mut bytes_after_headers = 0;
    while let Some(packet) = packets.next_packet() {
        given += 1;
        let bytes = packet.as_bytes();
        assert_eq!(&bytes[..4], &[255, 0x5a, 7, given as u8]);
        assert_eq!(crc8(&bytes[..bytes.len() - 1]), bytes[bytes.len() - 1]);
        bytes_after_headers += bytes.len() - 5;
    }
    assert_eq!(given, 17);
    // The parameters (250 bytes) and the command checksum.
    assert_eq!(bytes_after_headers, MAX_COMMAND_LEN);
    assert!(packets.all_packets_consumed());
    assert!(packets.next_packet().is_none());
}

#[test]
fn packet_count_at_each_limit() {
    for (len, count) in [(1, 1), (15, 1), (16, 2), (30, 2), (31, 3), (45, 3), (46, 4), (251, 17)] {
        let command = vec![1u8; len];
        let mut packets = CommandPackets::new(&command, 0).unwrap();
        assert_eq!(packets.packet_count(), count, "length {len}");
        let mut given = 0;
        while packets.next_packet().is_some() {
            given += 1;
        }
        assert_eq!(given, count, "length {len}");
    }
}

#[test]
fn a_first_packet_under_4_bytes_is_refused() {
    for len in 0..4 {
        assert_eq!(ReadData::new(&[9u8; 4][..len]).unwrap_err(), ReadError::FirstPacketTooShort, "length {len}");
    }
    assert!(ReadData::new(&[9u8; 4]).is_ok());
}

#[test]
fn a_next_packet_under_5_bytes_is_refused_and_changes_nothing() {
    // Size byte 100: not complete after the first packet.
    let mut message = ReadData::new(&[100, 1, 2, 3, 4, 5]).unwrap();
    let before = (message.data().to_vec(), message.failed(), message.all_data_received());
    for len in 0..5 {
        assert_eq!(message.add_data(&[7u8; 5][..len]).unwrap_err(), ReadError::PacketTooShort, "length {len}");
        assert_eq!((message.data().to_vec(), message.failed(), message.all_data_received()), before);
    }
    // The packet index was not counted up by the refused packets: index 4 is still the next one.
    let failed_before = message.failed();
    let next = [100, 1, 2, 4];
    let mut packet = next.to_vec();
    packet.push(crc8(&next));
    message.add_data(&packet).unwrap();
    assert_eq!(message.failed(), failed_before);
}

#[test]
fn a_message_over_255_bytes_is_refused_and_changes_nothing() {
    assert_eq!(ReadData::new(&[1u8; MAX_MESSAGE_LEN + 2]).unwrap_err(), ReadError::TooLong);
    // 255 bytes after the checksum is taken away: the most that fits.
    let mut message = ReadData::new(&[1u8; MAX_MESSAGE_LEN + 1]).unwrap();
    assert_eq!(message.data().len(), MAX_MESSAGE_LEN);
    assert_eq!(message.add_data(&[1, 1, 1, 1, 0, 0]).unwrap_err(), ReadError::TooLong);
    assert_eq!(message.data().len(), MAX_MESSAGE_LEN);
    // A packet with no data still fits.
    assert!(message.add_data(&[1, 1, 1, 1, 0]).is_ok());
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
            assert!(message.data().len() <= MAX_MESSAGE_LEN);
            let _ = (message.all_data_received(), message.failed());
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
