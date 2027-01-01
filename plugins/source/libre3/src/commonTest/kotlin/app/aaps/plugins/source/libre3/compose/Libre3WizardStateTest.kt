package app.aaps.plugins.source.libre3.compose

import app.aaps.core.interfaces.source.SensorSlot
import app.aaps.plugins.source.libre3.Libre3ScanOutcome
import app.aaps.plugins.source.libre3.identity.Libre3SensorIdentity
import app.aaps.plugins.source.libre3.nfc.Libre3ActivationResponse
import app.aaps.plugins.source.libre3.nfc.Libre3NfcCommands
import app.aaps.plugins.source.libre3.nfc.Libre3NfcFailure
import app.aaps.plugins.source.libre3.nfc.Libre3NfcScanResult
import app.aaps.plugins.source.libre3.nfc.Libre3NfcUids
import app.aaps.plugins.source.libre3.nfc.Libre3PatchInfo
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The scan wizard: the user's yes goes only to the second scan, and only for the sensor the user was asked about. */
class Libre3WizardStateTest {

    private val tagA = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
    private val askA = Libre3ScanOutcome.NeedsConsent("SERIAL_A", activate = false, tagId = tagA)
    private val askB = Libre3ScanOutcome.NeedsConsent("SERIAL_B", activate = true, tagId = ByteArray(8) { 9 })

    @Test
    fun theFirstScanHasNoConsent() {
        val read = Libre3WizardState().next()
        assertEquals(Libre3WizardStep.READ, read.step)
        assertTrue(read.waitsForScan)
        assertNull(read.consent)
    }

    @Test
    fun theSecondScanHasTheConsentForTheSensorAsked() {
        val confirm = Libre3WizardState(Libre3WizardStep.READ).scanDone(askA)
        assertEquals(Libre3WizardStep.CONFIRM, confirm.step)
        assertNull(confirm.consent)
        assertFalse(confirm.waitsForScan)

        val write = confirm.next()
        val consent = assertNotNull(write.consent)
        assertContentEquals(tagA, consent.tagId)
        assertFalse(consent.activate)
        assertTrue(write.askBeforeLeaving)
    }

    @Test
    fun anotherSensorAtTheSecondScanIsAskedAboutAgain() {
        val write = Libre3WizardState(Libre3WizardStep.READ).scanDone(askA).next()
        val again = write.scanDone(askB)
        assertEquals(Libre3WizardStep.CONFIRM, again.step)
        assertTrue(again.otherSensor)
        assertEquals("SERIAL_B", again.asked?.serialNumber)
    }

    @Test
    fun aFailedScanStaysOnItsStepWithTheReason() {
        val read = Libre3WizardState(Libre3WizardStep.READ)
        assertEquals(Libre3ScanFailure.READ_FAILED, read.scanDone(Libre3ScanOutcome.Failed(Libre3NfcFailure.LINK_LOST)).failure)
        assertEquals(Libre3ScanFailure.NOT_ACTIVE, read.scanDone(Libre3ScanOutcome.NotActive).failure)
        assertEquals(Libre3WizardStep.READ, read.scanDone(Libre3ScanOutcome.NotActive).step)
        assertNull(read.scanDone(Libre3ScanOutcome.NotActive).scanStarted().failure)
    }

    @Test
    fun aStoredSensorEndsTheWizardOnlyWhenItCanBeReached() {
        val write = Libre3WizardState(Libre3WizardStep.READ).scanDone(askA).next()
        assertEquals(Libre3WizardStep.DONE, write.scanDone(stored(readyForBle = true)).step)
        val notStored = write.scanDone(stored(readyForBle = false))
        assertEquals(Libre3WizardStep.WRITE, notStored.step)
        assertEquals(Libre3ScanFailure.NOT_STORED, notStored.failure)
    }

    @Test
    fun backLeadsToTheStepBefore() {
        val write = Libre3WizardState(Libre3WizardStep.READ).scanDone(askA).next()
        assertEquals(Libre3WizardStep.CONFIRM, write.back().step)
        assertEquals(Libre3WizardStep.READ, write.back().back().step)
        assertEquals(Libre3WizardStep.PREPARE, write.back().back().back().step)
    }

    /** The wizard of a second sensor keeps its slot over each step, so its scans write into the second slot. */
    @Test
    fun theSlotOfASecondSensorStaysOverEachStep() {
        val write = Libre3WizardState(slot = SensorSlot.STAGING).next().scanDone(askA).next()
        assertEquals(SensorSlot.STAGING, write.slot)
        assertEquals(SensorSlot.STAGING, write.back().back().slot)
        assertEquals(SensorSlot.STAGING, write.scanDone(askB).slot)
    }

    private fun stored(readyForBle: Boolean): Libre3ScanOutcome.Stored {
        val identity = Libre3SensorIdentity("SERIAL_A", "AA:BB:CC:DD:EE:FF", byteArrayOf(1, 2, 3, 4), 42, 1, 60, 21600, 1L)
        return Libre3ScanOutcome.Stored(
            Libre3NfcScanResult(
                patchInfo = PATCH_INFO,
                commandUsed = Libre3NfcUids.CMD_SWITCH_RECEIVER,
                activation = ACTIVATION,
                identity = identity,
                readyForBle = readyForBle
            )
        )
    }

    private companion object {

        /** The captured frames of the LibreCRKit tests at pin `a86b92f`: a running sensor and its take-over answer. */
        val PATCH_INFO: Libre3PatchInfo = Libre3NfcCommands.parsePatchInfo(bytes("00a50001000200010060541e020401040c04305252433938394151c6ca"))
        val ACTIVATION: Libre3ActivationResponse = Libre3NfcCommands.parseActivationResponse(bytes("00a50058f9b8df22cc02bafbbbfc2bee698e6e"))

        fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}
