package app.aaps.plugins.aps.openAPSAIMI.ml

import java.io.File

/**
 * The text of one file of `src/tfliteParity`. Gradle runs the JVM and Android host tests with the
 * module folder as working folder. The iOS tests have their own function with this name.
 */
internal fun readTfliteParityFile(name: String): String {
    val file = File("src/tfliteParity/$name")
    check(file.isFile) { "No file ${file.absolutePath}" }
    return file.readText()
}

/** The environment variable that makes [writeTfliteParityFileIfAsked] write. The same name is in `UamDoseStepsVectors`. */
private const val WRITE_VARIABLE = "AIMI_UAM_VECTORS_WRITE"

/**
 * Writes [text] to the file [name] of `src/tfliteParity` when the environment variable
 * `AIMI_UAM_VECTORS_WRITE` is `1`, and returns true then. Returns false, and writes nothing, in
 * every other case. The iOS tests have their own function with this name: it never writes.
 */
internal fun writeTfliteParityFileIfAsked(name: String, text: String): Boolean {
    if (System.getenv(WRITE_VARIABLE) != "1") return false
    File("src/tfliteParity/$name").writeText(text)
    return true
}
