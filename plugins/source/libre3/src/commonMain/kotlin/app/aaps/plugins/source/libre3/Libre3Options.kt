package app.aaps.plugins.source.libre3

import app.aaps.core.interfaces.configuration.ExternalOption

/** The switches of the Libre 3 driver. */
enum class Libre3Options(override val filename: String) : ExternalOption {

    /** An emulated sensor instead of NFC, the Bluetooth of the phone and the first pairing scheme. */
    EMULATE_LIBRE3("emulate_libre3")
}
