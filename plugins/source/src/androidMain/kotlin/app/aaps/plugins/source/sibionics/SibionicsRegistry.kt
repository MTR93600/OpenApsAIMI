package app.aaps.plugins.source.sibionics

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import java.util.Locale

data class SibionicsCalibrationPoint(
    val glucoseMgdl: Int,
    val timestampMs: Long,
    val sensorIndex: Int,
)

class SibionicsRegistry(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("aaps_sibionics_prefs", Context.MODE_PRIVATE)

    fun activeSensorId(): String =
        SibionicsConstants.canonicalSensorId(prefs.getString("active_sensor_id", ""))

    fun setActiveSensorId(sensorId: String) {
        val id = SibionicsConstants.canonicalSensorId(sensorId)
        prefs.edit().putString("active_sensor_id", id).apply()
    }

    fun getDeviceName(sensorId: String): String =
        prefs.getString("name_${key(sensorId)}", "").orEmpty()

    fun setDeviceName(sensorId: String, name: String) {
        if (sensorId.isBlank() || name.isBlank()) return
        prefs.edit().putString("name_${key(sensorId)}", name.trim()).apply()
    }

    fun getMacAddress(sensorId: String): String =
        prefs.getString("mac_${key(sensorId)}", "").orEmpty()

    fun setMacAddress(sensorId: String, mac: String) {
        if (sensorId.isBlank() || mac.isBlank()) return
        prefs.edit().putString("mac_${key(sensorId)}", mac.trim().uppercase(Locale.US)).apply()
    }

    fun getVariant(sensorId: String): SibionicsConstants.Variant =
        SibionicsConstants.Variant.fromId(prefs.getString("variant_${key(sensorId)}", null))

    fun setVariant(sensorId: String, variant: SibionicsConstants.Variant) {
        if (sensorId.isBlank()) return
        prefs.edit().putString("variant_${key(sensorId)}", variant.id).apply()
    }

    fun getQrCode(sensorId: String): String =
        prefs.getString("qr_${key(sensorId)}", "").orEmpty()

    fun setQrCode(sensorId: String, qr: String) {
        if (sensorId.isBlank()) return
        prefs.edit().putString("qr_${key(sensorId)}", qr.trim()).apply()
    }

    fun getSensitivity(sensorId: String): Float =
        prefs.getFloat("sens_${key(sensorId)}", 1.27f)

    fun setSensitivity(sensorId: String, sensitivity: Float) {
        if (sensorId.isBlank() || !sensitivity.isFinite()) return
        prefs.edit().putFloat("sens_${key(sensorId)}", sensitivity).apply()
    }

    fun getSensorStartMs(sensorId: String): Long =
        prefs.getLong("start_ms_${key(sensorId)}", 0L)

    fun setSensorStartMs(sensorId: String, startMs: Long) {
        if (sensorId.isBlank() || startMs <= 0L) return
        prefs.edit().putLong("start_ms_${key(sensorId)}", startMs).apply()
    }

    fun getLastIndex(sensorId: String): Int =
        prefs.getInt("last_idx_${key(sensorId)}", 0)

    fun setLastIndex(sensorId: String, index: Int) {
        if (sensorId.isBlank() || index < 0) return
        prefs.edit().putInt("last_idx_${key(sensorId)}", index).apply()
    }

    fun getSessionKeyHex(sensorId: String): String =
        prefs.getString("sess_key_${key(sensorId)}", "").orEmpty()

    fun setSessionKeyHex(sensorId: String, hex: String) {
        if (sensorId.isBlank()) return
        prefs.edit().putString("sess_key_${key(sensorId)}", hex.trim()).apply()
    }

    fun saveCoreSnapshot(sensorId: String, bytes: ByteArray) {
        if (sensorId.isBlank()) return
        val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
        prefs.edit().putString("core_snap_${key(sensorId)}", encoded).apply()
    }

    fun loadCoreSnapshot(sensorId: String): ByteArray? {
        if (sensorId.isBlank()) return null
        val encoded = prefs.getString("core_snap_${key(sensorId)}", null) ?: return null
        return runCatching { Base64.decode(encoded, Base64.NO_WRAP) }.getOrNull()
    }

    fun addCalibration(sensorId: String, point: SibionicsCalibrationPoint) {
        if (sensorId.isBlank()) return
        val existing = getCalibrations(sensorId).toMutableList()
        existing.add(point)
        if (existing.size > 30) existing.subList(0, existing.size - 30).clear()
        val serialized = existing.joinToString(";") { "${it.glucoseMgdl}:${it.timestampMs}:${it.sensorIndex}" }
        prefs.edit().putString("cals_${key(sensorId)}", serialized).apply()
    }

    fun getCalibrations(sensorId: String): List<SibionicsCalibrationPoint> {
        if (sensorId.isBlank()) return emptyList()
        val raw = prefs.getString("cals_${key(sensorId)}", "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split(";").mapNotNull { entry ->
            val parts = entry.split(":")
            if (parts.size != 3) return@mapNotNull null
            val mgdl = parts[0].toIntOrNull() ?: return@mapNotNull null
            val ts = parts[1].toLongOrNull() ?: return@mapNotNull null
            val idx = parts[2].toIntOrNull() ?: 0
            SibionicsCalibrationPoint(mgdl, ts, idx)
        }
    }

    fun clearCalibrations(sensorId: String) {
        if (sensorId.isBlank()) return
        prefs.edit().remove("cals_${key(sensorId)}").apply()
    }

    fun resetSensorSession(sensorId: String) {
        if (sensorId.isBlank()) return
        val k = key(sensorId)
        prefs.edit()
            .remove("last_idx_$k")
            .remove("core_snap_$k")
            .remove("sess_key_$k")
            .remove("cals_$k")
            .apply()
    }

    private fun key(sensorId: String): String =
        SibionicsConstants.canonicalSensorId(sensorId)
}