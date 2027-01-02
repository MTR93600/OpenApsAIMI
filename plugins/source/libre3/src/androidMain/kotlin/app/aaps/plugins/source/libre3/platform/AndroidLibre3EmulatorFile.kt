package app.aaps.plugins.source.libre3.platform

import android.content.Context
import android.util.AtomicFile
import app.aaps.plugins.source.libre3.ports.Libre3EmulatorFile
import java.io.File

/** The save file of the emulated Libre 3, in the private files of the app. */
class AndroidLibre3EmulatorFile(context: Context) : Libre3EmulatorFile {

    /** Found at the first use: the graph is built also where the emulator never runs, as in the tests of the app. */
    private val file by lazy { AtomicFile(File(context.filesDir, FILE_NAME)) }

    override fun read(): String? = if (file.baseFile.exists()) file.readFully().decodeToString() else null

    override fun write(text: String) {
        val out = file.startWrite()
        try {
            out.write(text.encodeToByteArray())
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    companion object {

        /** In the private files of the app. A scenario test deletes it, so it starts with a new sensor. */
        const val FILE_NAME = "libre3-emulator.json"
    }
}
