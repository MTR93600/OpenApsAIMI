// Medtrum driver core - MTRDIAB
//! The counter of the commands of one Bluetooth link.
//! Kotlin: `writeSequenceNumber` of the two transports (`MedtrumBleTransportImpl.sendMessage`
//! and `IosMedtrumBleTransport.sendMessage`):
//!
//! ```text
//! writePackets = WriteCommandPackets(message, writeSequenceNumber)
//! writeSequenceNumber = (writeSequenceNumber + 1) % 256
//! ```
//!
//! Each command of a link goes out with the next number: 0, 1, ... 255, then 0 again. The
//! Kotlin transports put the counter back to 0 when a connection is started: the Android one
//! in `connectGatt`, the iOS one where it starts a connect to a pump and in `onRestored` when
//! the restored link is gone. Neither puts it back when a link ends. Here a new connection is
//! a new [`Link`].
//!
//! The link is a help, not a guard. It gives the numbers in order when every command of a
//! connection goes through one `Link`. It cannot stop a caller from making a second `Link`
//! for the same connection, and the two functions that it uses
//! ([`Request::into_parts`] and [`CommandPackets::new`]) are public, for the tests; they are
//! hidden in the documentation. The session slice must own the one link of a connection.
//!
//! Not here: the sequence byte of an answer is not compared with the number of its command.
//! Kotlin does not look at that byte, and whether the pump sends the number back is not known
//! yet. Also not here: a retry, a time limit, the order of the commands of a session.

use crate::command::{Expected, Request};
use crate::write::CommandPackets;

/// One command that got its sequence number: the packets to write, and the value that reads
/// its answer.
#[must_use = "the packets must be written to the pump and the answer must be read"]
#[derive(Debug)]
pub struct Sent<A> {
    /// The packets of the command, with the sequence number in each header.
    pub packets: CommandPackets,
    /// The value that reads the answer of the command.
    pub expected: Expected<A>,
    /// The sequence number that the command got.
    pub sequence: u8,
}

/// The command counter of one Bluetooth link.
///
/// It cannot be copied or cloned: one link has one counter. [`Link::send`] takes a
/// [`Request`] for good, so each command is given out once, with one number.
#[must_use]
#[derive(Debug)]
pub struct Link {
    next_sequence: u8,
}

impl Link {
    /// The counter of a connection that was just started: the first command gets the number 0.
    pub const fn new() -> Self {
        Self { next_sequence: 0 }
    }

    /// The number that the next command gets.
    #[must_use]
    pub const fn next_sequence(&self) -> u8 {
        self.next_sequence
    }

    /// Gives `request` the next sequence number and counts one up. After 255 comes 0.
    ///
    /// The number is used up also when the caller never writes the packets. The Kotlin
    /// transports count the same way: one number per call of `sendMessage` that builds
    /// packets, also for a command that is sent again.
    pub fn send<A>(&mut self, request: Request<A>) -> Sent<A> {
        let sequence = self.next_sequence;
        // Kotlin: `(writeSequenceNumber + 1) % 256`.
        self.next_sequence = sequence.wrapping_add(1);
        let (command, expected) = request.into_parts();
        Sent { packets: CommandPackets::new(command, sequence), expected, sequence }
    }
}

impl Default for Link {
    fn default() -> Self {
        Self::new()
    }
}
