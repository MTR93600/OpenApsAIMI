package app.aaps.pump.omnipod.o5ctl.ui

/**
 * The rules of the certificate web page bridge, as pure functions so they are tested on every
 * platform. The page loads in a web view; when the user is done it calls
 * `aapsKeymanagerBridge.postMessage(text)` with the certificate JSON.
 *
 * Ported from milos/o5 `ui/O5CredentialWebViewScreen.kt` (`BRIDGE_NAME`, `ALLOWED_ORIGIN_RULES`,
 * `O5CredentialWebViewClient`). Upstream uses the Android `WebViewCompat.addWebMessageListener`, which
 * makes the bridge object for the allowed origin and takes string messages. iOS `WKWebView` has no
 * such call, so the iOS page (`O5CertificatePage`, iosMain) builds the same thing:
 * - a `WKScriptMessageHandler` named [BRIDGE_NAME];
 * - [SHIM_SCRIPT], injected at document start in the main frame only, which defines
 *   `window.aapsKeymanagerBridge.postMessage(s)` and forwards to
 *   `window.webkit.messageHandlers.aapsKeymanagerBridge.postMessage(s)`;
 * - [acceptMessage]: a message is taken only from the main frame, only from exactly [ALLOWED_ORIGIN]
 *   (`https`, host `api.osaid-keymanager.org`, default port), and only when it is a string.
 *
 * Main frame network errors are shown as upstream does ([mainFrameError]).
 */
object O5CertificateBridge {

    /** The name the page uses for the bridge. Upstream `BRIDGE_NAME`. */
    const val BRIDGE_NAME = "aapsKeymanagerBridge"

    /** The only origin that may send messages. Upstream `ALLOWED_ORIGIN_RULES`. */
    const val ALLOWED_ORIGIN = "https://api.osaid-keymanager.org"

    /**
     * The page the certificate screen opens. Same address as the Android string `omnipod_5_login`
     * (upstream milos/o5). The root of [ALLOWED_ORIGIN] alone answers "not found". The page is on
     * [ALLOWED_ORIGIN], so its bridge messages are taken.
     */
    const val START_URL = "$ALLOWED_ORIGIN/o5/aaps/start"

    private const val ALLOWED_SCHEME = "https"
    private const val ALLOWED_HOST = "api.osaid-keymanager.org"
    private const val HTTPS_DEFAULT_PORT = 443

    /**
     * The JavaScript put into the main frame at document start. It defines the bridge object only on
     * a page of [ALLOWED_ORIGIN] (Android makes the object only there too) and never replaces one that
     * is there already. The native side checks the origin again for each message ([acceptMessage]).
     */
    val SHIM_SCRIPT: String = """
        (function () {
            if (window.location.origin !== "$ALLOWED_ORIGIN") return;
            if (window.$BRIDGE_NAME) return;
            var handler = window.webkit && window.webkit.messageHandlers && window.webkit.messageHandlers.$BRIDGE_NAME;
            if (!handler) return;
            Object.defineProperty(window, "$BRIDGE_NAME", {
                value: Object.freeze({
                    postMessage: function (message) { handler.postMessage(message); }
                }),
                writable: false,
                configurable: false
            });
        })();
    """.trimIndent()

    /**
     * The text of a bridge message, or null when it must be dropped: not from the main frame, not
     * from exactly [ALLOWED_ORIGIN], or not a string. [scheme], [host] and [port] are the security
     * origin of the frame that sent it (`WKSecurityOrigin`: `protocol`, `host`, `port`; port 0 means
     * the default port of the scheme). Scheme and host are compared without case, as browsers do.
     */
    fun acceptMessage(isMainFrame: Boolean, scheme: String?, host: String?, port: Int, body: Any?): String? {
        if (!isMainFrame) return null
        if (!isAllowedOrigin(scheme, host, port)) return null
        return body as? String
    }

    /** True for exactly `https://api.osaid-keymanager.org` (default port). */
    fun isAllowedOrigin(scheme: String?, host: String?, port: Int): Boolean =
        scheme.equals(ALLOWED_SCHEME, ignoreCase = true) &&
            host.equals(ALLOWED_HOST, ignoreCase = true) &&
            (port == 0 || port == HTTPS_DEFAULT_PORT)

    /**
     * What a failed page load means, upstream `O5CredentialWebViewClient.onReceivedError`: nothing for
     * a frame that is not the main frame (a sub resource does not stop the page); [O5PageError.Network]
     * for the errors that mean "no internet" (upstream: host lookup, connect, IO, timeout); else
     * [O5PageError.Other].
     *
     * The codes are the iOS `NSURLErrorDomain` codes. A cancelled load ([URL_CANCELLED], a new
     * navigation took its place) is not an error: null.
     */
    fun mainFrameError(isMainFrame: Boolean, domain: String?, code: Long, message: String): O5PageError? {
        if (!isMainFrame) return null
        if (domain == URL_ERROR_DOMAIN && code == URL_CANCELLED) return null
        return if (domain == URL_ERROR_DOMAIN && code in NETWORK_ERROR_CODES) O5PageError.Network(message) else O5PageError.Other(message)
    }

    /** `NSURLErrorDomain`. */
    const val URL_ERROR_DOMAIN = "NSURLErrorDomain"

    /** `NSURLErrorCancelled`. */
    const val URL_CANCELLED = -999L

    /**
     * The `NSURLErrorDomain` codes that mean the network is not there: timed out (-1001), cannot find
     * host (-1003), cannot connect to host (-1004), connection lost (-1005), DNS lookup failed
     * (-1006), not connected to the internet (-1009), roaming off (-1018), call is active (-1019),
     * data not allowed (-1020). The same group as the Android codes upstream picks.
     */
    val NETWORK_ERROR_CODES: Set<Long> = setOf(-1001L, -1003L, -1004L, -1005L, -1006L, -1009L, -1018L, -1019L, -1020L)
}

/** A failed load of the certificate page. Upstream `O5CertificateNetworkException` and `IOException`. */
sealed class O5PageError {

    abstract val message: String

    /** No internet: the screen explains that the certificate needs the internet once. */
    data class Network(override val message: String) : O5PageError()

    data class Other(override val message: String) : O5PageError()
}
