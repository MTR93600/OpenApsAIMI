package app.aaps.pump.omnipod.o5ctl.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [O5CertificateBridge]: which bridge messages are taken (main frame, exactly
 * `https://api.osaid-keymanager.org`, strings only), and the page errors of milos/o5
 * `O5CredentialWebViewClientTest` (main frame network errors ask for the internet; sub resource errors
 * do not stop the page; other errors keep the normal failure flow), with the iOS error codes.
 */
class O5CertificateBridgeTest {

    private fun accept(isMainFrame: Boolean = true, scheme: String? = "https", host: String? = "api.osaid-keymanager.org", port: Int = 0, body: Any? = "{}") =
        O5CertificateBridge.acceptMessage(isMainFrame, scheme, host, port, body)

    @Test
    fun aStringFromTheMainFrameOfTheAllowedOriginIsTaken() {
        assertEquals("{\"controllerId\":\"1\"}", accept(body = "{\"controllerId\":\"1\"}"))
        assertEquals("{}", accept(port = 443))
        assertEquals("{}", accept(scheme = "HTTPS", host = "API.OSAID-KEYMANAGER.ORG"))
    }

    @Test
    fun theStartPageIsTheKeymanagerStartPageOnTheAllowedOrigin() {
        assertEquals("https://api.osaid-keymanager.org/o5/aaps/start", O5CertificateBridge.START_URL)
        assertTrue(O5CertificateBridge.START_URL.startsWith(O5CertificateBridge.ALLOWED_ORIGIN + "/"))
    }

    @Test
    fun aMessageFromAnotherFrameIsDropped() {
        assertNull(accept(isMainFrame = false))
    }

    @Test
    fun aMessageFromAnyOtherOriginIsDropped() {
        assertNull(accept(scheme = "http"))
        assertNull(accept(scheme = null))
        assertNull(accept(host = "osaid-keymanager.org"))
        assertNull(accept(host = "evil.api.osaid-keymanager.org"))
        assertNull(accept(host = "api.osaid-keymanager.org.evil.com"))
        assertNull(accept(host = "api.osaid-keymanager.org."))
        assertNull(accept(host = ""))
        assertNull(accept(host = null))
        assertNull(accept(port = 8443))
        assertNull(accept(port = 80))
        assertNull(accept(scheme = "file", host = ""))
    }

    @Test
    fun onlyStringsAreTaken() {
        assertNull(accept(body = null))
        assertNull(accept(body = 42))
        assertNull(accept(body = mapOf("controllerId" to "1")))
        assertNull(accept(body = listOf("{}")))
    }

    @Test
    fun theShimDefinesTheBridgeOnlyOnTheAllowedOriginAndForwardsToTheHandler() {
        val script = O5CertificateBridge.SHIM_SCRIPT
        assertTrue(script.contains("window.location.origin !== \"https://api.osaid-keymanager.org\""), script)
        assertTrue(script.contains("window.webkit.messageHandlers.aapsKeymanagerBridge"), script)
        assertTrue(script.contains("\"aapsKeymanagerBridge\""), script)
        assertTrue(script.contains("handler.postMessage(message)"), script)
    }

    /** Upstream `main page network errors request the internet dialog`, with the iOS codes. */
    @Test
    fun mainPageNetworkErrorsAskForTheInternet() {
        for (code in listOf(-1001L, -1003L, -1004L, -1005L, -1006L, -1009L, -1018L, -1019L, -1020L)) {
            val error = O5CertificateBridge.mainFrameError(true, O5CertificateBridge.URL_ERROR_DOMAIN, code, "Page load failed")
            assertEquals(O5PageError.Network("Page load failed"), error, "code $code")
        }
    }

    /** Upstream `subresource errors do not interrupt the certificate page`. */
    @Test
    fun subResourceErrorsDoNotStopThePage() {
        assertNull(O5CertificateBridge.mainFrameError(false, O5CertificateBridge.URL_ERROR_DOMAIN, -1003L, "Page load failed"))
    }

    /** Upstream `other page errors keep the normal failure flow`: a TLS failure is not "no internet". */
    @Test
    fun otherPageErrorsKeepTheNormalFailureFlow() {
        val tls = O5CertificateBridge.mainFrameError(true, O5CertificateBridge.URL_ERROR_DOMAIN, -1200L, "Page load failed")
        assertIs<O5PageError.Other>(tls)
        assertEquals("Page load failed", tls.message)
        assertIs<O5PageError.Other>(O5CertificateBridge.mainFrameError(true, "WebKitErrorDomain", -1009L, "x"))
    }

    /** A load that a new navigation cancelled is not an error. */
    @Test
    fun aCancelledLoadIsNotAnError() {
        assertNull(O5CertificateBridge.mainFrameError(true, O5CertificateBridge.URL_ERROR_DOMAIN, O5CertificateBridge.URL_CANCELLED, "cancelled"))
    }
}
