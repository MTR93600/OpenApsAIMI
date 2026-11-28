package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.keys.BooleanComposedKey
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntComposedKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.IntNonKey
import app.aaps.core.keys.IntentKey
import app.aaps.core.keys.LongComposedKey
import app.aaps.core.keys.LongNonKey
import app.aaps.core.keys.ProfileComposedBooleanKey
import app.aaps.core.keys.ProfileComposedStringKey
import app.aaps.core.keys.ProfileIntKey
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.core.keys.interfaces.BooleanComposedNonPreferenceKey
import app.aaps.core.keys.interfaces.BooleanNonPreferenceKey
import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.ComposedKey
import app.aaps.core.keys.interfaces.DoubleComposedNonPreferenceKey
import app.aaps.core.keys.interfaces.DoubleNonPreferenceKey
import app.aaps.core.keys.interfaces.DoublePreferenceKey
import app.aaps.core.keys.interfaces.IntComposedNonPreferenceKey
import app.aaps.core.keys.interfaces.IntNonPreferenceKey
import app.aaps.core.keys.interfaces.IntPreferenceKey
import app.aaps.core.keys.interfaces.LongComposedNonPreferenceKey
import app.aaps.core.keys.interfaces.LongNonPreferenceKey
import app.aaps.core.keys.interfaces.LongPreferenceKey
import app.aaps.core.keys.interfaces.NonPreferenceKey
import app.aaps.core.keys.interfaces.PreferenceKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.StringComposedNonPreferenceKey
import app.aaps.core.keys.interfaces.StringNonPreferenceKey
import app.aaps.core.keys.interfaces.StringPreferenceKey
import app.aaps.core.keys.interfaces.UnitDoublePreferenceKey
import app.aaps.plugins.aps.openAPSAIMI.keys.AimiLongKey
import app.aaps.plugins.aps.openAPSAIMI.keys.AimiStringKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * The keys the app registers when it starts: the list `PreferencesImpl` begins with, and the two
 * key lists `OpenAPSAIMIPlugin` adds. A dump of [RigPreferences] then holds the same keys as a dump
 * made on a phone. Keys that other plugins register are not here.
 */
internal val RIG_REGISTERED_KEYS: List<NonPreferenceKey> =
    listOf<List<NonPreferenceKey>>(
        BooleanComposedKey.entries,
        BooleanKey.entries,
        BooleanNonKey.entries,
        DoubleKey.entries,
        IntentKey.entries,
        IntKey.entries,
        IntComposedKey.entries,
        IntNonKey.entries,
        LongComposedKey.entries,
        LongNonKey.entries,
        StringKey.entries,
        StringNonKey.entries,
        UnitDoubleKey.entries,
        ProfileComposedStringKey.entries,
        ProfileComposedBooleanKey.entries,
        ProfileIntKey.entries,
        AimiLongKey.entries,
        AimiStringKey.entries,
    ).flatten()

/**
 * One write to [RigPreferences].
 *
 * @property key the full name of the key, with the arguments of a composed key filled in.
 * @property value the written value, or null when the key was removed.
 * @property thread the thread that made the write.
 */
internal class RigPreferenceWrite(val key: String, val value: Any?, val thread: Thread)

/**
 * [Preferences] for the recording side of the replay rig: a plain store in memory.
 *
 * A key that was never written reads as its default value, and `getIfExists` gives null for it.
 * Every `put` is kept, for every key type, so the preference dump at the end of a tick shows what
 * the tick wrote. Nothing more is done to a value: there is no simple mode, no hard limit and no
 * unit conversion, so a glucose value is always in mg/dl.
 *
 * Every write is also noted in order, with the thread that made it, see [drainWrites]. The dump
 * does not show a write that gives a key the value it had, or a write to a key that is not
 * registered. The note does.
 *
 * Safe for use from more than one thread: the tick writes on its own thread and its loaders read
 * on others.
 */
internal class RigPreferences : Preferences {

    private val stored = ConcurrentHashMap<String, Any>()
    private val writes = Collections.synchronizedList(mutableListOf<RigPreferenceWrite>())

    private fun store(name: String, value: Any?) {
        if (value == null) stored.remove(name) else stored[name] = value
        writes += RigPreferenceWrite(name, value, Thread.currentThread())
    }

    /** Gives the writes noted so far, in order, and forgets them. */
    fun drainWrites(): List<RigPreferenceWrite> = synchronized(writes) {
        val result = writes.toList()
        writes.clear()
        result
    }

    override val simpleMode: Boolean = false
    override val apsMode: Boolean = true
    override val nsclientMode: Boolean = false
    override val pumpControlMode: Boolean = false

    private inline fun <reified T : Any> read(name: String, defaultValue: T): T = stored[name] as? T ?: defaultValue

    private inline fun <reified T : Any> readIfExists(name: String): T? = stored[name] as? T

    /* BOOLEAN */

    override fun get(key: BooleanNonPreferenceKey): Boolean = read(key.key, key.defaultValue)
    override fun getIfExists(key: BooleanNonPreferenceKey): Boolean? = readIfExists(key.key)
    override fun put(key: BooleanNonPreferenceKey, value: Boolean) {
        store(key.key, value)
    }

    override fun observe(key: BooleanNonPreferenceKey): StateFlow<Boolean> = MutableStateFlow(get(key))
    override fun get(key: BooleanPreferenceKey): Boolean = read(key.key, key.defaultValue)
    override fun get(key: BooleanComposedNonPreferenceKey, vararg arguments: Any): Boolean = read(key.composeKey(*arguments), key.defaultValue)
    override fun get(key: BooleanComposedNonPreferenceKey, vararg arguments: Any, defaultValue: Boolean): Boolean =
        read(key.composeKey(*arguments), defaultValue)

    override fun getIfExists(key: BooleanComposedNonPreferenceKey, vararg arguments: Any): Boolean? = readIfExists(key.composeKey(*arguments))
    override fun put(key: BooleanComposedNonPreferenceKey, vararg arguments: Any, value: Boolean) {
        store(key.composeKey(*arguments), value)
    }

    override fun observe(key: BooleanComposedNonPreferenceKey, vararg arguments: Any): StateFlow<Boolean> =
        MutableStateFlow(get(key, *arguments))

    override fun remove(key: ComposedKey, vararg arguments: Any) {
        store(key.composeKey(*arguments), null)
    }

    /* STRING */

    override fun get(key: StringNonPreferenceKey): String = read(key.key, key.defaultValue)
    override fun getIfExists(key: StringNonPreferenceKey): String? = readIfExists(key.key)
    override fun put(key: StringNonPreferenceKey, value: String) {
        store(key.key, value)
    }

    override fun observe(key: StringNonPreferenceKey): StateFlow<String> = MutableStateFlow(get(key))
    override fun get(key: StringPreferenceKey): String = read(key.key, key.defaultValue)
    override fun get(key: StringComposedNonPreferenceKey, vararg arguments: Any): String = read(key.composeKey(*arguments), key.defaultValue)
    override fun getIfExists(key: StringComposedNonPreferenceKey, vararg arguments: Any): String? = readIfExists(key.composeKey(*arguments))
    override fun put(key: StringComposedNonPreferenceKey, vararg arguments: Any, value: String) {
        store(key.composeKey(*arguments), value)
    }

    override fun observe(key: StringComposedNonPreferenceKey, vararg arguments: Any): StateFlow<String> =
        MutableStateFlow(get(key, *arguments))

    /* DOUBLE */

    override fun get(key: DoubleNonPreferenceKey): Double = read(key.key, key.defaultValue)
    override fun get(key: DoublePreferenceKey): Double = read(key.key, key.defaultValue)
    override fun getIfExists(key: DoublePreferenceKey): Double? = readIfExists(key.key)
    override fun put(key: DoubleNonPreferenceKey, value: Double) {
        store(key.key, value)
    }

    override fun observe(key: DoubleNonPreferenceKey): StateFlow<Double> = MutableStateFlow(get(key))
    override fun get(key: DoubleComposedNonPreferenceKey, vararg arguments: Any): Double = read(key.composeKey(*arguments), key.defaultValue)
    override fun getIfExists(key: DoubleComposedNonPreferenceKey, vararg arguments: Any): Double? = readIfExists(key.composeKey(*arguments))
    override fun put(key: DoubleComposedNonPreferenceKey, vararg arguments: Any, value: Double) {
        store(key.composeKey(*arguments), value)
    }

    override fun observe(key: DoubleComposedNonPreferenceKey, vararg arguments: Any): StateFlow<Double> =
        MutableStateFlow(get(key, *arguments))

    /* UNIT DOUBLE */

    override fun get(key: UnitDoublePreferenceKey): Double = read(key.key, key.defaultValue)
    override fun getIfExists(key: UnitDoublePreferenceKey): Double? = readIfExists(key.key)
    override fun put(key: UnitDoublePreferenceKey, value: Double) {
        store(key.key, value)
    }

    override fun observe(key: UnitDoublePreferenceKey): StateFlow<Double> = MutableStateFlow(get(key))

    /* INT */

    override fun get(key: IntNonPreferenceKey): Int = read(key.key, key.defaultValue)
    override fun getIfExists(key: IntNonPreferenceKey): Int? = readIfExists(key.key)
    override fun put(key: IntComposedNonPreferenceKey, vararg arguments: Any, value: Int) {
        store(key.composeKey(*arguments), value)
    }

    override fun put(key: IntNonPreferenceKey, value: Int) {
        store(key.key, value)
    }

    override fun observe(key: IntNonPreferenceKey): StateFlow<Int> = MutableStateFlow(get(key))
    override fun inc(key: IntNonPreferenceKey) {
        put(key, get(key) + 1)
    }

    override fun get(key: IntComposedNonPreferenceKey, vararg arguments: Any): Int = read(key.composeKey(*arguments), key.defaultValue)
    override fun observe(key: IntComposedNonPreferenceKey, vararg arguments: Any): StateFlow<Int> =
        MutableStateFlow(get(key, *arguments))

    override fun get(key: IntPreferenceKey): Int = read(key.key, key.defaultValue)

    /* LONG */

    override fun get(key: LongNonPreferenceKey): Long = read(key.key, key.defaultValue)
    override fun getIfExists(key: LongNonPreferenceKey): Long? = readIfExists(key.key)
    override fun put(key: LongNonPreferenceKey, value: Long) {
        store(key.key, value)
    }

    override fun observe(key: LongNonPreferenceKey): StateFlow<Long> = MutableStateFlow(get(key))
    override fun get(key: LongPreferenceKey): Long = read(key.key, key.defaultValue)
    override fun inc(key: LongNonPreferenceKey) {
        put(key, get(key) + 1)
    }

    override fun get(key: LongComposedNonPreferenceKey, vararg arguments: Any): Long = read(key.composeKey(*arguments), key.defaultValue)
    override fun getIfExists(key: LongComposedNonPreferenceKey, vararg arguments: Any): Long? = readIfExists(key.composeKey(*arguments))
    override fun put(key: LongComposedNonPreferenceKey, vararg arguments: Any, value: Long) {
        store(key.composeKey(*arguments), value)
    }

    override fun observe(key: LongComposedNonPreferenceKey, vararg arguments: Any): StateFlow<Long> =
        MutableStateFlow(get(key, *arguments))

    /* GENERAL */

    override fun remove(key: NonPreferenceKey) {
        store(key.key, null)
    }

    override fun isUnitDependent(key: String): Boolean = RIG_REGISTERED_KEYS.any { it.key == key && it is UnitDoublePreferenceKey }
    override fun get(key: String): NonPreferenceKey? = RIG_REGISTERED_KEYS.firstOrNull { it.key == key }
    override fun getIfExists(key: String): NonPreferenceKey? = get(key)
    override fun registerPreferences(keys: List<NonPreferenceKey>) = Unit
    override fun allMatchingStrings(key: ComposedKey): List<String> = emptyList()
    override fun allMatchingInts(key: ComposedKey): List<Int> = emptyList()
    override fun isExportableKey(key: String): Boolean = false
    override fun getAllPreferenceKeys(): List<PreferenceKey> = RIG_REGISTERED_KEYS.filterIsInstance<PreferenceKey>()
    override fun getAllKeys(): List<NonPreferenceKey> = RIG_REGISTERED_KEYS
    override fun reloadFromStore() = Unit
}

/**
 * Holds the [Preferences] the replayed engine reads right now, and gives one fixed [preferences]
 * object that passes every call on to it.
 *
 * The engine and its collaborators keep the object they were built with, but a replay must answer
 * each tick from the dump of that tick. So the rig builds the engine with [preferences] and sets
 * [current] before each tick.
 */
internal class SwitchingPreferences(@Volatile var current: Preferences) {

    val preferences: Preferences = Proxy.newProxyInstance(
        Preferences::class.java.classLoader,
        arrayOf(Preferences::class.java),
    ) { _, method, arguments ->
        try {
            method.invoke(current, *(arguments ?: emptyArray()))
        } catch (wrapped: InvocationTargetException) {
            // The caller must see the real exception, for example an unrecorded read.
            throw wrapped.targetException
        }
    } as Preferences
}
