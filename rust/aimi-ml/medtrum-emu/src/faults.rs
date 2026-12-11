// Medtrum patch emulator for tests - MTRDIAB
//! The failure switches. All are off in a new emulator. Each one is used once (or as many times
//! as it was set) and counts when it fires, so a test can check that its fault did happen: a
//! test whose fault never fired passes and tests nothing.
//!
//! These are faults of the radio link and of timing. None of them is a claim about what a real
//! patch does: a lost packet is a lost packet.

/// What went wrong so far, counted.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct Fired {
    /// Write packets that never reached the patch.
    pub writes_dropped: u32,
    /// Answers that the patch made and that were never sent. The command was done, or refused:
    /// the answer of a refused command can be lost as well.
    pub answers_dropped: u32,
    /// Answers of a set bolus command that STARTED a bolus and that were never sent.
    pub bolus_acks_lost: u32,
    /// Links that dropped in the middle of an answer.
    pub links_dropped: u32,
    /// Answers that were sent late.
    pub answers_late: u32,
    /// Notifications that were sent twice.
    pub notifications_repeated: u32,
    /// Answers that were sent with a wrong checksum.
    pub answers_corrupted: u32,
    /// "Wait" answers that were sent before the real answer.
    pub waits_sent: u32,
    /// Notifications that were sent between two packets of an answer.
    pub notifications_in_answers: u32,
    /// Connects that failed because a test asked for it.
    pub connects_failed: u32,
}

/// The failure switches of one emulator.
#[derive(Debug, Clone, Default)]
pub struct Faults {
    pub(crate) drop_writes: u32,
    pub(crate) drop_answers: u32,
    pub(crate) drop_answer_of: Vec<u8>,
    pub(crate) lose_bolus_acks: u32,
    pub(crate) drop_link_after_packets: Option<usize>,
    pub(crate) late_answer_millis: Option<u64>,
    pub(crate) repeat_notifications: u32,
    pub(crate) corrupt_answers: u32,
    pub(crate) wait_before_answer_millis: Option<u64>,
    pub(crate) notifications_in_answers: u32,
    pub(crate) fail_connects: u32,
    pub(crate) fired: Fired,
}

impl Faults {
    /// The next `count` write packets never reach the patch. The patch does nothing and sends
    /// nothing for them.
    pub fn drop_next_writes(&mut self, count: u32) {
        self.drop_writes = count;
    }

    /// The patch takes the next command, and its answer is never sent, whatever the answer is:
    /// "done" or an error.
    pub fn drop_next_answer(&mut self) {
        self.drop_answers += 1;
    }

    /// The patch takes the next command with this op code, and its answer is never sent,
    /// whatever the answer is. Other commands before it are answered.
    pub fn drop_answer_of(&mut self, op_code: u8) {
        self.drop_answer_of.push(op_code);
    }

    /// The next set bolus command that STARTS a bolus gets no answer. For the driver this is a
    /// bolus it cannot be sure about. A set bolus that the patch refuses is answered as ever
    /// and does not use this switch up; [`Fired::bolus_acks_lost`] counts only a bolus that
    /// runs.
    pub fn lose_bolus_ack(&mut self) {
        self.lose_bolus_acks += 1;
    }

    /// The link drops in the next answer of more than `packets` packets, after that many
    /// packets were sent. The command was done.
    pub fn drop_link_in_answer_after(&mut self, packets: usize) {
        self.drop_link_after_packets = Some(packets);
    }

    /// The next answer goes out this many milliseconds late.
    pub fn late_next_answer(&mut self, millis: u64) {
        self.late_answer_millis = Some(millis);
    }

    /// The next notification is sent twice.
    pub fn repeat_next_notification(&mut self) {
        self.repeat_notifications += 1;
    }

    /// The next answer has a wrong checksum in its first packet.
    pub fn corrupt_next_answer(&mut self) {
        self.corrupt_answers += 1;
    }

    /// Before the next answer the patch sends an answer with the response code "wait"
    /// (16384); the real answer follows this many milliseconds later.
    pub fn wait_before_next_answer(&mut self, millis: u64) {
        self.wait_before_answer_millis = Some(millis);
    }

    /// In the next answer of more than one packet, on a link that subscribed, the patch sends a
    /// notification after the first packet of the answer.
    pub fn notification_in_next_answer(&mut self) {
        self.notifications_in_answers += 1;
    }

    /// The next `count` connects fail, as when the patch does not answer the radio at once.
    pub fn fail_next_connects(&mut self, count: u32) {
        self.fail_connects = count;
    }

    /// What fired so far.
    pub fn fired(&self) -> Fired {
        self.fired
    }
}
