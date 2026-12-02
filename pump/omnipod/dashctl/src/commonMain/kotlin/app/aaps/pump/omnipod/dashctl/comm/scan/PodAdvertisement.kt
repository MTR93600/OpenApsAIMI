package app.aaps.pump.omnipod.dashctl.comm.scan

import app.aaps.pump.omnipod.dashctl.pod.definition.PodType

/**
 * Reads the service UUID list of a BLE advertisement into the pod identity, by [PodType]: Dash and
 * Omnipod 5 pods advertise completely different UUID layouts.
 *
 * Ported from milos/o5 `pump/omnipod/omnipod5/.../pod/util/PodAdvertisement.kt` (itself from
 * OmnipodKit's PodAdvertisement.swift, loopandlearn/OmnipodKit). The same checks in the same order,
 * and [parse] gives null where upstream gives null. Only change: the UUIDs come as text (as
 * `BleCentralEvent.ScanResult.serviceUuids` gives them), not as Android `ParcelUuid`. They are read in
 * lower case, as `ParcelUuid.toString()` prints them; `CoreBluetoothCentral` already gives the full
 * 128-bit lower case form.
 *
 * The Dash scan of this module keeps its own parser ([DashPodAdvertisement.check], with the texts of
 * the Android Dash driver); the Dash branch here is kept for the parity with upstream.
 */
data class PodAdvertisement(
    val podType: PodType,
    /** Dash only: the pod's 32-bit id, from service UUIDs 3 and 4. */
    val podId: Long?,
    /** Dash only: the pod's lot number, from service UUIDs 5 to 7. */
    val lotNo: Long?,
    /** Dash only: the pod's sequence number, from service UUIDs 7 and 8. */
    val sequenceNo: Int?,
    /** Omnipod 5 only: the PDM id in the single 128-bit service UUID. */
    val pdmId: Long?,
    /** True when the pod is not paired to any PDM yet (it shows its placeholder id), so it can be paired. */
    val pairable: Boolean
) {

    companion object {

        private const val DASH_MAIN_SERVICE_UUID = "4024"
        private const val DASH_UNKNOWN_THIRD_SERVICE_UUID = "000a"
        private const val DASH_UNPAIRED_POD_ID_HIGH = "ffff"
        private const val DASH_UNPAIRED_POD_ID_LOW = "fffe"
        private const val O5_UNPAIRED_PDM_ID_HEX = "fffffffe"

        /**
         * Reads [serviceUuids] as the advertisement of a pod of [podType]. Null when it does not
         * have the shape of that pod type (wrong UUID count, wrong fixed UUIDs, ids that are not hex).
         */
        fun parse(serviceUuids: List<String>?, podType: PodType): PodAdvertisement? {
            if (serviceUuids.isNullOrEmpty()) return null
            return when (podType) {
                PodType.DASH      -> parseDash(serviceUuids.map { it.lowercase() })
                PodType.OMNIPOD_5 -> parseO5(serviceUuids.map { it.lowercase() })
                PodType.EROS,
                PodType.UNKNOWN   -> null
            }
        }

        /**
         * The 16-bit UUID hex (4 characters) of a 36-character UUID text. Upstream throws for a text
         * shorter than 8 characters (it cannot get one from a `ParcelUuid`); here that gives null.
         */
        private fun extractUuid16(uuid: String): String? = if (uuid.length < 8) null else uuid.substring(4, 8)

        private fun parseDash(serviceUuids: List<String>): PodAdvertisement? {
            if (serviceUuids.size != 9) return null
            val short = serviceUuids.map { extractUuid16(it) ?: return null }
            if (short[0] != DASH_MAIN_SERVICE_UUID) return null
            if (short[2] != DASH_UNKNOWN_THIRD_SERVICE_UUID) return null

            val podIdHigh = short[3]
            val podIdLow = short[4]
            val podId = (podIdHigh + podIdLow).toLongOrNull(16) ?: return null

            val lotSeqPrefix = short[5] + short[6] + short[7]
            if (lotSeqPrefix.length < 10) return null
            val lotNo = lotSeqPrefix.substring(0, 10).toLongOrNull(16) ?: return null

            val seqHex = short[7] + short[8]
            if (seqHex.length < 3) return null
            val sequenceNo = seqHex.substring(2).toIntOrNull(16) ?: return null

            val pairable = podIdHigh.equals(DASH_UNPAIRED_POD_ID_HIGH, ignoreCase = true) &&
                podIdLow.equals(DASH_UNPAIRED_POD_ID_LOW, ignoreCase = true)

            return PodAdvertisement(
                podType = PodType.DASH,
                podId = podId,
                lotNo = lotNo,
                sequenceNo = sequenceNo,
                pdmId = null,
                pairable = pairable
            )
        }

        private fun parseO5(serviceUuids: List<String>): PodAdvertisement? {
            if (serviceUuids.size != 1) return null

            val idString = serviceUuids[0]
            if (idString.length != 36) return null

            val pdmIdHex = idString.substring(26, 34)
            val pdmId = pdmIdHex.toLongOrNull(16) ?: return null
            val pairable = pdmIdHex.equals(O5_UNPAIRED_PDM_ID_HEX, ignoreCase = true)

            return PodAdvertisement(
                podType = PodType.OMNIPOD_5,
                podId = null,
                lotNo = null,
                sequenceNo = null,
                pdmId = pdmId,
                pairable = pairable
            )
        }
    }
}
