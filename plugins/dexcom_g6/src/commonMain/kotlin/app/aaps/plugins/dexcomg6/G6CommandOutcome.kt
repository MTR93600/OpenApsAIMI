package app.aaps.plugins.dexcomg6

/**
 * What happened to one command, written at named points of the cycle and never inferred.
 *
 * `G6CgmDriver.enqueue` only writes to a store. Between that write and a transmitter that has
 * really acted there are five places where nothing happens and nothing is said: listen-only mode
 * returns before the driver writes, a deferred bond never opens the control channel, a missing
 * transmitter id fails the cycle, `G6CommandQueue.enqueue` drops an older command of the same kind
 * without a word, and the transmitter only shows itself every five minutes.
 *
 * A screen that says "sensor started" on the strength of `enqueue` would therefore be lying on five
 * different days. These events are the only honest source: each one is recorded where the thing it
 * describes actually happens.
 */
sealed interface G6CommandEvent {

    val kind: G6CommandKind

    /** The bytes went out on the control channel, stamped with [stampDexSeconds]. */
    data class Sent(override val kind: G6CommandKind, val stampDexSeconds: Long) : G6CommandEvent

    /**
     * The transmitter answered.
     *
     * [received] is the raw answer byte, kept as it came. [accepted] is what the driver made of it,
     * and it is NOT the same question: `G6SessionStartResponse.isAccepted` is true for
     * `ALREADY_IN_PROGRESS` and for `AUTO_CALIBRATION_IN_PROGRESS` as well as for `STARTED`. A
     * caller that shows one sentence for "accepted" tells someone a new session began when the
     * transmitter said the opposite.
     *
     * [sessionStartDexSeconds] and [transmitterTimeDexSeconds] come from the same frame, so a
     * reply of `ALREADY_IN_PROGRESS` can say WHICH session was already running without waiting a
     * cycle.
     */
    data class Answered(
        override val kind: G6CommandKind,
        val received: Int,
        val accepted: Boolean,
        val sessionStartDexSeconds: Long?,
        val transmitterTimeDexSeconds: Long?,
    ) : G6CommandEvent

    /**
     * The cycle reached the command and did not send it.
     *
     * [keptInQueue] matters: the queue survives the cycle, so a command that stays in it is still
     * going to be tried. A screen must then stay on "waiting", with [reason], instead of saying
     * the command was dropped.
     */
    data class NotSent(
        override val kind: G6CommandKind,
        val reason: String,
        val keptInQueue: Boolean,
    ) : G6CommandEvent
}

/**
 * What a caller may tell the person about the last command.
 *
 * The distinction that must never be blurred is [Unknown] against [NotSent]. After [NotSent]
 * nothing reached the transmitter and asking again is safe. After [Unknown] something was written
 * and the answer was lost, so asking again could start a second session. Two different sentences,
 * always.
 */
sealed interface G6CommandOutcome {

    /** No command has been asked for since the app started. */
    data object None : G6CommandOutcome

    /** In the queue, waiting for a cycle. [waitingReason] says why it has not gone yet, when known. */
    data class Queued(
        val kind: G6CommandKind,
        val queuedAtMs: Long,
        val waitingReason: String? = null,
    ) : G6CommandOutcome

    /** Written to the control channel. The transmitter has not answered yet. */
    data class Sent(val kind: G6CommandKind, val sentAtMs: Long) : G6CommandOutcome

    /**
     * The transmitter answered and the driver reads that answer as accepted.
     *
     * [received] is still the raw byte, because "accepted" covers more than one answer. A caller
     * must map [received] to its own sentence, never print "accepted".
     */
    data class Accepted(
        val kind: G6CommandKind,
        val received: Int,
        val sessionStartDexSeconds: Long?,
        val atMs: Long,
    ) : G6CommandOutcome

    /** The transmitter answered and refused. [received] names which refusal. */
    data class Refused(val kind: G6CommandKind, val received: Int, val atMs: Long) : G6CommandOutcome

    /** Written, and then the connection ended before an answer. Asking again may act twice. */
    data class Unknown(val kind: G6CommandKind, val atMs: Long) : G6CommandOutcome

    /** The cycle refused to send it. Nothing reached the transmitter, so asking again is safe. */
    data class NotSent(val kind: G6CommandKind, val reason: String, val atMs: Long) : G6CommandOutcome
}
