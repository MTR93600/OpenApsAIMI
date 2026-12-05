package app.aaps.pump.omnipod.o5ctl.history

import app.aaps.pump.omnipod.dashctl.history.DashHistoryBolusType
import app.aaps.pump.omnipod.dashctl.history.DashHistoryInitialResult
import app.aaps.pump.omnipod.dashctl.history.DashHistoryResolvedResult
import app.aaps.pump.omnipod.dashctl.history.DashHistoryType
import app.aaps.pump.omnipod.dashctl.history.DashPodHistory
import app.aaps.pump.omnipod.dashctl.history.DashPodHistoryCodec
import app.aaps.pump.omnipod.dashctl.history.DashPodHistoryStore
import app.aaps.pump.omnipod.dashctl.session.DashActiveCommand
import app.aaps.pump.omnipod.dashctl.session.DashCommandConfirmation
import app.aaps.pump.omnipod.dashctl.session.DashCommandKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Omnipod 5 pod history (step 6 of the O5 port). The O5 plugin keeps its history in the `dashctl`
 * [DashPodHistory] with its own store (on the iPhone its own user defaults key), as the plan says.
 *
 * Upstream `O5HistoryTest` and `ConvertersTest` test the Room entity and its converters of the Android
 * O5 history. Here there is no Room: each upstream case is mapped onto the same promise of the shared
 * history and its codec.
 */
class O5PodHistoryTest {

    private class MemoryStore : DashPodHistoryStore {
        var bytes: ByteArray? = null
        override fun load(): ByteArray? = bytes
        override fun save(bytes: ByteArray) {
            this.bytes = bytes
        }
    }

    private val store = MemoryStore()
    private val history = DashPodHistory(store) { NOW }

    private fun command(kind: DashCommandKind, at: Long, units: Double? = null, rate: Double? = null, minutes: Int? = null, basalCorrection: Boolean = false) =
        DashActiveCommand(
            sequence = 1, kind = kind, historyId = 0L, statusCountAtCreation = 0L, sent = true,
            requestedBolusUnits = units, tempBasalRate = rate, tempBasalMinutes = minutes, createdAtMs = at, basalCorrection = basalCorrection
        )

    /** Upstream `mapper preserves shared bolus records and history fields`. */
    @Test
    fun `a bolus record keeps its type amount and results`() {
        history.nextBolusIsSmb = true
        val smb = command(DashCommandKind.BOLUS, at = NOW - 1_000, units = 0.35)
        history.onCommandSent(smb)
        history.onCommandDecided(smb, DashCommandConfirmation.SUCCESS, NOW)

        val record = history.recentRecords().single()
        assertEquals(DashHistoryType.SET_BOLUS, record.type)
        assertEquals(DashHistoryBolusType.SMB, record.bolusType)
        assertEquals(0.35, record.bolusUnits)
        assertEquals(DashHistoryInitialResult.SENT, record.initialResult)
        assertEquals(DashHistoryResolvedResult.SUCCESS, record.resolvedResult)
        assertEquals(NOW, record.resolvedAtMs)
    }

    /** Upstream `mapper preserves shared temp basal and basal profile records`. */
    @Test
    fun `temp basal and basal profile records keep their values`() {
        val temp = command(DashCommandKind.TEMP_BASAL, at = NOW - 2_000, rate = 0.45, minutes = 30)
        val profile = command(DashCommandKind.BASAL_PROGRAM, at = NOW - 1_000)
        history.onCommandSent(temp)
        history.onCommandSent(profile)

        val records = history.recentRecords()
        assertEquals(listOf(DashHistoryType.SET_BASAL_PROFILE, DashHistoryType.SET_TEMPORARY_BASAL), records.map { it.type })
        assertEquals(0.45, records[1].tempBasalRate)
        assertEquals(30, records[1].tempBasalMinutes)
        assertNull(records[0].bolusType)
    }

    /** Upstream `unresolved and failed records are not successful`. */
    @Test
    fun `unresolved and failed records are not successful`() {
        val open = command(DashCommandKind.BOLUS, at = NOW - 3_000, units = 1.0)
        val denied = command(DashCommandKind.TEMP_BASAL, at = NOW - 2_000, rate = 0.0, minutes = 30)
        val notSent = command(DashCommandKind.BOLUS, at = NOW - 1_000, units = 0.5)
        history.onCommandSent(open)
        history.onCommandSent(denied)
        history.onCommandDecided(denied, DashCommandConfirmation.DENIED, NOW)
        history.onCommandDecided(notSent, DashCommandConfirmation.SENDING_FAILURE, NOW)

        assertTrue(history.recentRecords().none { it.isSuccess() })
        assertEquals(DashHistoryInitialResult.FAILURE_SENDING, history.recentRecords().first().initialResult)
    }

    /** Upstream `history creates a record with the shared bolus type`. */
    @Test
    fun `a basal correction bolus is recorded with its own type`() {
        history.onCommandSent(command(DashCommandKind.BOLUS, at = NOW - 1_000, units = 0.05, basalCorrection = true))

        assertEquals(DashHistoryBolusType.BASAL_CORRECTION, history.recentRecords().single().bolusType)
    }

    /** Upstream `history reads shared records by id and in lists`: here by time, newest first. */
    @Test
    fun `records are read after a time newest first`() {
        history.onCommandSent(command(DashCommandKind.BOLUS, at = NOW - 3_000, units = 1.0))
        history.onCommandSent(command(DashCommandKind.STOP_TEMP_BASAL, at = NOW - 2_000))
        history.onCommandSent(command(DashCommandKind.RESUME_DELIVERY, at = NOW - 1_000))

        assertEquals(listOf(NOW - 1_000, NOW - 2_000), history.recordsAfter(NOW - 2_500).map { it.createdAtMs })
    }

    /** Upstream `ConvertersTest`: the stored form reads back the same after a restart. */
    @Test
    fun `the stored history reads back the same after a restart`() {
        history.nextBolusIsSmb = false
        val bolus = command(DashCommandKind.BOLUS, at = NOW - 2_000, units = 2.0)
        history.onCommandSent(bolus)
        history.onCommandDecided(bolus, DashCommandConfirmation.SUCCESS, NOW - 1_000)
        history.addActivationStep(DashHistoryType.INITIALIZE_POD, success = false)

        val reloaded = DashPodHistory(store) { NOW }

        assertEquals(history.recentRecords(), reloaded.recentRecords())
        assertEquals(history.recentRecords(), DashPodHistoryCodec.decode(store.bytes!!).sortedByDescending { it.createdAtMs })
        assertFalse(reloaded.recentRecords().first().isSuccess(), "the failed activation part stays failed")
    }

    private companion object {

        const val NOW = 1_800_000_000_000L
    }
}
