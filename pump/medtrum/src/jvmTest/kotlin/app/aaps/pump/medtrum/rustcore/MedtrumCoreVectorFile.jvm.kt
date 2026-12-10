package app.aaps.pump.medtrum.rustcore

import java.io.File

// Gradle runs the JVM tests with the module folder as working folder. The Android host tests have
// the same two functions in their own source set: the two targets share no test source set.

internal actual fun readMedtrumCoreVectorFile(): String {
    val file = File(MedtrumCoreVectors.FILE_PATH)
    check(file.isFile) { "No file ${file.absolutePath}. Run this test once with ${MedtrumCoreVectors.WRITE_VARIABLE}=1 to write it." }
    return file.readText()
}

internal actual fun writeMedtrumCoreVectorFileIfAsked(text: String): Boolean {
    if (System.getenv(MedtrumCoreVectors.WRITE_VARIABLE) != "1") return false
    val file = File(MedtrumCoreVectors.FILE_PATH)
    file.parentFile.mkdirs()
    file.writeText(text)
    return true
}
