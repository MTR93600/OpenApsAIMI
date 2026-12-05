package app.aaps.pump.omnipod.o5ctl.ui

import app.aaps.pump.omnipod.o5ctl.O5Strings
import app.aaps.pump.omnipod.o5ctl.comm.pair.O5RegistrationData
import app.aaps.pump.omnipod.o5ctl.comm.pair.O5RegistrationData.O5RegistrationSource
import app.aaps.pump.omnipod.o5ctl.store.FakeVault
import app.aaps.pump.omnipod.o5ctl.store.O5RegistrationStore
import app.aaps.pump.omnipod.o5ctl.util.JavaBase64
import app.aaps.pump.omnipod.o5ctl.util.NoLogger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * [O5CredentialImportModel]: the cases of milos/o5 `O5CredentialImportViewModelTest` (one test each,
 * same names), with an in-memory vault instead of a mocked `SecureO5RegistrationStorage`, plus the
 * JSON import, the web message and the pod state refresh. Every test cleans the process-wide
 * [O5RegistrationData] registry, as upstream.
 */
class O5CredentialImportModelTest {

    private val vault = FakeVault()
    private val store = O5RegistrationStore(NoLogger, vault)
    private var activePod = false

    private fun newModel() = O5CredentialImportModel(store) { activePod }

    private fun packedCredential(controllerId: Long): String {
        val privB64 = JavaBase64.encode(byteArrayOf(1, 2, 3, 4))
        val pubB64 = JavaBase64.encode(byteArrayOf(5, 6, 7, 8))
        return "$controllerId|$privB64|$pubB64||"
    }

    private fun storedIds(): List<Long> = vault.stored?.let { O5RegistrationStore.decode(it).map { e -> e.controllerId } }.orEmpty()

    @BeforeTest
    @AfterTest
    fun clearRegistrationData() {
        O5RegistrationData.allValues.forEach { O5RegistrationData.remove(it.controllerId) }
    }

    @Test
    fun `importCurrentInput fails with a helpful message when the input is blank`() {
        val model = newModel()
        model.onInputChanged("   ")

        model.importCurrentInput()

        assertEquals(O5ImportResult.Failure(O5Strings.omnipod_5_certificate_import_paste_first), model.importResult.value)
    }

    @Test
    fun `importCurrentInput fails when the certificate string is malformed`() {
        val model = newModel()
        model.onInputChanged("not a valid certificate string")

        model.importCurrentInput()

        assertIs<O5ImportResult.Failure>(model.importResult.value)
    }

    @Test
    fun `importCurrentInput fails when certificate JSON misses a required key`() {
        val model = newModel()
        model.onInputChanged("""{"controllerId":"1","privateKey":"a","publicKey":"b","intermediateCA":"c"}""")

        model.importCurrentInput()

        assertEquals(O5ImportResult.Failure(O5Strings.omnipod_5_certificate_import_parse_error), model.importResult.value)
    }

    @Test
    fun `importCurrentInput fails when certificate JSON has a null required key`() {
        val model = newModel()
        model.onInputChanged("""{"controllerId":"1","privateKey":null,"publicKey":"b","intermediateCA":"c","tlsCertificate":"d"}""")

        model.importCurrentInput()

        assertEquals(O5ImportResult.Failure(O5Strings.omnipod_5_certificate_import_parse_error), model.importResult.value)
    }

    @Test
    fun `importCurrentInput installs and persists and reports success for a well-formed certificate`() {
        val model = newModel()
        val controllerId = 99887766L
        model.onInputChanged(packedCredential(controllerId))

        model.importCurrentInput()

        assertEquals(O5ImportResult.Success(controllerId), model.importResult.value)
        assertEquals("", model.inputText.value)
        assertTrue(O5RegistrationData.contains(controllerId))
        assertEquals(listOf(controllerId), storedIds())
        assertEquals("IMPORTED", O5RegistrationStore.decode(vault.stored!!).single().sourceName)
    }

    @Test
    fun `importCurrentInput updates installedCredentials after a successful import`() {
        val model = newModel()
        val controllerId = 55443322L
        model.onInputChanged(packedCredential(controllerId))

        model.importCurrentInput()

        assertEquals(listOf(InstalledCredentialRow(controllerId, O5RegistrationSource.IMPORTED)), model.installedCredentials.value)
    }

    @Test
    fun `onInputChanged updates inputText and clears a stale import result`() {
        val model = newModel()
        model.onInputChanged("not valid")
        model.importCurrentInput()
        assertNotEquals<O5ImportResult>(O5ImportResult.None, model.importResult.value)

        model.onInputChanged("something new")

        assertEquals("something new", model.inputText.value)
        assertEquals(O5ImportResult.None, model.importResult.value)
    }

    @Test
    fun `removeCredential removes from the registry and persisted storage then refreshes the list`() {
        val model = newModel()
        val controllerId = 11223344L
        model.onInputChanged(packedCredential(controllerId))
        model.importCurrentInput()
        assertEquals(1, model.installedCredentials.value.size)

        model.removeCredential(controllerId)

        assertFalse(O5RegistrationData.contains(controllerId))
        assertEquals(emptyList(), model.installedCredentials.value)
        assertEquals(emptyList(), storedIds())
    }

    @Test
    fun `removeCredential does not remove when there is an active pod`() {
        val model = newModel()
        val controllerId = 11223344L
        model.onInputChanged(packedCredential(controllerId))
        model.importCurrentInput()
        activePod = true

        model.removeCredential(controllerId)

        assertTrue(O5RegistrationData.contains(controllerId))
        assertEquals(1, model.installedCredentials.value.size)
        assertEquals(O5ImportResult.RemoveBlocked, model.importResult.value)
        assertEquals(listOf(controllerId), storedIds())
        assertFalse(model.canRemoveCertificate.value)
    }

    // Not upstream tests.

    @Test
    fun theOmnipodKitJsonIsImportedAndANumberControllerIdIsTakenAsText() {
        val model = newModel()
        model.onInputChanged(
            """ {"controllerId":4660,"privateKey":"0102","publicKey":"0304","intermediateCA":"AQI=","tlsCertificate":"AwQ="} """
        )

        model.importCurrentInput()

        assertEquals(O5ImportResult.Success(4660L), model.importResult.value)
        assertEquals("0102", O5RegistrationData.get(4660L)?.privateKeyHex)
        assertEquals(listOf(4660L), storedIds())
    }

    @Test
    fun brokenJsonIsAParseError() {
        val model = newModel()
        model.onInputChanged("""{"controllerId":"1", """)

        model.importCurrentInput()

        assertEquals(O5ImportResult.Failure(O5Strings.omnipod_5_certificate_import_parse_error), model.importResult.value)
    }

    @Test
    fun aWebMessageImportsTheSameWayAndSaysIfItWorked() {
        val model = newModel()

        assertFalse(model.importFromWebMessage("  "))
        assertEquals(O5ImportResult.Failure(O5Strings.omnipod_5_certificate_import_empty), model.importResult.value)
        assertFalse(model.importFromWebMessage("{}"))
        assertTrue(model.importFromWebMessage(packedCredential(77L)))
        assertEquals(O5ImportResult.Success(77L), model.importResult.value)
    }

    @Test
    fun anErrorWithoutAMessageShowsTheUnexpectedText() {
        val model = newModel()

        model.importError(IllegalStateException())
        assertEquals(O5ImportResult.Failure(O5Strings.omnipod_5_certificate_import_unexpected), model.importResult.value)

        model.importError(IllegalStateException("boom"))
        assertEquals(O5ImportResult.Failure(null, "boom"), model.importResult.value)
    }

    @Test
    fun theRemoveBlockedMessageGoesAwayWhenThePodIsGone() {
        val model = newModel()
        model.onInputChanged(packedCredential(5L))
        model.importCurrentInput()
        activePod = true
        model.removeCredential(5L)
        assertEquals(O5ImportResult.RemoveBlocked, model.importResult.value)

        activePod = false
        model.refreshPodState()

        assertTrue(model.canRemoveCertificate.value)
        assertEquals(O5ImportResult.None, model.importResult.value)
    }

    @Test
    fun theControllerIdIsShownAsUpstreamShowsIt() {
        assertEquals("0x0012AB34", formatControllerId(0x0012AB34L))
        assertEquals("0xFFFFFFFE", formatControllerId(0xFFFFFFFEL))
    }
}
