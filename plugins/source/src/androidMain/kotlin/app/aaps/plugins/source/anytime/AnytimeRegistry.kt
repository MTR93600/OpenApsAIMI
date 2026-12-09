package app.aaps.plugins.source.anytime

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.util.Locale

class AnytimeRegistry(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("anytime_driver_prefs", Context.MODE_PRIVATE)

    fun sensors(): Set<String> {
        val raw = prefs.getString(AnytimeConstants.PREF_SENSORS_KEY, "").orEmpty()
        if (raw.isBlank()) return emptySet()
        return raw.split(",")
            .map { AnytimeConstants.canonicalSensorId(it) }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    fun registerSensor(sensorId: String): String {
        val canonical = AnytimeConstants.canonicalSensorId(sensorId)
        if (canonical.isEmpty()) return ""
        val current = sensors().toMutableSet()
        if (current.add(canonical)) {
            prefs.edit().putString(AnytimeConstants.PREF_SENSORS_KEY, current.joinToString(",")).apply()
        }
        return canonical
    }

    fun removeSensor(sensorId: String) {
        val canonical = AnytimeConstants.canonicalSensorId(sensorId)
        if (canonical.isEmpty()) return
        val current = sensors().toMutableSet()
        if (current.remove(canonical)) {
            prefs.edit().putString(AnytimeConstants.PREF_SENSORS_KEY, current.joinToString(",")).apply()
        }
    }

    fun setQrContent(sensorId: String, qr: String) {
        val id = registerSensor(sensorId)
        if (id.isEmpty()) return
        prefs.edit().putString(AnytimeConstants.PREF_QR_CONTENT_PREFIX + id, qr.trim()).apply()
    }

    fun getQrContent(sensorId: String): String =
        prefs.getString(AnytimeConstants.PREF_QR_CONTENT_PREFIX + AnytimeConstants.canonicalSensorId(sensorId), "")
            .orEmpty()

    fun setKr(sensorId: String, k: Float, r: Float) {
        val id = registerSensor(sensorId)
        if (id.isEmpty()) return
        prefs.edit()
            .putFloat(AnytimeConstants.PREF_K_PREFIX + id, k)
            .putFloat(AnytimeConstants.PREF_R_PREFIX + id, r)
            .apply()
    }

    fun getK(sensorId: String): Float =
        prefs.getFloat(AnytimeConstants.PREF_K_PREFIX + AnytimeConstants.canonicalSensorId(sensorId), -1f)

    fun getR(sensorId: String): Float =
        prefs.getFloat(AnytimeConstants.PREF_R_PREFIX + AnytimeConstants.canonicalSensorId(sensorId), -1f)

    fun setLifetimeDays(sensorId: String, days: Int) {
        val id = registerSensor(sensorId)
        if (id.isEmpty()) return
        prefs.edit().putInt(AnytimeConstants.PREF_LIFETIME_PREFIX + id, days).apply()
    }

    fun getLifetimeDays(sensorId: String): Int =
        prefs.getInt(
            AnytimeConstants.PREF_LIFETIME_PREFIX + AnytimeConstants.canonicalSensorId(sensorId),
            AnytimeConstants.DEFAULT_RATED_LIFETIME_DAYS,
        )

    fun setLastGlucoseId(sensorId: String, glucoseId: Int) {
        val id = registerSensor(sensorId)
        if (id.isEmpty()) return
        prefs.edit().putInt(AnytimeConstants.PREF_LAST_GLUCOSE_ID_PREFIX + id, glucoseId).apply()
    }

    fun getLastGlucoseId(sensorId: String): Int =
        prefs.getInt(AnytimeConstants.PREF_LAST_GLUCOSE_ID_PREFIX + AnytimeConstants.canonicalSensorId(sensorId), -1)

    fun setSensorStartAtMs(sensorId: String, timestampMs: Long) {
        val id = registerSensor(sensorId)
        if (id.isEmpty() || timestampMs <= 0L) return
        prefs.edit().putLong(AnytimeConstants.PREF_SENSOR_START_AT_PREFIX + id, timestampMs).apply()
    }

    fun getSensorStartAtMs(sensorId: String): Long =
        prefs.getLong(AnytimeConstants.PREF_SENSOR_START_AT_PREFIX + AnytimeConstants.canonicalSensorId(sensorId), 0L)

    fun setTimelineStartAtMs(sensorId: String, timestampMs: Long) {
        val id = registerSensor(sensorId)
        if (id.isEmpty() || timestampMs <= 0L) return
        prefs.edit().putLong(AnytimeConstants.PREF_TIMELINE_START_AT_PREFIX + id, timestampMs).apply()
    }

    fun getTimelineStartAtMs(sensorId: String): Long =
        prefs.getLong(AnytimeConstants.PREF_TIMELINE_START_AT_PREFIX + AnytimeConstants.canonicalSensorId(sensorId), 0L)

    fun setWarmupStartedAtMs(sensorId: String, timestampMs: Long) {
        val id = registerSensor(sensorId)
        if (id.isEmpty() || timestampMs <= 0L) return
        prefs.edit().putLong(AnytimeConstants.PREF_WARMUP_STARTED_AT_PREFIX + id, timestampMs).apply()
    }

    fun getWarmupStartedAtMs(sensorId: String): Long =
        prefs.getLong(AnytimeConstants.PREF_WARMUP_STARTED_AT_PREFIX + AnytimeConstants.canonicalSensorId(sensorId), 0L)

    fun setVoltage(sensorId: String, volts: Float) {
        val id = registerSensor(sensorId)
        if (id.isEmpty()) return
        prefs.edit().putFloat(AnytimeConstants.PREF_VOLTAGE_PREFIX + id, volts).apply()
    }

    fun getVoltage(sensorId: String): Float =
        prefs.getFloat(AnytimeConstants.PREF_VOLTAGE_PREFIX + AnytimeConstants.canonicalSensorId(sensorId), -1f)

    fun setDeviceName(sensorId: String, name: String) {
        val id = registerSensor(sensorId)
        if (id.isEmpty()) return
        prefs.edit().putString(AnytimeConstants.PREF_DEVICE_NAME_PREFIX + id, name.trim()).apply()
    }

    fun getDeviceName(sensorId: String): String =
        prefs.getString(AnytimeConstants.PREF_DEVICE_NAME_PREFIX + AnytimeConstants.canonicalSensorId(sensorId), "")
            .orEmpty()

    fun setTransmitterVersion(sensorId: String, version: String) {
        val id = registerSensor(sensorId)
        if (id.isEmpty()) return
        prefs.edit().putString(AnytimeConstants.PREF_TRANSMITTER_VERSION_PREFIX + id, version.trim()).apply()
    }

    fun getTransmitterVersion(sensorId: String): String =
        prefs.getString(AnytimeConstants.PREF_TRANSMITTER_VERSION_PREFIX + AnytimeConstants.canonicalSensorId(sensorId), "")
            .orEmpty()

    fun setBound(sensorId: String, bound: Boolean) {
        val id = registerSensor(sensorId)
        if (id.isEmpty()) return
        prefs.edit().putBoolean(AnytimeConstants.PREF_BOUND_PREFIX + id, bound).apply()
    }

    fun isBound(sensorId: String): Boolean =
        prefs.getBoolean(AnytimeConstants.PREF_BOUND_PREFIX + AnytimeConstants.canonicalSensorId(sensorId), false)

    fun setReferenceBg(sensorId: String, bgMgdl: Float, glucoseId: Int, timestampMs: Long = System.currentTimeMillis()) {
        val id = registerSensor(sensorId)
        if (id.isEmpty() || bgMgdl <= 0f) return
        val tenths = (bgMgdl * 10f).toInt()
        val existingHistory = getReferenceBgHistory(sensorId).toMutableList()
        existingHistory.add("$glucoseId:$tenths@$timestampMs")
        if (existingHistory.size > 50) {
            existingHistory.subList(0, existingHistory.size - 50).clear()
        }
        prefs.edit()
            .putInt(AnytimeConstants.PREF_REF_BG_MGDL_TIMES10_PREFIX + id, tenths)
            .putInt(AnytimeConstants.PREF_REF_BG_GLUCOSE_ID_PREFIX + id, glucoseId)
            .putString(AnytimeConstants.PREF_REF_BG_HISTORY_PREFIX + id, existingHistory.joinToString(";"))
            .apply()
    }

    fun getReferenceBgMgdl(sensorId: String): Float {
        val tenths = prefs.getInt(
            AnytimeConstants.PREF_REF_BG_MGDL_TIMES10_PREFIX + AnytimeConstants.canonicalSensorId(sensorId),
            -1,
        )
        return if (tenths > 0) tenths / 10f else -1f
    }

    fun getReferenceBgGlucoseId(sensorId: String): Int =
        prefs.getInt(AnytimeConstants.PREF_REF_BG_GLUCOSE_ID_PREFIX + AnytimeConstants.canonicalSensorId(sensorId), -1)

    fun setReferenceBgAppliedGlucoseId(sensorId: String, glucoseId: Int) {
        val id = registerSensor(sensorId)
        if (id.isEmpty()) return
        prefs.edit().putInt(AnytimeConstants.PREF_REF_BG_APPLIED_GLUCOSE_ID_PREFIX + id, glucoseId).apply()
    }

    fun getReferenceBgAppliedGlucoseId(sensorId: String): Int =
        prefs.getInt(
            AnytimeConstants.PREF_REF_BG_APPLIED_GLUCOSE_ID_PREFIX + AnytimeConstants.canonicalSensorId(sensorId),
            -1,
        )

    fun getReferenceBgHistory(sensorId: String): List<String> {
        val raw = prefs.getString(
            AnytimeConstants.PREF_REF_BG_HISTORY_PREFIX + AnytimeConstants.canonicalSensorId(sensorId),
            "",
        ).orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split(";").filter { it.isNotBlank() }
    }

    fun saveCalibratorState(sensorId: String, calibrator: AnytimeCalibrator) {
        val id = registerSensor(sensorId)
        if (id.isEmpty()) return
        val editor = prefs.edit()
        val tempSmooth = calibrator.exportTempSmoothPrev()
        val filtered = calibrator.exportFilteredPrev()
        if (tempSmooth != null) {
            editor.putFloat(AnytimeConstants.PREF_CALIBRATOR_TEMP_SMOOTH_PREV_PREFIX + id, tempSmooth)
        } else {
            editor.remove(AnytimeConstants.PREF_CALIBRATOR_TEMP_SMOOTH_PREV_PREFIX + id)
        }
        if (filtered != null) {
            editor.putFloat(AnytimeConstants.PREF_CALIBRATOR_FILTERED_PREV_PREFIX + id, filtered)
        } else {
            editor.remove(AnytimeConstants.PREF_CALIBRATOR_FILTERED_PREV_PREFIX + id)
        }
        editor.putInt(AnytimeConstants.PREF_CALIBRATOR_LAST_ID_PREFIX + id, calibrator.exportLastGlucoseId())
        editor.apply()
    }

    fun restoreCalibratorState(sensorId: String, calibrator: AnytimeCalibrator) {
        val id = AnytimeConstants.canonicalSensorId(sensorId)
        if (id.isEmpty()) return
        val tempKey = AnytimeConstants.PREF_CALIBRATOR_TEMP_SMOOTH_PREV_PREFIX + id
        val filterKey = AnytimeConstants.PREF_CALIBRATOR_FILTERED_PREV_PREFIX + id
        val tempSmooth = if (prefs.contains(tempKey)) prefs.getFloat(tempKey, 0f) else null
        val filtered = if (prefs.contains(filterKey)) prefs.getFloat(filterKey, 0f) else null
        val lastId = prefs.getInt(AnytimeConstants.PREF_CALIBRATOR_LAST_ID_PREFIX + id, -1)
        val refBg = getReferenceBgMgdl(id).takeIf { it > 0f }?.div(18.0f)
        val refId = getReferenceBgGlucoseId(id).takeIf { it >= 0 }
        val appliedId = getReferenceBgAppliedGlucoseId(id).takeIf { it >= 0 }
        calibrator.restoreState(tempSmooth, filtered, lastId, refBg, refId, appliedId)
    }

    fun setCt3NativeStateHex(sensorId: String, hex: String) {
        val id = registerSensor(sensorId)
        if (id.isEmpty()) return
        prefs.edit().putString(AnytimeConstants.PREF_CT3_NATIVE_STATE_PREFIX + id, hex.trim()).apply()
    }

    fun getCt3NativeStateHex(sensorId: String): String =
        prefs.getString(AnytimeConstants.PREF_CT3_NATIVE_STATE_PREFIX + AnytimeConstants.canonicalSensorId(sensorId), "")
            .orEmpty()

    fun setCt5CipherKey(sensorId: String, cipherKey: Int) {
        val id = registerSensor(sensorId)
        if (id.isEmpty() || cipherKey !in 0..255) return
        prefs.edit().putInt(AnytimeConstants.PREF_CT5_CIPHER_KEY_PREFIX + id, cipherKey).apply()
    }

    fun getCt5CipherKey(sensorId: String): Int =
        prefs.getInt(AnytimeConstants.PREF_CT5_CIPHER_KEY_PREFIX + AnytimeConstants.canonicalSensorId(sensorId), -1)

    fun setCt5RandomB(sensorId: String, randomB: IntArray) {
        val id = registerSensor(sensorId)
        if (id.isEmpty() || randomB.size != 4) return
        val hex = randomB.joinToString("") { String.format(Locale.US, "%02X", it and 0xFF) }
        prefs.edit().putString(AnytimeConstants.PREF_CT5_RANDOM_B_PREFIX + id, hex).apply()
    }

    fun getCt5RandomB(sensorId: String): IntArray? {
        val hex = prefs.getString(
            AnytimeConstants.PREF_CT5_RANDOM_B_PREFIX + AnytimeConstants.canonicalSensorId(sensorId),
            "",
        ).orEmpty()
        if (hex.length != 8) return null
        return IntArray(4) { idx -> hex.substring(idx * 2, idx * 2 + 2).toIntOrNull(16) ?: return null }
    }

    fun setCt5TempId(sensorId: String, tempId: String) {
        val id = registerSensor(sensorId)
        if (id.isEmpty()) return
        prefs.edit().putString(AnytimeConstants.PREF_CT5_TEMP_ID_PREFIX + id, tempId.trim()).apply()
    }

    fun getCt5TempId(sensorId: String): String =
        prefs.getString(AnytimeConstants.PREF_CT5_TEMP_ID_PREFIX + AnytimeConstants.canonicalSensorId(sensorId), "")
            .orEmpty()

    fun saveCt5RecoveryCredentials(
        sensorId: String,
        cipherKey: Int,
        randomB: IntArray?,
        tempId: String,
    ) {
        val id = registerSensor(sensorId)
        if (id.isEmpty() || cipherKey !in 0..255) return
        val editor = prefs.edit()
            .putInt(AnytimeConstants.PREF_CT5_RECOVERY_CIPHER_KEY_PREFIX + id, cipherKey)
            .putString(AnytimeConstants.PREF_CT5_RECOVERY_TEMP_ID_PREFIX + id, tempId.trim())
        if (randomB != null && randomB.size == 4) {
            val hex = randomB.joinToString("") { String.format(Locale.US, "%02X", it and 0xFF) }
            editor.putString(AnytimeConstants.PREF_CT5_RECOVERY_RANDOM_B_PREFIX + id, hex)
        }
        editor.apply()
    }

    fun getCt5RecoveryCipherKey(sensorId: String): Int =
        prefs.getInt(
            AnytimeConstants.PREF_CT5_RECOVERY_CIPHER_KEY_PREFIX + AnytimeConstants.canonicalSensorId(sensorId),
            -1,
        )

    fun getCt5RecoveryRandomB(sensorId: String): IntArray? {
        val hex = prefs.getString(
            AnytimeConstants.PREF_CT5_RECOVERY_RANDOM_B_PREFIX + AnytimeConstants.canonicalSensorId(sensorId),
            "",
        ).orEmpty()
        if (hex.length != 8) return null
        return IntArray(4) { idx -> hex.substring(idx * 2, idx * 2 + 2).toIntOrNull(16) ?: return null }
    }

    fun getCt5RecoveryTempId(sensorId: String): String =
        prefs.getString(
            AnytimeConstants.PREF_CT5_RECOVERY_TEMP_ID_PREFIX + AnytimeConstants.canonicalSensorId(sensorId),
            "",
        ).orEmpty()

    fun exportCt5CredentialsToFile(sensorId: String, file: File, nowMs: Long = System.currentTimeMillis()): Boolean {
        val canonical = AnytimeConstants.canonicalSensorId(sensorId)
        if (canonical.isEmpty()) return false
        val cipherKey = getCt5CipherKey(canonical).takeIf { it in 0..255 }
            ?: getCt5RecoveryCipherKey(canonical).takeIf { it in 0..255 }
            ?: return false
        val randomB = getCt5RandomB(canonical) ?: getCt5RecoveryRandomB(canonical) ?: IntArray(4)
        val tempId = getCt5TempId(canonical).ifBlank { getCt5RecoveryTempId(canonical) }
        if (tempId.length != 4) return false
        val backup = AnytimeCt5CredentialBackup(
            sensorId = canonical,
            cipherKey = cipherKey,
            randomB = randomB,
            tempId = tempId,
            deviceName = getDeviceName(canonical),
            savedAtMs = nowMs,
        )
        return AnytimeCt5CredentialFile.writeToFile(file, backup)
    }

    fun importCt5CredentialsFromFile(file: File, targetSensorId: String? = null): AnytimeCt5CredentialBackup? {
        val backup = AnytimeCt5CredentialFile.readFromFile(file) ?: return null
        val id = AnytimeConstants.canonicalSensorId(targetSensorId ?: backup.sensorId)
        if (id.isEmpty()) return null
        setCt5CipherKey(id, backup.cipherKey)
        if (backup.randomB.size == 4) setCt5RandomB(id, backup.randomB)
        setCt5TempId(id, backup.tempId)
        saveCt5RecoveryCredentials(id, backup.cipherKey, backup.randomB, backup.tempId)
        if (backup.deviceName.isNotBlank()) setDeviceName(id, backup.deviceName)
        return backup.copy(sensorId = id)
    }

    fun setCt5HighestImportedId(sensorId: String, glucoseId: Int) {
        val id = registerSensor(sensorId)
        if (id.isEmpty() || glucoseId < 0) return
        val current = getCt5HighestImportedId(id)
        if (glucoseId > current) {
            prefs.edit().putInt(AnytimeConstants.PREF_CT5_HIGHEST_IMPORTED_ID_PREFIX + id, glucoseId).apply()
        }
    }

    fun getCt5HighestImportedId(sensorId: String): Int =
        prefs.getInt(
            AnytimeConstants.PREF_CT5_HIGHEST_IMPORTED_ID_PREFIX + AnytimeConstants.canonicalSensorId(sensorId),
            -1,
        )

    fun setCt5PendingGap(sensorId: String, fromId: Int, stopBeforeId: Int) {
        val id = registerSensor(sensorId)
        if (id.isEmpty()) return
        prefs.edit()
            .putInt(AnytimeConstants.PREF_CT5_GAP_FROM_PREFIX + id, fromId)
            .putInt(AnytimeConstants.PREF_CT5_GAP_STOP_BEFORE_PREFIX + id, stopBeforeId)
            .apply()
    }

    fun getCt5PendingGapFrom(sensorId: String): Int =
        prefs.getInt(AnytimeConstants.PREF_CT5_GAP_FROM_PREFIX + AnytimeConstants.canonicalSensorId(sensorId), -1)

    fun getCt5PendingGapStopBefore(sensorId: String): Int =
        prefs.getInt(AnytimeConstants.PREF_CT5_GAP_STOP_BEFORE_PREFIX + AnytimeConstants.canonicalSensorId(sensorId), -1)

    fun clearCt5PendingGap(sensorId: String) {
        val id = AnytimeConstants.canonicalSensorId(sensorId)
        if (id.isEmpty()) return
        prefs.edit()
            .remove(AnytimeConstants.PREF_CT5_GAP_FROM_PREFIX + id)
            .remove(AnytimeConstants.PREF_CT5_GAP_STOP_BEFORE_PREFIX + id)
            .apply()
    }

    fun getCt5SkippedHistoryIds(sensorId: String): Set<Int> =
        readIntSet(AnytimeConstants.PREF_CT5_SKIPPED_HISTORY_IDS_PREFIX + AnytimeConstants.canonicalSensorId(sensorId))

    fun addCt5SkippedHistoryIds(sensorId: String, ids: Collection<Int>) {
        val id = registerSensor(sensorId)
        if (id.isEmpty() || ids.isEmpty()) return
        val updated = getCt5SkippedHistoryIds(id).toMutableSet().apply { addAll(ids) }
        writeIntSet(AnytimeConstants.PREF_CT5_SKIPPED_HISTORY_IDS_PREFIX + id, updated)
    }

    fun getCt5ResolvedHistoryIds(sensorId: String): Set<Int> =
        readIntSet(AnytimeConstants.PREF_CT5_RESOLVED_HISTORY_IDS_PREFIX + AnytimeConstants.canonicalSensorId(sensorId))

    fun addCt5ResolvedHistoryIds(sensorId: String, ids: Collection<Int>) {
        val id = registerSensor(sensorId)
        if (id.isEmpty() || ids.isEmpty()) return
        val updated = getCt5ResolvedHistoryIds(id).toMutableSet().apply { addAll(ids) }
        writeIntSet(AnytimeConstants.PREF_CT5_RESOLVED_HISTORY_IDS_PREFIX + id, updated)
    }

    fun setCt5GapFailure(sensorId: String, fromId: Int, stopBeforeId: Int, count: Int) {
        val id = registerSensor(sensorId)
        if (id.isEmpty()) return
        prefs.edit()
            .putInt(AnytimeConstants.PREF_CT5_GAP_FAILURE_FROM_PREFIX + id, fromId)
            .putInt(AnytimeConstants.PREF_CT5_GAP_FAILURE_STOP_PREFIX + id, stopBeforeId)
            .putInt(AnytimeConstants.PREF_CT5_GAP_FAILURE_COUNT_PREFIX + id, count)
            .apply()
    }

    fun getCt5GapFailureFrom(sensorId: String): Int =
        prefs.getInt(AnytimeConstants.PREF_CT5_GAP_FAILURE_FROM_PREFIX + AnytimeConstants.canonicalSensorId(sensorId), -1)

    fun getCt5GapFailureStop(sensorId: String): Int =
        prefs.getInt(AnytimeConstants.PREF_CT5_GAP_FAILURE_STOP_PREFIX + AnytimeConstants.canonicalSensorId(sensorId), -1)

    fun getCt5GapFailureCount(sensorId: String): Int =
        prefs.getInt(AnytimeConstants.PREF_CT5_GAP_FAILURE_COUNT_PREFIX + AnytimeConstants.canonicalSensorId(sensorId), 0)

    fun clearCt5GapFailure(sensorId: String) {
        val id = AnytimeConstants.canonicalSensorId(sensorId)
        if (id.isEmpty()) return
        prefs.edit()
            .remove(AnytimeConstants.PREF_CT5_GAP_FAILURE_FROM_PREFIX + id)
            .remove(AnytimeConstants.PREF_CT5_GAP_FAILURE_STOP_PREFIX + id)
            .remove(AnytimeConstants.PREF_CT5_GAP_FAILURE_COUNT_PREFIX + id)
            .apply()
    }

    fun setCt5RawScale(sensorId: String, scale: Float, sampleCount: Int) {
        val id = registerSensor(sensorId)
        if (id.isEmpty()) return
        prefs.edit()
            .putFloat(AnytimeConstants.PREF_CT5_RAW_SCALE_PREFIX + id, scale)
            .putInt(AnytimeConstants.PREF_CT5_RAW_SCALE_SAMPLES_PREFIX + id, sampleCount)
            .apply()
    }

    fun getCt5RawScale(sensorId: String): Float =
        prefs.getFloat(AnytimeConstants.PREF_CT5_RAW_SCALE_PREFIX + AnytimeConstants.canonicalSensorId(sensorId), -1f)

    fun getCt5RawScaleSamples(sensorId: String): Int =
        prefs.getInt(
            AnytimeConstants.PREF_CT5_RAW_SCALE_SAMPLES_PREFIX + AnytimeConstants.canonicalSensorId(sensorId),
            0,
        )

    fun appendRawHistory(sensorId: String, glucoseId: Int, iwNa: Float, ibNa: Float) {
        val id = registerSensor(sensorId)
        if (id.isEmpty()) return
        val key = AnytimeConstants.PREF_RAW_HISTORY_PREFIX + id
        val list = prefs.getString(key, "").orEmpty()
            .split(";")
            .filter { it.isNotBlank() }
            .toMutableList()
        list.add(String.format(Locale.US, "%d:%.2f:%.2f", glucoseId, iwNa, ibNa))
        if (list.size > 200) {
            list.subList(0, list.size - 200).clear()
        }
        prefs.edit().putString(key, list.joinToString(";")).apply()
    }

    fun appendTemperatureHistory(sensorId: String, glucoseId: Int, temperatureC: Float) {
        val id = registerSensor(sensorId)
        if (id.isEmpty()) return
        val key = AnytimeConstants.PREF_TEMPERATURE_HISTORY_PREFIX + id
        val list = prefs.getString(key, "").orEmpty()
            .split(";")
            .filter { it.isNotBlank() }
            .toMutableList()
        list.add(String.format(Locale.US, "%d:%.2f", glucoseId, temperatureC))
        if (list.size > 200) {
            list.subList(0, list.size - 200).clear()
        }
        prefs.edit().putString(key, list.joinToString(";")).apply()
    }

    private fun readIntSet(key: String): Set<Int> {
        val raw = prefs.getString(key, "").orEmpty()
        if (raw.isBlank()) return emptySet()
        return raw.split(",").mapNotNull { it.trim().toIntOrNull() }.toSet()
    }

    private fun writeIntSet(key: String, values: Set<Int>) {
        prefs.edit().putString(key, values.sorted().joinToString(",")).apply()
    }
}