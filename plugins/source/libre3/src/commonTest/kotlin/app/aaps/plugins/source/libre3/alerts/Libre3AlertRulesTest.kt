package app.aaps.plugins.source.libre3.alerts

import app.aaps.core.interfaces.alerts.AlertGroup
import app.aaps.core.interfaces.alerts.AlertOrigin
import app.aaps.core.interfaces.alerts.DosingEffect
import app.aaps.plugins.source.libre3.alerts.Libre3AlertRules.Fault
import app.aaps.plugins.source.libre3.alerts.Libre3AlertRules.SensorFault
import app.aaps.plugins.source.libre3.alerts.Libre3AlertRules.Wanted
import app.aaps.plugins.source.libre3.identity.Libre3SensorIdentity
import app.aaps.plugins.source.libre3.parse.Libre3PatchState
import app.aaps.plugins.source.libre3.parse.Libre3PatchStatus
import app.aaps.plugins.source.libre3.parse.Libre3SensorError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Which alerts are raised (`_docs/CGM_DRIVER_ACCEPTANCE.md`, section A), and the kinds (A7, T4). */
class Libre3AlertRulesTest {

    private companion object {

        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        const val START = 1_777_216_508_000L
        const val WEAR_MINUTES = 15 * 24 * 60
        const val END = START + WEAR_MINUTES * MINUTE

        val IDENTITY = Libre3SensorIdentity(
            serialNumber = "0RRC989AQ", bleAddress = "CC:22:DF:B8:F9:58", blePin = byteArrayOf(1, 2, 3, 4), receiverId = 42,
            generation = 1, warmupMinutes = 60, wearDurationMinutes = WEAR_MINUTES, activatedAtMs = START,
        )

        /** Day 3 of the sensor: nothing about its end yet. */
        const val NOW = START + 3 * 24 * HOUR
    }

    private fun status(error: Int = 0, state: Int = 4, life: Int = 100) = Libre3PatchStatus(
        lifeCount = life, errorData = error, eventData = 0, index = 0, patchState = Libre3PatchState(state),
        currentLifeCount = life, stackDisconnectReason = 0, appDisconnectReason = 0,
    )

    private fun wanted(fault: SensorFault? = null, pairingLostSince: Long? = null, now: Long = NOW) =
        Libre3AlertRules.wanted(IDENTITY, fault, pairingLostSince, now)

    @Test
    fun aSensorThatIsWellRaisesNothing() {
        assertEquals(emptyList(), wanted())
        assertEquals(emptyList(), Libre3AlertRules.wanted(null, null, null, NOW))
    }

    @Test
    fun whatEachHealthMessageSays() {
        assertNull(Libre3AlertRules.faultOf(status()))
        assertEquals(Fault.ERROR, Libre3AlertRules.faultOf(status(error = 3)))
        assertEquals(Fault.ENDED, Libre3AlertRules.faultOf(status(error = 5)))
        assertEquals(Fault.ENDED, Libre3AlertRules.faultOf(status(error = 6)))
        assertEquals(Fault.ENDED, Libre3AlertRules.faultOf(status(state = 6)))
        assertEquals(Fault.ENDED, Libre3AlertRules.faultOf(status(state = 5)))
        // A transmission problem often passes by itself: no fault.
        assertNull(Libre3AlertRules.faultOf(status(error = 7)))
        assertEquals(Fault.ERROR, Libre3AlertRules.faultOf(status(error = 99)))
    }

    /** T4: each code of the sensor has its kind, or is one that raises nothing. */
    @Test
    fun eachCodeOfTheSensorHasAKindOrRaisesNothing() {
        for (error in Libre3SensorError.entries) {
            val code = when (error) {
                Libre3SensorError.NONE               -> 0
                Libre3SensorError.INSERTION_FAILURE  -> 3
                Libre3SensorError.EXPIRED            -> 5
                Libre3SensorError.TERMINATED         -> 6
                Libre3SensorError.TRANSMISSION_ERROR -> 7
                Libre3SensorError.UNKNOWN            -> 99
            }
            val fault = Libre3AlertRules.faultOf(status(error = code))
            val raisesNothing = error == Libre3SensorError.NONE || error == Libre3SensorError.TRANSMISSION_ERROR
            assertEquals(raisesNothing, fault == null, "$error")
            if (fault != null) assertTrue(wanted(SensorFault(fault, NOW)).isNotEmpty(), "$error")
        }
    }

    /** A7 and T4: a kind is protected exactly when its effect affects dosing, and it is in the CGM group of its effect. */
    @Test
    fun aKindIsProtectedExactlyWhenItAffectsDosing() {
        for (kind in Libre3AlertKind.all) {
            assertEquals(kind.effect.affectsDosing, kind.isProtected, kind.id)
            assertEquals(AlertOrigin.CGM, kind.origin, kind.id)
            assertEquals(AlertGroup.of(AlertOrigin.CGM, listOf(kind.effect)), kind.group, kind.id)
            assertTrue(kind.id.startsWith("libre3."), kind.id)
        }
        assertEquals(DosingEffect.SOON, Libre3AlertKind.SENSOR_ENDING.effect)
        assertEquals(Libre3AlertKind.all.size, Libre3AlertKind.all.map { it.id }.toSet().size)
    }

    /** A4: the time of the alert is the time of the sensor's message, not the time of the call. */
    @Test
    fun aFaultIsRaisedAtTheTimeOfTheSensor() {
        val since = Libre3AlertRules.timeOf(status(error = 3, life = 2000), IDENTITY, seenAtMs = NOW)
        assertEquals(START + 2000 * MINUTE, since)
        assertEquals(listOf(Wanted(Libre3AlertKind.SENSOR_ERROR, since)), wanted(SensorFault(Fault.ERROR, since)))
    }

    @Test
    fun anEndBeforeTheEndOfLifeIsAnEarlyEnd() {
        assertEquals(listOf(Wanted(Libre3AlertKind.SENSOR_ENDED_EARLY, NOW)), wanted(SensorFault(Fault.ENDED, NOW)))
    }

    @Test
    fun anEndAfterTheEndOfLifeIsTheEnd() {
        assertEquals(listOf(Wanted(Libre3AlertKind.SENSOR_ENDED, END, END)), wanted(SensorFault(Fault.ENDED, END), now = END + MINUTE))
    }

    /** No grace period: the end is the life read over NFC; "ends soon" comes 12 hours before it. */
    @Test
    fun theEndOfLifeIsAnnouncedTwelveHoursBeforeAndRaisedAtTheEnd() {
        val ending = END - Libre3AlertRules.ENDING_LEAD_MS
        assertEquals(12 * HOUR, Libre3AlertRules.ENDING_LEAD_MS)
        assertEquals(emptyList(), wanted(now = ending - 1))
        assertEquals(listOf(Wanted(Libre3AlertKind.SENSOR_ENDING, ending, END)), wanted(now = ending))
        assertEquals(listOf(Wanted(Libre3AlertKind.SENSOR_ENDED, END, END)), wanted(now = END))
        assertEquals(ending, Libre3AlertRules.nextChangeMs(IDENTITY, NOW))
        assertEquals(END, Libre3AlertRules.nextChangeMs(IDENTITY, ending))
        assertNull(Libre3AlertRules.nextChangeMs(IDENTITY, END))
    }

    @Test
    fun aRefusedLinkIsRaisedAtTheTimeItStopped() {
        assertEquals(listOf(Wanted(Libre3AlertKind.PAIRING_LOST, NOW - MINUTE)), wanted(pairingLostSince = NOW - MINUTE))
    }

    @Test
    fun aSensorWithAnUnknownStartHasNoEndOfLife() {
        val noStart = IDENTITY.copy(activatedAtMs = 0)
        assertEquals(emptyList(), Libre3AlertRules.wanted(noStart, null, null, END + HOUR))
        assertNull(Libre3AlertRules.nextChangeMs(noStart, NOW))
        assertEquals(NOW, Libre3AlertRules.timeOf(status(error = 3), noStart, seenAtMs = NOW))
    }
}
