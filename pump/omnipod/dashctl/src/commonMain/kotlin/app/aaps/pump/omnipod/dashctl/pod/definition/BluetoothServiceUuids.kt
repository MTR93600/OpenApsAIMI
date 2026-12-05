package app.aaps.pump.omnipod.dashctl.pod.definition

/**
 * The BLE service and characteristic UUIDs of Dash and Omnipod 5 pods, in one place.
 *
 * Ported from milos/o5 `pump/omnipod/common/.../pod/util/BluetoothServiceUuids.kt` (itself from
 * OmnipodKit's BluetoothServices.swift, loopandlearn/OmnipodKit). Same values. Only change:
 * [o5AdvertisementUuidForPdmId] builds the hex by hand instead of `String.format`, with the same
 * text (8 upper case hex digits).
 *
 * Dash and O5 share the GATT service UUID and the CMD characteristic UUID. Only the DATA
 * characteristic and the advertisement before pairing differ. The Dash code of this module keeps its
 * own constants (`DashBleLink.SERVICE_UUID`, `CharacteristicType`); this object is for the code that
 * must choose by pod type.
 */
object BluetoothServiceUuids {

    /** GATT service UUID, the same for Dash and O5. */
    const val SERVICE_UUID = "1A7E4024-E3ED-4464-8B7E-751E03D0DC5F"

    /** CMD characteristic UUID, the same for Dash and O5. */
    const val COMMAND_CHARACTERISTIC_UUID = "1A7E2441-E3ED-4464-8B7E-751E03D0DC5F"

    /** The Dash DATA characteristic UUID. */
    const val DASH_DATA_CHARACTERISTIC_UUID = "1A7E2442-E3ED-4464-8B7E-751E03D0DC5F"

    /** The O5 DATA characteristic UUID (only this one segment differs from Dash). */
    const val O5_DATA_CHARACTERISTIC_UUID = "1A7E2443-E3ED-4464-8B7E-751E03D0DC5F"

    /** The Dash 16-bit advertisement service UUID, used as a scan filter. */
    const val DASH_ADVERTISEMENT_UUID = "00004024-0000-1000-8000-00805f9b34fb"

    /**
     * The O5 128-bit advertisement service UUID BEFORE pairing (it holds the placeholder PDM id
     * 0xFFFFFFFE). After pairing the pod puts the real PDM id at the same place, see
     * [o5AdvertisementUuidForPdmId].
     */
    const val O5_UNPAIRED_ADVERTISEMENT_UUID = "CE1F923D-C539-48EA-7300-0AFFFFFFFE00"

    /** The O5 heartbeat service, used to keep the pod link alive. Not the main pod service. */
    const val O5_HEARTBEAT_SERVICE_UUID = "7DED7A6C-CA72-46A7-A3A2-6061F6FDCAEB"
    const val O5_HEARTBEAT_ADVERTISEMENT_UUID = "ECF301E2-674B-4474-94D0-364F3AA653E6"
    const val O5_HEARTBEAT_CHARACTERISTIC_UUID = "7DED7A6D-CA72-46A7-A3A2-6061F6FDCAEB"

    /** The O5 advertisement UUID that holds a given (already paired) PDM id. */
    fun o5AdvertisementUuidForPdmId(pdmId: Long): String =
        "CE1F923D-C539-48EA-7300-0A" + (pdmId and 0xFFFFFFFFL).toString(16).uppercase().padStart(8, '0') + "00"

    /** The DATA characteristic UUID for [podType] (Dash or O5). */
    fun dataCharacteristicUuid(podType: PodType): String = when (podType) {
        PodType.OMNIPOD_5 -> O5_DATA_CHARACTERISTIC_UUID
        else              -> DASH_DATA_CHARACTERISTIC_UUID
    }

    /** The advertisement UUID to scan for before pairing, for [podType]. */
    fun unpairedAdvertisementUuid(podType: PodType): String = when (podType) {
        PodType.OMNIPOD_5 -> O5_UNPAIRED_ADVERTISEMENT_UUID
        else              -> DASH_ADVERTISEMENT_UUID
    }
}
