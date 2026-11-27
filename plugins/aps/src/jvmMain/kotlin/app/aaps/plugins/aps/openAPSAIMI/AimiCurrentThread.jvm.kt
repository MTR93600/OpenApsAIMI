package app.aaps.plugins.aps.openAPSAIMI

/** Plain JVM half of [aimiCurrentThread]: the `Thread` object, which is one object per thread. */
internal actual fun aimiCurrentThread(): Any = Thread.currentThread()
