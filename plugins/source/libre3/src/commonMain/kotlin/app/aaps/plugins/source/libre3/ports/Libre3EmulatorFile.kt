package app.aaps.plugins.source.libre3.ports

/**
 * The file where the emulated Libre 3 keeps its sensors, in the private storage of the app, so they stay over an app
 * restart as a real sensor does (`_docs/CGM_DRIVER_ACCEPTANCE.md`, E4).
 */
interface Libre3EmulatorFile {

    /** The whole file, or null when it is not there. Throws when the storage fails. */
    fun read(): String?

    /** Writes the whole file. A killed app leaves the old file or the new one, never half of one. Throws when it fails. */
    fun write(text: String)
}
