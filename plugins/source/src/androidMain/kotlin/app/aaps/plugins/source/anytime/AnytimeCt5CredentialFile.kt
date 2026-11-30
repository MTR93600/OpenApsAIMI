package app.aaps.plugins.source.anytime

import org.json.JSONObject
import java.io.File
import java.util.Locale

data class AnytimeCt5CredentialBackup(
    val sensorId: String,
    val cipherKey: Int,
    val randomB: IntArray,
    val tempId: String,
    val deviceName: String = "",
    val savedAtMs: Long = 0L,
) {
    fun randomBHex(): String =
        randomB.joinToString("") { String.format(Locale.US, "%02X", it and 0xFF) }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AnytimeCt5CredentialBackup) return false
        return sensorId == other.sensorId &&
            cipherKey == other.cipherKey &&
            randomB.contentEquals(other.randomB) &&
            tempId == other.tempId &&
            deviceName == other.deviceName &&
            savedAtMs == other.savedAtMs
    }

    override fun hashCode(): Int {
        var result = sensorId.hashCode()
        result = 31 * result + cipherKey
        result = 31 * result + randomB.contentHashCode()
        result = 31 * result + tempId.hashCode()
        result = 31 * result + deviceName.hashCode()
        result = 31 * result + savedAtMs.hashCode()
        return result
    }
}

object AnytimeCt5CredentialFile {

    fun toJson(backup: AnytimeCt5CredentialBackup): String {
        val obj = JSONObject()
        obj.put("sensorId", backup.sensorId)
        obj.put("cipherKey", backup.cipherKey)
        obj.put("randomBHex", backup.randomBHex())
        obj.put("tempId", backup.tempId)
        obj.put("deviceName", backup.deviceName)
        obj.put("savedAtMs", backup.savedAtMs)
        return obj.toString(2)
    }

    fun fromJson(json: String): AnytimeCt5CredentialBackup? {
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val sensorId = AnytimeConstants.canonicalSensorId(obj.optString("sensorId", ""))
        val cipherKey = obj.optInt("cipherKey", -1)
        val randomBHex = obj.optString("randomBHex", "").trim()
        val tempId = obj.optString("tempId", "").trim()
        if (sensorId.isEmpty() || cipherKey !in 0..255 || randomBHex.length != 8 || tempId.length != 4) {
            return null
        }
        val randomB = IntArray(4) { idx ->
            randomBHex.substring(idx * 2, idx * 2 + 2).toIntOrNull(16) ?: return null
        }
        return AnytimeCt5CredentialBackup(
            sensorId = sensorId,
            cipherKey = cipherKey,
            randomB = randomB,
            tempId = tempId,
            deviceName = obj.optString("deviceName", ""),
            savedAtMs = obj.optLong("savedAtMs", 0L),
        )
    }

    fun writeToFile(file: File, backup: AnytimeCt5CredentialBackup): Boolean = runCatching {
        file.parentFile?.mkdirs()
        file.writeText(toJson(backup), Charsets.UTF_8)
        true
    }.getOrDefault(false)

    fun readFromFile(file: File): AnytimeCt5CredentialBackup? {
        if (!file.exists() || !file.isFile) return null
        val content = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        return fromJson(content)
    }
}