package app.aaps.pump.omnipod.o5ctl.ui

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.pump.omnipod.o5ctl.O5Strings
import app.aaps.pump.omnipod.o5ctl.comm.pair.O5RegistrationData
import app.aaps.pump.omnipod.o5ctl.comm.pair.O5RegistrationData.O5RegistrationSource
import app.aaps.pump.omnipod.o5ctl.store.O5RegistrationStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The controller id as upstream shows it: `0x` and 8 upper case hex digits (upstream `formatControllerId`). */
fun formatControllerId(controllerId: Long): String =
    "0x" + (controllerId and 0xFFFFFFFFL).toString(16).uppercase().padStart(8, '0')

/** One row of the list of installed certificates. */
data class InstalledCredentialRow(
    val controllerId: Long,
    val source: O5RegistrationSource
)

/** Result of the last certificate action, so the screen can show a message. Upstream `ImportResult`. */
sealed class O5ImportResult {

    object None : O5ImportResult()

    object RemoveBlocked : O5ImportResult()

    data class Success(val controllerId: Long) : O5ImportResult()

    /** [text] is a text of this module; [message] a text from elsewhere (an exception), shown as it is. */
    data class Failure(val text: TextRef?, val message: String? = null) : O5ImportResult()
}

/**
 * The model of the Omnipod 5 certificate screens: import a certificate, list and remove the installed
 * ones. Takes either format, told apart by the first character of the trimmed text:
 * - `{`: the `.o5keypair` JSON object of OmnipodKit's `toJSON()` (`controllerId`, `privateKey`,
 *   `publicKey`, `intermediateCA`, `tlsCertificate`), see [O5RegistrationData.fromJsonMap];
 * - anything else: the packed `"controllerId|priv|pub|ica|tls"` text, see
 *   [O5RegistrationData.installPacked].
 *
 * It has nothing to do with dosing: it only manages which certificates [O5RegistrationData] knows.
 *
 * Ported from milos/o5 `pump/omnipod/omnipod5/.../ui/O5CredentialImportViewModel.kt`. The same rules in
 * the same order. Differences required by common code:
 * - a plain class with [StateFlow]s, not an Android `ViewModel`;
 * - the JSON is read with kotlinx.serialization instead of `org.json`. As `optString`, a number value
 *   is taken as its text and a JSON null counts as missing;
 * - the texts are [TextRef]s of [O5Strings] instead of `rh.gs(...)` strings;
 * - "is a pod active" is [hasActivePod], read again by [refreshPodState] (upstream watches the pod
 *   state preference). Upstream asks `activationProgress == COMPLETED`.
 */
class O5CredentialImportModel(
    private val store: O5RegistrationStore,
    private val hasActivePod: () -> Boolean,
) {

    private val _inputText = MutableStateFlow("")
    val inputText: StateFlow<String> = _inputText.asStateFlow()

    private val _importResult = MutableStateFlow<O5ImportResult>(O5ImportResult.None)
    val importResult: StateFlow<O5ImportResult> = _importResult.asStateFlow()

    private val _installedCredentials = MutableStateFlow<List<InstalledCredentialRow>>(emptyList())
    val installedCredentials: StateFlow<List<InstalledCredentialRow>> = _installedCredentials.asStateFlow()

    private val _canRemoveCertificate = MutableStateFlow(!hasActivePod())
    val canRemoveCertificate: StateFlow<Boolean> = _canRemoveCertificate.asStateFlow()

    init {
        refreshInstalledCredentials()
    }

    /** Reads [hasActivePod] again. A "remove blocked" message goes away once removing is allowed. */
    fun refreshPodState() {
        val canRemove = !hasActivePod()
        _canRemoveCertificate.value = canRemove
        if (canRemove && _importResult.value == O5ImportResult.RemoveBlocked) {
            _importResult.value = O5ImportResult.None
        }
    }

    fun onInputChanged(text: String) {
        _inputText.value = text
        if (_importResult.value != O5ImportResult.None) {
            _importResult.value = O5ImportResult.None
        }
    }

    /**
     * Imports the current [inputText] (see the class KDoc). On success the certificate is also stored
     * ([O5RegistrationStore.persistEntry]) and the input is cleared. On a failure the input stays, so
     * the user can correct it.
     */
    fun importCurrentInput() {
        val text = _inputText.value.trim()
        if (text.isEmpty()) {
            _importResult.value = O5ImportResult.Failure(O5Strings.omnipod_5_certificate_import_paste_first)
            return
        }
        importText(text)
    }

    /**
     * Imports a certificate the certificate web page sent through the message bridge, or the text of a
     * file. The same path as a paste. True when a certificate was installed.
     */
    fun importFromWebMessage(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            _importResult.value = O5ImportResult.Failure(O5Strings.omnipod_5_certificate_import_empty)
            return false
        }
        importText(trimmed)
        return _importResult.value is O5ImportResult.Success
    }

    fun importError(throwable: Throwable) {
        val message = throwable.message
        _importResult.value =
            if (message != null) O5ImportResult.Failure(null, message)
            else O5ImportResult.Failure(O5Strings.omnipod_5_certificate_import_unexpected)
    }

    private fun importText(text: String) {
        val controllerId = if (text.startsWith("{")) importJsonCredential(text) else importPackedCredential(text)
        if (controllerId == null) {
            _importResult.value = O5ImportResult.Failure(O5Strings.omnipod_5_certificate_import_parse_error)
            return
        }

        val installed = O5RegistrationData.get(controllerId)
        if (installed == null) {
            _importResult.value = O5ImportResult.Failure(O5Strings.omnipod_5_certificate_import_unexpected)
            return
        }

        store.persistEntry(installed, O5RegistrationSource.IMPORTED)
        _importResult.value = O5ImportResult.Success(controllerId)
        _inputText.value = ""
        refreshInstalledCredentials()
    }

    /** The JSON form; the controller id, or null when the text is not such a JSON object. */
    private fun importJsonCredential(text: String): Long? {
        val json = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (e: Exception) {
            null
        } ?: return null
        val map = REQUIRED_JSON_KEYS.associateWith { key -> json[key]?.let { optString(it) } }
        val data = O5RegistrationData.fromJsonMap(map) ?: return null
        O5RegistrationData.install(data, O5RegistrationSource.IMPORTED)
        return data.controllerId
    }

    /** `org.json` `optString` of a present value: null for JSON null, the text of a primitive, else the JSON text. */
    private fun optString(element: JsonElement): String? = when (element) {
        is JsonNull      -> null
        is JsonPrimitive -> element.content
        else             -> element.toString()
    }

    /** The packed form; the controller id, or null when it did not install. */
    private fun importPackedCredential(text: String): Long? {
        val controllerId = parseControllerIdFromPacked(text)
        val ok = O5RegistrationData.installPacked(text)
        return controllerId.takeIf { ok }
    }

    /** Removes a certificate from the registry and from the store. Refused while a pod is active. */
    fun removeCredential(controllerId: Long) {
        refreshPodState()
        if (hasActivePod()) {
            _importResult.value = O5ImportResult.RemoveBlocked
            return
        }
        O5RegistrationData.remove(controllerId)
        store.removeEntry(controllerId)
        _importResult.value = O5ImportResult.None
        refreshInstalledCredentials()
    }

    private fun refreshInstalledCredentials() {
        _installedCredentials.value = O5RegistrationData.allValues.mapNotNull { data ->
            O5RegistrationData.source(data.controllerId)?.let { source -> InstalledCredentialRow(data.controllerId, source) }
        }
    }

    private fun parseControllerIdFromPacked(packed: String): Long? = packed.substringBefore("|").toLongOrNull()

    private companion object {

        /** The keys of OmnipodKit's `O5RegistrationData.toJSON()`. */
        val REQUIRED_JSON_KEYS = listOf("controllerId", "privateKey", "publicKey", "intermediateCA", "tlsCertificate")
    }
}
