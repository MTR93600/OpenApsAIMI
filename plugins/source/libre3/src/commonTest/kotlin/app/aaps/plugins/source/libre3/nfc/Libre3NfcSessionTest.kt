package app.aaps.plugins.source.libre3.nfc

import app.aaps.plugins.source.libre3.identity.Libre3IdentityStore
import app.aaps.plugins.source.libre3.identity.Libre3SensorIdentity
import app.aaps.plugins.source.libre3.libre3HexLower
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The whole NFC step with a fake tag. No radio, no `NfcAdapter`, no real settings file. Runs on every target, iOS too.
 *
 * The answers are the captured frames from the LibreCRKit tests at pin `a86b92f`.
 */
class Libre3NfcSessionTest {

    private companion object {

        const val FRESH_SENSOR = "00a50001000200010060541e020401040c0130525243393839415151ff17"
        const val RUNNING_SENSOR = "00a50001000200010060541e020401040c04305252433938394151c6ca"
        const val ACTIVATION_ANSWER = "00a50058f9b8df22cc3225ec7200000000ad06"
        const val TEST_RECEIVER_ID = 0x6F0D8378

        /** One second after the pinned vector time, because the sensor is sent `now - 1`. */
        const val NOW_MS = 1_777_216_509_000L

        /** Answer of a sensor that was already running when it was taken over. */
        const val TAKEOVER_ANSWER = "00a50058f9b8df22cc02bafbbbfc2bee698e6e"

        /** The NFC uid of the fake tag. */
        val TAG_ID = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
    }

    /** Remembers what was written and how many times, so the order of the steps can be checked. */
    private class FakeStore(
        private val storeWrites: Boolean = true,
        private val receiverIdFails: Boolean = false,
    ) : Libre3IdentityStore {

        var saved: Libre3SensorIdentity? = null
        var saveCount = 0

        override fun receiverId(): Int {
            check(!receiverIdFails) { "the receiver id of this phone could not be stored" }
            return TEST_RECEIVER_ID
        }

        override fun saveIdentityAndWait(identity: Libre3SensorIdentity): Boolean {
            saved = identity
            saveCount++
            return storeWrites
        }
    }

    /** Answers a fixed list of frames and keeps every frame that was sent to it. */
    private class FakeTag(private vararg val answers: String) : Libre3NfcTag, Libre3NfcTransceiver {

        override val id = TAG_ID
        val sent = mutableListOf<String>()
        private var index = 0

        override suspend fun <T> connected(block: suspend (Libre3NfcTransceiver) -> T): T = block(this)

        override suspend fun transceive(frame: ByteArray): ByteArray {
            sent.add(frame.libre3HexLower())
            if (index >= answers.size) throw Libre3NfcException("the fake tag has no answer left")
            return answers[index++].chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        }
    }

    private fun session(store: Libre3IdentityStore) = Libre3NfcSession(store, nowMs = { NOW_MS })

    private fun vetoedSession(store: Libre3IdentityStore, veto: (String) -> Boolean) =
        Libre3NfcSession({ store }, nowMs = { NOW_MS }, veto = veto)

    /** A scan that the user agreed to, for this tag and to start a new sensor. */
    private suspend fun Libre3NfcSession.agreedScan(tag: Libre3NfcTag): Libre3NfcScanResult =
        assertIs<Libre3NfcOutcome.Stored>(scan(tag, Libre3NfcConsent(TAG_ID, activate = true))).result

    private fun failureOf(result: Result<*>): Libre3NfcFailure = assertIs<Libre3NfcException>(result.exceptionOrNull()).failure

    /** One step further the PIN would be replaced already, and the store would have dropped the other slot's keys. */
    @Test
    fun aVetoedSensorIsRefusedBeforeTheActivationCommandIsSent() = runTest {
        val store = FakeStore()
        val tag = FakeTag(FRESH_SENSOR, ACTIVATION_ANSWER)

        val thrown = assertFailsWith<Libre3NfcException> { vetoedSession(store) { true }.agreedScan(tag) }

        assertEquals(Libre3NfcFailure.SAME_SENSOR_OTHER_SLOT, thrown.failure)
        // Only the patch info frame went out, and nothing was written.
        assertEquals(listOf("02a17a"), tag.sent)
        assertEquals(0, store.saveCount)
        assertNull(store.saved)
    }

    @Test
    fun theVetoIsAskedWithTheSerialReadFromTheSensor() = runTest {
        val store = FakeStore()
        val asked = mutableListOf<String>()

        vetoedSession(store) { serial -> asked.add(serial); false }.agreedScan(FakeTag(FRESH_SENSOR, ACTIVATION_ANSWER))

        assertEquals(listOf("0RRC989AQ"), asked)
        assertEquals(1, store.saveCount)
    }

    /** A screen where the user changes the slot in the middle of a scan must not read one file and write the other. */
    @Test
    fun theStoreIsAskedForOncePerScan() = runTest {
        val store = FakeStore()
        var supplied = 0

        Libre3NfcSession({ supplied++; store }, nowMs = { NOW_MS }).agreedScan(FakeTag(FRESH_SENSOR, ACTIVATION_ANSWER))

        assertEquals(1, supplied)
    }

    @Test
    fun aFreshSensorGetsTheActivateCommand() = runTest {
        val tag = FakeTag(FRESH_SENSOR, ACTIVATION_ANSWER)

        val result = session(FakeStore()).agreedScan(tag)

        assertEquals("02a17a", tag.sent[0])
        assertEquals(Libre3NfcUids.CMD_ACTIVATE, result.commandUsed)
        assertEquals("02a07afc2bee6978830d6fb471", tag.sent[1])
    }

    @Test
    fun aRunningSensorGetsTheSwitchReceiverCommandNeverTheActivateCommand() = runTest {
        val tag = FakeTag(RUNNING_SENSOR, ACTIVATION_ANSWER)

        val result = session(FakeStore()).agreedScan(tag)

        assertEquals(Libre3NfcUids.CMD_SWITCH_RECEIVER, result.commandUsed)
        assertEquals("02a87afc2bee6978830d6fb471", tag.sent[1])
    }

    @Test
    fun everyFrameCarriesTheManufacturerCode() = runTest {
        val tag = FakeTag(FRESH_SENSOR, ACTIVATION_ANSWER)

        session(FakeStore()).agreedScan(tag)

        tag.sent.forEach { frame -> assertEquals("7a", frame.substring(4, 6)) }
    }

    @Test
    fun theSensorIsStoredWithItsAddressPinAndWarmupBeforeBluetoothIsAllowed() = runTest {
        val store = FakeStore()

        val result = session(store).agreedScan(FakeTag(FRESH_SENSOR, ACTIVATION_ANSWER))

        val saved = assertNotNull(store.saved)
        assertEquals(1, store.saveCount)
        assertEquals("0RRC989AQ", saved.serialNumber)
        assertEquals("CC:22:DF:B8:F9:58", saved.bleAddress)
        assertEquals("3225ec72", saved.blePin.libre3HexLower())
        assertEquals(60, saved.warmupMinutes)
        assertEquals(21600, saved.wearDurationMinutes)
        assertEquals(1, saved.generation)
        assertEquals(NOW_MS, saved.activatedAtMs)
        assertTrue(result.readyForBle)
    }

    /**
     * The sensor answered with 0x69ee2bfc, which is 1777216508 seconds since 1970. The scan time here would push each
     * sample of a sensor that is days old into the future.
     */
    @Test
    fun aSensorTakenOverKeepsItsOwnActivationTime() = runTest {
        val store = FakeStore()

        val result = session(store).agreedScan(FakeTag(RUNNING_SENSOR, TAKEOVER_ANSWER))

        assertEquals(1_777_216_508L, result.activation.activationEpochSeconds)
        assertEquals(1_777_216_508_000L, assertNotNull(store.saved).activatedAtMs)
        assertNotEquals(NOW_MS, assertNotNull(store.saved).activatedAtMs)
    }

    @Test
    fun aSensorActivatedNowUsesThePhoneClock() = runTest {
        val store = FakeStore()

        val result = session(store).agreedScan(FakeTag(FRESH_SENSOR, ACTIVATION_ANSWER))

        assertEquals(0L, result.activation.activationEpochSeconds)
        assertEquals(NOW_MS, assertNotNull(store.saved).activatedAtMs)
    }

    /** NOW_MS is 1777216509000, so the time on the wire is 1777216508, the pinned vector. */
    @Test
    fun theSensorIsGivenATimeOneSecondBehindThePhoneClock() = runTest {
        val tag = FakeTag(FRESH_SENSOR, ACTIVATION_ANSWER)

        session(FakeStore()).agreedScan(tag)

        assertEquals("02a07afc2bee6978830d6fb471", tag.sent[1])
    }

    /**
     * The receiver id is read before the tag is touched, so a phone that cannot store its id sends nothing, and no
     * sensor is bound to an id that could not be made again.
     */
    @Test
    fun nothingIsSentWhenThisPhoneCannotStoreItsReceiverId() = runTest {
        val store = FakeStore(receiverIdFails = true)
        val tag = FakeTag(FRESH_SENSOR, ACTIVATION_ANSWER)

        assertFailsWith<Libre3NfcException> { session(store).agreedScan(tag) }

        assertTrue(tag.sent.isEmpty())
        assertEquals(0, store.saveCount)
    }

    @Test
    fun bluetoothStaysBlockedWhenTheSensorCouldNotBeStored() = runTest {
        val result = session(FakeStore(storeWrites = false)).agreedScan(FakeTag(FRESH_SENSOR, ACTIVATION_ANSWER))

        assertFalse(result.readyForBle)
    }

    @Test
    fun eachFailureCarriesAReasonTheScreenCanTranslate() = runTest {
        val notASensor = runCatching { session(FakeStore()).agreedScan(FakeTag("000102030405060708090a0b0c0d0e0f")) }
        val brokenAnswer = runCatching { session(FakeStore()).agreedScan(FakeTag(FRESH_SENSOR, "00a50058f9b8df22cc")) }
        val phoneFailed = runCatching { session(FakeStore(receiverIdFails = true)).agreedScan(FakeTag(FRESH_SENSOR)) }

        assertEquals(Libre3NfcFailure.NOT_A_LIBRE3_SENSOR, failureOf(notASensor))
        assertEquals(Libre3NfcFailure.SENSOR_REFUSED, failureOf(brokenAnswer))
        assertEquals(Libre3NfcFailure.PHONE_STORAGE_FAILED, failureOf(phoneFailed))
    }

    /** Some other ISO 15693 tag, that answers something that is not a patch info frame. */
    @Test
    fun aTagThatIsNotALibre3StopsTheScanBeforeAnyActivationCommand() = runTest {
        val store = FakeStore()
        val tag = FakeTag("000102030405060708090a0b0c0d0e0f")

        assertFailsWith<Libre3NfcException> { session(store).agreedScan(tag) }

        assertEquals(1, tag.sent.size)
        assertEquals(0, store.saveCount)
    }

    @Test
    fun aBrokenActivationAnswerStoresNothing() = runTest {
        val store = FakeStore()

        assertFailsWith<Libre3NfcException> { session(store).agreedScan(FakeTag(FRESH_SENSOR, "00a50058f9b8df22cc")) }

        assertEquals(0, store.saveCount)
    }

    // ---- nothing is written without the user's yes for this tag ----

    @Test
    fun aNewSensorIsOnlyReadWithoutConsentAndNothingIsStored() = runTest {
        val store = FakeStore()
        val tag = FakeTag(FRESH_SENSOR, ACTIVATION_ANSWER)

        val outcome = assertIs<Libre3NfcOutcome.NeedsConsent>(session(store).scan(tag, consent = null))

        assertTrue(outcome.activate)
        assertContentEquals(TAG_ID, outcome.tagId)
        // Only the patch info was asked for: no activation command reached the sensor.
        assertEquals(listOf("02a17a"), tag.sent)
        assertEquals(0, store.saveCount)
    }

    @Test
    fun aRunningSensorIsNotTakenFromItsAppWithoutConsent() = runTest {
        val store = FakeStore()
        val tag = FakeTag(RUNNING_SENSOR, TAKEOVER_ANSWER)

        val outcome = assertIs<Libre3NfcOutcome.NeedsConsent>(session(store).scan(tag, consent = null))

        assertFalse(outcome.activate)
        assertEquals(listOf("02a17a"), tag.sent)
        assertEquals(0, store.saveCount)
    }

    @Test
    fun aYesForAnotherTagCountsAsNoYes() = runTest {
        val store = FakeStore()
        val tag = FakeTag(RUNNING_SENSOR, TAKEOVER_ANSWER)

        assertIs<Libre3NfcOutcome.NeedsConsent>(session(store).scan(tag, Libre3NfcConsent(ByteArray(8) { 9 }, activate = true)))

        assertEquals(listOf("02a17a"), tag.sent)
        assertEquals(0, store.saveCount)
    }

    @Test
    fun aYesToPairARunningSensorDoesNotStartANewOne() = runTest {
        val store = FakeStore()
        val tag = FakeTag(FRESH_SENSOR, ACTIVATION_ANSWER)

        val outcome = assertIs<Libre3NfcOutcome.NeedsConsent>(session(store).scan(tag, Libre3NfcConsent(TAG_ID, activate = false)))

        assertTrue(outcome.activate)
        assertEquals(listOf("02a17a"), tag.sent)
        assertEquals(0, store.saveCount)
    }

    @Test
    fun aYesToPairTakesOverARunningSensor() = runTest {
        val tag = FakeTag(RUNNING_SENSOR, TAKEOVER_ANSWER)

        val outcome = assertIs<Libre3NfcOutcome.Stored>(session(FakeStore()).scan(tag, Libre3NfcConsent(TAG_ID, activate = false)))

        assertEquals(Libre3NfcUids.CMD_SWITCH_RECEIVER, outcome.result.commandUsed)
        assertTrue(outcome.result.readyForBle)
    }
}
