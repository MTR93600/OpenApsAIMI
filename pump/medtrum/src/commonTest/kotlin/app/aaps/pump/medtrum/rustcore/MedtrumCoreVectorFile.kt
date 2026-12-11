package app.aaps.pump.medtrum.rustcore

/**
 * The text of one vector file of the checkout. [path] is a path from the folder of this module,
 * for example [MedtrumCoreVectors.FILE_PATH].
 *
 * Shared code cannot read a file, so each test target has its own function.
 */
internal expect fun readMedtrumCoreVectorFile(path: String): String

/**
 * Writes [text] to the vector file [path] when the environment variable
 * [MedtrumCoreVectors.WRITE_VARIABLE] is `1`, and returns true then. Returns false, and writes
 * nothing, in every other case.
 *
 * Only the JVM and the Android host tests can write. The iOS simulator tests always return false.
 */
internal expect fun writeMedtrumCoreVectorFileIfAsked(path: String, text: String): Boolean
