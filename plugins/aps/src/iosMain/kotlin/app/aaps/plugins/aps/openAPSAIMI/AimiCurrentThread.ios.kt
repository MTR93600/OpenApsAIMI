package app.aaps.plugins.aps.openAPSAIMI

import platform.Foundation.NSThread

/**
 * iOS half of [aimiCurrentThread], on `NSThread`.
 *
 * Kotlin/Native gives a new Kotlin object for every read of `NSThread.currentThread`. `==` is
 * `isEqual:`, which for an `NSThread` is true for the same thread, so callers must use `==`.
 */
internal actual fun aimiCurrentThread(): Any = NSThread.currentThread
