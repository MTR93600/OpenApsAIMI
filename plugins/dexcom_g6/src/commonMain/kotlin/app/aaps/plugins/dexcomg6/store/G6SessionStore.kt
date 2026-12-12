package app.aaps.plugins.dexcomg6.store

import app.aaps.plugins.dexcomg6.G6Command
import app.aaps.plugins.dexcomg6.G6SensorCode
import kotlin.random.Random

/**
 * Transmitter id, auth token, peripheral id, and commands waiting for the next connection.
 *
 * The token is 8 random bytes chosen by the phone and kept until the transmitter id changes.
 * The peripheral id is a MAC address on Android and a CoreBluetooth id on iOS.
 */
class G6SessionStore(private val prefs: G6Prefs) {

    var transmitterId: String
        get() = prefs.getString(KEY_TRANSMITTER_ID).orEmpty()
        set(value) {
            prefs.edit { putString(KEY_TRANSMITTER_ID, value.trim()) }
        }

    var peripheralId: String?
        get() = prefs.getString(KEY_PERIPHERAL_ID)
        set(value) {
            prefs.edit { putString(KEY_PERIPHERAL_ID, value) }
        }

    var bonded: Boolean
        get() = prefs.getBoolean(KEY_BONDED, false)
        set(value) {
            prefs.edit { putBoolean(KEY_BONDED, value) }
        }

    var lastDexSeconds: Long?
        get() = if (prefs.contains(KEY_LAST_DEX)) prefs.getLong(KEY_LAST_DEX, 0L) else null
        set(value) {
            prefs.edit {
                if (value == null) remove(KEY_LAST_DEX) else putLong(KEY_LAST_DEX, value)
            }
        }

    /** The stored token, or a new 8-byte token saved for the next sessions. */
    fun token(): ByteArray {
        val existing = prefs.getString(KEY_TOKEN_HEX)?.fromG6StoreHex()
        if (existing != null && existing.size == 8) return existing
        val fresh = Random.nextBytes(8)
        prefs.edit { putString(KEY_TOKEN_HEX, fresh.toG6StoreHex()) }
        return fresh
    }

    fun setToken(token: ByteArray) {
        prefs.edit { putString(KEY_TOKEN_HEX, token.toG6StoreHex()) }
    }

    fun clearToken() {
        prefs.edit { remove(KEY_TOKEN_HEX) }
    }

    /**
     * Forgets the radio identity but keeps the transmitter id.
     * Used when the id changes, and when a challenge is rejected and the bond is dropped.
     */
    fun clearRadio() {
        prefs.edit {
            remove(KEY_TOKEN_HEX)
            remove(KEY_PERIPHERAL_ID)
            putBoolean(KEY_BONDED, false)
            remove(KEY_LAST_DEX)
            remove(KEY_COMMANDS)
        }
    }

    fun enqueue(command: G6Command, queuedAtMs: Long, notifyIfUndelivered: Boolean = false) {
        val pending = pending().filterNot { it.command.sameKind(command) } +
            Pending(command, queuedAtMs, notifyIfUndelivered)
        writePending(pending)
    }

    fun pending(): List<Pending> {
        val raw = prefs.getString(KEY_COMMANDS).orEmpty()
        if (raw.isEmpty()) return emptyList()
        return raw.split('\n').mapNotNull { decodePending(it) }
    }

    fun removeKind(kind: String) {
        writePending(pending().filterNot { it.command.storeKind() == kind })
    }

    private fun writePending(pending: List<Pending>) {
        val text = pending.joinToString("\n") { encodePending(it) }
        prefs.edit {
            if (text.isEmpty()) remove(KEY_COMMANDS) else putString(KEY_COMMANDS, text)
        }
    }

    data class Pending(
        val command: G6Command,
        val queuedAtMs: Long,
        val notifyIfUndelivered: Boolean,
    )

    companion object {
        const val FILE_NAME: String = "dexcom_g6_session"

        private const val KEY_TRANSMITTER_ID = "transmitter_id"
        private const val KEY_TOKEN_HEX = "token_hex"
        private const val KEY_PERIPHERAL_ID = "peripheral_id"
        private const val KEY_BONDED = "bonded"
        private const val KEY_LAST_DEX = "last_dex_seconds"
        private const val KEY_COMMANDS = "pending_commands"
    }
}

internal fun G6Command.storeKind(): String = when (this) {
    is G6Command.StartSensor -> "start"
    is G6Command.StopSensor -> "stop"
    is G6Command.Calibrate -> "calibrate"
    G6Command.Reset -> "reset"
}

private fun encodePending(pending: G6SessionStore.Pending): String {
    val notify = if (pending.notifyIfUndelivered) "1" else "0"
    val body = when (val command = pending.command) {
        is G6Command.StartSensor ->
            "start|${command.startDexSeconds}|${command.unixSeconds}|${command.sensorCode.code}"
        is G6Command.StopSensor -> "stop|${command.stopDexSeconds}"
        is G6Command.Calibrate ->
            "calibrate|${command.glucoseMgDl}|${command.atDexSeconds}|${command.measuredAtMs}"
        G6Command.Reset -> "reset"
    }
    return "$body|${pending.queuedAtMs}|$notify"
}

private fun decodePending(line: String): G6SessionStore.Pending? {
    val parts = line.split('|')
    if (parts.size < 3) return null
    val notify = parts.last() == "1"
    val queuedAt = parts[parts.size - 2].toLongOrNull() ?: return null
    val command = when (parts[0]) {
        "start" -> {
            if (parts.size < 6) return null
            val code = G6SensorCode.parse(parts[3]) ?: return null
            G6Command.StartSensor(
                startDexSeconds = parts[1].toLongOrNull() ?: return null,
                unixSeconds = parts[2].toLongOrNull() ?: return null,
                sensorCode = code,
            )
        }
        "stop" -> {
            if (parts.size < 4) return null
            G6Command.StopSensor(parts[1].toLongOrNull() ?: return null)
        }
        "calibrate" -> {
            if (parts.size < 6) return null
            G6Command.Calibrate(
                glucoseMgDl = parts[1].toIntOrNull() ?: return null,
                atDexSeconds = parts[2].toLongOrNull() ?: return null,
                measuredAtMs = parts[3].toLongOrNull() ?: return null,
            )
        }
        "reset" -> G6Command.Reset
        else -> return null
    }
    return G6SessionStore.Pending(command, queuedAt, notify)
}

internal fun ByteArray.toG6StoreHex(): String = buildString {
    for (byte in this@toG6StoreHex) {
        val value = byte.toInt() and 0xff
        append(hexDigit(value shr 4))
        append(hexDigit(value and 0xf))
    }
}

internal fun String.fromG6StoreHex(): ByteArray? {
    if (length % 2 != 0 || isEmpty()) return null
    return try {
        ByteArray(length / 2) { index ->
            substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    } catch (_: NumberFormatException) {
        null
    }
}

private fun hexDigit(value: Int): Char = if (value < 10) '0' + value else 'a' + (value - 10)
