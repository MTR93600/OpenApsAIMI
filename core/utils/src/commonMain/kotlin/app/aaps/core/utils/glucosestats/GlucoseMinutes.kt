package app.aaps.core.utils.glucosestats

/**
 * How many minutes each CGM reading stands for.
 *
 * A reading counts for the time since the reading before it, capped at 5 minutes. The first reading counts 5
 * minutes. So a sensor that sends a value every minute does not count five times more than a sensor that sends one
 * every five minutes, and a reading before a gap does not count for the whole gap. This is the same rule as the
 * Glucose Pentagon in `DexcomTirImpl`.
 *
 * Call this once on the whole sorted stream of valid readings and split the result by day afterwards. Called once
 * per day, the first reading of each day would count 5 minutes whatever its real gap.
 *
 * @param timestamps reading times in ms, sorted from old to new. Two equal times are allowed: the second one counts
 * 0 minutes. Unsorted input is rejected.
 * @return one weight in minutes per reading, in the same order
 */
fun readingMinutes(timestamps: LongArray): DoubleArray {
    val minutes = DoubleArray(timestamps.size)
    for (i in timestamps.indices) {
        if (i == 0) {
            minutes[i] = MAX_MINUTES_PER_READING
            continue
        }
        require(timestamps[i] >= timestamps[i - 1]) { "timestamps must be sorted, index $i goes back in time" }
        minutes[i] = ((timestamps[i] - timestamps[i - 1]) / MINUTE_MS).coerceAtMost(MAX_MINUTES_PER_READING)
    }
    return minutes
}

/** A 5-minute CGM is the slowest common sensor, so one reading never counts for more than 5 minutes. */
private const val MAX_MINUTES_PER_READING = 5.0

private const val MINUTE_MS = 60_000.0
