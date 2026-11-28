package app.aaps.plugins.aps.openAPSAIMI

/**
 * An input of the AIMI tick could not be prepared by the caller, before the tick.
 *
 * The caller does not let the failure stop the loop run. It passes an input that is marked as
 * failed, and the tick throws this at its start. The error path of the tick then gives the safe
 * hold, as it did when the tick made the same read itself.
 */
class AimiTickInputFailedException(message: String) : IllegalStateException(message)
