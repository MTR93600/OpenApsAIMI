package app.aaps.plugins.dexcomg6.store

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock

import app.aaps.plugins.dexcomg6.G6Command
import app.aaps.plugins.dexcomg6.G6CommandKind
import app.aaps.plugins.dexcomg6.G6SensorCode
import kotlin.random.Random

/**
 * Transmitter id, peripheral id, what earlier links learned, and commands waiting for the next
 * connection.
 *
 * The auth token is not stored: a new random token is used for every authentication, as in
 * CGMBLEKit and G6SensorKit ([newG6AuthToken]). A fixed token would let a recorded reply be
 * played back. The peripheral id is a MAC address on Android and a CoreBluetooth id on iOS.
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

    /**
     * True once a version answer said this transmitter runs Anubis firmware. Kept across links,
     * so the next authentication can use the Anubis slot and the warm-up uses the Anubis length.
     */
    var knownAnubis: Boolean
        get() = prefs.getBoolean(KEY_ANUBIS, false)
        set(value) {
            prefs.edit { putBoolean(KEY_ANUBIS, value) }
        }

    /**
     * Phone time (ms) of transmitter time 0, learned from the last transmitter time message.
     * The listen-only mode dates a glucose with it when the other app did not ask for the time
     * on that link. Null before the first time message.
     */
    var dexEpochMs: Long?
        get() = if (prefs.contains(KEY_DEX_EPOCH)) prefs.getLong(KEY_DEX_EPOCH, 0L) else null
        set(value) {
            prefs.edit {
                if (value == null) remove(KEY_DEX_EPOCH) else putLong(KEY_DEX_EPOCH, value)
            }
        }

    /**
     * Forgets the radio identity but keeps the transmitter id.
     * Used when the id changes, and when a challenge is rejected and the bond is dropped.
     */
    fun clearRadio() {
        prefs.edit {
            // The token is no longer stored; an old build may have left one.
            remove(KEY_TOKEN_HEX)
            remove(KEY_PERIPHERAL_ID)
            putBoolean(KEY_BONDED, false)
            remove(KEY_LAST_DEX)
            remove(KEY_COMMANDS)
            remove(KEY_ANUBIS)
            remove(KEY_DEX_EPOCH)
        }
    }

    /**
     * Guards the pending list.
     *
     * [enqueue] and [removeKind] both read the whole list, change it and write it all back, and
     * they run on different threads: a press reaches [enqueue] on the caller's thread, while the
     * driver worker removes a command once its bytes have gone out. Interleaved without this lock
     * they lose one command or bring a delivered one back, and a resurrected start or stop is sent
     * to the transmitter a second time.
     */
    private val commandsLock = AapsLock()

    fun enqueue(command: G6Command, queuedAtMs: Long, notifyIfUndelivered: Boolean = false) {
        commandsLock.withLock {
            val pending = pending().filterNot { it.command.sameKind(command) } +
                Pending(command, queuedAtMs, notifyIfUndelivered)
            writePending(pending)
        }
    }

    fun pending(): List<Pending> {
        val raw = prefs.getString(KEY_COMMANDS).orEmpty()
        if (raw.isEmpty()) return emptyList()
        return raw.split('\n').mapNotNull { decodePending(it) }
    }

    fun removeKind(kind: String) {
        commandsLock.withLock {
            writePending(pending().filterNot { it.command.storeKind() == kind })
        }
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
        private const val KEY_ANUBIS = "known_anubis"
        private const val KEY_DEX_EPOCH = "dex_epoch_ms"
    }
}

/** A new random 8-byte auth token. One per authentication. */
fun newG6AuthToken(): ByteArray = Random.nextBytes(8)

/**
 * The word this command is written as in the store.
 *
 * Derived from [G6Command.kind] so the two lists cannot drift apart. The words themselves must not
 * change: `decodePending` reads back lines written by older versions.
 */
internal fun G6Command.storeKind(): String = kind().storeWord()

/**
 * The word a kind is written as in the store.
 *
 * The words themselves must not change: `decodePending` reads back lines written by older
 * versions. `G6CgmDriver` removes a command by this word once its bytes have gone out, or once it
 * has been thrown away.
 */
internal fun G6CommandKind.storeWord(): String = when (this) {
    G6CommandKind.START     -> "start"
    G6CommandKind.STOP      -> "stop"
    G6CommandKind.CALIBRATE -> "calibrate"
    G6CommandKind.RESET     -> "reset"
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
