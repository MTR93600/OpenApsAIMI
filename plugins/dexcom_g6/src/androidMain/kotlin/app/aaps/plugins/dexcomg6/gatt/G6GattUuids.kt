package app.aaps.plugins.dexcomg6.gatt

import app.aaps.plugins.dexcomg6.G6Uuids
import app.aaps.plugins.dexcomg6.radio.G6RadioUuids
import java.util.UUID

/** Android `UUID` values for the G6 radio. Built once so callbacks can compare them. */
internal object G6GattUuids {
    val Advertisement: UUID = UUID.fromString(G6RadioUuids.ADVERTISEMENT)
    val CgmService: UUID = UUID.fromString(G6Uuids.CGM_SERVICE)
    val Communication: UUID = UUID.fromString(G6Uuids.COMMUNICATION)
    val Control: UUID = UUID.fromString(G6Uuids.CONTROL)
    val Authentication: UUID = UUID.fromString(G6Uuids.AUTHENTICATION)
    val Backfill: UUID = UUID.fromString(G6Uuids.BACKFILL)
    val Cccd: UUID = UUID.fromString(G6RadioUuids.CCCD)
}
