package app.aaps.plugins.source.libre3.ports

/** The log file of the whole app, where the driver's lines go (see `Libre3Log`). Read by the driver log screen. */
fun interface Libre3AppLog {

    /** The last lines of the log, oldest first, from at most [maxBytes] of it. Empty when there is no log yet. */
    fun lastLines(maxBytes: Long): List<String>
}
