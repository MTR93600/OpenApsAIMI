package app.aaps.plugins.source.sibionics

import java.util.Locale
import kotlin.math.max

data class SibionicsParsedQr(
    val rawQr: String,
    val serial: String,
    val macAddress: String?,
    val sensitivityCode: String,
    val decodedSensitivity: Float,
    val suggestedVariant: SibionicsConstants.Variant?,
)

data class SibionicsRawRecord(
    val index: Int,
    val rawCurrent: Float,
    val temperatureC: Float,
    val impedance: Float,
    val statusFlags: Int,
    val timestampMs: Long,
    val isLive: Boolean,
)

object SibionicsProtocol {
    // Chave mestra RC4 oficial do firmware Sibionics V120
    private val masterKey = byteArrayOf(
        0x01, 0x38, 0x0B, 0x9A.toByte(), 0x00, 0x5B, 0x02, 0x5D,
        0xCD.toByte(), 0x9E.toByte(), 0xC3.toByte(), 0x99.toByte(),
        0x09, 0x37, 0xAA.toByte(), 0xE8.toByte(),
    )

    private val v120AuthMarker = byteArrayOf(0x23, 0xF7.toByte(), 0x6F, 0xD9.toByte(), 0xF4.toByte())

    enum class ResponseType(val code: Int) {
        AUTH_ACCEPTED(0x01),
        TIME_SYNC_NEEDED(0x07),
        DATA_REQUESTED(0x03),
        STREAMING_READY(0x08);

        companion object {
            fun fromCode(code: Int): ResponseType? = entries.firstOrNull { it.code == code }
        }
    }

    sealed class ParseResult {
        data class Handshake(val response: ResponseType) : ParseResult()
        data class V120Data(val entries: List<SibionicsRawRecord>) : ParseResult()
        data class ChineseData(val entries: List<SibionicsRawRecord>) : ParseResult()
        data object ChineseEcho : ParseResult()
        data object V120AuthRequired : ParseResult()
        data class ChecksumError(val plaintext: ByteArray) : ParseResult()
        data class Unknown(val bytes: ByteArray) : ParseResult()
    }

    fun encrypt(plain: ByteArray): ByteArray = rc4(masterKey, plain)

    fun decrypt(encrypted: ByteArray): ByteArray = encrypt(encrypted)

    fun checksum(bytes: ByteArray, count: Int = bytes.size): Byte {
        var sum = 0
        for (i in 0 until count) {
            sum = (sum + (bytes[i].toInt() and 0xFF)) and 0xFF
        }
        return ((-sum) and 0xFF).toByte()
    }

    fun verifyChecksum(plaintext: ByteArray): Boolean {
        if (plaintext.size < 2) return false
        val length = plaintext[0].toInt() and 0xFF
        if (length >= plaintext.size) return false
        var sum = 0
        for (i in 0..length) {
            sum = (sum + (plaintext[i].toInt() and 0xFF)) and 0xFF
        }
        return sum == 0
    }

    fun deriveSessionKey(variant: SibionicsConstants.Variant): ByteArray? {
        val hex = variant.registrationKeyHex.uppercase(Locale.US)
        if (hex.length < 44 || hex.length % 2 != 0) return null
        val packed = ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        val decrypted = decrypt(packed)
        if (decrypted.size < 22) return null
        val app = decrypted.drop(22)
            .takeWhile { (it.toInt() and 0xFF) in 0x20..0x7E }
            .map { it.toInt().toChar() }
            .joinToString("")
        if (!app.startsWith(variant.appId)) return null
        return decrypted.copyOfRange(6, 22)
    }

    fun buildAuthPacket(macAddress: ByteArray?, sessionKey: ByteArray): ByteArray {
        val mac = macAddress.takeIf { it?.size == 6 } ?: ByteArray(6)
        require(sessionKey.size == 16)
        val p = ByteArray(26)
        p[0] = 0x19
        p[1] = 0x01
        p[2] = 0x00
        for (i in 0 until 6) p[3 + i] = mac[5 - i]
        for (i in 0 until 16) p[9 + i] = sessionKey[i]
        p[25] = checksum(p, 25)
        return encrypt(p)
    }

    fun buildActivationPacket(unixSeconds: Long = System.currentTimeMillis() / 1000L): ByteArray {
        val p = ByteArray(11)
        p[0] = 0x0A
        p[1] = 0x07
        writeU32Le(p, 2, unixSeconds)
        writeU32Le(p, 6, 1234L)
        p[10] = checksum(p, 10)
        return encrypt(p)
    }

    fun buildTimeSyncPacket(unixSeconds: Long = System.currentTimeMillis() / 1000L): ByteArray {
        val p = ByteArray(7)
        p[0] = 0x06
        p[1] = 0x03
        writeU32Le(p, 2, unixSeconds)
        p[6] = checksum(p, 6)
        return encrypt(p)
    }

    fun buildDataRequestPacket(lastIndex: Int): ByteArray {
        val p = ByteArray(7)
        p[0] = 0x06
        p[1] = 0x08
        writeU16Le(p, 2, lastIndex.coerceIn(0, 0xFFFF))
        p[4] = 0
        p[5] = 0
        p[6] = checksum(p, 6)
        return encrypt(p)
    }

    fun buildChineseDataRequest(lastIndex: Int, macAddress: ByteArray?): ByteArray {
        val mac = macAddress.takeIf { it?.size == 6 } ?: ByteArray(6)
        val p = ByteArray(20)
        p[0] = 0xAA.toByte()
        p[1] = 0x55
        p[2] = 0x07
        writeU16Le(p, 3, max(lastIndex, 1).coerceIn(1, 0xFFFF))
        for (i in 0 until 6) p[5 + i] = mac[5 - i]
        p[19] = checksum(p, 19)
        return p
    }

    fun parseChinese(raw: ByteArray, nowMs: Long = System.currentTimeMillis()): ParseResult {
        if (raw.contentEquals(v120AuthMarker)) return ParseResult.V120AuthRequired
        if (raw.size >= 3 && raw[0] == 0xAA.toByte() && raw[1] == 0x55.toByte() && raw[2] == 0x07.toByte()) {
            return ParseResult.ChineseEcho
        }
        if (raw.size < 4 || raw[0] != 0xAA.toByte() || raw[1] != 0x55.toByte() || raw[2] != 0x09.toByte()) {
            return ParseResult.Unknown(raw)
        }
        val expected = checksum(raw, raw.size - 1)
        if (raw.last() != expected) return ParseResult.ChecksumError(raw)
        val count = raw[3].toInt() and 0xFF
        val expectedSize = 4 + count * 14 + 1
        if (raw.size < expectedSize) return ParseResult.Unknown(raw)
        val entries = ArrayList<SibionicsRawRecord>(count)
        for (i in 0 until count) {
            val o = 4 + i * 14
            val idx = u16Be(raw, o)
            val rawTemp = u16Be(raw, o + 2)
            val rawImp = u16Be(raw, o + 4)
            val rawGluc = u16Be(raw, o + 6)
            val status = u16Be(raw, o + 8)
            val unreceived = u16Be(raw, o + 10)
            val addSec = u16Be(raw, o + 12)
            val offsetSec = (addSec - unreceived * 60).coerceAtMost(0)
            entries += SibionicsRawRecord(
                index = idx,
                rawCurrent = rawGluc / 10f,
                temperatureC = rawTemp / 10f,
                impedance = rawImp.toFloat(),
                statusFlags = status,
                timestampMs = nowMs + offsetSec * 1000L,
                isLive = unreceived == 0,
            )
        }
        return ParseResult.ChineseData(entries)
    }

    fun parseV120(encrypted: ByteArray, nowMs: Long = System.currentTimeMillis()): ParseResult {
        if (encrypted.contentEquals(v120AuthMarker)) return ParseResult.V120AuthRequired
        val plain = decrypt(encrypted)
        if (!verifyChecksum(plain)) return ParseResult.ChecksumError(plain)
        val length = plain[0].toInt() and 0xFF
        if (plain.size == 5 && length == 4) {
            return ResponseType.fromCode(plain[1].toInt() and 0xFF)
                ?.let { ParseResult.Handshake(it) }
                ?: ParseResult.Unknown(plain)
        }
        if (plain.size > 9 && (plain[1].toInt() and 0xFF) == 0x08) {
            return parseV120Data(plain, nowMs)
        }
        return ParseResult.Unknown(plain)
    }

    private fun parseV120Data(plain: ByteArray, nowMs: Long): ParseResult {
        val count = plain[2].toInt() and 0xFF
        if (count == 0) return ParseResult.V120Data(emptyList())
        val expectedSize = 9 + count * 8 + 1
        if (plain.size < expectedSize) return ParseResult.Unknown(plain)
        val baseIndex = u16Le(plain, 3)
        val baseEventMs = u32Le(plain, 5) * 1000L
        val entries = ArrayList<SibionicsRawRecord>(count)
        for (i in 0 until count) {
            val o = 9 + i * 8
            val eventTime = baseEventMs + i * SibionicsConstants.READING_INTERVAL_MS
            val isLive = (i == count - 1) && (eventTime in (nowMs - 90_000L)..(nowMs + 10L * 60_000L))
            entries += SibionicsRawRecord(
                index = baseIndex + i,
                rawCurrent = u16Le(plain, o + 4) / 10f,
                temperatureC = u16Le(plain, o) / 10f,
                impedance = u16Le(plain, o + 2).toFloat(),
                statusFlags = plain[o + 6].toInt() and 0xFF,
                timestampMs = eventTime,
                isLive = isLive,
            )
        }
        return ParseResult.V120Data(entries)
    }

    fun toHex(bytes: ByteArray): String =
        bytes.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }

    // ---- Parser de QR Code GS1 & Sensibilidade Real ----

    fun parseQrCode(rawInput: String?): SibionicsParsedQr? {
        val clean = rawInput.orEmpty()
            .trim()
            .uppercase(Locale.US)
            .removePrefix("]D2")
            .replace("^]", "\u001D")
            .filter { it.isLetterOrDigit() || it == '\u001D' }
        if (clean.isEmpty()) return null

        val gs1Pos = clean.indexOf(SibionicsConstants.GS1_PREFIX)
        if (gs1Pos >= 0) {
            val ai21 = extractAi21(clean, gs1Pos)
            val isV120Id = ai21.startsWith("P") || ai21.startsWith("XPT")
            val variant = when {
                "S3" in clean || "GS3" in clean -> SibionicsConstants.Variant.S3
                isV120Id -> SibionicsConstants.Variant.SB2_SPLIT
                else -> SibionicsConstants.Variant.SBI_GLOBAL
            }
            val sens = tryDecodeProbeSensitivity(ai21)
                ?: tryDecodeShortCodeSensitivity(ai21.take(8))
                ?: tryDecodeShortCodeSensitivity(clean.takeLast(11).take(8))
                ?: 1.27f
            val serial = ai21.ifBlank { clean.filter(Char::isLetterOrDigit).takeLast(11) }
            val mac = extractMacCandidate(serial) ?: extractMacCandidate(clean)
            return SibionicsParsedQr(
                rawQr = rawInput.orEmpty().trim(),
                serial = SibionicsConstants.canonicalSensorId(serial),
                macAddress = mac,
                sensitivityCode = ai21.take(8),
                decodedSensitivity = sens,
                suggestedVariant = variant,
            )
        }
        val normalized = SibionicsConstants.normalizeBleName(rawInput)
        val mac = extractMacCandidate(normalized)
        val sens = tryDecodeProbeSensitivity(normalized)
            ?: tryDecodeShortCodeSensitivity(normalized.take(8))
            ?: 1.27f
        val variant = when {
            normalized.startsWith("P") || normalized.startsWith("XPT") || normalized.startsWith("SB2") ->
                SibionicsConstants.Variant.SB2_SPLIT
            normalized.startsWith("S3") || normalized.startsWith("GS3") ->
                SibionicsConstants.Variant.S3
            else -> null
        }
        return SibionicsParsedQr(
            rawQr = rawInput.orEmpty().trim(),
            serial = mac?.replace(":", "") ?: SibionicsConstants.canonicalSensorId(normalized),
            macAddress = mac,
            sensitivityCode = normalized.take(8),
            decodedSensitivity = sens,
            suggestedVariant = variant,
        )
    }
    private fun extractAi21(payload: String, magicPos: Int): String {
        val explicit = payload.indexOf("\u001D21", startIndex = magicPos + 10)
        if (explicit >= 0) {
            return payload.substring(explicit + 3).takeWhile { it != '\u001D' }
        }
        val compact = payload.filter(Char::isLetterOrDigit)
        val ai21 = compact.indexOf("21", startIndex = (magicPos + 28).coerceAtMost(compact.length))
        return if (ai21 >= 0) compact.substring(ai21 + 2) else compact.takeLast(16)
    }
    private fun extractMacCandidate(text: String): String? {
        val hexOnly = text.filter { it in '0'..'9' || it in 'A'..'F' }
        if (hexOnly.length == 12) return hexOnly.chunked(2).joinToString(":")
        return null
    }
    private fun tryDecodeShortCodeSensitivity(shortCode: String?): Float? {
        val token = SibionicsConstants.normalizeBleName(shortCode).takeLast(4)
        if (token.length != 4) return null
        if (token.all(Char::isDigit)) {
            val v = token.toFloatOrNull()?.div(1000f) ?: return null
            return v.takeIf { it in 0.8f..2.5f }
        }
        for (base in charArrayOf('A', 'P')) {
            val mapped = token.map { when (it) { 'K' -> 'I'; 'I' -> '!'; else -> it } }
            val chars = mapped.map { it.code }
            val b = base.code
            val t0 = chars[0]; val t1 = chars[1]; val t2 = chars[2]; val t3 = chars[3]
            val out3 = (b - t3) + 57
            var w9 = (t3 - b) + 48
            val w10: Int
            if (t2 >= b) {
                val w11 = t2 - b; w9 += (9 - w11); w10 = w11 + 48
            } else {
                val w11 = if (t2 <= (w9 and 0xFF)) 48 else 57; w9 += (w11 - t2); w10 = t2
            }
            val w11b: Int; var w10b = w10
            if (t1 >= b) {
                val w12 = t1 - b; w11b = w12 + 48; w10b += (9 - w12)
            } else {
                val w12 = (if (t1 <= (w10b and 0xFF)) 48 else 57) - t1; w11b = t1; w10b += w12
            }
            val out0 = if (t0 >= b) (b - t0) + 9 + w11b else ((if (t0 <= (w11b and 0xFF)) 48 else 57) - t0) + w11b
            val sum = (out0 + w10b + w9 - 0x90)
            val mod = ((sum % 10) + 10) % 10
            if (out3 - 48 == mod) {
                val num = String(charArrayOf(out0.toChar(), w10b.toChar(), w9.toChar())).toIntOrNull()
                if (num != null && (num / 100f) in 0.8f..2.5f) return num / 100f
            }
        }
        return null
    }
    private fun tryDecodeProbeSensitivity(code: String?): Float? {
        if (code == null || code.length != 14) return null
        val alphabet = "123456789ACDEFGHJKLMNPQRSTUVWXYZ"
        val sensBits = intArrayOf(7, 8, 9, 0, 1, 2, 4, 5, 6, 3)
        val values = code.map(alphabet::indexOf)
        if (values.any { it < 0 } || (values[7] + values[11]) % 32 != 1) return null
        val sensitivity = (0..2).map { (values[it] + values[it + 4] + values[it + 8]) % 32 }
        val packed = sensitivity[0] * 32 + sensitivity[1]
        val hundredths = sensBits.fold(0) { acc, bit -> (acc shl 1) or ((packed shr (9 - bit)) and 1) }
        if (hundredths >= 1000) return null
        return (hundredths / 100f).takeIf { it in 0.8f..2.5f }
    }
    private fun rc4(key: ByteArray, data: ByteArray): ByteArray {
        val s = IntArray(256) { it }
        var j = 0
        for (i in 0 until 256) {
            j = (j + s[i] + (key[i % key.size].toInt() and 0xFF)) and 0xFF
            val tmp = s[i]; s[i] = s[j]; s[j] = tmp
        }
        var i = 0; j = 0
        val out = ByteArray(data.size)
        for (k in data.indices) {
            i = (i + 1) and 0xFF
            j = (j + s[i]) and 0xFF
            val tmp = s[i]; s[i] = s[j]; s[j] = tmp
            val stream = s[(s[i] + s[j]) and 0xFF]
            out[k] = (data[k].toInt() xor stream).toByte()
        }
        return out
    }
    private fun writeU16Le(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value and 0xFF).toByte()
        target[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }
    private fun writeU32Le(target: ByteArray, offset: Int, value: Long) {
        target[offset] = (value and 0xFF).toByte()
        target[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        target[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        target[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }
    private fun u16Le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    private fun u16Be(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
    private fun u32Le(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)
}