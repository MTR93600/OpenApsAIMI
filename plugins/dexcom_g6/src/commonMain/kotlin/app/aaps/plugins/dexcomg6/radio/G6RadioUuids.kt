package app.aaps.plugins.dexcomg6.radio

import app.aaps.plugins.dexcomg6.G6Characteristic
import app.aaps.plugins.dexcomg6.G6Uuids

/**
 * Radio spellings of the G6 identifiers.
 *
 * [G6Uuids.ADVERTISEMENT] is the 16-bit form `FEBC`. Android scan filters and iOS background
 * scans need the full 128-bit Bluetooth UUID. The characteristic strings in [G6Uuids] are
 * already full length.
 */
internal object G6RadioUuids {

    const val ADVERTISEMENT: String = "0000FEBC-0000-1000-8000-00805F9B34FB"

    /** Client Characteristic Configuration descriptor. Both platforms write this to subscribe. */
    const val CCCD: String = "00002902-0000-1000-8000-00805F9B34FB"

    const val DEFAULT_MTU: Int = 247
}

internal fun g6SameUuid(left: String, right: String): Boolean {
    val a = left.filter { it != '-' }
    val b = right.filter { it != '-' }
    return a.equals(b, ignoreCase = true)
}

/** True for the short `FEBC` form and for the full advertisement UUID. */
internal fun g6IsAdvertisement(uuid: String): Boolean {
    val compact = uuid.filter { it != '-' }.uppercase()
    return compact == "FEBC" || compact == "0000FEBC00001000800000805F9B34FB"
}

internal fun g6CharacteristicOf(uuid: String): G6Characteristic? =
    G6Characteristic.entries.firstOrNull { g6SameUuid(it.uuid, uuid) }

internal fun g6CgmService(uuid: String): Boolean = g6SameUuid(uuid, G6Uuids.CGM_SERVICE)
