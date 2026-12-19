// Medtrum driver core - MTRDIAB
//! The commands of the life of a patch: prime, activate, settings, stop, alarms, resume.
//! Kotlin: `PrimePacket`, `ActivatePacket`, `SetPatchPacket`, `StopPatchPacket`,
//! `ClearPumpAlarmPacket`, `ResumePumpPacket`.
//!
//! The answers of prime, set patch, clear alarm and resume pump have no fields: [`crate::Ack`].
//!
//! Not here: `PollPatchPacket`. The Kotlin driver has this class and never sends it, so this
//! crate cannot build it.

use crate::bytes::{u16_at, u32_at};
use crate::cmd_basal::{basal_block, BasalAnswer, BasalProfile};
use crate::command::{check_answer, Ack, AnswerError, EncodeError, Expected, Request};
use crate::dose::Steps;
use crate::enums::{AlarmSetting, OpCode};
use crate::read::Message;
use core::num::NonZeroU16;

/// The settings that the patch gets at activation and with set patch.
/// Kotlin: the `desired...` values of `MedtrumProtocolState`.
///
/// The two limits are in steps of 0.05 U. Kotlin holds them in whole units (an `Int`) and
/// writes `round(units / 0.05)`: [`crate::Units::to_steps`] gives the same steps. These are
/// limits that the PUMP keeps. This crate does not compare any dose with them.
///
/// A limit of 0 steps is refused by [`activate`] and [`set_patch`]
/// ([`EncodeError::ZeroHourlyMax`], [`EncodeError::ZeroDailyMax`]). The TOP of the two limits
/// has no bound here: 65535 steps (3276.75 U) is built. A safety layer above this crate must
/// bound them before a command goes to a pump.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PatchSettings {
    /// True: the patch warns and stops after 3 days. Kotlin: `desiredPatchExpiration`.
    pub expiration: bool,
    /// How the patch tells an alarm. Kotlin: `desiredAlarmSetting`.
    pub alarm_setting: AlarmSetting,
    /// The most insulin in one hour. Kotlin: `desiredHourlyMaxInsulin`.
    pub hourly_max: Steps,
    /// The most insulin in one day. Kotlin: `desiredDailyMaxInsulin`.
    pub daily_max: Steps,
}

/// Kotlin: `PrimePacket.getRequest()`: `[16]`.
pub fn prime() -> Request<Ack> {
    Request::fixed(OpCode::Prime, [])
}

/// Kotlin: `ActivatePacket.getRequest()`:
///
/// ```text
/// byte 0      18
/// byte 1      0    auto suspend off
/// byte 2      12   auto suspend time (the pump needs it)
/// byte 3      expiration: 0 or 1
/// byte 4      alarm setting
/// byte 5-6    0, 0 low suspend off
/// byte 7      30   (the pump needs it)
/// byte 8-9    hourly max in steps
/// byte 10-11  daily max in steps
/// byte 12-13  insulin of today in steps
/// byte 14     1
/// byte 15...  the basal profile
/// ```
///
/// `tdd_today` is the insulin given so far today, in steps. Kotlin:
/// `round(tddToday / concentration / 0.05)`. It cut before, and a value that is exact in steps
/// lost one (0.15 / 0.05 is 2.9999999999999996 in floating point, so 0.15 U gave 2 steps and not
/// 3); it rounds since, so [`crate::Units::to_steps`] gives the same steps.
///
/// The patch counts insulin in its own units: one patch unit is `concentration` × U, and with U200
/// the patch counted twice the insulin of today and could stop at once. The caller divides by the
/// concentration of the patch before it converts; this command only carries the steps.
///
/// Refused: a limit of 0 steps in `settings` ([`EncodeError::ZeroHourlyMax`], then
/// [`EncodeError::ZeroDailyMax`]), and then a profile of more than 78 entries, which does not
/// fit in one command ([`EncodeError::TooLong`]).
pub fn activate(settings: &PatchSettings, tdd_today: Steps, profile: &BasalProfile) -> Result<Request<ActivateAnswer>, EncodeError> {
    check_limits(settings)?;
    let [h0, h1] = settings.hourly_max.get().to_le_bytes();
    let [d0, d1] = settings.daily_max.get().to_le_bytes();
    let [t0, t1] = tdd_today.get().to_le_bytes();
    let head = [0, 12, u8::from(settings.expiration), settings.alarm_setting.code(), 0, 0, 30, h0, h1, d0, d1, t0, t1, 1];
    Request::joined(OpCode::Activate, &head, profile.as_bytes()).ok_or(EncodeError::TooLong)
}

/// A limit of 0 steps is refused, the hourly one first. See [`PatchSettings`].
fn check_limits(settings: &PatchSettings) -> Result<(), EncodeError> {
    if settings.hourly_max.get() == 0 {
        return Err(EncodeError::ZeroHourlyMax);
    }
    if settings.daily_max.get() == 0 {
        return Err(EncodeError::ZeroDailyMax);
    }
    Ok(())
}

/// Why the patch id of an activate answer cannot be the known patch id.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PatchIdError {
    /// The pump told the id 0. Everywhere else 0 means "no patch id".
    Zero,
    /// The id is over 65535. Everywhere else the pump sends 2 bytes, so no status and no
    /// record could ever be of this patch.
    TooLarge { got: u32 },
}

/// The answer of activate.
///
/// Only `decode` makes this value: it cannot be written or changed by hand outside this crate.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ActivateAnswer {
    /// The id of the new patch as it came: 4 bytes. See [`ActivateAnswer::known_patch_id`].
    patch_id: u32,
    pub(crate) pump_seconds: u32,
    pub(crate) basal: BasalAnswer,
}

impl ActivateAnswer {
    /// The time of the pump, in pump seconds (since 2014).
    #[must_use]
    pub const fn pump_seconds(&self) -> u32 {
        self.pump_seconds
    }

    /// The basal that runs now.
    pub const fn basal(&self) -> BasalAnswer {
        self.basal
    }

    /// The id of the new patch, as the value that [`crate::parse_status`],
    /// [`crate::parse_notification`] and [`crate::get_record`] take.
    ///
    /// The answer of activate holds the id in 4 bytes; everywhere else the pump sends 2 bytes.
    /// An id of 0 and an id over 65535 are refused. NEVER make the known patch id with a plain
    /// cast (`as u16`) of [`ActivateAnswer::raw_patch_id`]: a cast would cut 65536 to 0, which
    /// means "no patch id" and takes the patch check of every status away, and it would cut
    /// 65537 to 1, which may be the id of another patch.
    pub fn known_patch_id(&self) -> Result<NonZeroU16, PatchIdError> {
        let id = u16::try_from(self.patch_id).map_err(|_| PatchIdError::TooLarge { got: self.patch_id })?;
        NonZeroU16::new(id).ok_or(PatchIdError::Zero)
    }

    /// The 4 bytes of the patch id as they came, for a log. Kotlin stores this number as
    /// `patchId`. Do not cast it: use [`ActivateAnswer::known_patch_id`].
    #[must_use]
    pub fn raw_patch_id(&self) -> u32 {
        self.patch_id
    }
}

impl Expected<ActivateAnswer> {
    /// Kotlin: `ActivatePacket.handleResponse`.
    pub fn decode(&self, message: Message<'_>) -> Result<ActivateAnswer, AnswerError> {
        let message = message.as_bytes();
        check_answer(self.op_code(), 25, message)?;
        Ok(ActivateAnswer {
            patch_id: u32_at(message, 6).ok_or(AnswerError::TooShort)?,
            pump_seconds: u32_at(message, 10).ok_or(AnswerError::TooShort)?,
            basal: basal_block(message, 14)?,
        })
    }
}

/// Kotlin: `SetPatchPacket.getRequest()`:
/// `[35, alarm setting, hourly max (2), daily max (2), expiration, 0, 12, 0, 0, 30]`.
///
/// Refused: a limit of 0 steps ([`EncodeError::ZeroHourlyMax`], then
/// [`EncodeError::ZeroDailyMax`]). The top of the two limits has no bound here, see
/// [`PatchSettings`].
pub fn set_patch(settings: &PatchSettings) -> Result<Request<Ack>, EncodeError> {
    check_limits(settings)?;
    let [h0, h1] = settings.hourly_max.get().to_le_bytes();
    let [d0, d1] = settings.daily_max.get().to_le_bytes();
    Ok(Request::fixed(OpCode::SetPatch, [settings.alarm_setting.code(), h0, h1, d0, d1, u8::from(settings.expiration), 0, 12, 0, 0, 30]))
}

/// Kotlin: `StopPatchPacket.getRequest()`: `[31]`.
pub fn stop_patch() -> Request<StopPatchAnswer> {
    Request::fixed(OpCode::StopPatch, [])
}

/// The answer of stop patch.
///
/// Only `decode` makes this value: it cannot be written or changed by hand outside this crate.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct StopPatchAnswer {
    pub(crate) sequence: u16,
    pub(crate) patch_id: u16,
}

impl StopPatchAnswer {
    /// The sequence number of the stop.
    #[must_use]
    pub const fn sequence(&self) -> u16 {
        self.sequence
    }

    /// The patch id.
    #[must_use]
    pub const fn patch_id(&self) -> u16 {
        self.patch_id
    }
}

impl Expected<StopPatchAnswer> {
    /// Kotlin: `StopPatchPacket.handleResponse`.
    pub fn decode(&self, message: Message<'_>) -> Result<StopPatchAnswer, AnswerError> {
        let message = message.as_bytes();
        check_answer(self.op_code(), 10, message)?;
        Ok(StopPatchAnswer {
            sequence: u16_at(message, 6).ok_or(AnswerError::TooShort)?,
            patch_id: u16_at(message, 8).ok_or(AnswerError::TooShort)?,
        })
    }
}

/// Kotlin: `ClearPumpAlarmPacket.getRequest()`: `[115, clear type (2 bytes)]`.
/// Kotlin takes an `Int` and writes its low 2 bytes; here the type is 2 bytes from the start.
pub fn clear_alarm(clear_type: u16) -> Request<Ack> {
    let [c0, c1] = clear_type.to_le_bytes();
    Request::fixed(OpCode::ClearAlarm, [c0, c1])
}

/// Kotlin: `ResumePumpPacket.getRequest()`: `[29]`.
pub fn resume_pump() -> Request<Ack> {
    Request::fixed(OpCode::ResumePump, [])
}
