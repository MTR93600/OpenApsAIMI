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
    /// 0x0008: the basal that runs.
    pub basal: Option<BasalNow>,
    /// 0x0008, when no basal runs: the field is one byte 0 and not 12 bytes. Not used together
    /// with `basal`.
    pub no_basal: bool,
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
        if self.no_basal && self.basal.is_none() {
            mask |= 0x0008;
            out = out.u8(0);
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

/// Which firmware the emulated pump base has. It changes lengths only: the field logs show three
/// firmware versions of one device type, and they differ in the lengths below.
///
/// FIELD F07: the data of a record is longer on the two newer versions: a basal record has 16
/// or 20 bytes, a bolus record 28 or 32, an alarm record (kind 3) 16 or 20, a record of kind 12
/// has 12 or 16, and a record of kind 10 has 24 (seen on one version only) [142 records].
/// FIELD F21: the answer of authorize has 7 field bytes on the two older versions and 9 on the
/// newest one [68 links].
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Firmware {
    /// The oldest of the three: the short records.
    Old,
    /// The middle one: the long records, and one more record at a fault.
    Middle,
    /// The newest one: the long records and the long answer of authorize.
    New,
}

impl Firmware {
    /// All three, for a test that runs over each.
    pub const ALL: [Firmware; 3] = [Firmware::Old, Firmware::Middle, Firmware::New];

    /// The bytes that a record has more than on the oldest version.
    fn extra(self) -> usize {
        if self == Firmware::Old {
            0
        } else {
            4
        }
    }

    /// The number of data bytes of a record of this kind. `None` for a kind that the field
    /// logs do not hold.
    pub fn record_len(self, kind: u8) -> Option<usize> {
        match kind {
            RECORD_TYPE_BOLUS => Some(28 + self.extra()),
            RECORD_TYPE_BASAL => Some(16 + self.extra()),
            RECORD_TYPE_ALARM => Some(16 + self.extra()),
            RECORD_TYPE_TDD => Some(68),
            10 => Some(24),
            12 => Some(12 + self.extra()),
            _ => None,
        }
    }

    /// The field bytes of the answer of authorize.
    pub fn authorize_len(self) -> usize {
        if self == Firmware::New {
            9
        } else {
            7
        }
    }
}

/// One record of the history of the patch.
///
/// FIELD F23: records of the kinds 1 (bolus), 2 (basal), 3 (alarm), 10 and 12 take sequence
/// numbers [142 records: 15, 121, 2, 1 and 3]. The Kotlin reader reads kinds 1 and 2 and passes
/// over the others. What the bytes of the kinds 3, 10 and 12 mean is not known: the emulator
/// writes bytes 0 of the seen length.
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
    /// A basal that ended. A basal that runs has no record.
    Basal {
        /// The position in the Kotlin list `BasalType`.
        basal_type: u8,
        rate_steps: u16,
        start_seconds: u32,
        end_seconds: u32,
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
    /// A record of another kind (3, 10 or 12). Its bytes are 0.
    Other {
        /// The record type byte.
        kind: u8,
    },
}

/// The record type byte of a bolus record. Kotlin: `BOLUS_RECORD`.
pub const RECORD_TYPE_BOLUS: u8 = 1;
/// Kotlin: `BASAL_RECORD`.
pub const RECORD_TYPE_BASAL: u8 = 2;
/// Kotlin: `ALARM_RECORD`.
pub const RECORD_TYPE_ALARM: u8 = 3;
/// Kotlin: `TDD_RECORD`.
pub const RECORD_TYPE_TDD: u8 = 9;

impl Record {
    /// The fields of the answer of get record for this record: the head (12 bytes), then the
    /// record, with the data length of `firmware`.
    ///
    /// SEEN S03: the head is `170, length, record type, 255, serial (4), patch id (2), sequence
    /// (2)`, and the length byte is the number of bytes of the record plus 12: 40 for a bolus
    /// record of 28 bytes, 28 for a basal record of 16 bytes, 80 for a daily total of 68 bytes
    /// (the vectors of Kotlin `GetRecordPacketTest`).
    pub fn answer_fields(&self, serial: u32, patch_id: u16, sequence: u16, firmware: Firmware) -> Vec<u8> {
        let (record_type, mut data) = match *self {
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
                // FIELD F08: in the record of a temporary basal the percent field holds the rate
                // in steps [60 records].
                let percent = if basal_type == 6 { rate_steps } else { 0 };
                (
                    RECORD_TYPE_BASAL,
                    Bytes::default().u32(start_seconds).u32(end_seconds).u8(basal_type).u8(end_reason).u16(rate_steps).u16(delivered_steps).u16(percent).0,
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
            Record::Other { kind } => (kind, Vec::new()),
        };
        // The length of the firmware: the bytes after the known ones are 0. GUESS G52: where the
        // 4 bytes more of the newer versions are, and what they hold. Here they are 4 bytes 0
        // at the end, which the Kotlin reader does not read.
        data.resize(firmware.record_len(record_type).unwrap_or(data.len()), 0);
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

    /// The minutes from `minute_of_day` to the next start of an entry whose rate is not
    /// `running` (the entries of the next day count). `None` when no entry has another rate.
    pub fn minutes_to_rate_change(&self, minute_of_day: u16, running: u16) -> Option<u32> {
        let today = self.entries.iter().filter(|entry| entry.0 > minute_of_day).map(|entry| (u32::from(entry.0 - minute_of_day), entry.1));
        let next_day = self.entries.iter().map(|entry| ((u32::from(entry.0) + 1440).saturating_sub(u32::from(minute_of_day)), entry.1));
        today.chain(next_day).find(|&(_, rate)| rate != running).map(|(minutes, _)| minutes)
    }
}

#[cfg(test)]
mod tests {
    use super::{BasalNow, Profile, StatusFields};

    #[test]
    fn a_status_has_its_mask_and_its_fields_in_the_order_of_the_bits() {
        // Every number here is made up for this test.
        let status = StatusFields {
            suspend_seconds: Some(0x0a0b_0c0d),
            bolus: Some((true, 0x0102)),
            extended_bolus: true,
            reservoir: Some(0x0304),
            battery: Some((0x0abc, 0x0def)),
            storage: Some((0x0506, 0x0708)),
            alarm: Some((0x0004, 0)),
            patch_age: Some(0x1112_1314),
            magneto_place: Some(0x1516),
            cgm: true,
            ..Default::default()
        };
        assert_eq!(
            status.encode(),
            [
                0xa7, 0x1f, // the mask: 0x0001, 2, 4, 0x20, 0x80, 0x100, 0x200, 0x400, 0x800, 0x1000
                0x0d, 0x0c, 0x0b, 0x0a, // suspend time
                0x80, 0x02, 0x01, // bolus: done, steps
                0x80, 0x00, 0x00, // extended bolus: done, nothing
                0x04, 0x03, // reservoir
                0xbc, 0xfa, 0xde, // battery: 0xabc and 0xdef, 12 bits each
                0x06, 0x05, 0x08, 0x07, // storage
                0x04, 0x00, 0x00, 0x00, // alarm
                0x14, 0x13, 0x12, 0x11, // patch age
                0x16, 0x15, // magneto place
                0, 0, 0, 0, 0, // CGM
            ]
        );
        let basal = BasalNow { basal_type: 9, sequence: 0x2122, patch_id: 0x2324, start_seconds: 0x3132_3334, rate_steps: 0x0345, delivered_steps: 0x0067 };
        let status = StatusFields {
            bolus: Some((false, 3)),
            basal: Some(basal),
            prime_progress: Some(0x41),
            patch_start_seconds: Some(0x5152_5354),
            auto_status: Some(0x6162),
            ..Default::default()
        };
        assert_eq!(
            status.encode(),
            [
                0x5a, 0x40, // the mask: 2, 8, 0x10, 0x40, 0x4000
                0x00, 0x03, 0x00, // bolus: not done, steps
                9, 0x22, 0x21, 0x24, 0x23, 0x34, 0x33, 0x32, 0x31, // basal: type, sequence, patch id, start
                0x45, 0x73, 0x06, // basal: rate 0x345 and given 0x067, 12 bits each
                0x41, // prime progress
                0x54, 0x53, 0x52, 0x51, // patch start
                0x62, 0x61, // auto status
            ]
        );
        assert_eq!(basal.answer_block(), [9, 0x45, 0x03, 0x22, 0x21, 0x24, 0x23, 0x34, 0x33, 0x32, 0x31]);
        // No basal runs: the basal bit is set and its field is one byte 0.
        let status = StatusFields { no_basal: true, reservoir: Some(0x0304), ..Default::default() };
        assert_eq!(status.encode(), [0x28, 0x00, 0x00, 0x04, 0x03]);
        // A basal that runs is told in full, whatever `no_basal` says.
        let status = StatusFields { basal: Some(basal), no_basal: true, ..Default::default() };
        assert_eq!(status.encode().len(), 2 + 12);
    }

    #[test]
    fn a_record_has_the_length_of_its_firmware() {
        use super::{Firmware, Record};
        let basal = Record::Basal { basal_type: 6, rate_steps: 0x0102, start_seconds: 0x0a0b_0c0d, end_seconds: 0x1a1b_1c1d, end_reason: 7, delivered_steps: 0x0304 };
        let old = basal.answer_fields(0x2122_2324, 0x3132, 0x4142, Firmware::Old);
        assert_eq!(
            old,
            [
                170, 28, 2, 255, // head: 170, the length of the data and 12, the kind, 255
                0x24, 0x23, 0x22, 0x21, 0x32, 0x31, 0x42, 0x41, // serial, patch id, sequence
                0x0d, 0x0c, 0x0b, 0x0a, 0x1d, 0x1c, 0x1b, 0x1a, // start, end
                6, 7, 0x02, 0x01, 0x04, 0x03, 0x02, 0x01, // type, end reason, rate, given, percent
            ]
        );
        for firmware in [Firmware::Middle, Firmware::New] {
            let long = basal.answer_fields(0x2122_2324, 0x3132, 0x4142, firmware);
            assert_eq!(long[1], 32);
            assert_eq!((&long[2..28], &long[28..]), (&old[2..], &[0u8; 4][..]), "the same bytes, and 4 bytes 0 after them");
        }
        // A record of another kind: the head and bytes 0.
        let other = Record::Other { kind: 10 }.answer_fields(1, 2, 3, Firmware::Middle);
        assert_eq!((other.len(), other[1], other[2]), (12 + 24, 36, 10));
        assert!(other[12..].iter().all(|byte| *byte == 0));
        assert_eq!(Record::Other { kind: 12 }.answer_fields(1, 2, 3, Firmware::Old).len(), 12 + 12);
        assert_eq!(Record::Other { kind: 3 }.answer_fields(1, 2, 3, Firmware::New).len(), 12 + 20);
    }

    #[test]
    fn a_profile_gives_its_rate_and_its_next_change() {
        // 00:00 13 steps, 07:30 9 steps: (13 << 12 | 0) and (9 << 12 | 450), lowest byte first.
        let profile = Profile::parse(&[2, 0x00, 0xd0, 0x00, 0xc2, 0x91, 0x00]).unwrap();
        assert_eq!(profile.entries, [(0, 13), (450, 9)]);
        assert_eq!((profile.rate_at(0), profile.rate_at(449), profile.rate_at(450), profile.rate_at(1439)), (13, 13, 9, 9));
        assert_eq!(profile.minutes_to_rate_change(0, 13), Some(450));
        assert_eq!(profile.minutes_to_rate_change(449, 13), Some(1));
        assert_eq!(profile.minutes_to_rate_change(450, 9), Some(990), "to midnight, where the rate is 13 again");
        // A profile whose entries all have one rate never changes its rate.
        let flat = Profile::parse(&[2, 0x00, 0x00, 0x00, 0xc2, 0x01, 0x00]).unwrap();
        assert_eq!(flat.entries, [(0, 0), (450, 0)]);
        assert_eq!(flat.minutes_to_rate_change(100, 0), None);
        assert!(Profile::parse(&[]).is_none());
        assert!(Profile::parse(&[0]).is_none());
        assert!(Profile::parse(&[2, 0, 0xd0, 0x00]).is_none(), "fewer bytes than the count tells");
        assert!(Profile::parse(&[1, 1, 0xd0, 0x00]).is_none(), "the first entry is not at midnight");
    }
}
