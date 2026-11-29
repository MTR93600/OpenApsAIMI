package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.LongComposedKey
import app.aaps.core.keys.LongNonKey
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.core.keys.interfaces.IntPreferenceKey
import app.aaps.core.keys.interfaces.NonPreferenceKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.StringPreferenceKey
import app.aaps.plugins.aps.openAPSAIMI.MapPreferences
import app.aaps.plugins.aps.openAPSAIMI.keys.AimiLongKey
import app.aaps.plugins.aps.openAPSAIMI.keys.AimiStringKey
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Step C1: the preferences of a tick are recorded by `dumpAimiPreferences` and given back by
 * [ReplayPreferences]. What goes in must come out the same, a key that was not recorded must be
 * loud, and a secret must never reach the record.
 */
class AimiPreferenceDumpTest {

    /**
     * [MapPreferences] with three additions the tests need: a list of keys, string values, and one
     * int key whose read throws.
     */
    private class ScriptedPreferences(
        private val base: MapPreferences,
        private val keys: List<NonPreferenceKey>
    ) : Preferences by base {

        val strings: MutableMap<String, String> = mutableMapOf()
        var brokenInt: IntPreferenceKey? = null

        override fun getAllKeys(): List<NonPreferenceKey> = keys
        override fun get(key: StringPreferenceKey): String = strings[key.key] ?: key.defaultValue
        override fun get(key: IntPreferenceKey): Int =
            if (key == brokenInt) throw IllegalStateException("broken read") else base.get(key)
    }

    private val keys: List<NonPreferenceKey> = listOf(
        BooleanKey.OApsAIMIpregnancy,
        BooleanNonKey.OApsAIMIPkpdPaceMigrated,
        IntKey.OApsAIMIHighBGinterval,
        IntKey.OApsAIMImealinterval,
        AimiLongKey.LastPrebolusTime,
        LongNonKey.OApsAIMIPkpdLearnedStateGeneration,
        DoubleKey.OApsAIMIMaxSMB,
        UnitDoubleKey.OverviewLowMark,
        StringKey.ContextMode,
        AimiStringKey.ActivitySourceMode,
        StringKey.NsClientApiSecret,
        AimiStringKey.OuraPersonalAccessToken,
        LongComposedKey.AppExpiration
    )

    private val map = MapPreferences().apply {
        booleans[BooleanKey.OApsAIMIpregnancy] = true
        nonPreferenceBooleans[BooleanNonKey.OApsAIMIPkpdPaceMigrated] = true
        ints[IntKey.OApsAIMIHighBGinterval] = 7
        longs[AimiLongKey.LastPrebolusTime] = 123L
        doubles[DoubleKey.OApsAIMIMaxSMB] = 2.5
    }

    private val preferences = ScriptedPreferences(map, keys).apply {
        strings[StringKey.ContextMode.key] = "AGGRESSIVE"
        strings[StringKey.NsClientApiSecret.key] = "a-real-api-secret"
        strings[AimiStringKey.OuraPersonalAccessToken.key] = "a-real-token"
    }

    @Test
    fun `a replay gives back the dumped value for every key type`() {
        val replay = ReplayPreferences(dumpAimiPreferences(preferences))

        assertEquals(true, replay.get(BooleanKey.OApsAIMIpregnancy))
        assertEquals(true, replay.get(BooleanNonKey.OApsAIMIPkpdPaceMigrated))
        assertEquals(7, replay.get(IntKey.OApsAIMIHighBGinterval))
        assertEquals(IntKey.OApsAIMImealinterval.defaultValue, replay.get(IntKey.OApsAIMImealinterval))
        assertEquals(123L, replay.get(AimiLongKey.LastPrebolusTime))
        assertEquals(2.5, replay.get(DoubleKey.OApsAIMIMaxSMB))
        assertEquals(2.5, replay.getIfExists(DoubleKey.OApsAIMIMaxSMB))
        assertEquals(UnitDoubleKey.OverviewLowMark.defaultValue, replay.get(UnitDoubleKey.OverviewLowMark))
        assertEquals("AGGRESSIVE", replay.get(StringKey.ContextMode))
        assertEquals(AimiStringKey.ActivitySourceMode.defaultValue, replay.get(AimiStringKey.ActivitySourceMode))
        assertTrue(replay.unrecorded.isEmpty())
    }

    @Test
    fun `a key with no stored value keeps its default and is unset`() {
        val dump = dumpAimiPreferences(preferences)
        val key = LongNonKey.OApsAIMIPkpdLearnedStateGeneration

        assertTrue(key.key in dump.unset)
        assertFalse(AimiLongKey.LastPrebolusTime.key in dump.unset)

        val replay = ReplayPreferences(dump)
        assertEquals(key.defaultValue, replay.get(key))
        assertNull(replay.getIfExists(key))
    }

    @Test
    fun `every read is logged in order`() {
        val replay = ReplayPreferences(dumpAimiPreferences(preferences))

        replay.get(DoubleKey.OApsAIMIMaxSMB)
        replay.get(BooleanKey.OApsAIMIpregnancy)
        replay.get(DoubleKey.OApsAIMIMaxSMB)

        assertEquals(
            listOf(DoubleKey.OApsAIMIMaxSMB.key, BooleanKey.OApsAIMIpregnancy.key, DoubleKey.OApsAIMIMaxSMB.key),
            replay.readKeys
        )
    }

    @Test
    fun `a key that is not in the dump throws and is listed`() {
        val replay = ReplayPreferences(dumpAimiPreferences(preferences))

        val thrown = assertFailsWith<UnrecordedPreferenceRead> { replay.get(DoubleKey.OApsAIMIweight) }

        assertEquals(DoubleKey.OApsAIMIweight.key, thrown.keyName)
        assertEquals(listOf(DoubleKey.OApsAIMIweight.key), replay.unrecorded)
    }

    @Test
    fun `a write is read back and logged`() {
        val replay = ReplayPreferences(dumpAimiPreferences(preferences))
        val unsetKey = LongNonKey.OApsAIMIPkpdLearnedStateGeneration

        replay.put(DoubleKey.OApsAIMIMaxSMB, 4.0)
        replay.put(unsetKey, 9L)
        replay.inc(AimiLongKey.LastPrebolusTime)

        assertEquals(4.0, replay.get(DoubleKey.OApsAIMIMaxSMB))
        assertEquals(9L, replay.getIfExists(unsetKey))
        assertEquals(124L, replay.get(AimiLongKey.LastPrebolusTime))
        assertEquals(
            listOf(
                ReplayWrite.OfDouble(DoubleKey.OApsAIMIMaxSMB.key, 4.0),
                ReplayWrite.OfLong(unsetKey.key, 9L),
                ReplayWrite.OfLong(AimiLongKey.LastPrebolusTime.key, 124L)
            ),
            replay.writes
        )
    }

    @Test
    fun `the effects of a tick hold only the changed key`() {
        val before = dumpAimiPreferences(preferences)
        preferences.put(DoubleKey.OApsAIMIMaxSMB, 3.0)
        val after = dumpAimiPreferences(preferences)

        val effects = preferenceEffects(before, after)

        assertEquals(mapOf(DoubleKey.OApsAIMIMaxSMB.key to 3.0), effects.doubles)
        assertTrue(effects.booleans.isEmpty())
        assertTrue(effects.ints.isEmpty())
        assertTrue(effects.longs.isEmpty())
        assertTrue(effects.strings.isEmpty())
        assertTrue(effects.unset.isEmpty())
        assertTrue(effects.failed.isEmpty())
    }

    @Test
    fun `a first write of the default value is an effect`() {
        val key = LongNonKey.OApsAIMIPkpdLearnedStateGeneration
        val before = dumpAimiPreferences(preferences)
        preferences.put(key, key.defaultValue)
        val after = dumpAimiPreferences(preferences)

        assertEquals(mapOf(key.key to key.defaultValue), preferenceEffects(before, after).longs)
    }

    @Test
    fun `a NaN that stays NaN is not an effect`() {
        map.doubles[DoubleKey.OApsAIMIMaxSMB] = Double.NaN
        val before = dumpAimiPreferences(preferences)
        val after = dumpAimiPreferences(preferences)

        assertTrue(preferenceEffects(before, after).doubles.isEmpty())
    }

    @Test
    fun `a secret string is not in the dump`() {
        val dump = dumpAimiPreferences(preferences)

        assertEquals(
            setOf(StringKey.ContextMode.key, AimiStringKey.ActivitySourceMode.key),
            dump.strings.keys
        )
        val text = Json.encodeToString(AimiPreferenceDump.serializer(), dump)
        assertFalse("a-real-api-secret" in text)
        assertFalse("a-real-token" in text)
        assertFalse(StringKey.NsClientApiSecret.key in text)
        assertFalse(AimiStringKey.OuraPersonalAccessToken.key in text)
    }

    @Test
    fun `no key marked as a password or a PIN is on the allow list`() {
        val stringKeys: List<StringPreferenceKey> = StringKey.entries + AimiStringKey.entries
        val secrets = stringKeys.filter { it.isPassword || it.isPin }.map { it.key }

        assertTrue(secrets.isNotEmpty())
        assertTrue(secrets.none { it in AIMI_DUMPED_STRING_KEYS })
    }

    @Test
    fun `a composed key is not in the dump`() {
        val dump = dumpAimiPreferences(preferences)

        assertFalse(LongComposedKey.AppExpiration.key in dump.longs)
        assertFalse(LongComposedKey.AppExpiration.key in dump.failed)
    }

    @Test
    fun `a read that throws is skipped and named`() {
        preferences.brokenInt = IntKey.OApsAIMIHighBGinterval

        val dump = dumpAimiPreferences(preferences)

        assertEquals(setOf(IntKey.OApsAIMIHighBGinterval.key), dump.failed)
        assertFalse(IntKey.OApsAIMIHighBGinterval.key in dump.ints)
        assertEquals(IntKey.OApsAIMImealinterval.defaultValue, dump.ints[IntKey.OApsAIMImealinterval.key])
    }

    private fun withString(key: StringPreferenceKey, value: String): ScriptedPreferences =
        ScriptedPreferences(MapPreferences(), listOf(key)).apply { strings[key.key] = value }

    @Test
    fun `the stored context list keeps its shape and loses its free text`() {
        val stored = """[{"id":"CTX_1700000000000_3","type":"Custom","start":1700000000000,"duration":3600000,""" +
            """"intensity":"MEDIUM","confidence":0.8,"desc":"dinner at Anna's place","strat":"long walk after"},""" +
            """{"id":"CTX_1700000000001_4","type":"Activity","start":1700000000001,"duration":1800000,""" +
            """"intensity":"HIGH","confidence":1.0,"activityType":"CARDIO"}]"""

        val dump = dumpAimiPreferences(withString(StringKey.OApsAIMIContextStorage, stored))
        val dumped = dump.strings.getValue(StringKey.OApsAIMIContextStorage.key)

        assertFalse("Anna" in dumped)
        assertFalse("walk" in dumped)
        val list = Json.parseToJsonElement(dumped).jsonArray
        assertEquals(2, list.size)
        val custom = list[0].jsonObject
        assertEquals(setOf("id", "type", "start", "duration", "intensity", "confidence", "desc", "strat"), custom.keys)
        assertEquals("CTX_1700000000000_3", custom.getValue("id").jsonPrimitive.content)
        assertEquals("Custom", custom.getValue("type").jsonPrimitive.content)
        assertEquals(1_700_000_000_000L, custom.getValue("start").jsonPrimitive.long)
        assertEquals(3_600_000L, custom.getValue("duration").jsonPrimitive.long)
        assertEquals("MEDIUM", custom.getValue("intensity").jsonPrimitive.content)
        assertEquals(0.8, custom.getValue("confidence").jsonPrimitive.double)
        assertTrue(custom.getValue("desc").jsonPrimitive.isString)
        assertEquals("", custom.getValue("desc").jsonPrimitive.content)
        assertEquals("", custom.getValue("strat").jsonPrimitive.content)
        assertEquals("CARDIO", list[1].jsonObject.getValue("activityType").jsonPrimitive.content)
    }

    @Test
    fun `a sentence in a fixed word field and a text in an unknown field are emptied`() {
        val cleaned = contextStorageWithoutFreeText("""[{"id":"my private note","type":"Custom","later":"new free text","n":{"type":"a b"}}]""")

        assertEquals("""[{"id":"","type":"Custom","later":"","n":{"type":""}}]""", cleaned)
    }

    @Test
    fun `a stored context list that is not a JSON list is left out`() {
        for (broken in listOf("not json {", """{"id":"CTX_1"}""", "\"just a text\"")) {
            val dump = dumpAimiPreferences(withString(StringKey.OApsAIMIContextStorage, broken))

            assertFalse(StringKey.OApsAIMIContextStorage.key in dump.strings, broken)
            assertFalse(StringKey.OApsAIMIContextStorage.key in dump.unset, broken)
        }
    }

    @Test
    fun `an empty stored context list stays empty`() {
        val dump = dumpAimiPreferences(withString(StringKey.OApsAIMIContextStorage, ""))

        assertEquals("", dump.strings[StringKey.OApsAIMIContextStorage.key])
    }

    @Test
    fun `the due date is kept as a number of days and never as a date`() {
        val today = LocalDate(2026, 11, 27)
        val preferences = withString(AimiStringKey.PregnancyDueDateString, "2027-03-01")

        val dump = dumpAimiPreferences(preferences, today = today)

        assertEquals(94, dump.ints[AIMI_PREGNANCY_DAYS_TO_DUE_KEY])
        assertTrue(dump.strings.isEmpty())
        val text = Json.encodeToString(AimiPreferenceDump.serializer(), dump)
        assertFalse("2027-03-01" in text)
        assertFalse(AimiStringKey.PregnancyDueDateString.key in text)
    }

    @Test
    fun `a due date in the past gives a negative number of days`() {
        val dump = dumpAimiPreferences(withString(AimiStringKey.PregnancyDueDateString, "2026-11-20"), today = LocalDate(2026, 11, 27))

        assertEquals(-7, dump.ints[AIMI_PREGNANCY_DAYS_TO_DUE_KEY])
    }

    @Test
    fun `an empty due date is kept as an empty text`() {
        val dump = dumpAimiPreferences(withString(AimiStringKey.PregnancyDueDateString, ""), today = LocalDate(2026, 11, 27))

        assertTrue(dump.ints.isEmpty())
        assertEquals(mapOf(AimiStringKey.PregnancyDueDateString.key to ""), dump.strings)
        assertTrue(dump.failed.isEmpty())
    }

    @Test
    fun `a due date that is not a date leaves nothing in the dump`() {
        for (text in listOf("soon", "01/03/2027")) {
            val dump = dumpAimiPreferences(withString(AimiStringKey.PregnancyDueDateString, text), today = LocalDate(2026, 11, 27))

            assertTrue(dump.ints.isEmpty(), text)
            assertTrue(dump.strings.isEmpty(), text)
            assertTrue(dump.failed.isEmpty(), text)
        }
    }

    @Test
    fun `a dump with a NaN survives JSON`() {
        map.doubles[DoubleKey.OApsAIMIMaxSMB] = Double.NaN
        val dump = dumpAimiPreferences(preferences)
        val json = Json { allowSpecialFloatingPointValues = true }

        val decoded = json.decodeFromString(AimiPreferenceDump.serializer(), json.encodeToString(AimiPreferenceDump.serializer(), dump))

        assertTrue(decoded.doubles.getValue(DoubleKey.OApsAIMIMaxSMB.key).isNaN())
        assertEquals(dump, decoded)
    }
}
