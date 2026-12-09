package app.aaps.pump.omnipod.o5ctl.ui

import android.annotation.SuppressLint
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.stringResource
import app.aaps.pump.omnipod.o5ctl.O5Strings

/**
 * The certificate web page on Android: a `WebView` with the web message listener of milos/o5
 * `O5CredentialWebViewScreen`, the original of the iPhone bridge ([O5CertificateBridge]):
 * - `WebViewCompat.addWebMessageListener` named [O5CertificateBridge.BRIDGE_NAME], for the origin
 *   [O5CertificateBridge.ALLOWED_ORIGIN] only (Android makes the bridge object nowhere else);
 * - only string messages reach [onMessage];
 * - a failed load of the main frame reaches [onError]: no network ([O5PageError.Network]) for the
 *   host lookup, connect, I/O and timeout errors, as upstream, anything else [O5PageError.Other].
 *   A failed sub resource never stops the page.
 *
 * Use it as the `page` of [O5CertificateImportPage]. A spinner shows until the first load ends. On a
 * WebView with no web message listener (very old) it says so through [onError]; the manual import
 * ([O5CertificateStoreScreen]) is the fallback.
 *
 * Not tested on a phone.
 */
@SuppressLint("SetJavaScriptEnabled") // The certificate page needs JavaScript; messages come only from its origin.
@Composable
fun AndroidO5CertificateWebView(
    url: String,
    onMessage: (String) -> Unit,
    onError: (O5PageError) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnMessage by rememberUpdatedState(onMessage)
    val currentOnError by rememberUpdatedState(onError)
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
        LaunchedEffect(Unit) { currentOnError(O5PageError.Other("This WebView cannot pass the certificate to the app (no web message listener). Update Android System WebView, or import the certificate by hand.")) }
        return
    }
    var loading by remember { mutableStateOf(true) }
    Box(modifier = modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                            if (newProgress >= 100) loading = false
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun onReceivedError(view: WebView?, request: WebResourceRequest, error: WebResourceError) {
                            if (!request.isForMainFrame) return
                            loading = false
                            val message = error.description.toString()
                            currentOnError(
                                when (error.errorCode) {
                                    ERROR_HOST_LOOKUP, ERROR_CONNECT, ERROR_IO, ERROR_TIMEOUT -> O5PageError.Network(message)
                                    else                                                   -> O5PageError.Other(message)
                                }
                            )
                        }
                    }
                    WebViewCompat.addWebMessageListener(this, O5CertificateBridge.BRIDGE_NAME, setOf(O5CertificateBridge.ALLOWED_ORIGIN)) { _, message, _, isMainFrame, _ ->
                        if (isMainFrame && message.type == WebMessageCompat.TYPE_STRING) message.data?.let { currentOnMessage(it) }
                    }
                    loadUrl(url)
                }
            },
            onRelease = { webView ->
                WebViewCompat.removeWebMessageListener(webView, O5CertificateBridge.BRIDGE_NAME)
                webView.stopLoading()
                webView.webChromeClient = null
                webView.webViewClient = WebViewClient()
                webView.destroy()
            }
        )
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
