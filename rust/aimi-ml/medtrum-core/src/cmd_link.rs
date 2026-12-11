// Medtrum driver core - MTRDIAB
//! The commands that open a link with the pump: authorize, device type, time, synchronize,
//! subscribe. Kotlin: `AuthorizePacket`, `GetDeviceTypePacket`, `GetTimePacket`, `SetTimePacket`,
//! `SetTimeZonePacket`, `SynchronizePacket` (request only), `SubscribePacket`.
//!
//! The answer of synchronize carries the pump status: it is read in `status.rs`.

use crate::bytes::{u32_at, u8_at};
use crate::command::{check_answer, Ack, AnswerError, EncodeError, Expected, Request, TimeZoneAck};
use crate::crypt::key_gen;
use crate::enums::OpCode;
use crate::read::Message;
use crate::status::SynchronizeAnswer;
use crate::time::pump_seconds_to_unix_millis;

/// Kotlin: `AuthorizePacket.getRequest()`.
///
/// `[5, 2, session token (4 bytes), key (4 bytes)]`. 2 is the role "pump". The key is
/// [`key_gen`] of the pump serial number.
///
/// Kotlin holds the session token in a `Long` and writes its low 4 bytes; here it is 4 bytes
/// from the start. The serial number stays a 64-bit number, as [`key_gen`] takes it.
pub fn authorize(session_token: u32, pump_serial: i64) -> Request<AuthorizeAnswer> {
    let [t0, t1, t2, t3] = session_token.to_le_bytes();
    // Kotlin: `key.toByteArray(4)`, the low 4 bytes. `key_gen` gives 0..=u32::MAX.
    let [k0, k1, k2, k3] = (key_gen(pump_serial) as u32).to_le_bytes();
    Request::fixed(OpCode::Authorize, [2, t0, t1, t2, t3, k0, k1, k2, k3])
}

/// The answer of authorize.
///
/// Only `decode` makes this value: it cannot be written or changed by hand outside this crate.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct AuthorizeAnswer {
    pub(crate) device_type: u8,
    pub(crate) version: [u8; 3],
}

impl AuthorizeAnswer {
    /// The device type, one byte. Kotlin: `deviceType`.
    #[must_use]
    pub const fn device_type(&self) -> u8 {
        self.device_type
    }

    /// The three numbers of the software version. Kotlin joins them with points (`swVersion`).
    #[must_use]
    pub const fn version(&self) -> [u8; 3] {
        self.version
    }
}

impl Expected<AuthorizeAnswer> {
    /// Kotlin: `AuthorizePacket.handleResponse`. Byte 6 is not read; the fields are bytes 7 to
    /// 10.
    pub fn decode(&self, message: Message<'_>) -> Result<AuthorizeAnswer, AnswerError> {
        let message = message.as_bytes();
        check_answer(self.op_code(), 11, message)?;
        let byte = |at| u8_at(message, at).ok_or(AnswerError::TooShort);
        Ok(AuthorizeAnswer { device_type: byte(7)?, version: [byte(8)?, byte(9)?, byte(10)?] })
    }
}

/// Kotlin: `GetDeviceTypePacket.getRequest()`: `[6]`.
pub fn get_device_type() -> Request<DeviceTypeAnswer> {
    Request::fixed(OpCode::GetDeviceType, [])
}

/// The answer of get device type.
///
/// Only `decode` makes this value: it cannot be written or changed by hand outside this crate.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct DeviceTypeAnswer {
    pub(crate) device_type: u8,
    pub(crate) serial: u32,
}

impl DeviceTypeAnswer {
    /// The device type, one byte.
    #[must_use]
    pub const fn device_type(&self) -> u8 {
        self.device_type
    }

    /// The serial number of the pump, 4 bytes.
    #[must_use]
    pub const fn serial(&self) -> u32 {
        self.serial
    }
}

impl Expected<DeviceTypeAnswer> {
    /// Kotlin: `GetDeviceTypePacket.handleResponse`.
    pub fn decode(&self, message: Message<'_>) -> Result<DeviceTypeAnswer, AnswerError> {
        let message = message.as_bytes();
        check_answer(self.op_code(), 11, message)?;
        Ok(DeviceTypeAnswer {
            device_type: u8_at(message, 6).ok_or(AnswerError::TooShort)?,
            serial: u32_at(message, 7).ok_or(AnswerError::TooShort)?,
        })
    }
}

/// Kotlin: `GetTimePacket.getRequest()`: `[11]`.
pub fn get_time() -> Request<TimeAnswer> {
    Request::fixed(OpCode::GetTime, [])
}

/// The answer of get time.
///
/// Only `decode` makes this value: it cannot be written or changed by hand outside this crate.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct TimeAnswer {
    pub(crate) pump_seconds: u32,
}

impl TimeAnswer {
    /// The time of the pump, in seconds since 2014.
    #[must_use]
    pub const fn pump_seconds(&self) -> u32 {
        self.pump_seconds
    }

    /// The time of the pump in milliseconds since 1970, which is what Kotlin stores.
    #[must_use]
    pub fn unix_millis(&self) -> i64 {
        pump_seconds_to_unix_millis(self.pump_seconds)
    }
}

impl Expected<TimeAnswer> {
    /// Kotlin: `GetTimePacket.handleResponse`.
    pub fn decode(&self, message: Message<'_>) -> Result<TimeAnswer, AnswerError> {
        let message = message.as_bytes();
        check_answer(self.op_code(), 10, message)?;
        Ok(TimeAnswer { pump_seconds: u32_at(message, 6).ok_or(AnswerError::TooShort)? })
    }
}

/// Kotlin: `SetTimePacket.getRequest()`: `[10, 2, time (4 bytes)]`.
///
/// The time is the pump time in seconds since 2014, which the caller makes with
/// [`crate::pump_seconds_from_unix_millis`]. Kotlin reads its clock here.
pub fn set_time(pump_seconds: u32) -> Request<Ack> {
    let [t0, t1, t2, t3] = pump_seconds.to_le_bytes();
    Request::fixed(OpCode::SetTime, [2, t0, t1, t2, t3])
}

/// Kotlin: `SetTimeZonePacket.getRequest()`: `[12, offset (2 bytes), time (4 bytes)]`.
///
/// `utc_offset_minutes` is the offset of the phone from UTC. As in Kotlin, an offset over 720
/// minutes (12 hours) is sent as the offset minus 1440 (the pump refuses more than +12 hours),
/// and a negative offset is sent as a 16-bit number with a sign.
///
/// Kotlin writes the low 16 bits of whatever comes out. This function refuses an offset whose
/// result does not fit in 16 bits with a sign: [`EncodeError::UtcOffsetTooLow`] or
/// [`EncodeError::UtcOffsetTooHigh`]. Real offsets are -720 to 840 minutes.
pub fn set_time_zone(utc_offset_minutes: i32, pump_seconds: u32) -> Result<Request<TimeZoneAck>, EncodeError> {
    let sent = if utc_offset_minutes > 720 { utc_offset_minutes - 1440 } else { utc_offset_minutes };
    let sent = i16::try_from(sent).map_err(|_| if sent < 0 { EncodeError::UtcOffsetTooLow } else { EncodeError::UtcOffsetTooHigh })?;
    // Kotlin: `if (calcOffset < 0) calcOffset += 65536`, then the low 2 bytes. These are the
    // 2 bytes of the 16-bit number with a sign.
    let [o0, o1] = sent.to_le_bytes();
    let [t0, t1, t2, t3] = pump_seconds.to_le_bytes();
    Ok(Request::fixed(OpCode::SetTimeZone, [o0, o1, t0, t1, t2, t3]).with_note(utc_offset_minutes))
}

/// Kotlin: `SynchronizePacket.getRequest()`: `[3]`.
pub fn synchronize() -> Request<SynchronizeAnswer> {
    Request::fixed(OpCode::Synchronize, [])
}

/// Kotlin: `SubscribePacket.getRequest()`: `[4, 0xFF, 0x0F]` (4095: all 12 kinds of
/// notification).
pub fn subscribe() -> Request<Ack> {
    Request::fixed(OpCode::Subscribe, [0xff, 0x0f])
}
