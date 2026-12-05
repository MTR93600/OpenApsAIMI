package app.aaps.plugins.source.sibionics

import app.aaps.core.data.model.SourceSensor
import java.util.Locale
import java.util.UUID

object SibionicsConstants {
    const val TAG = "Sibionics"

    // UUIDs BLE reais do hardware Sibionics (FF31 = NOTIFY, FF32 = WRITE)
    val SERVICE_UUID: UUID = UUID.fromString("0000ff30-0000-1000-8000-00805f9b34fb")
    val CHAR_NOTIFY_UUID: UUID = UUID.fromString("0000ff31-0000-1000-8000-00805f9b34fb")
    val CHAR_WRITE_UUID: UUID = UUID.fromString("0000ff32-0000-1000-8000-00805f9b34fb")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    val BATTERY_SERVICE_UUID: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
    val BATTERY_LEVEL_UUID: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")

    const val DEFAULT_MTU = 247
    const val MGDL_PER_MMOLL = 18.0f
    const val READING_INTERVAL_MS = 60_000L
    const val WARMUP_MINUTES = 60
    const val WARMUP_MS = WARMUP_MINUTES * 60_000L
    const val GS1_PREFIX = "0697283164"

    enum class ProtocolMode {
        UNKNOWN,
        CHINESE,
        V120,
    }

    enum class Variant(
        val id: String,
        val displayName: String,
        val subtitle: String,
        val appId: String,
        val registrationKeyHex: String,
        val fallbackShortCode: String,
        val usesV116A: Boolean,
        val usesChineseFraming: Boolean,
        val officialDays: Int,
        val extendedDays: Int,
        val sourceSensor: SourceSensor,
    ) {
        SB2_SPLIT(
            id = "SB2_SPLIT",
            displayName = "SB2 Split (Sibionics 2)",
            subtitle = "Transmissor Split (até 23–24 dias) • Algoritmo V1.1.6A",
            appId = "com.sisensing.eco",
            registrationKeyHex = "068449FA5C1B1F97EEC9C1475A8752D5C387D17A65B002D9132489C0BFDFC99F0CAC670E9AB10D62FDE0B2B1E7",
            fallbackShortCode = "0316015A",
            usesV116A = true,
            usesChineseFraming = false,
            officialDays = 22,
            extendedDays = 23,
            sourceSensor = SourceSensor.SIBIONIC_SB2,
        ),
        SBI_GLOBAL(
            id = "SBI_GLOBAL",
            displayName = "SBI Global (GS1 EU)",
            subtitle = "Sibionics GS1 Global / EU • Algoritmo V1.1.6A",
            appId = "com.sisensing.sijoy",
            registrationKeyHex = "56CE249349040C94F8B4B2375A8752D5CBE7A17814B502D9132489C0BFDFC99F0CAC670E8CBB085AF1C780B3D282E3",
            fallbackShortCode = "YMWD016F",
            usesV116A = true,
            usesChineseFraming = false,
            officialDays = 14,
            extendedDays = 22,
            sourceSensor = SourceSensor.SIBIONIC_GS1,
        ),
        S3(
            id = "S3",
            displayName = "S3 (Sibionics GS3)",
            subtitle = "Série Sibionics S3 / GS3 • Algoritmo V1.1.5G",
            appId = "com.sisensing.gs3",
            registrationKeyHex = "46C04E9267430C94F8B4B2375A8752D5CBE7A17814B502D9132489C0BFDFC99F0CAC670E98A1510AEA9186FAC6",
            fallbackShortCode = "YEZ1450H",
            usesV116A = false,
            usesChineseFraming = false,
            officialDays = 14,
            extendedDays = 16,
            sourceSensor = SourceSensor.SIBIONIC_GS3,
        ),
        HEMATONIX(
            id = "HEMATONIX",
            displayName = "Hematonix / Sibionics OEM",
            subtitle = "Variante OEM • Algoritmo V1.1.6A",
            appId = "com.sisensing.rusibionics",
            registrationKeyHex = "60B05FEB7C0A148DEED2B3375A8754D9D0E6A5751BCE02D9132489C0BFDFC99F0CAC670E8DA7115CEACF87B7DE8FD4612E1B7638C2",
            fallbackShortCode = "YEZ1450H",
            usesV116A = true,
            usesChineseFraming = false,
            officialDays = 14,
            extendedDays = 22,
            sourceSensor = SourceSensor.SIBIONIC_GS1,
        ),
        CN(
            id = "CN",
            displayName = "Sibionics GS1 (China / AA55)",
            subtitle = "Protocolo Chinês (AA 55) • Algoritmo V1.1.5G",
            appId = "com.sisensing.sisensingcgm",
            registrationKeyHex = "4E8E1CAF43051F97EEC9C1475A8752D5C387D17A65B002D9132489C0BFDFC99F0CAC670E8CBB1150E6D581B7D08FC03404052C57AD58",
            fallbackShortCode = "GEPD802J",
            usesV116A = false,
            usesChineseFraming = true,
            officialDays = 14,
            extendedDays = 22,
            sourceSensor = SourceSensor.SIBIONIC_GS1,
        );

        companion object {
            fun fromId(id: String?): Variant =
                entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: SB2_SPLIT

            fun keyFallbackOrder(locked: Variant): List<Variant> =
                (listOf(locked) + listOf(SB2_SPLIT, SBI_GLOBAL, S3, HEMATONIX, CN))
                    .distinctBy { it.appId + it.registrationKeyHex }

            fun resolveFromBleName(name: String?): Variant? {
                val clean = normalizeBleName(name)
                if (clean.isEmpty()) return null
                return when {
                    isSibionics2TransmitterName(clean) || clean.startsWith("SB2") || clean.startsWith("GS2") || "SPLIT" in clean -> SB2_SPLIT
                    clean.startsWith("S3") || clean.startsWith("GS3") -> S3
                    clean.startsWith("SBI") || clean.startsWith("GS1") || clean.startsWith("SIBIONICS") -> SBI_GLOBAL
                    else -> null
                }
            }
        }
    }

    private val MAC_REGEX = Regex("^(?:[0-9A-F]{2}:){5}[0-9A-F]{2}$", RegexOption.IGNORE_CASE)
    private val HEX12_REGEX = Regex("^[0-9A-F]{12}$", RegexOption.IGNORE_CASE)

    fun normalizeBleName(raw: String?): String =
        raw.orEmpty().trim().uppercase(Locale.US).filter { it.isLetterOrDigit() }

    fun isSibionics2TransmitterName(raw: String?): Boolean {
        val name = normalizeBleName(raw)
        return name.length in 8..16 &&
            name.startsWith('P') &&
            name.substring(1, 4).all(Char::isDigit)
    }

    fun isSibionicsBleDevice(name: String?): Boolean {
        val upper = normalizeBleName(name)
        if (upper.isEmpty()) return false
        return isSibionics2TransmitterName(upper) ||
            upper.startsWith("SBI") ||
            upper.startsWith("SB2") ||
            upper.startsWith("S3") ||
            upper.startsWith("SIBIONICS") ||
            upper.startsWith("SI") ||
            upper.startsWith("GS1") ||
            upper.startsWith("GS2") ||
            upper.startsWith("GS3") ||
            upper.startsWith("HEMATONIX") ||
            upper.contains("SIBIONICS")
    }

    fun canonicalSensorId(input: String?): String {
        val clean = input?.trim()?.uppercase(Locale.US).orEmpty()
        if (clean.isEmpty()) return ""
        if (MAC_REGEX.matches(clean)) return clean.replace(":", "")
        if (HEX12_REGEX.matches(clean)) return clean
        return clean.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(24)
    }

    fun macFromCanonicalId(sensorId: String?): String? {
        val clean = canonicalSensorId(sensorId)
        if (!HEX12_REGEX.matches(clean)) return null
        return clean.chunked(2).joinToString(":")
    }

    fun macBytes(raw: String?): ByteArray? {
        val address = raw?.trim()?.uppercase(Locale.US)?.takeIf { MAC_REGEX.matches(it) }
            ?: macFromCanonicalId(raw)
            ?: return null
        val parts = address.split(':')
        if (parts.size != 6) return null
        return ByteArray(6) { i -> parts[i].toInt(16).toByte() }
    }
}
