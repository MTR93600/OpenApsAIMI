package app.aaps.plugins.aps.openAPSAIMI.parity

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
import app.aaps.plugins.aps.openAPSAIMI.keys.AimiStringKey
import kotlinx.coroutines.flow.StateFlow
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

/**
 * Thrown by [ReplayPreferences] when the replayed code asks for something the record cannot answer.
 *
 * @property keyName the stored name of the preference, or `method(name)` for a call that a replay
 * does not support.
 */
internal class UnrecordedPreferenceRead(val keyName: String) :
    IllegalStateException("The replay has no recorded answer for '$keyName'")

/** One write done during a replay. */
internal sealed interface ReplayWrite {

    val key: String

    data class OfBoolean(override val key: String, val value: Boolean) : ReplayWrite
    data class OfInt(override val key: String, val value: Int) : ReplayWrite
    data class OfLong(override val key: String, val value: Long) : ReplayWrite
    data class OfDouble(override val key: String, val value: Double) : ReplayWrite
    data class OfString(override val key: String, val value: String) : ReplayWrite
}

/**
 * [Preferences] for a replay: every `get` and `getIfExists` is answered from an
 * [AimiPreferenceDump], never from a default. A `put` is kept, so a later read gives it back.
 *
 * A read of a key that is not in the dump throws [UnrecordedPreferenceRead]. The replayed code may
 * catch that exception, so the name is also kept in [unrecorded]: check that list after a replay.
 *
 * The recorded values already have simple mode, hard limits and the glucose unit applied, so they
 * are given back as they are. A `put` of a unit double is read back as written, with no unit
 * conversion.
 *
 * Not supported, each throws [UnrecordedPreferenceRead] with the method name: keys that take an
 * argument, `observe`, `remove`, and the calls that list or look up keys. The dose path uses none
 * of them today.
 *
 * Not safe for use from more than one thread at a time.
 *
 * @param tickDate the local date of the replayed tick, or null for a replay with no tick. A dump
 * holds no pregnancy due date, only the days from the date of the tick to it
 * ([AIMI_PREGNANCY_DAYS_TO_DUE_KEY]). With [tickDate] the due date is given back as that date plus
 * the days. Without it, a read of the due date of such a dump is unrecorded.
 */
internal class ReplayPreferences(dump: AimiPreferenceDump, tickDate: LocalDate? = null) : Preferences {

    private val booleans = dump.booleans.toMutableMap()
    private val ints = dump.ints.toMutableMap()
    private val longs = dump.longs.toMutableMap()
    private val doubles = dump.doubles.toMutableMap()
    private val strings = dump.strings.toMutableMap()
    private val unset = dump.unset.toMutableSet()

    init {
        val daysToDue = dump.ints[AIMI_PREGNANCY_DAYS_TO_DUE_KEY]
        if (daysToDue != null && tickDate != null) {
            strings[AimiStringKey.PregnancyDueDateString.key] = tickDate.plus(DatePeriod(days = daysToDue)).toString()
        }
    }

    /** The name of every key read, in order. A key read twice is here twice. */
    val readKeys: MutableList<String> = mutableListOf()

    /** Every write, in order. */
    val writes: MutableList<ReplayWrite> = mutableListOf()

    /** Every name an [UnrecordedPreferenceRead] was thrown for, in order. */
    val unrecorded: MutableList<String> = mutableListOf()

    // The recorded values were read with the real modes applied, so these are not used for a read.
    override val simpleMode: Boolean = false
    override val apsMode: Boolean = true
    override val nsclientMode: Boolean = false
    override val pumpControlMode: Boolean = false

    private fun missing(name: String): Nothing {
        unrecorded += name
        throw UnrecordedPreferenceRead(name)
    }

    private fun <T : Any> answer(values: Map<String, T>, name: String): T {
        readKeys += name
        return values[name] ?: missing(name)
    }

    private fun <T : Any> answerIfExists(values: Map<String, T>, name: String): T? {
        readKeys += name
        if (name in unset) return null
        return values[name] ?: missing(name)
    }

    private fun <T : Any> store(values: MutableMap<String, T>, name: String, value: T) {
        values[name] = value
        unset -= name
    }

    /* BOOLEAN */

    override fun get(key: BooleanNonPreferenceKey): Boolean = answer(booleans, key.key)
    override fun getIfExists(key: BooleanNonPreferenceKey): Boolean? = answerIfExists(booleans, key.key)
    override fun put(key: BooleanNonPreferenceKey, value: Boolean) {
        store(booleans, key.key, value)
        writes += ReplayWrite.OfBoolean(key.key, value)
    }

    override fun observe(key: BooleanNonPreferenceKey): StateFlow<Boolean> = missing("observe(${key.key})")
    override fun get(key: BooleanPreferenceKey): Boolean = answer(booleans, key.key)
    override fun get(key: BooleanComposedNonPreferenceKey, vararg arguments: Any): Boolean = missing("get(${key.composeKey(*arguments)})")
    override fun get(key: BooleanComposedNonPreferenceKey, vararg arguments: Any, defaultValue: Boolean): Boolean =
        missing("get(${key.composeKey(*arguments)})")

    override fun getIfExists(key: BooleanComposedNonPreferenceKey, vararg arguments: Any): Boolean? =
        missing("getIfExists(${key.composeKey(*arguments)})")

    override fun put(key: BooleanComposedNonPreferenceKey, vararg arguments: Any, value: Boolean) {
        missing("put(${key.composeKey(*arguments)})")
    }

    override fun observe(key: BooleanComposedNonPreferenceKey, vararg arguments: Any): StateFlow<Boolean> =
        missing("observe(${key.composeKey(*arguments)})")

    override fun remove(key: ComposedKey, vararg arguments: Any) {
        missing("remove(${key.composeKey(*arguments)})")
    }

    /* STRING */

    override fun get(key: StringNonPreferenceKey): String = answer(strings, key.key)
    override fun getIfExists(key: StringNonPreferenceKey): String? = answerIfExists(strings, key.key)
    override fun put(key: StringNonPreferenceKey, value: String) {
        store(strings, key.key, value)
        writes += ReplayWrite.OfString(key.key, value)
    }

    override fun observe(key: StringNonPreferenceKey): StateFlow<String> = missing("observe(${key.key})")
    override fun get(key: StringPreferenceKey): String = answer(strings, key.key)
    override fun get(key: StringComposedNonPreferenceKey, vararg arguments: Any): String = missing("get(${key.composeKey(*arguments)})")
    override fun getIfExists(key: StringComposedNonPreferenceKey, vararg arguments: Any): String? =
        missing("getIfExists(${key.composeKey(*arguments)})")

    override fun put(key: StringComposedNonPreferenceKey, vararg arguments: Any, value: String) {
        missing("put(${key.composeKey(*arguments)})")
    }

    override fun observe(key: StringComposedNonPreferenceKey, vararg arguments: Any): StateFlow<String> =
        missing("observe(${key.composeKey(*arguments)})")

    /* DOUBLE */

    override fun get(key: DoubleNonPreferenceKey): Double = answer(doubles, key.key)
    override fun get(key: DoublePreferenceKey): Double = answer(doubles, key.key)
    override fun getIfExists(key: DoublePreferenceKey): Double? = answerIfExists(doubles, key.key)
    override fun put(key: DoubleNonPreferenceKey, value: Double) {
        store(doubles, key.key, value)
        writes += ReplayWrite.OfDouble(key.key, value)
    }

    override fun observe(key: DoubleNonPreferenceKey): StateFlow<Double> = missing("observe(${key.key})")
    override fun get(key: DoubleComposedNonPreferenceKey, vararg arguments: Any): Double = missing("get(${key.composeKey(*arguments)})")
    override fun getIfExists(key: DoubleComposedNonPreferenceKey, vararg arguments: Any): Double? =
        missing("getIfExists(${key.composeKey(*arguments)})")

    override fun put(key: DoubleComposedNonPreferenceKey, vararg arguments: Any, value: Double) {
        missing("put(${key.composeKey(*arguments)})")
    }

    override fun observe(key: DoubleComposedNonPreferenceKey, vararg arguments: Any): StateFlow<Double> =
        missing("observe(${key.composeKey(*arguments)})")

    /* UNIT DOUBLE */

    override fun get(key: UnitDoublePreferenceKey): Double = answer(doubles, key.key)
    override fun getIfExists(key: UnitDoublePreferenceKey): Double? = answerIfExists(doubles, key.key)
    override fun put(key: UnitDoublePreferenceKey, value: Double) {
        store(doubles, key.key, value)
        writes += ReplayWrite.OfDouble(key.key, value)
    }

    override fun observe(key: UnitDoublePreferenceKey): StateFlow<Double> = missing("observe(${key.key})")

    /* INT */

    override fun get(key: IntNonPreferenceKey): Int = answer(ints, key.key)
    override fun getIfExists(key: IntNonPreferenceKey): Int? = answerIfExists(ints, key.key)
    override fun put(key: IntComposedNonPreferenceKey, vararg arguments: Any, value: Int) {
        missing("put(${key.composeKey(*arguments)})")
    }

    override fun put(key: IntNonPreferenceKey, value: Int) {
        store(ints, key.key, value)
        writes += ReplayWrite.OfInt(key.key, value)
    }

    override fun observe(key: IntNonPreferenceKey): StateFlow<Int> = missing("observe(${key.key})")

    /** A read and then a write, and both are logged. */
    override fun inc(key: IntNonPreferenceKey) {
        put(key, get(key) + 1)
    }

    override fun get(key: IntComposedNonPreferenceKey, vararg arguments: Any): Int = missing("get(${key.composeKey(*arguments)})")
    override fun observe(key: IntComposedNonPreferenceKey, vararg arguments: Any): StateFlow<Int> =
        missing("observe(${key.composeKey(*arguments)})")

    override fun get(key: IntPreferenceKey): Int = answer(ints, key.key)

    /* LONG */

    override fun get(key: LongNonPreferenceKey): Long = answer(longs, key.key)
    override fun getIfExists(key: LongNonPreferenceKey): Long? = answerIfExists(longs, key.key)
    override fun put(key: LongNonPreferenceKey, value: Long) {
        store(longs, key.key, value)
        writes += ReplayWrite.OfLong(key.key, value)
    }

    override fun observe(key: LongNonPreferenceKey): StateFlow<Long> = missing("observe(${key.key})")
    override fun get(key: LongPreferenceKey): Long = answer(longs, key.key)

    /** A read and then a write, and both are logged. */
    override fun inc(key: LongNonPreferenceKey) {
        put(key, get(key) + 1)
    }

    override fun get(key: LongComposedNonPreferenceKey, vararg arguments: Any): Long = missing("get(${key.composeKey(*arguments)})")
    override fun getIfExists(key: LongComposedNonPreferenceKey, vararg arguments: Any): Long? =
        missing("getIfExists(${key.composeKey(*arguments)})")

    override fun put(key: LongComposedNonPreferenceKey, vararg arguments: Any, value: Long) {
        missing("put(${key.composeKey(*arguments)})")
    }

    override fun observe(key: LongComposedNonPreferenceKey, vararg arguments: Any): StateFlow<Long> =
        missing("observe(${key.composeKey(*arguments)})")

    /* GENERAL */

    override fun remove(key: NonPreferenceKey) {
        missing("remove(${key.key})")
    }

    override fun isUnitDependent(key: String): Boolean = missing("isUnitDependent($key)")
    override fun get(key: String): NonPreferenceKey? = missing("get($key)")
    override fun getIfExists(key: String): NonPreferenceKey? = missing("getIfExists($key)")
    override fun registerPreferences(keys: List<NonPreferenceKey>) {
        missing("registerPreferences")
    }

    override fun allMatchingStrings(key: ComposedKey): List<String> = missing("allMatchingStrings(${key.key})")
    override fun allMatchingInts(key: ComposedKey): List<Int> = missing("allMatchingInts(${key.key})")
    override fun isExportableKey(key: String): Boolean = missing("isExportableKey($key)")
    override fun getAllPreferenceKeys(): List<PreferenceKey> = missing("getAllPreferenceKeys")
    override fun getAllKeys(): List<NonPreferenceKey> = missing("getAllKeys")
    override fun reloadFromStore() {
        missing("reloadFromStore")
    }
}
