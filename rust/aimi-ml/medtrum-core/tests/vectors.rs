// Medtrum driver core - MTRDIAB
//! Every line of the vector file that the Kotlin code wrote must be what this crate gives.

use medtrum_core::{crc8, key_gen, simple_decrypt, CommandPackets, ReadData, ReadError};
use std::collections::BTreeMap;

/// One copy in git, in the Kotlin module. The Kotlin test `MedtrumCoreVectorsTest` builds the
/// same lines from the Kotlin code and compares them with this file. The format is in its header.
const VECTORS: &str = include_str!("../../../../pump/medtrum/src/commonTest/vectors/medtrum_core_p1.txt");

/// The number of case lines of each kind. The same numbers are in `MedtrumCoreVectorsTest`.
const EXPECTED_COUNTS: [(&str, usize); 11] = [
    ("crc8", 515),
    ("decrypt", 433),
    ("keygen", 433),
    ("read bad_crc", 36),
    ("read extra", 9),
    ("read good", 56),
    ("read index_wrap", 4),
    ("read signed_size", 5),
    ("read truncated", 26),
    ("read wrong_order", 17),
    ("write", 190),
];

/// Hex to bytes. `-` is no bytes.
fn bytes(hex: &str) -> Vec<u8> {
    if hex == "-" {
        return Vec::new();
    }
    assert!(hex.len() % 2 == 0 && hex.is_ascii(), "bad hex '{hex}'");
    (0..hex.len()).step_by(2).map(|i| u8::from_str_radix(&hex[i..i + 2], 16).unwrap()).collect()
}

fn byte_lists(text: &str) -> Vec<Vec<u8>> {
    text.split(',').map(bytes).collect()
}

fn check_crc8(fields: &[&str]) -> Result<(), String> {
    let [data, crc] = fields else { return Err("crc8 needs 2 fields".into()) };
    let got = crc8(&bytes(data));
    let want = bytes(crc);
    if want == [got] {
        Ok(())
    } else {
        Err(format!("crc8 gives {got:02x}"))
    }
}

fn check_long(fields: &[&str], function: fn(i64) -> i64) -> Result<(), String> {
    let [input, output] = fields else { return Err("needs 2 fields".into()) };
    let got = function(input.parse().unwrap());
    if got == output.parse::<i64>().unwrap() {
        Ok(())
    } else {
        Err(format!("this crate gives {got}"))
    }
}

fn check_write(fields: &[&str]) -> Result<(), String> {
    let [sequence, command, packets] = fields else { return Err("write needs 3 fields".into()) };
    // The Kotlin `Int`. Kotlin `toByte()` keeps the low 8 bits; `as u8` does the same.
    let sequence = sequence.parse::<i32>().unwrap() as u8;
    let want = byte_lists(packets);
    let mut writer = CommandPackets::new(&bytes(command), sequence).map_err(|e| format!("{e:?}"))?;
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

fn flags(message: &ReadData) -> String {
    format!("{}{}", u8::from(message.all_data_received()), u8::from(message.failed()))
}

fn check_read(fields: &[&str]) -> Result<(), String> {
    let [_kind, packets, steps, data] = fields else { return Err("read needs 4 fields".into()) };
    let packets = byte_lists(packets);
    let want_steps: Vec<&str> = steps.split(',').collect();
    let mut got_steps: Vec<String> = Vec::new();
    let mut message: Option<ReadData> = None;
    for (number, packet) in packets.iter().enumerate() {
        match message.as_mut() {
            None => {
                if number != 0 {
                    return Err("a case goes on after its first packet was refused".into());
                }
                match ReadData::new(packet) {
                    Ok(started) => {
                        got_steps.push(flags(&started));
                        message = Some(started);
                    }
                    Err(ReadError::FirstPacketTooShort) => got_steps.push("T".into()),
                    Err(other) => return Err(format!("first packet: {other:?}, which is not a Kotlin case")),
                }
            }
            Some(message) => match message.add_data(packet) {
                Ok(()) => got_steps.push(flags(message)),
                Err(ReadError::PacketTooShort) => got_steps.push("T".into()),
                Err(other) => return Err(format!("packet {number}: {other:?}, which is not a Kotlin case")),
            },
        }
    }
    if got_steps != want_steps {
        return Err(format!("steps are {}", got_steps.join(",")));
    }
    let got_data = message.as_ref().map(|m| m.data().to_vec()).unwrap_or_default();
    if got_data != bytes(data) {
        return Err(format!("data is {got_data:02x?}"));
    }
    Ok(())
}

#[test]
fn every_line_of_the_kotlin_vector_file_matches() {
    let mut counts: BTreeMap<String, usize> = BTreeMap::new();
    let mut wrong = 0usize;
    for (number, line) in VECTORS.lines().enumerate() {
        if line.trim().is_empty() || line.starts_with('#') {
            continue;
        }
        let fields: Vec<&str> = line.split(' ').collect();
        let (kind, result) = match fields[0] {
            "crc8" => ("crc8".to_string(), check_crc8(&fields[1..])),
            "keygen" => ("keygen".to_string(), check_long(&fields[1..], key_gen)),
            "decrypt" => ("decrypt".to_string(), check_long(&fields[1..], simple_decrypt)),
            "write" => ("write".to_string(), check_write(&fields[1..])),
            "read" => (format!("read {}", fields[1]), check_read(&fields[1..])),
            other => (other.to_string(), Err("unknown kind of line".to_string())),
        };
        *counts.entry(kind).or_default() += 1;
        if let Err(why) = result {
            wrong += 1;
            if wrong <= 10 {
                println!("line {}: {why}\n  {line}", number + 1);
            }
        }
    }
    let total: usize = counts.values().sum();
    println!("Medtrum core vectors: {} of {total} case lines match, {counts:?}", total - wrong);
    assert_eq!(wrong, 0, "{wrong} of {total} lines differ from the Kotlin code");
    let expected: BTreeMap<String, usize> = EXPECTED_COUNTS.iter().map(|&(kind, count)| (kind.to_string(), count)).collect();
    assert_eq!(counts, expected, "the number of case lines of each kind");
}
