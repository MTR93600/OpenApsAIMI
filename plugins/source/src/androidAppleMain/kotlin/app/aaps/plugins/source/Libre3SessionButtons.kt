package app.aaps.plugins.source

import app.aaps.plugins.libre3.Libre3CgmDriver
import app.aaps.plugins.libre3.identity.Libre3SensorStore

/** What a tap on the Connect / Disconnect button of the status screen did. */
internal enum class Libre3SessionButtonAction { DISCONNECTED, CONNECT_ASKED, REFUSED_PLUGIN_STOPPED }

/**
 * The Connect / Disconnect button of the status screen.
 *
 * The driver is asked for at the tap, never kept: after a promotion or a plugin restart the
 * instance from the first composition is retired, and a disconnect sent to it would leave the
 * real session running.
 */
internal fun libre3SessionButtonClick(
    sessionUp: Boolean,
    pluginStopped: Boolean,
    currentDriver: () -> Libre3CgmDriver,
    connect: () -> Unit,
): Libre3SessionButtonAction = when {
    sessionUp     -> {
        currentDriver().disconnect()
        Libre3SessionButtonAction.DISCONNECTED
    }

    pluginStopped -> Libre3SessionButtonAction.REFUSED_PLUGIN_STOPPED

    else          -> {
        connect()
        Libre3SessionButtonAction.CONNECT_ASKED
    }
}

/**
 * Undo a pairing: hang up, wipe the slot, and forget what was already read from that sensor.
 *
 * The only way back for someone whose pairing went wrong. The order matters: the link goes first,
 * so nothing can write the slot back after it is wiped.
 */
internal fun forgetSensor(driver: Libre3CgmDriver, store: Libre3SensorStore) {
    driver.disconnect()
    store.clear()
    Libre3Ingest.reset()
}
