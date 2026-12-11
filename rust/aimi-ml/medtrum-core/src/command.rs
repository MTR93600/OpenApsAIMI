// Medtrum driver core - MTRDIAB
//! What every command and every answer share.
//! Kotlin: class `MedtrumPacket` in `comm/packets/MedtrumPacket.kt`.
//!
//! A command is the op code followed by its parameters: the bytes that Kotlin `getRequest()`
//! gives and that go to [`crate::CommandPackets`]. An answer is the joined message of
//! [`crate::ReadData`]:
//!
//! ```text
//! byte 0     size
//! byte 1     op code of the command it answers
//! byte 2     sequence number
//! byte 3     packet index
//! byte 4-5   response code, lowest byte first: 0 is good, 16384 is "wait", all else is an error
//! byte 6...  the fields of the answer
//! ```
//!
//! This module decides nothing. It builds bytes from what the caller gives, and it tells what
//! an answer says.
//!
//! A function that builds a command gives a [`Request`]: the [`Command`] and, with it, the
//! answer that this command expects ([`Expected`]). The command goes to
//! [`crate::CommandPackets::new`], which takes it for good. The answer is read with the
//! `decode` function of that [`Expected`], which refuses an answer with the op code of another
//! command. `decode` takes a [`Message`], which only [`crate::ReadData::message`] makes: an
//! answer that is not complete, or that has a wrong checksum or packet index, never gets here.

use crate::bytes::{u16_at, u8_at};
use crate::enums::OpCode;
use crate::read::Message;
use crate::write::MAX_COMMAND_LEN;
use core::fmt;
use core::marker::PhantomData;

/// The response code that means "not done yet, another answer will come".
/// Kotlin: `RESP_WAITING`.
pub const RESPONSE_WAITING: u16 = 16384;

/// The shortest answer: 6 bytes, up to the end of the response code. Kotlin: `RESP_RESULT_END`.
pub const MIN_ANSWER_LEN: usize = 6;

/// One command, ready for [`crate::CommandPackets::new`].
///
/// It cannot be copied: one built command is sent once. To send the same thing again, build it
/// again, which is a decision of the caller.
#[must_use = "a command that is not given to CommandPackets is not sent"]
#[derive(Debug, PartialEq, Eq)]
pub struct Command {
    bytes: [u8; MAX_COMMAND_LEN],
    len: usize,
}

impl Command {
    /// `op_code` followed by `parameters`. `None` when both do not fit in one command.
    fn build(op_code: OpCode, parameters: &[u8], more: &[u8]) -> Option<Self> {
        let mut bytes = [0u8; MAX_COMMAND_LEN];
        *bytes.first_mut()? = op_code.code();
        let first_end = 1usize.checked_add(parameters.len())?;
        let len = first_end.checked_add(more.len())?;
        bytes.get_mut(1..first_end)?.copy_from_slice(parameters);
        bytes.get_mut(first_end..len)?.copy_from_slice(more);
        Some(Self { bytes, len })
    }

    /// Any bytes as a command, for the tests of the packet cutter only. This does not exist in
    /// the built crate: a command for a pump comes from one of the command functions.
    #[cfg(test)]
    pub(crate) fn raw_for_tests(bytes: &[u8]) -> Result<Self, RawCommandError> {
        if bytes.is_empty() {
            return Err(RawCommandError::Empty);
        }
        let mut copy = [0u8; MAX_COMMAND_LEN];
        copy.get_mut(..bytes.len()).ok_or(RawCommandError::TooLong)?.copy_from_slice(bytes);
        Ok(Self { bytes: copy, len: bytes.len() })
    }

    /// The op code followed by the parameters.
    #[must_use]
    pub fn as_bytes(&self) -> &[u8] {
        self.bytes.get(..self.len).unwrap_or(&[])
    }

    /// The first byte.
    #[must_use]
    pub fn op_code(&self) -> u8 {
        self.bytes.first().copied().unwrap_or(0)
    }
}

/// Why [`Command::raw_for_tests`] gives no command.
#[cfg(test)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum RawCommandError {
    /// No byte, so no op code. Kotlin `WriteCommandPackets` throws here (`data[0]`).
    Empty,
    /// More than [`MAX_COMMAND_LEN`] bytes. Kotlin keeps the low 8 bits of the size.
    TooLong,
}

/// The answer that one command expects. It comes with the command, in a [`Request`].
///
/// `A` is what a good answer gives: [`Ack`] for an answer without fields, or the answer type of
/// the command. The `decode` function of each kind checks first that the answer has the op code
/// of the command that was built; an answer to another command gives
/// [`AnswerError::WrongOpCode`].
///
/// The sequence number of the answer (byte 2) is not checked, as in Kotlin. [`crate::Link`]
/// gives each command its number; whether the pump sends that number back is not known yet.
///
/// `decode` takes `&self`, so one answer can be read more than once. That is needed for the
/// answer "wait" ([`AnswerError::Waiting`]), after which the real answer comes. Nothing here
/// stops a caller from reading, and then storing, one good answer twice.
#[must_use = "the answer of a command must be read with this value"]
pub struct Expected<A> {
    op_code: OpCode,
    /// A number of the command that the answer type needs: the offset of set time zone. 0 for
    /// every other command.
    note: i32,
    answer: PhantomData<fn() -> A>,
}

impl<A> Expected<A> {
    /// The op code that the answer must carry: the one of the command.
    #[must_use]
    pub fn op_code(&self) -> OpCode {
        self.op_code
    }
}

impl<A> fmt::Debug for Expected<A> {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("Expected").field("op_code", &self.op_code).finish()
    }
}

/// A good answer that has no fields: the pump took the command.
///
/// Only `decode` makes this value: it cannot be written by hand outside this crate.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Ack(pub(crate) ());

/// The good answer of set time zone: the pump took the offset. It holds the offset that the
/// command was built with, so the pump state can store it without asking the caller again.
///
/// Only the `decode` of a set time zone request makes this value.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct TimeZoneAck {
    utc_offset_minutes: i32,
}

impl TimeZoneAck {
    /// The offset from UTC that was given to [`crate::set_time_zone`], in minutes. Kotlin:
    /// `offsetMinutes` of `SetTimeZonePacket`, the number before the "minus one day" change.
    #[must_use]
    pub const fn utc_offset_minutes(&self) -> i32 {
        self.utc_offset_minutes
    }
}

impl Expected<TimeZoneAck> {
    /// Reads the answer of set time zone: "good", "wait" or an error.
    /// Kotlin: `SetTimeZonePacket.handleResponse`.
    pub fn decode(&self, message: Message<'_>) -> Result<TimeZoneAck, AnswerError> {
        check_answer(self.op_code, MIN_ANSWER_LEN, message.as_bytes())?;
        Ok(TimeZoneAck { utc_offset_minutes: self.note })
    }
}

impl Expected<Ack> {
    /// Reads the answer of a command that has no fields: "good", "wait" or an error.
    ///
    /// Kotlin: the packet classes that do not override `handleResponse` (subscribe, set time,
    /// prime, set bolus, cancel bolus, set patch, clear alarm, resume pump).
    pub fn decode(&self, message: Message<'_>) -> Result<Ack, AnswerError> {
        check_answer(self.op_code, MIN_ANSWER_LEN, message.as_bytes())?;
        Ok(Ack(()))
    }
}

/// One command with the answer it expects. Every function that builds a command gives this.
#[must_use = "a request that is not sent does nothing"]
#[derive(Debug)]
pub struct Request<A> {
    command: Command,
    expected: Expected<A>,
}

impl<A> Request<A> {
    /// A command of a size known when the code is built: `op_code`, then `parameters`. A size
    /// over the limit does not build.
    pub(crate) fn fixed<const N: usize>(op_code: OpCode, parameters: [u8; N]) -> Self {
        const {
            assert!(N < MAX_COMMAND_LEN);
        }
        let mut bytes = [0u8; MAX_COMMAND_LEN];
        for (slot, byte) in bytes.iter_mut().zip(core::iter::once(op_code.code()).chain(parameters)) {
            *slot = byte;
        }
        Self { command: Command { bytes, len: N + 1 }, expected: Expected { op_code, note: 0, answer: PhantomData } }
    }

    /// The same request with a number for its answer type. See [`Expected`].
    pub(crate) fn with_note(mut self, note: i32) -> Self {
        self.expected.note = note;
        self
    }

    /// `op_code`, then `parameters`, then `more`. `None` when all do not fit in one command.
    pub(crate) fn joined(op_code: OpCode, parameters: &[u8], more: &[u8]) -> Option<Self> {
        let command = Command::build(op_code, parameters, more)?;
        Some(Self { command, expected: Expected { op_code, note: 0, answer: PhantomData } })
    }

    /// The command, to look at its bytes before it is sent.
    #[must_use]
    pub fn command(&self) -> &Command {
        &self.command
    }

    /// The answer that the command expects.
    #[must_use = "the answer of a command must be read with this value"]
    pub fn expected(&self) -> &Expected<A> {
        &self.expected
    }

    /// The command for [`crate::CommandPackets::new`], and the value that reads its answer.
    ///
    /// A caller gives the request to [`crate::Link::send`], which counts the sequence number.
    /// This function is the way around the link: it is kept for the tests, and it is hidden in
    /// the documentation.
    #[doc(hidden)]
    #[must_use = "the command must be sent and its answer must be read"]
    pub fn into_parts(self) -> (Command, Expected<A>) {
        (self.command, self.expected)
    }
}

/// Why a command was not built.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum EncodeError {
    /// A bolus of 0 steps. Kotlin builds the command. Here a bolus that gives no insulin is
    /// refused, so that a dose that was rounded to nothing is seen and not sent.
    ZeroBolus,
    /// A temporary basal of 0 minutes. Kotlin builds the command. A RATE of 0 is legal (a zero
    /// temporary basal is a safety action); a length of 0 is not.
    ZeroDuration,
    /// The most insulin in one hour of the patch settings is 0 steps. Kotlin builds the
    /// command. A limit of 0 is not a limit that a patch can work with; it is refused so that a
    /// value that was never set is seen and not sent.
    ZeroHourlyMax,
    /// The most insulin in one day of the patch settings is 0 steps. Kotlin builds the command.
    /// See [`EncodeError::ZeroHourlyMax`].
    ZeroDailyMax,
    /// The time zone offset is under what 16 bits with a sign hold. Kotlin writes the low 2
    /// bytes.
    UtcOffsetTooLow,
    /// The time zone offset is over what 16 bits with a sign hold. Kotlin writes the low 2
    /// bytes.
    UtcOffsetTooHigh,
    /// The command would be longer than [`MAX_COMMAND_LEN`]: a basal profile of more than 78
    /// entries in the activate command.
    TooLong,
}

/// Why an answer gives no result.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AnswerError {
    /// The message is shorter than 6 bytes, or it says "good" and is shorter than the fields of
    /// this answer. Kotlin: `failed = true`.
    TooShort,
    /// The op code is not the one of the command. Kotlin: `failed = true`.
    WrongOpCode { got: u8 },
    /// The response code is 16384: the pump is not done, another answer will come.
    /// Kotlin: `handleResponse` gives false and `failed` stays false.
    Waiting,
    /// The pump gave an error code. Kotlin: `failed = true`.
    PumpError { code: u16 },
    /// The pump state byte is not in the list. Kotlin throws (`MedtrumPumpState.fromByte`).
    UnknownPumpState(u8),
    /// The basal type is not in the list. Kotlin throws (`enumValues<BasalType>()[...]`).
    UnknownBasalType(u8),
    /// The bolus type is not in the list. Kotlin throws (`enumValues<BolusType>()[...]`).
    UnknownBolusType(u8),
    /// The fixed part is there but a later part is cut. Kotlin throws (`copyOfRange`).
    Truncated,
}

/// What the Kotlin code does where this crate gives an [`AnswerError`].
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum KotlinOutcome {
    /// `handleResponse` gives false and `failed` is true.
    Failed,
    /// `handleResponse` gives false and `failed` is false.
    Waiting,
    /// An exception leaves `handleResponse`.
    Throws,
}

impl AnswerError {
    /// What the Kotlin code does in this case.
    #[must_use]
    pub fn kotlin_outcome(self) -> KotlinOutcome {
        match self {
            AnswerError::TooShort | AnswerError::WrongOpCode { .. } | AnswerError::PumpError { .. } => KotlinOutcome::Failed,
            AnswerError::Waiting => KotlinOutcome::Waiting,
            AnswerError::UnknownPumpState(_) | AnswerError::UnknownBasalType(_) | AnswerError::UnknownBolusType(_) | AnswerError::Truncated => {
                KotlinOutcome::Throws
            }
        }
    }
}

/// The checks that every answer gets. Kotlin: `MedtrumPacket.handleResponse`.
///
/// `op_code` is the one of the command that was sent; it comes from the [`Expected`] value.
/// `min_len` is the length of the message up to the end of the fixed fields of this answer
/// (Kotlin: `expectedMinRespLength`). The order of the checks is the Kotlin order: 6 bytes,
/// then the op code, then the response code, and the length only when the code is "good".
///
/// The size byte, the sequence number and the packet index (bytes 0, 2 and 3) are not looked
/// at, as in Kotlin.
pub(crate) fn check_answer(op_code: OpCode, min_len: usize, message: &[u8]) -> Result<(), AnswerError> {
    if message.len() < MIN_ANSWER_LEN {
        return Err(AnswerError::TooShort);
    }
    let got = u8_at(message, 1).ok_or(AnswerError::TooShort)?;
    let code = u16_at(message, 4).ok_or(AnswerError::TooShort)?;
    if got != op_code.code() {
        return Err(AnswerError::WrongOpCode { got });
    }
    if code == 0 {
        if message.len() < min_len {
            return Err(AnswerError::TooShort);
        }
        return Ok(());
    }
    if code == RESPONSE_WAITING {
        return Err(AnswerError::Waiting);
    }
    Err(AnswerError::PumpError { code })
}

#[cfg(test)]
mod tests {
    use super::{AnswerError, Expected};
    use crate::cmd_link::{get_time, synchronize};
    use crate::read::Message;
    use crate::record::{get_record, RecordIndex};

    /// A message of fewer than 6 bytes is too short for every reader. [`crate::ReadData`] never
    /// gives a message of fewer than 3 bytes, so the lengths 0 to 2 can only be given here,
    /// where a message can be made from raw bytes. The vector files hold such lines (Kotlin
    /// marks them as failed); the tests in `tests/` count them and cannot run them.
    #[test]
    fn a_message_under_6_bytes_is_too_short_for_every_kind_of_reader() {
        let good_time = [10u8, 11, 0, 0, 0, 0, 1, 2, 3, 4];
        for len in 0..6 {
            let message = Message::raw_for_tests(&good_time[..len]);
            let (_, time) = get_time().into_parts();
            assert_eq!(time.decode(message), Err(AnswerError::TooShort), "length {len}");
            let ack: Expected<super::Ack> = crate::cmd_link::subscribe().into_parts().1;
            assert_eq!(ack.decode(message), Err(AnswerError::TooShort), "length {len}");
            assert_eq!(synchronize().into_parts().1.decode(message, None), Err(AnswerError::TooShort), "length {len}");
            assert_eq!(get_record(RecordIndex::new(0), None).into_parts().1.decode(message), Err(AnswerError::TooShort), "length {len}");
        }
        let (_, time) = get_time().into_parts();
        assert_eq!(time.decode(Message::raw_for_tests(&good_time)).map(|answer| answer.pump_seconds), Ok(0x0403_0201));
    }
}
