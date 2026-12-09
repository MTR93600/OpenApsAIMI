package app.aaps.plugins.source.medtrum

import android.content.Context
import android.content.SharedPreferences

object MedtrumPersistence {

    private const val PREFS_NAME = "aaps_medtrum_prefs"
    private const val KEY_SERIAL_NUMBER = "medtrum_serial_number"
    private const val KEY_BT_ADDRESS = "medtrum_bt_address"
    private const val KEY_SENSOR_ID = "medtrum_sensor_id"
    private const val KEY_LEGACY_AUTH = "medtrum_legacy_auth"
    private const val KEY_SENSOR_START_MS = "medtrum_sensor_start_ms"
    private const val KEY_SESSION_KEY = "medtrum_sensor_session_key"
    private const val KEY_PENDING_ARCHIVE = "medtrum_pending_calibration_archive"
    private const val KEY_PENDING_ARCHIVE_CUTOFF = "medtrum_pending_calibration_archive_cutoff"

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getSerialNumber(context: Context): Long =
        prefs(context).getLong(KEY_SERIAL_NUMBER, 0L)

    fun setSerialNumber(context: Context, sn: Long) {
        prefs(context).edit().putLong(KEY_SERIAL_NUMBER, sn).apply()
    }

    fun getLastBtAddress(context: Context): String =
        prefs(context).getString(KEY_BT_ADDRESS, "") ?: ""

    fun setLastBtAddress(context: Context, address: String) {
        prefs(context).edit().putString(KEY_BT_ADDRESS, address).apply()
    }

    fun getSensorId(context: Context): String =
        prefs(context).getString(KEY_SENSOR_ID, "") ?: ""

    fun setSensorId(context: Context, id: String) {
        prefs(context).edit().putString(KEY_SENSOR_ID, id).apply()
    }

    fun getSensorStartMs(context: Context): Long =
        prefs(context).getLong(KEY_SENSOR_START_MS, 0L)

    fun setSensorStartMs(context: Context, startMs: Long) {
        prefs(context).edit().putLong(KEY_SENSOR_START_MS, startMs).apply()
    }

    fun getSessionKey(context: Context): String =
        prefs(context).getString(KEY_SESSION_KEY, "") ?: ""

    fun setSessionKey(context: Context, key: String) {
        prefs(context).edit().putString(KEY_SESSION_KEY, key).apply()
    }

    fun getPendingArchive(context: Context): String =
        prefs(context).getString(KEY_PENDING_ARCHIVE, "") ?: ""

    fun getPendingArchiveCutoff(context: Context): Long =
        prefs(context).getLong(KEY_PENDING_ARCHIVE_CUTOFF, 0L)

    fun setPendingArchive(context: Context, archiveId: String, cutoffMs: Long = 0L) {
        prefs(context).edit()
            .putString(KEY_PENDING_ARCHIVE, archiveId)
            .putLong(KEY_PENDING_ARCHIVE_CUTOFF, if (archiveId.isBlank()) 0L else cutoffMs)
            .apply()
    }

    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
    }

    fun isLegacyAuth(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LEGACY_AUTH, false)

    fun setLegacyAuth(context: Context, legacy: Boolean) {
        prefs(context).edit().putBoolean(KEY_LEGACY_AUTH, legacy).apply()
    }

    fun canonicalSensorId(serialNumber: Long): String = serialNumber.toString()

    fun parseSerialNumber(input: String?): Long? {
        val trimmed = input?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > 8) return null
        if (!trimmed.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) return null
        val value = trimmed.toLongOrNull(16) ?: return null
        return value.takeIf { it in 1..0xFFFFFFFFL }
    }

    fun formatSerialHex(serialNumber: Long): String = "%08X".format(serialNumber)

    fun isMedtrumSensorId(sensorId: String?): Boolean {
        if (sensorId.isNullOrBlank()) return false
        return sensorId.all { it.isDigit() } && sensorId.length in 6..12
    }
}





























