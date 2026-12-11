// Medtrum driver core - MTRDIAB
//! The bolus commands. Kotlin: `SetBolusPacket`, `CancelBolusPacket`.
//!
//! The answers have no fields: [`crate::Ack`].
//!
//! Not here: `SetBolusMotorPacket` and `ReadBolusStatePacket`. The Kotlin driver has these
//! classes and never sends them, so this crate cannot build them.

use crate::command::{Ack, EncodeError, Request};
use crate::dose::Steps;
use crate::enums::OpCode;

/// Kotlin: `SetBolusPacket.getRequest()`: `[19, 1, steps (2 bytes), 0]`. 1 is the type "normal
/// bolus".
///
/// The amount is in steps of 0.05 U. The caller makes them from units with
/// [`crate::Units::to_steps`], sees how many they are, and then builds the command. Kotlin
/// takes units and rounds inside the packet class.
///
/// A bolus of 0 steps is refused: [`EncodeError::ZeroBolus`]. There is no upper limit here but
/// the 2 bytes of the field (65535 steps, 3276.75 U): the limits of a dose are the work of a
/// safety layer above this crate.
pub fn set_bolus(amount: Steps) -> Result<Request<Ack>, EncodeError> {
    if amount.get() == 0 {
        return Err(EncodeError::ZeroBolus);
    }
    let [s0, s1] = amount.get().to_le_bytes();
    Ok(Request::fixed(OpCode::SetBolus, [1, s0, s1, 0]))
}

/// Kotlin: `CancelBolusPacket.getRequest()`: `[20, 1]`. 1 is the type "normal bolus".
pub fn cancel_bolus() -> Request<Ack> {
    Request::fixed(OpCode::CancelBolus, [1])
}
