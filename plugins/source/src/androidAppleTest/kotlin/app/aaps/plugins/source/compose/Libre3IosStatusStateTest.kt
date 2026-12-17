package app.aaps.plugins.source.compose

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.libre3.Libre3CommLog
import app.aaps.plugins.libre3.Libre3WarmupState
import app.aaps.plugins.libre3.nfc.Libre3NfcFailure
import app.aaps.plugins.source.Libre3NfcAvailability
import app.aaps.plugins.source.Libre3NfcScanHook
import app.aaps.plugins.source.Libre3NfcScanOutcome
import app.aaps.plugins.source.Libre3ScanAside
import app.aaps.plugins.source.SourceStrings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The iPhone Libre 3 status card, NFC banner and log lines. No driver and no Bluetooth.
 * Runs on the JVM host and on the iOS simulator. No test name may contain a comma.
 */
class Libre3IosStatusStateTest {

    @Test
    fun theCardMasksTheSerialAndTheAddress() {
        val ui = Libre3IosStatusState.assemble(
            input(
                production = slot(
                    serial = "0D00012ABC",
                    mac = "AA:BB:CC:DD:EE:FF",
                    phase = Libre3WarmupState.Phase.READY,
                    sessionUp = true,
                ),
            ),
        )
        assertEquals("***2ABC", ui.production.maskedSerial)
        assertEquals("***EE:FF", ui.production.maskedMac)
        assertTrue(ui.production.hasSensor)
        assertFalse(ui.production.maskedSerial.contains("0D00012ABC"))
        assertFalse(ui.production.maskedMac.contains("AA:BB"))
        assertEquals(Libre3WarmupState.Phase.READY, ui.production.phase)
        assertEquals(SourceStrings.libre3_phase_ready, ui.production.phaseLabel)
        assertEquals(SourceStrings.libre3_slot_production_short, ui.production.title)
        assertTrue(ui.production.sessionUp)
        assertNull(ui.production.countdown)
    }

    @Test
    fun warmUpShowsTheCountdownAndAFailureKeepsItsMessage() {
        val warming = Libre3IosStatusState.assemble(
            input(
                production = slot(
                    phase = Libre3WarmupState.Phase.WARMING,
                    remainingMs = 90_000L,
                ),
            ),
        )
        assertEquals("01:30", warming.production.countdown)
        assertEquals(SourceStrings.libre3_phase_warming, warming.production.phaseLabel)

        val failed = Libre3IosStatusState.assemble(
            input(
                production = slot(
                    phase = Libre3WarmupState.Phase.FAILED,
                    message = "the sensor refused the session",
                ),
            ),
        )
        assertEquals(Libre3SlotKind.PRODUCTION, failed.production.kind)
        assertEquals("the sensor refused the session", failed.production.message)
        assertNull(failed.production.countdown)
        assertEquals(SourceStrings.libre3_phase_failed, failed.production.phaseLabel)
    }

    @Test
    fun anEmptySlotSaysThereIsNoSensor() {
        val ui = Libre3IosStatusState.assemble(input(production = slot()))
        assertFalse(ui.production.hasSensor)
        assertEquals("none", ui.production.maskedSerial)
        assertEquals("none", ui.production.maskedMac)
        assertEquals(Libre3WarmupState.Phase.IDLE, ui.production.phase)
    }

    @Test
    fun aPreSoakSlotIsSeparateFromTheSensorThatFeedsTheLoop() {
        val ui = Libre3IosStatusState.assemble(
            input(
                production = slot(serial = "PROD1234", phase = Libre3WarmupState.Phase.READY, sessionUp = true),
                staging = slot(
                    kind = Libre3SlotKind.STAGING,
                    serial = "SOAK9876",
                    phase = Libre3WarmupState.Phase.WARMING,
                    remainingMs = 60_000L,
                ),
            ),
        )
        assertEquals(Libre3SlotKind.STAGING, ui.staging?.kind)
        assertEquals(SourceStrings.libre3_slot_staging_short, ui.staging?.title)
        assertEquals("***9876", ui.staging?.maskedSerial)
        assertEquals("01:00", ui.staging?.countdown)
        assertEquals("***1234", ui.production.maskedSerial)
    }

    @Test
    fun missingPairingFilesBecomeABanner() {
        val ui = Libre3IosStatusState.assemble(
            input(
                tablesBlockedReason = "this build does not ship the files the pairing needs: phone_cert.bin, phase5.bin",
            ),
        )
        val banner = ui.tablesBanner
        assertIs<TextRef.Named>(banner)
        assertEquals("libre3_ios_tables_blocked", banner.name)
        assertEquals(listOf("phone_cert.bin, phase5.bin"), banner.args)
    }

    @Test
    fun aDriverMessageHidesAnAddressBeforeItIsShown() {
        val ui = Libre3IosStatusState.assemble(
            input(
                production = slot(
                    phase = Libre3WarmupState.Phase.FAILED,
                    message = "link lost AA:BB:CC:DD:EE:FF",
                ),
            ),
        )
        val message = ui.production.message
        assertNotNull(message)
        assertTrue(message.contains("***EE:FF"))
        assertFalse(message.contains("AA:BB:CC:DD:EE:FF"))
    }

    @Test
    fun noNfcReaderMeansTheScanIsUnavailable() {
        val ui = Libre3IosStatusState.assemble(input(nfcHook = null))
        assertFalse(ui.nfc.available)
        assertEquals(SourceStrings.libre3_ios_nfc_unavailable, ui.nfc.reason)
        assertFalse(ui.pluginStarted)
    }

    @Test
    fun aReaderThatCanScanClearsTheBanner() {
        val hook = object : Libre3NfcScanHook {
            override fun availability() = Libre3NfcAvailability(available = true, reason = null)
            override fun startScan(onFinished: (Libre3NfcScanOutcome) -> Unit) = Unit
        }
        val nfc = Libre3IosStatusState.nfc(hook)
        assertTrue(nfc.available)
        assertNull(nfc.reason)
    }

    @Test
    fun aReaderThatCannotScanKeepsItsOwnReason() {
        val reason = SourceStrings.libre3_nfc_link_lost
        val hook = object : Libre3NfcScanHook {
            override fun availability() = Libre3NfcAvailability(available = false, reason = reason)
            override fun startScan(onFinished: (Libre3NfcScanOutcome) -> Unit) = Unit
        }
        val nfc = Libre3IosStatusState.nfc(hook)
        assertFalse(nfc.available)
        assertEquals(reason, nfc.reason)
    }

    @Test
    fun aScanFailurePicksTheMatchingSentenceAndAStoredSerialIsMasked() {
        val failed = Libre3IosStatusState.noticeFor(Libre3NfcScanOutcome.Failed(Libre3NfcFailure.NOT_A_LIBRE3_SENSOR))
        assertEquals(SourceStrings.libre3_nfc_not_a_sensor, (failed as Libre3ScanNotice.Failed).text)

        val stored = Libre3IosStatusState.noticeFor(Libre3NfcScanOutcome.Stored(serial = "0D00012ABC", generation = 1))
        val notice = stored as Libre3ScanNotice.Stored
        assertEquals("***2ABC", notice.maskedSerial)
        assertEquals(SourceStrings.libre3_family_plus, notice.family)
        assertFalse(notice.maskedSerial.contains("0D00012ABC"))

        val unavailable = Libre3IosStatusState.noticeFor(Libre3NfcScanOutcome.Unavailable)
        assertEquals(SourceStrings.libre3_ios_nfc_unavailable, (unavailable as Libre3ScanNotice.Failed).text)
        val saved = Libre3IosStatusState.noticeForAside(Libre3ScanAside.SENSOR_SAVED)
        assertEquals(SourceStrings.libre3_plugin_stopped_sensor_saved, (saved as Libre3ScanNotice.Failed).text)
        val presoak = Libre3IosStatusState.noticeForAside(Libre3ScanAside.PLUGIN_STOPPED)
        assertEquals(SourceStrings.libre3_plugin_stopped, (presoak as Libre3ScanNotice.Failed).text)
        val loop = Libre3IosStatusState.noticeForAside(Libre3ScanAside.STAGING_IS_PRODUCTION)
        assertEquals(SourceStrings.libre3_staging_is_production, (loop as Libre3ScanNotice.Failed).text)
    }

    @Test
    fun warmUpUsesTheEndTimeWhenTheDriverGivesNoRemainder() {
        val now = 1_700_000_000_000L
        val ui = Libre3IosStatusState.assemble(
            input(
                nowMs = now,
                production = slot(
                    phase = Libre3WarmupState.Phase.WARMING,
                    endsAtEpochMs = now + 90_000L,
                ),
            ),
        )
        assertEquals("01:30", ui.production.countdown)
    }

    @Test
    fun aRunningSensorShowsHowMuchLifeIsLeft() {
        val now = 1_700_000_000_000L
        val day = 24L * 60L * 60L * 1000L
        val hour = 60L * 60L * 1000L
        val wearMinutes = 14 * 24 * 60
        val remaining = 2 * day + 4 * hour
        val ui = Libre3IosStatusState.assemble(
            input(
                nowMs = now,
                production = slot(
                    phase = Libre3WarmupState.Phase.READY,
                    serial = "PROD1234",
                    activatedAtMs = now - (14 * day - remaining),
                    wearDurationMinutes = wearMinutes,
                ),
            ),
        )
        val left = ui.production.lifeLeft
        assertIs<TextRef.Named>(left)
        assertEquals("libre3_status_life_left", left.name)
        assertEquals(listOf(2, 4), left.args)
        assertNull(ui.production.lifeNote)
    }

    @Test
    fun theLastTwelveHoursAreMarkedAsTheEndOfLife() {
        val now = 1_700_000_000_000L
        val hour = 60L * 60L * 1000L
        val ui = Libre3IosStatusState.assemble(
            input(
                nowMs = now,
                production = slot(
                    activatedAtMs = now - (14L * 24L * hour - 6L * hour),
                    wearDurationMinutes = 14 * 24 * 60,
                ),
            ),
        )
        assertEquals(SourceStrings.libre3_status_end_of_life, ui.production.lifeNote)
        assertTrue(ui.production.lifeNoteWarning)
        val left = ui.production.lifeLeft
        assertIs<TextRef.Named>(left)
        assertEquals("libre3_status_life_left_hours", left.name)
    }

    @Test
    fun aSensorPastItsEndSaysItHasEnded() {
        val now = 1_700_000_000_000L
        val day = 24L * 60L * 60L * 1000L
        val ui = Libre3IosStatusState.assemble(
            input(
                nowMs = now,
                production = slot(
                    activatedAtMs = now - 15 * day,
                    wearDurationMinutes = 14 * 24 * 60,
                ),
            ),
        )
        assertNull(ui.production.lifeLeft)
        assertEquals(SourceStrings.libre3_status_sensor_ended, ui.production.lifeNote)
        assertTrue(ui.production.lifeNoteWarning)
    }

    @Test
    fun theFirstTwelveHoursAreMarkedAsEarlyLife() {
        val now = 1_700_000_000_000L
        val hour = 60L * 60L * 1000L
        val ui = Libre3IosStatusState.assemble(
            input(
                nowMs = now,
                production = slot(
                    activatedAtMs = now - 2 * hour,
                    wearDurationMinutes = 14 * 24 * 60,
                ),
            ),
        )
        assertEquals(SourceStrings.libre3_status_early_life, ui.production.lifeNote)
        assertFalse(ui.production.lifeNoteWarning)
        val left = ui.production.lifeLeft
        assertIs<TextRef.Named>(left)
        assertEquals("libre3_status_life_left", left.name)
    }

    @Test
    fun lessThanOneHourIsShownInMinutes() {
        val now = 1_700_000_000_000L
        val minute = 60L * 1000L
        val ui = Libre3IosStatusState.assemble(
            input(
                nowMs = now,
                production = slot(
                    activatedAtMs = now - 20 * minute,
                    wearDurationMinutes = 60,
                ),
            ),
        )
        val left = ui.production.lifeLeft
        assertIs<TextRef.Named>(left)
        assertEquals("libre3_status_life_left_minutes", left.name)
        assertEquals(listOf(40), left.args)
    }

    @Test
    fun anUnknownStartShowsNoLifeLine() {
        val ui = Libre3IosStatusState.assemble(input(production = slot(activatedAtMs = 0L)))
        assertNull(ui.production.lifeLeft)
        assertNull(ui.production.lifeNote)
    }

    @Test
    fun logLinesKeepTheLevelAndTheScrubbedText() {
        val log = Libre3CommLog()
        val now = 1_700_000_000_000L
        log.add(now, "I", "link AA:BB:CC:DD:EE:FF up")
        val lines = log.lines(now)
        val shown = Libre3IosStatusState.formatLogLine(lines.single())
        assertTrue(shown.matches(Regex("""\d{2}:\d{2}:\d{2}\.\d{3} I link \*\*\*EE:FF up""")))
        assertFalse(shown.contains("AA:BB:CC:DD:EE:FF"))

        val ui = Libre3IosStatusState.assemble(input(logLines = lines, nowMs = now))
        assertEquals(listOf(shown), ui.logLines)
    }

    private fun input(
        pluginStarted: Boolean = false,
        production: Libre3SlotInput = slot(),
        staging: Libre3SlotInput? = null,
        tablesBlockedReason: String? = null,
        nfcHook: Libre3NfcScanHook? = null,
        logLines: List<Libre3CommLog.Line> = emptyList(),
        nowMs: Long = 1_700_000_000_000L,
    ) = Libre3IosStatusInput(
        pluginStarted = pluginStarted,
        production = production,
        staging = staging,
        tablesBlockedReason = tablesBlockedReason,
        nfcHook = nfcHook,
        logLines = logLines,
        nowMs = nowMs,
    )

    private fun slot(
        kind: Libre3SlotKind = Libre3SlotKind.PRODUCTION,
        phase: Libre3WarmupState.Phase = Libre3WarmupState.Phase.IDLE,
        sessionUp: Boolean = false,
        serial: String? = null,
        mac: String? = null,
        message: String? = null,
        remainingMs: Long? = null,
        endsAtEpochMs: Long? = null,
        activatedAtMs: Long = 0L,
        wearDurationMinutes: Int? = null,
    ) = Libre3SlotInput(
        kind = kind,
        phase = phase,
        sessionUp = sessionUp,
        serial = serial,
        mac = mac,
        message = message,
        remainingMs = remainingMs,
        endsAtEpochMs = endsAtEpochMs,
        activatedAtMs = activatedAtMs,
        wearDurationMinutes = wearDurationMinutes,
    )
}
