// Medtrum driver core - MTRDIAB
//! The Medtrum pump protocol without a session, with the same bytes as the Kotlin driver.
//!
//! Each part is a port of Kotlin code of `pump/medtrum` (commonMain):
//! - [`crc8`]: the checksum of every packet (`util/CrcUtil.kt`);
//! - [`key_gen`] and [`simple_decrypt`]: the key made from the pump serial number, and the
//!   decoding of a serial number (`encryption/Crypt.kt`);
//! - [`CommandPackets`]: one command cut into Bluetooth write packets
//!   (`comm/WriteCommandPackets.kt`);
//! - [`ReadData`]: the packets of one answer joined and checked (`comm/ReadDataPacket.kt`). Its
//!   [`ReadData::message`] is the only way to a [`Message`], which is what a reader of an answer
//!   takes;
//! - the commands and their answers (`comm/packets/*.kt`): one function that builds each
//!   command as a [`Request`], which holds the [`Command`] and the [`Expected`] value that reads
//!   its answer;
//! - [`Units`], [`Steps`] and the other dose types: a dose command takes pump steps, and the way
//!   from units to steps is a call of its own;
//! - [`parse_notification`], [`parse_status`] and the answer of [`synchronize`]: the pump
//!   status (`NotificationPacket`, `SynchronizePacket`);
//! - the answer of [`get_record`]: the history records (`GetRecordPacket`);
//! - [`State`]: the pump state object, and what each answer and each notification changes in
//!   it (`session/MedtrumSessionState.kt` and the lines of the packet classes that write into
//!   it). What Kotlin does through a callback comes out as [`Effects`];
//! - [`Handover`]: the pairing that one device hands to the next (`MedtrumHandover.kt`);
//! - [`Link`]: the counter that gives each command of a Bluetooth link its sequence number.
//!
//! Not here: the session (which command is sent when), the retry rules, the time limits, the
//! check of the sequence byte of an answer, Bluetooth, the clock. This crate decides nothing:
//! it never chooses whether a command is sent, and it has no dose ceiling. It refuses only what the bytes cannot say and what has no sense (a bolus of 0 steps,
//! a temporary basal of 0 minutes, a pump limit of 0 steps, a basal profile with a hole).
//!
//! The proof is a set of vector files that the Kotlin code writes and that both sides read:
//! `pump/medtrum/src/commonTest/vectors/medtrum_core_p1.txt` to `_p5.txt` (see `README.md`).
//!
//! No heap, no I/O, no clock. Every buffer has a fixed size. No function panics, whatever the
//! input is: every index is checked, and the arithmetic that could overflow is written with
//! wrapping operations, which is also what Kotlin does.

#![no_std]
#![forbid(unsafe_code)]
#![cfg_attr(
    not(test),
    deny(clippy::indexing_slicing, clippy::unwrap_used, clippy::expect_used, clippy::panic, clippy::todo, clippy::unimplemented)
)]

// The unit tests read the vector file and use `Vec` and `String`. The built crate does not.
#[cfg(test)]
extern crate std;

// `bytes` and `num` hold the number rules of the Kotlin code. They are public only so that the
// vector tests in `tests/` can compare them with the Kotlin code line by line. They are not a
// part of the API for a caller: a dose goes through `Units`, `Steps` and the other dose types.
#[doc(hidden)]
pub mod bytes;
mod cmd_basal;
mod cmd_bolus;
mod cmd_link;
mod cmd_patch;
mod command;
mod crc;
mod crypt;
mod dose;
mod enums;
mod link;
#[doc(hidden)]
pub mod num;
mod read;
mod record;
mod state;
mod status;
mod stored_profile;
mod tables;
mod time;
mod write;

pub use cmd_basal::{
    cancel_temp_basal, set_basal_profile, set_temp_basal, BasalAnswer, BasalEntry, BasalProfile, ProfileAnswer, ProfileError,
    TempBasalAnswer, MAX_BASAL_ENTRIES, MAX_PROFILE_RATE_STEPS, MINUTES_PER_DAY,
};
pub use cmd_bolus::{cancel_bolus, set_bolus};
pub use cmd_link::{
    authorize, get_device_type, get_time, set_time, set_time_zone, subscribe, synchronize, AuthorizeAnswer, DeviceTypeAnswer, TimeAnswer,
};
pub use cmd_patch::{
    activate, clear_alarm, prime, resume_pump, set_patch, stop_patch, ActivateAnswer, PatchIdError, PatchSettings, StopPatchAnswer,
};
pub use command::{Ack, AnswerError, Command, EncodeError, Expected, KotlinOutcome, Request, TimeZoneAck, MIN_ANSWER_LEN, RESPONSE_WAITING};
pub use crc::{crc8, crc8_update};
pub use crypt::{key_gen, simple_decrypt};
pub use dose::{Minutes, Steps, StepsError, StepsPerHour, Units, UnitsPerHour};
pub use enums::{AlarmSet, AlarmSetting, AlarmState, BasalEndReason, BasalType, BolusType, OpCode, PumpState};
pub use link::{Link, Sent};
pub use read::{Message, NotReady, ReadData, ReadError, MAX_MESSAGE_LEN};
pub use record::{get_record, BasalRecord, BolusRecord, Record, RecordAnswer, RecordIndex, TddRecord, RECORD_VALID_HEADER};
pub use state::{
    ApplyError, BasalContext, BasalStatusSync, BolusProgress, Effect, Effects, Handover, HandoverError, LastBasal, LastBolus, PatchId,
    SessionToken, State, UnixMillis, MAX_EFFECTS,
};
pub use status::{
    parse_notification, parse_status, AlarmStatus, BasalStatus, BatteryStatus, BolusStatus, Notification, NotificationError, StatusError,
    StatusFields, StorageStatus, SynchronizeAnswer,
};
pub use stored_profile::{basal_rate_at, ProfileCut, ProfileTooLong, StoredProfile, MAX_PROFILE_BYTES};
pub use time::{pump_seconds_from_unix_millis, pump_seconds_to_unix_millis, TimeError, PUMP_EPOCH_MILLIS};
pub use write::{CommandPackets, Packet, CHUNK_LEN, HEADER_LEN, MAX_COMMAND_LEN, MAX_PACKET_LEN};

#[cfg(test)]
mod tests {
    use super::tables::{CRC8_TABLE, INVERSE_S_BOX, S_BOX};

    /// The CRC table is the table of the polynomial 0x9B (x^8 + x^7 + x^4 + x^3 + x + 1), high
    /// bit first, start value 0. This builds it bit by bit and compares all 256 entries.
    #[test]
    fn the_crc_table_is_the_table_of_polynomial_9b() {
        for (value, &entry) in CRC8_TABLE.iter().enumerate() {
            let mut crc = value as u8;
            for _ in 0..8 {
                crc = if crc & 0x80 != 0 { (crc << 1) ^ 0x9b } else { crc << 1 };
            }
            assert_eq!(entry, crc, "entry {value}");
        }
    }

    /// The two tables of `Crypt` undo each other, and each holds every byte value once.
    #[test]
    fn the_two_s_boxes_undo_each_other() {
        let mut seen = [false; 256];
        for value in 0..=255u8 {
            let through = S_BOX[usize::from(value)];
            assert_eq!(INVERSE_S_BOX[usize::from(through)], value, "value {value}");
            assert!(!seen[usize::from(through)], "{through} is twice in the table");
            seen[usize::from(through)] = true;
        }
    }

    /// Known entries of the Rijndael (AES) S-box, from FIPS 197.
    #[test]
    fn the_s_box_has_the_known_aes_entries() {
        assert_eq!(S_BOX[0x00], 0x63);
        assert_eq!(S_BOX[0x01], 0x7c);
        assert_eq!(S_BOX[0x53], 0xed);
        assert_eq!(S_BOX[0xff], 0x16);
        assert_eq!(INVERSE_S_BOX[0x00], 0x52);
        assert_eq!(INVERSE_S_BOX[0xff], 0x7d);
    }
}
