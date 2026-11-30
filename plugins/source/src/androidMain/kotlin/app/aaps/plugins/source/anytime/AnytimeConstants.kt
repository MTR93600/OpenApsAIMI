package app.aaps.plugins.source.anytime

import java.util.Locale
import java.util.UUID

object AnytimeConstants {
    private val MAC_WITH_COLONS: Regex = Regex("^(?:[0-9A-F]{2}:){5}[0-9A-F]{2}$", RegexOption.IGNORE_CASE)
    private val PLAIN_HEX_12_16: Regex = Regex("^[0-9A-F]{12,16}$", RegexOption.IGNORE_CASE)
    private val PLAIN_HEX_12: Regex = Regex("^[0-9A-F]{12}$", RegexOption.IGNORE_CASE)
    private val PLAIN_HEX_12_16_CASE_SENSITIVE: Regex = Regex("^[0-9A-F]{12,16}$")

    // ---- Identificação e logging ----

    const val TAG = "Anytime"
    const val DEFAULT_DISPLAY_NAME = "Anytime CGM"
    const val PROVISIONAL_SENSOR_PREFIX = "ANY-"
    const val MAX_NATIVE_SENSOR_ID_CHARS = 16

    // ---- UUIDs BLE ----

    val SERVICE_PRIMARY: UUID = UUID.fromString("00001000-1212-efde-1523-785feabcd123")
    val CHAR_NOTIFY_PRIMARY: UUID = UUID.fromString("00001001-1212-efde-1523-785feabcd123")
    val CHAR_WRITE_PRIMARY: UUID = UUID.fromString("00001002-1212-efde-1523-785feabcd123")

    val SERVICE_LEGACY_CT2: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
    val CHAR_NOTIFY_LEGACY: UUID = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb")
    val CHAR_WRITE_LEGACY: UUID = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb")

    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val DEFAULT_MTU = 211

    // ---- Opcodes TX (CT3 / CT2.5 / CT4 / CT5) ----

    const val TX_VERSION: Byte = 0x01
    const val TX_SET_DATE: Byte = 0x03
    const val TX_CHECK: Byte = 0x05
    const val TX_INIT: Byte = 0x06
    const val TX_PULL_GLUCOSE: Byte = 0x08
    const val TX_PULL_GLUCOSE_SERIES: Byte = 0x22
    const val TX_INPUT_BG_MG: Byte = 0x09
    const val TX_UNBIND: Byte = 0x0A
    const val TX_INPUT_KR: Byte = 0x0B
    const val TX_FETCH_COMPUTED_GLUCOSE: Byte = 0x0C
    const val TX_LOW_POWER: Byte = 0x0F
    const val TX_RESET: Byte = 0x11
    const val TX_MODIFY_VOLTAGE: Byte = 0x15
    const val TX_TRANSMITTER_FORMAL: Byte = 0x20

    // ---- Opcodes TX específicos do CT5 ----

    const val TX_CT5_SET_ID: Byte = 0x30
    const val TX_CT5_CHECK_ID: Byte = 0x31
    const val TX_CT5_PUSH_ACK: Byte = 0x35
    const val TX_CT5_PULL_SERIES: Byte = 0x37
    const val TX_CT5_SET_PARAMETERS: Byte = 0x38
    const val TX_CT5_QUERY_SSN: Byte = 0x3F
    const val TX_CT5_END_CYCLE: Byte = TX_UNBIND

    // ---- Opcodes RX ----

    const val RX_VERSION: Byte = 0x01
    const val RX_SET_DATE_ACK_A: Byte = 0x03
    const val RX_SET_DATE_ACK_B: Byte = 0x04
    const val RX_CHECK: Byte = 0x05
    const val RX_INIT: Byte = 0x06
    const val RX_PUSH_GLUCOSE: Byte = 0x07
    const val RX_PULL_GLUCOSE: Byte = 0x08
    const val RX_INPUT_BG_ACK: Byte = 0x09
    const val RX_UNBIND_ACK: Byte = 0x0A
    const val RX_UNBIND_ACK_GENERIC: Byte = 0x58
    const val RX_INPUT_KR_ACK: Byte = 0x0B
    const val RX_COMPUTED_GLUCOSE: Byte = 0x0C
    const val RX_LOW_POWER_ACK: Byte = 0x0F
    const val RX_RESET: Byte = 0x11
    const val RX_MODIFY_VOLTAGE: Byte = 0x15
    const val RX_TRANSMITTER_FORMAL: Byte = 0x20
    const val RX_SERIES: Byte = 0x22
    const val RX_LEGACY_RAW_DUMP: Byte = 0x0D

    // ---- Opcodes RX específicos do CT5 ----

    const val RX_CT5_CHECK_ID: Byte = 0x31
    const val RX_CT5_PUSH_GLUCOSE: Byte = 0x35
    const val RX_CT5_SERIES: Byte = 0x37
    const val RX_CT5_SET_PARAMETERS: Byte = 0x38
    const val RX_CT5_QUERY_SSN: Byte = 0x3F

    // ---- Opcodes TX/RX CT2 (legado 0xFFF0) ----

    const val TX_CT2_VERSION: Byte = 0x03
    const val TX_CT2_HANDSHAKE: Byte = 0x48
    const val TX_CT2_SET_DATE: Byte = 0x54
    const val TX_CT2_INIT: Byte = 0x53
    const val TX_CT2_CHECK: Byte = 0x43
    const val TX_CT2_LOW_POWER: Byte = 0x57
    const val TX_CT2_UNBIND: Byte = 0x58
    const val TX_CT2_PULL_GLUCOSE: Byte = 0x55
    const val TX_CT2_INPUT_BG_MG: Byte = 0x08
    const val TX_CT2_GLUCOSE_BY_TRANSMITTER: Byte = 0x09

    const val RX_CT2_HANDSHAKE_ACK: Byte = 0x48
    const val RX_CT2_SET_DATE_ACK: Byte = 0x54
    const val RX_CT2_INIT_ACK: Byte = 0x53
    const val RX_CT2_CHECK: Byte = 0x43
    const val RX_CT2_PUSH_GLUCOSE: Byte = 0x44
    const val RX_CT2_PULL_RESPONSE: Byte = 0x47

    // ---- Layouts de pacotes ----

    const val RAW_RECORD_SIZE = 9
    const val WIDE_RAW_RECORD_SIZE = 11
    const val WIDE_RAW_SERIES_CHUNK_SIZE = 6
    const val CT5_RAW_CHUNK_SIZE = 11
    const val CT5_VOLTAGE_CHUNK_SIZE = 15
    const val RAW_OFFSET_OPCODE = 0
    const val RAW_OFFSET_ID_LO = 1
    const val RAW_OFFSET_ID_HI = 2
    const val RAW_OFFSET_IB_INT = 3
    const val RAW_OFFSET_IB_FRAC = 4
    const val RAW_OFFSET_IW_INT = 5
    const val RAW_OFFSET_IW_FRAC = 6
    const val RAW_OFFSET_T_INT_PLUS_40 = 7
    const val RAW_OFFSET_T_FRAC = 8
    const val RAW_RECORD_CONTINUATION_SIZE = 8

    const val COMPUTED_RECORD_SIZE = 19
    const val COMPUTED_OFFSET_OPCODE = 0
    const val COMPUTED_OFFSET_ID_LO = 1
    const val COMPUTED_OFFSET_ID_HI = 2
    const val COMPUTED_OFFSET_HYPO_MIN = 3
    const val COMPUTED_OFFSET_HYPER_MIN = 4
    const val COMPUTED_OFFSET_IB_INT = 5
    const val COMPUTED_OFFSET_IB_FRAC = 6
    const val COMPUTED_OFFSET_IW_INT = 7
    const val COMPUTED_OFFSET_IW_FRAC = 8
    const val COMPUTED_OFFSET_T_INT_PLUS_40 = 9
    const val COMPUTED_OFFSET_T_FRAC = 10
    const val COMPUTED_OFFSET_GLU_INT = 11
    const val COMPUTED_OFFSET_GLU_FRAC = 12
    const val COMPUTED_OFFSET_BG_INT = 13
    const val COMPUTED_OFFSET_BG_FRAC = 14
    const val COMPUTED_OFFSET_ERROR = 15
    const val COMPUTED_OFFSET_TREND = 16
    const val COMPUTED_OFFSET_WARN = 17
    const val COMPUTED_OFFSET_PADDING = 18

    const val TEMP_INT_OFFSET = 40

    // ---- Limites de bateria e ciclo ----

    const val BATTERY_LOW_VOLTS_CT3 = 4.05f
    const val BATTERY_LOW_VOLTS_CT3_A = 3.9f
    const val BATTERY_LOW_VOLTS_CT2_5 = 2.97f
    const val BATTERY_LOW_VOLTS_CT4 = 2.97f
    const val BATTERY_FULL_VOLTS = 4.2f
    const val BATTERY_WARN_PERCENT = 30
    const val BATTERY_LOW_PERCENT_CT2 = 20

    const val DEFAULT_RATED_LIFETIME_DAYS = 16
    const val DEFAULT_READING_INTERVAL_MINUTES = 3
    const val DEFAULT_WARMUP_MINUTES = 60
    const val CT5_WARMUP_MINUTES = 40

    const val CT5_DEFAULT_K = 1.10f
    const val CT5_DEFAULT_R = 1.0f
    const val CT4_DEFAULT_K0 = 1.13f

    const val CT14_AGING_NA_PER_DAY = 0.4f
    const val CT14_DEFAULT_SLOPE = 1.667f
    const val CT14_DEFAULT_INTERCEPT = 3.33f

    const val ALGO_MGDL_MIN_TIMES10 = 170
    const val ALGO_MGDL_MAX_TIMES10 = 4000
    const val ALGO_MMOL_FLOOR = 2.2
    const val PULL_WATCHDOG_SECONDS = 190L

    @JvmStatic
    fun isWithinWarmup(anchorMs: Long, sampleMs: Long, windowMs: Long): Boolean =
        anchorMs > 0L &&
            sampleMs > 0L &&
            windowMs > 0L &&
            sampleMs < anchorMs + windowMs

    @JvmStatic
    fun ct5CachedCipherLooksUnbound(lastGlucoseId: Int, lastDataRxAtMs: Long, streamingSinceMs: Long): Boolean =
        lastGlucoseId < 0 && lastDataRxAtMs < streamingSinceMs

    @JvmStatic
    fun isCt14Opcode(opcode: Byte): Boolean = when (opcode) {
        RX_CT2_HANDSHAKE_ACK,
        RX_CT2_SET_DATE_ACK,
        RX_CT2_INIT_ACK,
        RX_CT2_CHECK,
        RX_CT2_PUSH_GLUCOSE,
        RX_CT2_PULL_RESPONSE,
        RX_UNBIND_ACK_GENERIC -> true
        else -> false
    }

    enum class Family(val displayName: String, val needsLegacyUuids: Boolean) {
        CT2("CT2", true),
        CT2_5("CT2.5", false),
        CT3("CT3", false),
        CT3_PLUS("CT3-Plus", false),
        CT3_YUWELL("CT3-Yuwell", false),
        CT3_ULTRASONIC("CT3-Ultrasonic", false),
        CT4("CT4", false),
        CT5("CT5", false),
        UNKNOWN("Unknown", false),
    }

    data class FamilyEntry(
        val prefix: String,
        val family: Family,
        val algorithm: Int,
        val endNumber: Int,
    ) {
        val ratedLifetimeDays: Int
            get() = endNumber / 20 / 24

        val matchUpper: String get() = prefix.uppercase(Locale.US)
    }

    val FAMILY_TABLE: List<FamilyEntry> = listOf(
        FamilyEntry("SN04", Family.CT2, 8, 6740),
        FamilyEntry("SN06", Family.CT2, 6, 3420),
        FamilyEntry("SN08", Family.CT2, 1, 6720),
        FamilyEntry("SN12", Family.CT2, 1, 4800),
        FamilyEntry("SN18", Family.CT2, 7, 3380),
        FamilyEntry("SN20", Family.CT2, 7, 6740),
        FamilyEntry("SN22", Family.CT2, 1, 4800),
        FamilyEntry("SN48", Family.CT2, 7, 6740),
        FamilyEntry("SN50", Family.CT2, 7, 6740),
        FamilyEntry("SN52", Family.CT2, 7, 6740),

        FamilyEntry("SN30", Family.CT2_5, 7, 6740),
        FamilyEntry("SN32", Family.CT2_5, 7, 3380),
        FamilyEntry("SN36", Family.CT2_5, 7, 6740),
        FamilyEntry("SN38", Family.CT2_5, 7, 6740),
        FamilyEntry("SN40", Family.CT2_5, 7, 6740),

        FamilyEntry("SN16", Family.CT3, 3, 6740),

        FamilyEntry("SN26", Family.CT3_YUWELL, 3, 6740),
        FamilyEntry("SN28", Family.CT3_YUWELL, 3, 3380),
        FamilyEntry("SN42", Family.CT3_YUWELL, 3, 6740),
        FamilyEntry("SN46", Family.CT3_YUWELL, 3, 6740),

        FamilyEntry("SN56", Family.CT3_PLUS, 3, 6740),
        FamilyEntry("SN58", Family.CT3_PLUS, 3, 3380),
        FamilyEntry("SN60", Family.CT3_PLUS, 3, 6740),
        FamilyEntry("SN62", Family.CT3_PLUS, 3, 6740),
        FamilyEntry("SN66", Family.CT3_PLUS, 3, 6740),
        FamilyEntry("SN68", Family.CT3_PLUS, 3, 6740),
        FamilyEntry("SN70", Family.CT3_PLUS, 12, 6740),

        FamilyEntry("SN17", Family.CT3_ULTRASONIC, 9, 6740),
        FamilyEntry("SN27", Family.CT3_ULTRASONIC, 12, 6740),
        FamilyEntry("SN29", Family.CT3_ULTRASONIC, 12, 3380),
        FamilyEntry("SN43", Family.CT3_ULTRASONIC, 9, 6740),
        FamilyEntry("SN47", Family.CT3_ULTRASONIC, 9, 6740),
        FamilyEntry("SN91", Family.CT3_ULTRASONIC, 10, 6740),
        FamilyEntry("SN96", Family.CT3_ULTRASONIC, 12, 6740),
        FamilyEntry("SN98", Family.CT3_ULTRASONIC, 12, 6740),

        FamilyEntry("SN72", Family.CT4, 10, 7220),
        FamilyEntry("SN76", Family.CT4, 10, 7220),
        FamilyEntry("SN78", Family.CT4, 10, 7220),
        FamilyEntry("SN80", Family.CT4, 10, 7220),
        FamilyEntry("SN82", Family.CT4, 10, 3860),
        FamilyEntry("SN86", Family.CT4, 10, 3860),
        FamilyEntry("SN87", Family.CT4, 10, 7220),
        FamilyEntry("SN88", Family.CT4, 10, 7220),
        FamilyEntry("SN90", Family.CT4, 10, 4820),

        FamilyEntry("Anytime", Family.CT5, 11, 7695),
    )

    val FAMILY_UNKNOWN: FamilyEntry = FamilyEntry("UNKNOWN", Family.UNKNOWN, 3, 6740)
    val KNOWN_PREFIXES: List<String> = FAMILY_TABLE.map { it.prefix }

    @JvmStatic
    fun resolveFamily(deviceName: String?): FamilyEntry {
        val trimmed = deviceName?.trim().orEmpty()
        if (trimmed.length < 4) return FAMILY_UNKNOWN
        val upper = trimmed.uppercase(Locale.US)
        FAMILY_TABLE.firstOrNull { entry -> upper.startsWith(entry.matchUpper) }
            ?.let { return it }
        return FAMILY_UNKNOWN
    }

    @JvmStatic
    fun resolveHandshakeName(
        cachedName: String?,
        connectedName: String?,
        activeName: String?,
        serial: String?,
    ): String {
        val trimmed = listOf(connectedName, activeName, cachedName, serial)
            .map { it?.trim().orEmpty() }
        return trimmed.firstOrNull {
            val family = resolveFamily(it).family
            family != Family.UNKNOWN && family != Family.CT5
        }
            ?: trimmed.firstOrNull { resolveFamily(it).family != Family.UNKNOWN }
            ?: trimmed.firstOrNull { it.isNotBlank() }.orEmpty()
    }

    @JvmStatic
    fun isAnytimeDevice(name: String?): Boolean {
        val trimmed = name?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        return resolveFamily(trimmed).family != Family.UNKNOWN ||
            isLikelyPersistedSensorName(trimmed)
    }

    @JvmStatic
    fun supportsSelfTest(family: Family): Boolean = family == Family.CT2

    @JvmStatic
    fun isLikelyPersistedSensorName(name: String?): Boolean {
        val trimmed = name?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        if (isProvisionalSensorId(trimmed)) return true
        return MAC_WITH_COLONS.matches(trimmed) || PLAIN_HEX_12_16.matches(trimmed)
    }

    @JvmStatic
    fun isProvisionalSensorId(name: String?): Boolean =
        name?.trim()?.startsWith(PROVISIONAL_SENSOR_PREFIX, ignoreCase = true) == true

    @JvmStatic
    fun canonicalSensorId(sensorId: String?): String {
        val trimmed = sensorId?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        if (MAC_WITH_COLONS.matches(trimmed)) {
            return trimmed.uppercase(Locale.US).replace(":", "")
        }
        if (PLAIN_HEX_12_16.matches(trimmed)) {
            return trimmed.uppercase(Locale.US).take(MAX_NATIVE_SENSOR_ID_CHARS)
        }
        return trimmed
    }

    @JvmStatic
    fun macAddressFromSensorId(sensorId: String?): String? {
        val canonical = canonicalSensorId(sensorId)
        if (!PLAIN_HEX_12.matches(canonical)) return null
        return canonical.chunked(2).joinToString(":")
    }

    @JvmStatic
    fun matchesCanonicalOrKnownNativeAlias(a: String?, b: String?): Boolean {
        val ca = canonicalSensorId(a).uppercase(Locale.US)
        val cb = canonicalSensorId(b).uppercase(Locale.US)
        if (ca.isEmpty() || cb.isEmpty()) return false
        if (ca == cb) return true
        if (!ca.all { it in '0'..'9' || it in 'A'..'F' } ||
            !cb.all { it in '0'..'9' || it in 'A'..'F' }
        ) {
            return false
        }
        val shorter = if (ca.length < cb.length) ca else cb
        val longer = if (ca.length < cb.length) cb else ca
        return shorter.length >= 7 && longer.endsWith(shorter)
    }

    @JvmStatic
    fun deriveInitialSensorId(deviceName: String?, address: String?): String {
        val addr = canonicalSensorId(address)
        if (addr.isNotEmpty() && PLAIN_HEX_12_16_CASE_SENSITIVE.matches(addr)) return addr
        val fallback = deviceName?.trim().orEmpty()
            .uppercase(Locale.US)
            .filter { it.isLetterOrDigit() }
            .take(MAX_NATIVE_SENSOR_ID_CHARS - PROVISIONAL_SENSOR_PREFIX.length)
            .ifEmpty { "PENDING" }
        return PROVISIONAL_SENSOR_PREFIX + fallback
    }

    // ---- Chaves de SharedPreferences ----

    const val PREF_SENSORS_KEY = "anytime_sensors"
    const val PREF_FAMILY_PREFIX = "anytime_family_"
    const val PREF_QR_CONTENT_PREFIX = "anytime_qr_"
    const val PREF_K_PREFIX = "anytime_k_"
    const val PREF_R_PREFIX = "anytime_r_"
    const val PREF_LIFETIME_PREFIX = "anytime_lifetime_"
    const val PREF_LAST_GLUCOSE_ID_PREFIX = "anytime_last_id_"
    const val PREF_SENSOR_START_AT_PREFIX = "anytime_started_at_"
    const val PREF_WARMUP_STARTED_AT_PREFIX = "anytime_warmup_at_"
    const val PREF_TIMELINE_START_AT_PREFIX = "anytime_timeline_at_"
    const val PREF_VOLTAGE_PREFIX = "anytime_voltage_"
    const val PREF_DEVICE_NAME_PREFIX = "anytime_device_name_"
    const val PREF_TRANSMITTER_VERSION_PREFIX = "anytime_tx_version_"
    const val PREF_BOUND_PREFIX = "anytime_bound_"
    const val PREF_REF_BG_MGDL_TIMES10_PREFIX = "anytime_ref_bg_x10_"
    const val PREF_REF_BG_GLUCOSE_ID_PREFIX = "anytime_ref_bg_id_"
    const val PREF_REF_BG_APPLIED_GLUCOSE_ID_PREFIX = "anytime_ref_bg_applied_id_"
    const val PREF_REF_BG_HISTORY_PREFIX = "anytime_ref_bg_history_"
    const val PREF_RAW_HISTORY_PREFIX = "anytime_raw_history_"
    const val PREF_CALIBRATOR_TEMP_SMOOTH_PREV_PREFIX = "anytime_calib_temp_smooth_"
    const val PREF_CALIBRATOR_FILTERED_PREV_PREFIX = "anytime_calib_filtered_"
    const val PREF_CALIBRATOR_LAST_ID_PREFIX = "anytime_calib_last_id_"
    const val PREF_CT3_NATIVE_STATE_PREFIX = "anytime_ct3_native_state_"
    const val PREF_TEMPERATURE_HISTORY_PREFIX = "anytime_temp_history_"
    const val PREF_CT5_CIPHER_KEY_PREFIX = "anytime_ct5_cipher_"
    const val PREF_CT5_RAW_SCALE_PREFIX = "anytime_ct5_raw_scale_"
    const val PREF_CT5_RAW_SCALE_SAMPLES_PREFIX = "anytime_ct5_raw_scale_n_"
    const val PREF_CT5_RANDOM_B_PREFIX = "anytime_ct5_randomb_"
    const val PREF_CT5_TEMP_ID_PREFIX = "anytime_ct5_tempid_"
    const val PREF_CT5_RECOVERY_CIPHER_KEY_PREFIX = "anytime_ct5_recovery_cipher_"
    const val PREF_CT5_RECOVERY_RANDOM_B_PREFIX = "anytime_ct5_recovery_randomb_"
    const val PREF_CT5_RECOVERY_TEMP_ID_PREFIX = "anytime_ct5_recovery_tempid_"
    const val PREF_CT5_HIGHEST_IMPORTED_ID_PREFIX = "anytime_ct5_imported_id_"
    const val PREF_CT5_GAP_FROM_PREFIX = "anytime_ct5_gap_from_"
    const val PREF_CT5_GAP_STOP_BEFORE_PREFIX = "anytime_ct5_gap_stop_"
    const val PREF_CT5_SKIPPED_HISTORY_IDS_PREFIX = "anytime_ct5_skipped_history_ids_"
    const val PREF_CT5_RESOLVED_HISTORY_IDS_PREFIX = "anytime_ct5_resolved_history_ids_"
    const val PREF_CT5_GAP_FAILURE_FROM_PREFIX = "anytime_ct5_gap_failure_from_"
    const val PREF_CT5_GAP_FAILURE_STOP_PREFIX = "anytime_ct5_gap_failure_stop_"
    const val PREF_CT5_GAP_FAILURE_COUNT_PREFIX = "anytime_ct5_gap_failure_count_"
}