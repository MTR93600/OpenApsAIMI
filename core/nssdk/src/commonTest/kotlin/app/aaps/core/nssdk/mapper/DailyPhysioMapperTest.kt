package app.aaps.core.nssdk.mapper

import app.aaps.core.nssdk.localmodel.treatment.EventType
import app.aaps.core.nssdk.localmodel.treatment.NSDailyPhysio
import app.aaps.core.nssdk.nsSdkJson
import app.aaps.core.nssdk.remotemodel.RemoteTreatment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The `AIMI Daily Physio` document: sent with readable fields, never read back. Synthetic values only. */
class DailyPhysioMapperTest {

    private val summary = NSDailyPhysio(
        date = 1_796_900_000_000L,
        utcOffset = 3_600_000L,
        device = "AIMI",
        enteredBy = "AIMI",
        localDate = "2026-12-09",
        nightStart = 1_796_860_000_000L,
        nightEnd = 1_796_885_000_000L,
        nightFromSleep = true,
        nightHrMean = 61.5,
        nightHrMin = 55.0,
        nightHrMax = 70.0,
        nightHrMinutes = 410,
        steps = 8_421L,
        sleepMinutes = 395,
        hrvMs = 42.3,
        hrvMetric = "RMSSD",
    )

    @Test
    fun theSummaryIsSentWithItsFields() {
        val json = nsSdkJson.encodeToString(RemoteTreatment.serializer(), requireNotNull(summary.toRemoteTreatment()))
        val obj = nsSdkJson.parseToJsonElement(json).jsonObject

        assertEquals("AIMI Daily Physio", obj["eventType"]?.jsonPrimitive?.content)
        assertEquals("2026-12-09", obj["localDate"]?.jsonPrimitive?.content)
        assertEquals("61.5", obj["nightHrMean"]?.jsonPrimitive?.content)
        assertEquals("55.0", obj["nightHrMin"]?.jsonPrimitive?.content)
        assertEquals("70.0", obj["nightHrMax"]?.jsonPrimitive?.content)
        assertEquals("8421", obj["steps"]?.jsonPrimitive?.content)
        assertEquals("395", obj["sleepMinutes"]?.jsonPrimitive?.content)
        assertEquals("RMSSD", obj["hrvMetric"]?.jsonPrimitive?.content)
        assertEquals("true", obj["nightFromSleep"]?.jsonPrimitive?.content)
        // Not the loop prefix that readers use to find the loop boluses.
        assertFalse(obj["enteredBy"]?.jsonPrimitive?.content.orEmpty().startsWith("openaps://"))
    }

    @Test
    fun anUnknownValueIsLeftOutNotSentAsZero() {
        val json = nsSdkJson.encodeToString(
            RemoteTreatment.serializer(),
            requireNotNull(summary.copy(steps = null, hrvMs = null, hrvMetric = null, nightHrMean = null).toRemoteTreatment()),
        )
        val obj = nsSdkJson.parseToJsonElement(json).jsonObject

        assertFalse("steps" in obj)
        assertFalse("hrvMs" in obj)
        assertFalse("nightHrMean" in obj)
        assertTrue("nightHrMin" in obj)
    }

    @Test
    fun aDownloadedSummaryGivesNoTreatment() {
        val json = nsSdkJson.encodeToString(RemoteTreatment.serializer(), requireNotNull(summary.toRemoteTreatment()))

        assertNull(json.toNSTreatment())
    }

    @Test
    fun aDownloadedSummaryWithInsulinOrCarbsStillGivesNoTreatment() {
        // Someone could add such fields by hand in Nightscout: it must still never become a bolus.
        val json = """{"eventType":"AIMI Daily Physio","date":1796900000000,"utcOffset":0,"insulin":2.0,"carbs":30}"""

        assertNull(json.toNSTreatment())
        assertEquals(EventType.AIMI_DAILY_PHYSIO, EventType.fromString("AIMI Daily Physio"))
    }
}
