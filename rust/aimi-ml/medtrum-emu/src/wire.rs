// Medtrum patch emulator for tests - MTRDIAB
//! The bytes that the patch writes: the fields of a status, the basal block of an answer, a
//! history record.
//!
//! The driver core reads these bytes; it has no code that writes them. So every layout here is
//! written a second time, by hand, from the Kotlin packet classes, in the opposite direction.
//! That is wanted: see README.md, "The trap of a shared codec".

/// Bytes, lowest byte first.
#[derive(Debug, Default, Clone)]
pub struct Bytes(pub Vec<u8>);

impl Bytes {
    pub fn u8(mut self, value: u8) -> Self {
        self.0.push(value);
        self
    }

    pub fn u16(mut self, value: u16) -> Self {
        self.0.extend_from_slice(&value.to_le_bytes());
        self
    }

    /// The low 3 bytes.
    pub fn u24(mut self, value: u32) -> Self {
        self.0.extend_from_slice(&value.to_le_bytes()[..3]);
        self
    }

    pub fn u32(mut self, value: u32) -> Self {
        self.0.extend_from_slice(&value.to_le_bytes());
        self
    }

    pub fn zeros(mut self, count: usize) -> Self {
        self.0.resize(self.0.len() + count, 0);
        self
    }

    pub fn bytes(mut self, bytes: &[u8]) -> Self {
        self.0.extend_from_slice(bytes);
        self
    }
}

/// The basal that runs, as a status and an answer tell it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BasalNow {
    /// The position in the Kotlin list `BasalType`.
    pub basal_type: u8,
    pub sequence: u16,
    pub patch_id: u16,
    /// Pump seconds (since 2014).
    pub start_seconds: u32,
    /// Steps of 0.05 U/h.
    pub rate_steps: u16,
    /// Steps of 0.05 U given so far by this basal.
    pub delivered_steps: u16,
}

impl BasalNow {
    /// The 11 bytes of the basal in the answer of a basal command and of activate: type, rate,
    /// sequence, patch id, start. Kotlin: the `RESP_BASAL_...` offsets of `SetTempBasalPacket`.
    pub fn answer_block(&self) -> Vec<u8> {
        Bytes::default().u8(self.basal_type).u16(self.rate_steps).u16(self.sequence).u16(self.patch_id).u32(self.start_seconds).0
    }
}

/// The fields of one status. A field that is `None` (or false) is not in the status.
/// Kotlin: the masks and sizes of `NotificationPacket`.
#[derive(Debug, Default, Clone, PartialEq, Eq)]
pub struct StatusFields {
    /// 0x0001: when the pump was suspended, in pump seconds.
    pub suspend_seconds: Option<u32>,
    /// 0x0002: the bolus is done, and the steps given.
    pub bolus: Option<(bool, u16)>,
    /// 0x0004: an extended bolus field that tells "done, nothing given".
    pub extended_bolus: bool,
    /// 0x0008.
    pub basal: Option<BasalNow>,
    /// 0x0010.
    pub prime_progress: Option<u8>,
    /// 0x0020: steps of 0.05 U.
    pub reservoir: Option<u16>,
    /// 0x0040: pump seconds.
    pub patch_start_seconds: Option<u32>,
    /// 0x0080: the two battery numbers, 12 bits each.
    pub battery: Option<(u16, u16)>,
    /// 0x0100: the newest sequence number and the patch id.
    pub storage: Option<(u16, u16)>,
    /// 0x0200: the alarm flags and the alarm parameter.
    pub alarm: Option<(u16, u16)>,
    /// 0x0400.
    pub patch_age: Option<u32>,
    /// 0x0800.
    pub magneto_place: Option<u16>,
    /// 0x1000: five bytes 0.
    pub cgm: bool,
    /// 0x4000.
    pub auto_status: Option<u16>,
}

impl StatusFields {
    /// The field mask (2 bytes), then the fields in the order of the bits.
    pub fn encode(&self) -> Vec<u8> {
        let mut mask = 0u16;
        let mut out = Bytes::default();
        if let Some(seconds) = self.suspend_seconds {
            mask |= 0x0001;
            out = out.u32(seconds);
        }
        if let Some((done, steps)) = self.bolus {
            mask |= 0x0002;
            // The high bit of the first byte is "done", the low 7 bits are the bolus type.
            out = out.u8(if done { 0x80 } else { 0 }).u16(steps);
        }
        if self.extended_bolus {
            mask |= 0x0004;
            out = out.u8(0x80).u16(0);
        }
        if let Some(basal) = self.basal {
            mask |= 0x0008;
            let rate_and_delivery = u32::from(basal.rate_steps & 0xfff) | (u32::from(basal.delivered_steps.min(0xfff)) << 12);
            out = out.u8(basal.basal_type).u16(basal.sequence).u16(basal.patch_id).u32(basal.start_seconds).u24(rate_and_delivery);
        }
        if let Some(progress) = self.prime_progress {
            mask |= 0x0010;
            out = out.u8(progress);
        }
        if let Some(steps) = self.reservoir {
            mask |= 0x0020;
            out = out.u16(steps);
        }
        if let Some(seconds) = self.patch_start_seconds {
            mask |= 0x0040;
            out = out.u32(seconds);
        }
        if let Some((a, b)) = self.battery {
            mask |= 0x0080;
            out = out.u24(u32::from(a & 0xfff) | (u32::from(b & 0xfff) << 12));
        }
        if let Some((sequence, patch_id)) = self.storage {
            mask |= 0x0100;
            out = out.u16(sequence).u16(patch_id);
        }
        if let Some((flags, parameter)) = self.alarm {
            mask |= 0x0200;
            out = out.u16(flags).u16(parameter);
        }
        if let Some(age) = self.patch_age {
            mask |= 0x0400;
            out = out.u32(age);
        }
        if let Some(place) = self.magneto_place {
            mask |= 0x0800;
            out = out.u16(place);
        }
        if self.cgm {
            mask |= 0x1000;
            out = out.zeros(5);
        }
        if let Some(status) = self.auto_status {
            mask |= 0x4000;
            out = out.u16(status);
        }
        Bytes::default().u16(mask).bytes(&out.0).0
    }
}

/// One record of the history of the patch.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum Record {
    /// A bolus that ended.
    Bolus {
        /// Pump seconds.
        start_seconds: u32,
        /// Steps asked.
        amount_steps: u16,
        /// Steps given.
        delivered_steps: u16,
    },
    /// A basal. `end_seconds` is `None` while it runs.
    Basal {
        /// The position in the Kotlin list `BasalType`.
        basal_type: u8,
        rate_steps: u16,
        start_seconds: u32,
        end_seconds: Option<u32>,
        /// The position in the Kotlin list `BasalEndReason`.
        end_reason: u8,
        delivered_steps: u16,
    },
    /// The insulin of one day.
    Tdd {
        /// Pump seconds.
        seconds: u32,
        total_units: f32,
        basal_units: f32,
    },
}

/// The record type byte of a bolus record. Kotlin: `BOLUS_RECORD`.
pub const RECORD_TYPE_BOLUS: u8 = 1;
/// Kotlin: `BASAL_RECORD`.
pub const RECORD_TYPE_BASAL: u8 = 2;
/// Kotlin: `TDD_RECORD`.
pub const RECORD_TYPE_TDD: u8 = 9;

impl Record {
    /// The fields of the answer of get record for this record: the head (12 bytes), then the
    /// record. `now_seconds` is the end that an open basal record tells.
    ///
    /// SEEN S03: the head is `170, length, record type, 255, serial (4), patch id (2), sequence
    /// (2)`, and the length byte is the number of bytes of the record plus 12: 40 for a bolus
    /// record of 28 bytes, 28 for a basal record of 16 bytes, 80 for a daily total of 68 bytes
    /// (the vectors of Kotlin `GetRecordPacketTest`).
    pub fn answer_fields(&self, serial: u32, patch_id: u16, sequence: u16, now_seconds: u32) -> Vec<u8> {
        let (record_type, data) = match *self {
            // SEEN S04: a bolus record is `type 1, 0, 0, 0, start (4), asked (2), given (2)` and
            // 16 bytes that are 0 for a normal bolus (`GetRecordPacketTest`,
            // `handleResponseGivenBolusRecord...`).
            Record::Bolus { start_seconds, amount_steps, delivered_steps } => {
                (RECORD_TYPE_BOLUS, Bytes::default().u8(1).zeros(3).u32(start_seconds).u16(amount_steps).u16(delivered_steps).zeros(16).0)
            }
            // SEEN S05: a basal record is `start (4), end (4), type, end reason, rate (2), given
            // (2), percent (2)`; the percent is the rate for an absolute temporary basal and 0
            // for a standard basal (`GetRecordPacketTest`, `handleResponseGivenBasalRecord...`).
            Record::Basal { basal_type, rate_steps, start_seconds, end_seconds, end_reason, delivered_steps } => {
                // GUESS G02: the record of a basal that still runs can be read, and it tells the
                // moment of the read as its end, with end reason 0. No vector shows such a read.
                let end = end_seconds.unwrap_or(now_seconds);
                let percent = if basal_type == 6 { rate_steps } else { 0 };
                (
                    RECORD_TYPE_BASAL,
                    Bytes::default().u32(start_seconds).u32(end).u8(basal_type).u8(end_reason).u16(rate_steps).u16(delivered_steps).u16(percent).0,
                )
            }
            // SEEN S06: a daily total is 68 bytes with the time at 0, all insulin at 12 and the
            // basal insulin at 16, as 32-bit floating point numbers (`GetRecordPacketTest`,
            // `handleResponseGivenTDDRecordThenExpectPumpSync`). The other bytes are 0 here;
            // the Kotlin driver only logs them.
            Record::Tdd { seconds, total_units, basal_units } => (
                RECORD_TYPE_TDD,
                Bytes::default().u32(seconds).zeros(8).u32(total_units.to_bits()).u32(basal_units.to_bits()).zeros(48).0,
            ),
        };
        Bytes::default().u8(170).u8((data.len() + 12) as u8).u8(record_type).u8(0xff).u32(serial).u16(patch_id).u16(sequence).bytes(&data).0
    }
}

/// A basal profile as the patch holds it: the entries of the command, read back.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct Profile {
    /// The start in minutes after midnight and the rate in steps, in the order of the command.
    pub entries: Vec<(u16, u16)>,
    /// The bytes as they came.
    pub bytes: Vec<u8>,
}

impl Profile {
    /// Reads the profile bytes of a command: the number of entries, then 3 bytes per entry
    /// (`rate << 12 | start minute`, lowest byte first). `None` when the bytes are not that.
    pub fn parse(bytes: &[u8]) -> Option<Self> {
        let (&count, rest) = bytes.split_first()?;
        if count == 0 || rest.len() != usize::from(count) * 3 {
            return None;
        }
        let entries: Vec<(u16, u16)> = rest
            .chunks(3)
            .map(|entry| {
                let value = u32::from_le_bytes([entry[0], entry[1], entry[2], 0]);
                ((value & 0xfff) as u16, (value >> 12) as u16)
            })
            .collect();
        // The first entry starts at midnight and each next one starts later.
        if entries[0].0 != 0 || entries.windows(2).any(|pair| pair[1].0 <= pair[0].0) || entries.iter().any(|entry| entry.0 >= 1440) {
            return None;
        }
        Some(Self { entries, bytes: bytes.to_vec() })
    }

    /// The rate at a minute of the day, in steps of 0.05 U/h.
    pub fn rate_at(&self, minute_of_day: u16) -> u16 {
        self.entries.iter().rev().find(|entry| entry.0 <= minute_of_day).map_or(0, |entry| entry.1)
    }

    /// The minutes from `minute_of_day` to the next start of an entry (the first entry of the
    /// next day counts). 1 to 1440.
    pub fn minutes_to_next_entry(&self, minute_of_day: u16) -> u16 {
        self.entries.iter().map(|entry| entry.0).find(|&start| start > minute_of_day).unwrap_or(1440) - minute_of_day
    }
}

#[cfg(test)]
mod tests {
    use super::{BasalNow, Profile, StatusFields};

    #[test]
    fn a_status_has_its_mask_and_its_fields_in_the_order_of_the_bits() {
        let status = StatusFields { bolus: Some((true, 33)), reservoir: Some(0x0ca7), storage: Some((176, 14)), cgm: true, ..Default::default() };
        // The mask of the "bolus finished" notification of the Kotlin test: 0x1122.
        assert_eq!(status.encode(), [0x22, 0x11, 0x80, 33, 0, 0xa7, 0x0c, 176, 0, 14, 0, 0, 0, 0, 0, 0]);
        let basal = BasalNow { basal_type: 6, sequence: 25, patch_id: 14, start_seconds: 0x0102_0304, rate_steps: 17, delivered_steps: 4 };
        let status = StatusFields { basal: Some(basal), reservoir: Some(1), auto_status: Some(0x1000), ..Default::default() };
        assert_eq!(status.encode(), [0x28, 0x40, 6, 25, 0, 14, 0, 4, 3, 2, 1, 17, 0x40, 0, 1, 0, 0, 0x10]);
        assert_eq!(basal.answer_block(), [6, 17, 0, 25, 0, 14, 0, 4, 3, 2, 1]);
    }

    #[test]
    fn a_profile_gives_its_rate_and_its_next_change() {
        // 00:00 20 steps, 06:00 16 steps.
        let profile = Profile::parse(&[2, 0x00, 0x40, 0x01, 0x68, 0x01, 0x01]).unwrap();
        assert_eq!(profile.entries, [(0, 20), (360, 16)]);
        assert_eq!((profile.rate_at(0), profile.rate_at(359), profile.rate_at(360), profile.rate_at(1439)), (20, 20, 16, 16));
        assert_eq!((profile.minutes_to_next_entry(0), profile.minutes_to_next_entry(359), profile.minutes_to_next_entry(360)), (360, 1, 1080));
        assert!(Profile::parse(&[]).is_none());
        assert!(Profile::parse(&[0]).is_none());
        assert!(Profile::parse(&[2, 0, 0x40, 0x01]).is_none(), "fewer bytes than the count tells");
        assert!(Profile::parse(&[1, 1, 0x40, 0x01]).is_none(), "the first entry is not at midnight");
    }
}
