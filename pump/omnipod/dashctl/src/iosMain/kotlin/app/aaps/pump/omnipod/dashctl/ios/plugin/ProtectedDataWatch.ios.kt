package app.aaps.pump.omnipod.dashctl.ios.plugin

import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplicationProtectedDataDidBecomeAvailable

actual fun watchProtectedDataAvailable(onAvailable: () -> Unit): () -> Unit {
    val observer = NSNotificationCenter.defaultCenter.addObserverForName(
        name = UIApplicationProtectedDataDidBecomeAvailable, `object` = null, queue = null
    ) { _ -> onAvailable() }
    return { NSNotificationCenter.defaultCenter.removeObserver(observer) }
}
