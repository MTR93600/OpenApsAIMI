package app.aaps.pump.omnipod.dashctl.ios.store

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ptr
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFBooleanFalse
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRetain

/**
 * A Keychain query or attribute set, built as a real `CFDictionary`.
 *
 * Do not give the Keychain a Kotlin `Map` through `CFBridgingRetain`: the `kSec*` keys and a Kotlin
 * `true` do not become Core Foundation objects that way, and every `SecItem*` call answers
 * `errSecParam` (-50). The pod state and the O5 registration data were never stored because of that.
 * `AppleKeychain` in `:implementation` had the same bug (issue 5185) and is fixed the same way; this
 * is a copy so that no module dependency is added.
 *
 * Use it once and call [close] in a `finally`.
 */
@OptIn(ExperimentalForeignApi::class)
class KeychainQuery {

    private val dict: CFMutableDictionaryRef? = CFDictionaryCreateMutable(
        kCFAllocatorDefault, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr
    )
    private val bridged = mutableListOf<COpaquePointer?>()

    /** For values that are already Core Foundation objects: the `kSec*` constants. */
    fun put(key: COpaquePointer?, value: COpaquePointer?): KeychainQuery = apply { CFDictionaryAddValue(dict, key, value) }

    /** For a yes/no value, as `kCFBooleanTrue` or `kCFBooleanFalse`. */
    fun putBoolean(key: COpaquePointer?, value: Boolean): KeychainQuery = put(key, if (value) kCFBooleanTrue else kCFBooleanFalse)

    /** For Kotlin values (strings, `NSData`), which have to cross into Core Foundation first. */
    fun putBridged(key: COpaquePointer?, value: Any): KeychainQuery = apply {
        val retained = CFBridgingRetain(value)
        bridged += retained
        CFDictionaryAddValue(dict, key, retained)
    }

    fun dictionary(): CFDictionaryRef? = dict

    /** Gives back the bridged values and the dictionary. */
    fun close() {
        bridged.forEach { CFRelease(it) }
        bridged.clear()
        CFRelease(dict)
    }

    companion object {

        /** iOS `errSecInteractionNotAllowed`: the item is there but the phone is locked (before the first unlock). */
        const val STATUS_LOCKED = -25308

        /** Builds a query, gives it to [block] and always closes it. */
        inline fun <T> use(build: KeychainQuery.() -> Unit, block: (CFDictionaryRef?) -> T): T {
            val query = KeychainQuery()
            return try {
                query.build()
                block(query.dictionary())
            } finally {
                query.close()
            }
        }
    }
}
