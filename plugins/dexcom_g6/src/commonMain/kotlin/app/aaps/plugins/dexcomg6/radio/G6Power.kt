package app.aaps.plugins.dexcomg6.radio

/**
 * What keeps the phone awake for the G6.
 *
 * The transmitter advertises for a few seconds about every five minutes. Between two windows the
 * driver waits. On Android that wait must survive deep sleep (Doze): a plain thread sleep stops
 * while the phone sleeps, so the driver would miss the next window. So the driver asks for an
 * alarm at the end of every wait ([wakeAt]), and holds the CPU only while one connection runs
 * ([holdCpu]), never during the wait itself.
 *
 * iOS has no such alarm. There the app is woken by the pending connection instead
 * ([G6GattClient.keepsPendingConnect]), and every method here does nothing.
 *
 * Every method must be safe to call from the driver thread and must never throw.
 */
interface G6Power {

    /** Wake the phone at [epochMs] (phone clock). False when the platform could not set it. */
    fun wakeAt(epochMs: Long): Boolean = false

    /** Cancel the wake set by [wakeAt]. */
    fun cancelWake() {}

    /** Keep the CPU on for at most [maxMs]. Null when the platform cannot, or did not. */
    fun holdCpu(maxMs: Long): G6CpuHold? = null
}

/** One CPU hold from [G6Power.holdCpu]. [release] is safe to call more than once. */
fun interface G6CpuHold {

    fun release()
}

/** No alarm and no CPU hold. Used on iOS, on the JVM and in tests. */
object G6NoPower : G6Power
