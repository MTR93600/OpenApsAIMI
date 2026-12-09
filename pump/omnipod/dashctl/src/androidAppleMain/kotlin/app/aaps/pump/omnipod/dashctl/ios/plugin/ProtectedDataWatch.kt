package app.aaps.pump.omnipod.dashctl.ios.plugin

/**
 * Calls [onAvailable] each time the protected data of the phone can be read again, and returns the
 * function that stops the watch.
 *
 * iPhone: `UIApplicationProtectedDataDidBecomeAvailable`. iOS may start the app before the first unlock
 * (Bluetooth state restoration), when the Keychain cannot be read yet.
 * Android: nothing to watch. The app is not direct boot aware, so it never runs before the first
 * unlock, and the Keystore keys of the pod need no user authentication.
 */
expect fun watchProtectedDataAvailable(onAvailable: () -> Unit): () -> Unit
