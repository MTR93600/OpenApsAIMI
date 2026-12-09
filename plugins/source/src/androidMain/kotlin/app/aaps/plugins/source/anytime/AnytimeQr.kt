package app.aaps.plugins.source.anytime

import java.util.Locale

data class AnytimeQrCalibration(
    val rawQr: String,
    val format: Format,
    val k: Float,
    val r: Float,
    val lifeTime: Int,
    val productMonth: Int,
    val productYear: Int,
    val electrodeType: String,
    val electrodeTecNo: String,
    val enzymeTecNo: String,
    val membraneTecNo: String,
    val marketNo: String,
    val serialNo: String,
    val sensorNo: String,
    val unitOrder: Int,
    val voltageFlag: Int,
    val calibrationCount: Int,
) {
    enum class Format { A, B, C, D, MANUAL, UDI, DEFAULT }

    val isFactoryCalibration: Boolean
        get() = format != Format.UDI && format != Format.DEFAULT && k > 0f && r > 0f

    val hasTransmitterKr: Boolean
        get() = format != Format.UDI && k > 0f && r > 0f

    companion object {
        private const val MONTH = "(0[1-9]|[1-9][0-9]|[A-Z][1-9A-Z])"
        private const val THREE_DIGIT = "(00[1-9]|0[1-9][0-9]|[1-9][0-9][0-9])"

        @JvmField
        val PATTERN_A: Regex =
            Regex("^([A-Z0-9])([0-9])$MONTH$THREE_DIGIT$THREE_DIGIT([0-9]{5})([0-9A-Z]{3})$")

        @JvmField
        val PATTERN_B: Regex =
            Regex("^([1-3])([1-9])([A-Z0-9])([0-9])$MONTH$THREE_DIGIT$THREE_DIGIT([0-9]{6})([0-9A-Z]{3})$")

        @JvmField
        val PATTERN_C: Regex =
            Regex("^([A-C])([1-9])([A-Z0-9])([0-9])$MONTH$THREE_DIGIT$THREE_DIGIT([0-9]{5})([0-9A-HJ-NP-Z])([0-9A-Z]{3})$")

        @JvmField
        val PATTERN_D: Regex =
            Regex("^([1-9A-ZABDEFYTSRQ])([1-9])([A-Z0-9])([0-9])$MONTH$THREE_DIGIT$THREE_DIGIT([0-9]{6})([0-9A-Z]{3})$")

        @JvmField
        val PATTERN_MANUAL: Regex = Regex("^[A-Z0-9]{7}$")

        @JvmField
        val PATTERN_CT5_SSN_00: Regex =
            Regex("^00([A-Z0-9])([0-9])$MONTH$THREE_DIGIT$THREE_DIGIT([0-9]{6})([0-9A-Z]{3})$")

        @JvmField
        val PATTERN_GS1_UDI: Regex = Regex("^01(\\d{14})11(\\d{6})17(\\d{6})10(.+)$")
    }
}

object AnytimeQr {

    @JvmStatic
    fun inferVoltageFlag(qr: String?): Int {
        val first = qr?.trim()?.firstOrNull() ?: return 0
        return if (first in '0'..'9') 0 else 1
    }

    @JvmStatic
    fun parse(qr: String?): AnytimeQrCalibration? {
        val trimmed = qr?.trim()?.uppercase(Locale.US) ?: return null
        if (trimmed.isEmpty()) return null

        parseTrailingKrFactoryCode(trimmed)?.let { return it }
        AnytimeQrCalibration.PATTERN_A.matchEntire(trimmed)?.let { return parseFormatA(trimmed, it) }
        AnytimeQrCalibration.PATTERN_B.matchEntire(trimmed)?.let { return parseFormatB(trimmed, it) }
        AnytimeQrCalibration.PATTERN_C.matchEntire(trimmed)?.let { return parseFormatC(trimmed, it) }
        AnytimeQrCalibration.PATTERN_D.matchEntire(trimmed)?.let { return parseFormatD(trimmed, it) }
        parseManual(trimmed)?.let { return it }
        parseGs1Udi(trimmed)?.let { return it }
        return null
    }

    @JvmStatic
    fun ct5SetupCalibration(stored: AnytimeQrCalibration?, voltageFlag: Int): AnytimeQrCalibration =
        stored?.takeIf { it.hasTransmitterKr } ?: ct5Default(voltageFlag)

    @JvmStatic
    fun ct5Default(voltageFlag: Int): AnytimeQrCalibration =
        AnytimeQrCalibration(
            rawQr = "",
            format = AnytimeQrCalibration.Format.DEFAULT,
            k = AnytimeConstants.CT5_DEFAULT_K,
            r = AnytimeConstants.CT5_DEFAULT_R,
            lifeTime = AnytimeConstants.DEFAULT_RATED_LIFETIME_DAYS,
            productMonth = 0,
            productYear = 0,
            electrodeType = "",
            electrodeTecNo = "",
            enzymeTecNo = "",
            membraneTecNo = "",
            marketNo = "",
            serialNo = "",
            sensorNo = "",
            unitOrder = 0,
            voltageFlag = voltageFlag,
            calibrationCount = 0,
        )

    private fun parseTrailingKrFactoryCode(qr: String): AnytimeQrCalibration? {
        if (qr.length != 21) return null
        if (qr.first() !in 'A'..'C' && !AnytimeQrCalibration.PATTERN_CT5_SSN_00.matches(qr)) return null
        val kDigits = qr.substring(13, 16)
        val rDigits = qr.substring(16, 18)
        if (kDigits.any { it !in '0'..'9' } || rDigits.any { it !in '0'..'9' }) return null
        val k = "${kDigits[0]}.${kDigits.substring(1)}".toFloatOrNull() ?: return null
        val r = "${rDigits[0]}.${rDigits[1]}".toFloatOrNull() ?: return null
        if (k <= 0f || r <= 0f) return null

        return AnytimeQrCalibration(
            rawQr = qr,
            format = AnytimeQrCalibration.Format.C,
            k = k,
            r = r,
            lifeTime = inferLifeTimeDays(qr.takeLast(3)),
            productMonth = qr.substring(4, 6).toIntOrNull() ?: 0,
            productYear = 2000 + (qr.getOrNull(1)?.digitToIntOrNull() ?: 0) + 10,
            electrodeType = qr.getOrNull(2)?.toString().orEmpty(),
            electrodeTecNo = qr.substring(4, 6),
            enzymeTecNo = kDigits,
            membraneTecNo = rDigits,
            marketNo = qr.takeLast(3),
            serialNo = qr.substring(7, 13),
            sensorNo = qr.take(2),
            unitOrder = 0,
            voltageFlag = inferVoltageFlag(qr),
            calibrationCount = qr.getOrNull(3)?.digitToIntOrNull() ?: 0,
        )
    }

    private fun parseFormatA(qr: String, m: MatchResult): AnytimeQrCalibration {
        val electrodeType = m.groupValues[1]
        val yearChar = m.groupValues[2]
        val month = m.groupValues[3]
        val kRaw = m.groupValues[4].toInt()
        val rRaw = m.groupValues[5].toInt()
        val serial = m.groupValues[6]
        val marketNo = m.groupValues[7]
        return AnytimeQrCalibration(
            rawQr = qr,
            format = AnytimeQrCalibration.Format.A,
            k = kRaw / 100f,
            r = rRaw / 10f,
            lifeTime = inferLifeTimeDays(marketNo),
            productMonth = parseMonth(month),
            productYear = 2000 + (yearChar.toIntOrNull() ?: 0) + 10,
            electrodeType = electrodeType,
            electrodeTecNo = month,
            enzymeTecNo = m.groupValues[4],
            membraneTecNo = m.groupValues[7],
            marketNo = marketNo,
            serialNo = serial,
            sensorNo = qr.take(2),
            unitOrder = electrodeType.firstOrNull()?.digitToIntOrNull() ?: 0,
            voltageFlag = inferVoltageFlag(qr),
            calibrationCount = 0,
        )
    }

    private fun parseFormatB(qr: String, m: MatchResult): AnytimeQrCalibration {
        val unit = m.groupValues[1]
        val year = m.groupValues[2]
        val electrodeType = m.groupValues[3]
        val productMonthDigit = m.groupValues[4]
        val month = m.groupValues[5]
        val kRaw = m.groupValues[6].toInt()
        val rRaw = m.groupValues[7].toInt()
        val serial = m.groupValues[8]
        val marketNo = m.groupValues[9]
        return AnytimeQrCalibration(
            rawQr = qr,
            format = AnytimeQrCalibration.Format.B,
            k = kRaw / 100f,
            r = rRaw / 10f,
            lifeTime = inferLifeTimeDays(marketNo),
            productMonth = parseMonth(month),
            productYear = 2000 + (year.toIntOrNull() ?: 0) + 10,
            electrodeType = electrodeType,
            electrodeTecNo = month,
            enzymeTecNo = m.groupValues[6],
            membraneTecNo = m.groupValues[7],
            marketNo = marketNo,
            serialNo = serial,
            sensorNo = qr.take(2),
            unitOrder = unit.firstOrNull()?.digitToIntOrNull() ?: 0,
            voltageFlag = inferVoltageFlag(qr),
            calibrationCount = productMonthDigit.toIntOrNull() ?: 0,
        )
    }

    private fun parseFormatC(qr: String, m: MatchResult): AnytimeQrCalibration {
        val unit = m.groupValues[1]
        val year = m.groupValues[2]
        val electrodeType = m.groupValues[3]
        val productMonthDigit = m.groupValues[4]
        val month = m.groupValues[5]
        val kRaw = m.groupValues[6].toInt()
        val rRaw = m.groupValues[7].toInt()
        val serial = m.groupValues[8] + m.groupValues[9]
        val marketNo = m.groupValues[10]
        return AnytimeQrCalibration(
            rawQr = qr,
            format = AnytimeQrCalibration.Format.C,
            k = kRaw / 100f,
            r = rRaw / 10f,
            lifeTime = inferLifeTimeDays(marketNo),
            productMonth = parseMonth(month),
            productYear = 2000 + (year.toIntOrNull() ?: 0) + 10,
            electrodeType = electrodeType,
            electrodeTecNo = month,
            enzymeTecNo = m.groupValues[4],
            membraneTecNo = m.groupValues[5],
            marketNo = marketNo,
            serialNo = serial,
            sensorNo = qr.take(2),
            unitOrder = unit.firstOrNull()?.digitToIntOrNull() ?: 0,
            voltageFlag = inferVoltageFlag(qr),
            calibrationCount = productMonthDigit.toIntOrNull() ?: 0,
        )
    }

    private fun parseFormatD(qr: String, m: MatchResult): AnytimeQrCalibration {
        val unit = m.groupValues[1]
        val year = m.groupValues[2]
        val electrodeType = m.groupValues[3]
        val productMonthDigit = m.groupValues[4]
        val month = m.groupValues[5]
        val kRaw = m.groupValues[6].toInt()
        val rRaw = m.groupValues[7].toInt()
        val serial = m.groupValues[8]
        val marketNo = m.groupValues[9]
        return AnytimeQrCalibration(
            rawQr = qr,
            format = AnytimeQrCalibration.Format.D,
            k = kRaw / 100f,
            r = rRaw / 10f,
            lifeTime = inferLifeTimeDays(marketNo),
            productMonth = parseMonth(month),
            productYear = 2000 + (year.toIntOrNull() ?: 0) + 10,
            electrodeType = electrodeType,
            electrodeTecNo = month,
            enzymeTecNo = m.groupValues[6],
            membraneTecNo = m.groupValues[7],
            marketNo = marketNo,
            serialNo = serial,
            sensorNo = qr.take(2),
            unitOrder = unit.firstOrNull()?.digitToIntOrNull() ?: 0,
            voltageFlag = inferVoltageFlag(qr),
            calibrationCount = productMonthDigit.toIntOrNull() ?: 0,
        )
    }

    private fun parseManual(qr: String): AnytimeQrCalibration? {
        if (!AnytimeQrCalibration.PATTERN_MANUAL.matches(qr)) return null
        val k = runCatching { "${qr.substring(2, 3)}.${qr.substring(3, 5)}".toFloat() }.getOrNull()
            ?: return null
        val r = runCatching { qr.substring(5, 6).toFloat() }.getOrNull() ?: return null
        if (k <= 0f || r <= 0f) return null
        return AnytimeQrCalibration(
            rawQr = qr,
            format = AnytimeQrCalibration.Format.MANUAL,
            k = k,
            r = r,
            lifeTime = AnytimeConstants.DEFAULT_RATED_LIFETIME_DAYS,
            productMonth = 0,
            productYear = 0,
            electrodeType = "",
            electrodeTecNo = "",
            enzymeTecNo = "",
            membraneTecNo = "",
            marketNo = "",
            serialNo = "",
            sensorNo = qr.take(2),
            unitOrder = 0,
            voltageFlag = inferVoltageFlag(qr),
            calibrationCount = 0,
        )
    }

    private fun parseGs1Udi(qr: String): AnytimeQrCalibration? {
        val normalized = normalizeGs1(qr)
        val m = AnytimeQrCalibration.PATTERN_GS1_UDI.matchEntire(normalized) ?: return null
        val gtin = m.groupValues[1]
        val manufactureDate = m.groupValues[2]
        val expiryDate = m.groupValues[3]
        val lot = m.groupValues[4].substringBefore('\u001d').trim()

        if (!isGs1DateToken(manufactureDate) || !isGs1DateToken(expiryDate) || lot.isBlank()) {
            return null
        }

        return AnytimeQrCalibration(
            rawQr = qr,
            format = AnytimeQrCalibration.Format.UDI,
            k = 0.30f,
            r = 50f,
            lifeTime = AnytimeConstants.DEFAULT_RATED_LIFETIME_DAYS,
            productMonth = manufactureDate.substring(2, 4).toIntOrNull() ?: 0,
            productYear = 2000 + (manufactureDate.substring(0, 2).toIntOrNull() ?: 0),
            electrodeType = "",
            electrodeTecNo = "",
            enzymeTecNo = "",
            membraneTecNo = "",
            marketNo = lot,
            serialNo = gtin,
            sensorNo = gtin.takeLast(6),
            unitOrder = 0,
            voltageFlag = inferVoltageFlag(normalized),
            calibrationCount = 0,
        )
    }

    private fun normalizeGs1(qr: String): String =
        qr.uppercase(Locale.US)
            .replace("(", "")
            .replace(")", "")
            .filterNot { it.isWhitespace() }

    private fun isGs1DateToken(token: String): Boolean {
        if (token.length != 6 || token.any { it !in '0'..'9' }) return false
        val month = token.substring(2, 4).toIntOrNull() ?: return false
        val day = token.substring(4, 6).toIntOrNull() ?: return false
        return month in 1..12 && day in 1..31
    }

    private fun parseMonth(token: String): Int {
        if (token.isEmpty()) return 0
        token.toIntOrNull()?.let { return it }
        val first = token.firstOrNull() ?: return 0
        if (first in 'A'..'Z') return 10 + (first - 'A')
        return 0
    }

    private fun inferLifeTimeDays(marketNo: String): Int = when {
        marketNo.startsWith("44") -> 16
        marketNo.startsWith("55") -> 15
        marketNo.startsWith("33") -> 14
        else -> AnytimeConstants.DEFAULT_RATED_LIFETIME_DAYS
    }
}