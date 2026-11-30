package app.aaps.plugins.source.medtrum

object MedtrumProtocol {

    const val OP_AUTH = 0x05
    const val OP_STOP_UPDATE_CONNECT_PARAM = 0x0A
    const val OP_CALIBRATE = 0x40
    const val OP_READ_STATE = 0x41
    const val OP_READ_RECORD = 0x42
    const val OP_READ_DATA = 0x44
    const val OP_START_SENSOR = 0x45
    const val OP_SET_SENSOR_CODE = 0x48
    const val OP_CALIBRATE_TIME = 0x57
    const val OP_READ_ORIGINAL = 0x5D

    const val RESPONSE_AUTH = 149
    const val RESPONSE_CALIBRATE = 130

    const val PDU_SIZE = 20

    const val ROLE_MODERN = 201
    const val ROLE_LEGACY = 2

    fun encode(commandData: ByteArray): List<ByteArray> {
        val framed = ByteArray(commandData.size + 2)
        framed[0] = (commandData.size and 0xFF).toByte()
        framed[1] = ((commandData.size shr 8) and 0xFF).toByte()
        commandData.copyInto(framed, 2)
        if (framed.size <= PDU_SIZE) return listOf(framed)
        val out = ArrayList<ByteArray>((framed.size + PDU_SIZE - 1) / PDU_SIZE)
        var offset = 0
        while (offset < framed.size) {
            val end = minOf(offset + PDU_SIZE, framed.size)
            out.add(framed.copyOfRange(offset, end))
            offset = end
        }
        return out
    }

    fun declaredLength(pdu: ByteArray): Int {
        if (pdu.size < 2) return -1
        return (pdu[0].toInt() and 0xFF) or ((pdu[1].toInt() and 0xFF) shl 8)
    }

    fun unframe(framed: ByteArray): ByteArray? {
        val length = declaredLength(framed)
        if (length < 0 || length > framed.size - 2) return null
        return framed.copyOfRange(2, 2 + length)
    }

    fun authorize(role: Int, key: Long): ByteArray =
        byteArrayOf(OP_AUTH.toByte(), role.toByte()) + le32(0L) + le32(key)

    fun readState(): ByteArray = byteArrayOf(OP_READ_STATE.toByte())

    fun startSensor(seconds: Long): ByteArray =
        byteArrayOf(OP_START_SENSOR.toByte(), 1) + le32(seconds)

    fun readRecord(from: Int, count: Int): ByteArray =
        byteArrayOf(OP_READ_RECORD.toByte()) + le16(from) + le16(count)

    fun readData(sub: Int, sensorId: Int, sequence: Int): ByteArray =
        byteArrayOf(OP_READ_DATA.toByte(), sub.toByte()) + le16(sensorId) + le16(sequence)

    fun calibrate(glucoseMgdl: Int, seconds: Int, type: Int): ByteArray =
        byteArrayOf(OP_CALIBRATE.toByte()) +
            le16(glucoseMgdl) +
            le32(seconds.toLong()) +
            byteArrayOf(type.toByte())

    fun calibrateTime(seconds: Long): ByteArray =
        byteArrayOf(OP_CALIBRATE_TIME.toByte(), 1) + le32(seconds)

    fun stopUpdateConnectParam(): ByteArray =
        byteArrayOf(OP_STOP_UPDATE_CONNECT_PARAM.toByte(), 1)

    data class Response(
        val responseCode: Int,
        val opCode: Int,
        val errorCode: Int,
        val payload: ByteArray,
    ) {
        val ok: Boolean get() = errorCode == 0
        override fun equals(other: Any?): Boolean =
            other is Response && responseCode == other.responseCode && opCode == other.opCode &&
                errorCode == other.errorCode && payload.contentEquals(other.payload)

        override fun hashCode(): Int =
            ((responseCode * 31 + opCode) * 31 + errorCode) * 31 + payload.contentHashCode()
    }

    fun parseResponse(value: ByteArray): Response? {
        if (value.size < 4) return null
        return Response(
            responseCode = value[0].toInt() and 0xFF,
            opCode = value[1].toInt() and 0xFF,
            errorCode = (value[2].toInt() and 0xFF) or ((value[3].toInt() and 0xFF) shl 8),
            payload = value.copyOfRange(4, value.size),
        )
    }

    data class Version(val primary: Int, val secondary: Int, val tertiary: Int) {
        override fun toString(): String = "$primary.$secondary.$tertiary"
    }

    fun parseAuthVersion(response: Response): Version? {
        if (response.opCode != OP_AUTH || response.payload.size < 5) return null
        return Version(
            primary = response.payload[2].toInt() and 0xFF,
            secondary = response.payload[3].toInt() and 0xFF,
            tertiary = response.payload[4].toInt() and 0xFF,
        )
    }

    const val MANUFACTURER_ID = 0x4781

    fun parseAdvertisedSerial(manufacturerData: ByteArray?): Long? {
        if (manufacturerData == null || manufacturerData.size < 4) return null
        var serial = 0L
        for (i in 0 until 4) serial = serial or ((manufacturerData[i].toInt() and 0xFF).toLong() shl (8 * i))
        return serial
    }

    fun parseAdvertisedDeviceType(manufacturerData: ByteArray?): Int? =
        manufacturerData?.takeIf { it.size >= 5 }?.let { it[4].toInt() and 0xFF }

    data class StateRecord(
        val version: Int,
        val phase: Phase,
        val status: Int,
        val sensorId: Int,
        val sequence: Int,
        val signal: Int,
        val calibrationFactor: Int,
        val runningTime: Long,
        val insertTime: Long,
        val nextCalibrationSequence: Int,
        val batteryMillivolts: Int,
    ) {
        val elapsedSeconds: Long get() = runningTime - insertTime
    }

    fun parseStateRecord(value: ByteArray): StateRecord? {
        if (value.size < 37) return null
        return StateRecord(
            version = value[4].toInt() and 0xFF,
            phase = Phase.entries[value[5].toInt() and 0x03],
            status = u16(value, 6),
            sensorId = u16(value, 9),
            sequence = u16(value, 11),
            signal = u16(value, 13),
            calibrationFactor = u16(value, 23),
            runningTime = u32(value, 25),
            insertTime = u32(value, 29),
            nextCalibrationSequence = u16(value, 33),
            batteryMillivolts = u16(value, 35),
        )
    }

    enum class Phase { SETUP, TRANSITION, HYDRATION, MEASURING }

    data class CgmRecord(
        val phase: Phase,
        val status: Int,
        val sequence: Int,
        val sensorId: Int,
        val signal: Int,
        val rateLevel: Int,
        val intercept: Int,
        val calibrationFactor: Int,
    ) {
        val glucoseMgdl: Double?
            get() = if (phase == Phase.MEASURING && calibrationFactor != 0) {
                signal * 1000.0 / calibrationFactor + intercept
            } else {
                null
            }
    }

    fun parseCgmRecord(value: ByteArray): CgmRecord? {
        if (value.size < 20) return null
        return CgmRecord(
            phase = Phase.entries[value[0].toInt() and 0x03],
            status = u16(value, 1),
            sequence = u16(value, 4),
            sensorId = u16(value, 6),
            signal = u16(value, 8),
            rateLevel = value[16].toInt() and 0xFF,
            intercept = value[17].toInt(),
            calibrationFactor = u16(value, 18),
        )
    }

    fun u16(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)

    fun u32(data: ByteArray, offset: Int): Long =
        (u16(data, offset).toLong()) or (u16(data, offset + 2).toLong() shl 16)

    fun le16(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
    )

    fun le32(value: Long): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte(),
        ((value shr 24) and 0xFF).toByte(),
    )

    fun bytesToLong(data: ByteArray): Long {
        var result = 0L
        for (i in data.indices) result = result or ((data[i].toInt() and 0xFF).toLong() shl (8 * i))
        return result
    }
}