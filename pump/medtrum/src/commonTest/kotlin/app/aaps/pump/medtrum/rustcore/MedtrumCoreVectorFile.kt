package app.aaps.pump.medtrum.rustcore

/**
 * The text of the vector file [MedtrumCoreVectors.FILE_PATH] of the checkout.
 *
 * Shared code cannot read a file, so each test target has its own function.
 */
internal expect fun readMedtrumCoreVectorFile(): String

/**
 * Writes [text] to the vector file when the environment variable
 * [MedtrumCoreVectors.WRITE_VARIABLE] is `1`, and returns true then. Returns false, and writes
 * nothing, in every other case.
 *
 * Only the JVM and the Android host tests can write. The iOS simulator tests always return false.
 */
internal expect fun writeMedtrumCoreVectorFileIfAsked(text: String): Boolean
