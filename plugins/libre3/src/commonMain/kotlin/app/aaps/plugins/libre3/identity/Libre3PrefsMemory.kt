package app.aaps.plugins.libre3.identity

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** One lock per slot name, shared by every reader of that slot. */
internal object Libre3PrefsGates {
    private val gates = HashMap<String, AapsLock>()
    private val mapLock = AapsLock()

    fun of(name: String): AapsLock = mapLock.withLock { gates.getOrPut(name) { AapsLock() } }
}

/**
 * The durable slot. [load] distinguishes "nothing stored" from "the store did not answer", because
 * a write built on a failed read would replace a pairing this object never saw.
 */
internal interface Libre3PrefsVault {
    fun load(): Result<String?>

    /** True only when [text] is now what a later [load] returns. */
    fun store(text: String): Boolean

    /** True when the slot is empty afterwards, including when it was already empty. */
    fun delete(): Boolean
}

/**
 * One slot over a [Libre3PrefsVault]. Each call reloads the record. [gate] is shared by every
 * object on the same slot. [editAndWait] returns true only after the vault accepts the write.
 *
 * [discardLegacy] drops a store this class does not read. A vault that does not answer (including
 * before the first unlock after boot) is tried again next call: getters return defaults and a
 * write returns false. An unreadable record refuses a partial write. An explicit clear deletes it.
 */
internal class Libre3PrefsMemory(
    private val vault: Libre3PrefsVault,
    private val gate: AapsLock = AapsLock(),
    discardLegacy: () -> Unit = {},
) : Libre3SensorPrefs {

    /** Set once the bytes in the vault are not a record this class wrote. */
    private var corrupt = false

    init {
        discardLegacy()
    }

    override fun getString(key: String): String? = gate.withLock {
        (readable()[key] as? Libre3PrefValue.Text)?.text
    }

    override fun getInt(key: String, defaultValue: Int): Int = gate.withLock {
        (readable()[key] as? Libre3PrefValue.Int32)?.number ?: defaultValue
    }

    override fun getLong(key: String, defaultValue: Long): Long = gate.withLock {
        (readable()[key] as? Libre3PrefValue.Int64)?.number ?: defaultValue
    }

    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = gate.withLock {
        (readable()[key] as? Libre3PrefValue.Bool)?.flag ?: defaultValue
    }

    /** String values only. Empty when the record cannot be read. */
    fun stringEntries(): Map<String, String> = gate.withLock {
        buildMap {
            for ((key, value) in readable()) {
                if (value is Libre3PrefValue.Text) put(key, value.text)
            }
        }
    }

    override fun editAndWait(block: Libre3SensorPrefs.Editor.() -> Unit): Boolean = gate.withLock {
        val batch = PrefsBatch()
        batch.block()
        val current = snapshot()
        if (current == null) {
            // A clear with nothing after it is the one write allowed onto an unreadable record.
            if (!batch.cleared || !corrupt) return false
            if (applyBatch(emptyMap(), batch).isNotEmpty()) return false
            if (!vault.delete()) return false
            corrupt = false
            return true
        }
        val base = if (batch.cleared) emptyMap() else current
        persist(applyBatch(base, batch))
    }

    override fun edit(block: Libre3SensorPrefs.Editor.() -> Unit) {
        gate.withLock {
            val current = snapshot() ?: return
            val batch = PrefsBatch()
            batch.block()
            val base = if (batch.cleared) emptyMap() else current
            persist(applyBatch(base, batch))
        }
    }

    private fun readable(): Map<String, Libre3PrefValue> = snapshot() ?: emptyMap()

    /**
     * The stored record, or null when it must not be written over.
     * A vault that does not answer is tried again. An unreadable record is not, until [clear].
     */
    private fun snapshot(): Map<String, Libre3PrefValue>? {
        if (corrupt) return null
        val loaded = vault.load()
        if (loaded.isFailure) return null
        val text = loaded.getOrNull() ?: return emptyMap()
        return decodePrefs(text) ?: run {
            corrupt = true
            null
        }
    }

    private fun persist(next: Map<String, Libre3PrefValue>): Boolean =
        if (next.isEmpty()) vault.delete() else vault.store(encodePrefs(next))
}

private sealed interface Libre3PrefValue {
    data class Text(val text: String) : Libre3PrefValue
    data class Int32(val number: Int) : Libre3PrefValue
    data class Int64(val number: Long) : Libre3PrefValue
    data class Bool(val flag: Boolean) : Libre3PrefValue
}

private class PrefsBatch : Libre3SensorPrefs.Editor {
    var cleared = false
    val changes = mutableListOf<Pair<String, Libre3PrefValue?>>()

    override fun putString(key: String, value: String?) {
        changes += key to value?.let { Libre3PrefValue.Text(it) }
    }

    override fun putInt(key: String, value: Int) {
        changes += key to Libre3PrefValue.Int32(value)
    }

    override fun putLong(key: String, value: Long) {
        changes += key to Libre3PrefValue.Int64(value)
    }

    override fun putBoolean(key: String, value: Boolean) {
        changes += key to Libre3PrefValue.Bool(value)
    }

    override fun remove(key: String) {
        changes += key to null
    }

    override fun clear() {
        cleared = true
        changes.clear()
    }
}

private fun applyBatch(
    base: Map<String, Libre3PrefValue>,
    batch: PrefsBatch,
): Map<String, Libre3PrefValue> {
    val next = if (batch.cleared) mutableMapOf() else base.toMutableMap()
    for ((key, value) in batch.changes) {
        if (value == null) next.remove(key) else next[key] = value
    }
    return next
}

@OptIn(ExperimentalEncodingApi::class)
private fun encodePrefs(values: Map<String, Libre3PrefValue>): String = buildString {
    append(RECORD_VERSION)
    for (key in values.keys.sorted()) {
        append('\n')
        val keyLen = key.encodeToByteArray().size
        when (val value = values.getValue(key)) {
            is Libre3PrefValue.Text ->
                append("S $keyLen $key ${Base64.encode(value.text.encodeToByteArray())}")
            is Libre3PrefValue.Int32 -> append("I $keyLen $key ${value.number}")
            is Libre3PrefValue.Int64 -> append("G $keyLen $key ${value.number}")
            is Libre3PrefValue.Bool -> append("B $keyLen $key ${if (value.flag) 1 else 0}")
        }
    }
}

@OptIn(ExperimentalEncodingApi::class)
private fun decodePrefs(text: String): Map<String, Libre3PrefValue>? {
    val lines = text.split('\n')
    if (lines.firstOrNull() != RECORD_VERSION) return null
    val out = LinkedHashMap<String, Libre3PrefValue>()
    for (line in lines.drop(1)) {
        if (line.isEmpty()) continue
        val parsed = parseLine(line) ?: return null
        out[parsed.first] = parsed.second
    }
    return out
}

@OptIn(ExperimentalEncodingApi::class)
private fun parseLine(line: String): Pair<String, Libre3PrefValue>? {
    val parts = line.split(' ', limit = 4)
    if (parts.size != 4) return null
    val keyLen = parts[1].toIntOrNull() ?: return null
    val key = parts[2]
    if (key.encodeToByteArray().size != keyLen) return null
    val raw = parts[3]
    val value = when (parts[0]) {
        "S" -> {
            val bytes = try {
                Base64.decode(raw)
            } catch (_: IllegalArgumentException) {
                return null
            }
            Libre3PrefValue.Text(bytes.decodeToString())
        }
        "I" -> Libre3PrefValue.Int32(raw.toIntOrNull() ?: return null)
        "G" -> Libre3PrefValue.Int64(raw.toLongOrNull() ?: return null)
        "B" -> when (raw) {
            "0" -> Libre3PrefValue.Bool(false)
            "1" -> Libre3PrefValue.Bool(true)
            else -> return null
        }
        else -> return null
    }
    return key to value
}

private const val RECORD_VERSION = "1"
