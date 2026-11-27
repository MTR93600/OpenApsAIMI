package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.interfaces.utils.DateUtil

/**
 * A [DateUtil] that passes every call to [delegate] and writes into [log] each value that
 * [now] gives to the tick thread while a tick is recorded, in order.
 *
 * It never changes a result. While no tick is recorded, [now] costs one volatile read more.
 *
 * Only [now] is recorded. It is the only function of [DateUtil] that reads the clock and that the
 * AIMI code calls. The other functions that read the clock inside ([nowWithoutMilliseconds], the
 * functions with no time argument such as `timeString()` or `dayString()`, [isOlderThan],
 * [isAfterNoon], the "ago", "since" and "until" texts, and the time zone offsets) go straight to
 * [delegate] and are not recorded. The functions the AIMI code calls with a time argument
 * (`dateAndTimeString`, `dateString`, `beginOfDay`, ...) read no clock.
 */
class RecordingDateUtil(
    private val delegate: DateUtil,
    private val log: AimiReadLog,
) : DateUtil by delegate {

    override fun now(): Long {
        val value = delegate.now()
        log.addDateUtilNow(value)
        return value
    }
}
