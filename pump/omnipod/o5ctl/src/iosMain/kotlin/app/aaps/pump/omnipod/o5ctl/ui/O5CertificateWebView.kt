package app.aaps.pump.omnipod.o5ctl.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.stringResource
import app.aaps.pump.omnipod.o5ctl.O5Strings
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.readValue
import platform.CoreGraphics.CGRectZero
import platform.Foundation.NSError
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKScriptMessage
import platform.WebKit.WKScriptMessageHandlerProtocol
import platform.WebKit.WKUserContentController
import platform.WebKit.WKUserScript
import platform.WebKit.WKUserScriptInjectionTime
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.darwin.NSObject

/**
 * The certificate web page on iOS: a `WKWebView` in a Compose `UIKitView`, with the bridge of
 * [O5CertificateBridge] (the iOS form of the Android web message listener of milos/o5
 * `O5CredentialWebViewScreen`):
 * - a `WKScriptMessageHandler` named [O5CertificateBridge.BRIDGE_NAME];
 * - [O5CertificateBridge.SHIM_SCRIPT] as a `WKUserScript` at document start, main frame only;
 * - each message goes through [O5CertificateBridge.acceptMessage] (main frame, exact origin, string
 *   only) before [onMessage] sees it;
 * - a failed load of the main frame goes through [O5CertificateBridge.mainFrameError] to [onError].
 *   `WKWebView` reports only main frame loads to its navigation delegate, so a failed sub resource
 *   never stops the page, as upstream.
 *
 * Use it as the `page` of [O5CertificateImportPage]. A spinner shows until the first load ends.
 *
 * Not tested on a phone: the page may need something `WKWebView` does differently from the Android
 * WebView (risk R2 of the plan). The manual import ([O5CertificateStoreScreen]) is the fallback.
 */
@OptIn(ExperimentalForeignApi::class)
@Composable
fun O5CertificateWebView(
    url: String,
    onMessage: (String) -> Unit,
    onError: (O5PageError) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnMessage by rememberUpdatedState(onMessage)
    val currentOnError by rememberUpdatedState(onError)
    var loading by remember { mutableStateOf(true) }
    val bridge = remember {
        O5WebBridge(
            onMessage = { currentOnMessage(it) },
            onError = { currentOnError(it) },
            onLoaded = { loading = false },
        )
    }
    val webView = remember {
        val configuration = WKWebViewConfiguration()
        configuration.userContentController.addUserScript(
            WKUserScript(
                source = O5CertificateBridge.SHIM_SCRIPT,
                injectionTime = WKUserScriptInjectionTime.WKUserScriptInjectionTimeAtDocumentStart,
                forMainFrameOnly = true
            )
        )
        configuration.userContentController.addScriptMessageHandler(bridge, O5CertificateBridge.BRIDGE_NAME)
        WKWebView(frame = CGRectZero.readValue(), configuration = configuration).also { view ->
            view.navigationDelegate = bridge
            NSURL.URLWithString(url)?.let { view.loadRequest(NSURLRequest.requestWithURL(it)) }
        }
    }
    DisposableEffect(webView) {
        onDispose {
            // The content controller holds the handler strongly: remove it, or the page and the bridge stay.
            webView.stopLoading()
            webView.navigationDelegate = null
            webView.configuration.userContentController.removeScriptMessageHandlerForName(O5CertificateBridge.BRIDGE_NAME)
            webView.configuration.userContentController.removeAllUserScripts()
        }
    }

    Box(modifier = modifier) {
        UIKitView(factory = { webView }, modifier = Modifier.fillMaxSize())
        if (loading) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)
            ) {
                CircularProgressIndicator()
                Text(stringResource(O5Strings.omnipod_5_certificate_loading))
            }
        }
    }
}

/** The message handler and the navigation delegate of [O5CertificateWebView]. Runs on the main thread. */
@OptIn(ExperimentalForeignApi::class)
private class O5WebBridge(
    private val onMessage: (String) -> Unit,
    private val onError: (O5PageError) -> Unit,
    private val onLoaded: () -> Unit,
) : NSObject(), WKScriptMessageHandlerProtocol, WKNavigationDelegateProtocol {

    override fun userContentController(userContentController: WKUserContentController, didReceiveScriptMessage: WKScriptMessage) {
        if (didReceiveScriptMessage.name != O5CertificateBridge.BRIDGE_NAME) return
        val frame = didReceiveScriptMessage.frameInfo
        val origin = frame.securityOrigin
        val text = O5CertificateBridge.acceptMessage(
            isMainFrame = frame.mainFrame,
            scheme = origin.protocol,
            host = origin.host,
            port = origin.port.toInt(),
            body = didReceiveScriptMessage.body
        ) ?: return
        onMessage(text)
    }

    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, didFinishNavigation: WKNavigation?) {
        onLoaded()
    }

    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, didFailProvisionalNavigation: WKNavigation?, withError: NSError) {
        failed(withError)
    }

    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, didFailNavigation: WKNavigation?, withError: NSError) {
        failed(withError)
    }

    private fun failed(error: NSError) {
        onLoaded()
        O5CertificateBridge.mainFrameError(
            isMainFrame = true,
            domain = error.domain,
            code = error.code,
            message = error.localizedDescription
        )?.let(onError)
    }
}
