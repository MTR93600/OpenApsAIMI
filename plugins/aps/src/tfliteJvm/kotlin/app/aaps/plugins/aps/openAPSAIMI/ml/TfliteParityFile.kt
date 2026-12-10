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
