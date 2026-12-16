package app.aaps.plugins.libre3.identity

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.base64EncodedStringWithOptions
import platform.Foundation.create
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecItemUpdate
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * One Libre 3 slot, stored as a single Keychain item.
 *
 * The item is `AfterFirstUnlockThisDeviceOnly`. iOS then leaves it out of iCloud and out of a
 * device backup, and it stays readable after the first unlock of a boot so a background read can
 * still load the pairing. `WhenUnlocked` would refuse that read while the phone is locked.
 *
 * `SecItemUpdate` replaces the bytes in place. Deleting and adding again would drop the previous
 * pairing when the add then failed.
 *
 * The query is built as a `CFDictionary`. A Kotlin `Map` bridged with `CFBridgingRetain` boxes the
 * `kSec*` constants, and SecItem answers `errSecParam` (-50) for every call. The app's own Keychain
 * wrapper already hit that, and nothing was stored.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class, ExperimentalEncodingApi::class)
internal class Libre3KeychainVault(private val account: String) : Libre3PrefsVault {

    override fun load(): Result<String?> {
        val read = read()
        return when (read.status) {
            errSecSuccess ->
                read.text?.let { Result.success(it) }
                    ?: Result.failure(IllegalStateException("OSStatus ${read.status}"))
            errSecItemNotFound -> Result.success(null)
            else -> Result.failure(IllegalStateException("OSStatus ${read.status}"))
        }
    }

    override fun store(text: String): Boolean {
        val data = text.toNSData() ?: return false
        val updated = write(data, update = true)
        if (updated == errSecSuccess) return true
        if (updated != errSecItemNotFound) return false
        return write(data, update = false) == errSecSuccess
    }

    override fun delete(): Boolean {
        val status = deleteItem()
        return status == errSecSuccess || status == errSecItemNotFound
    }

    /**
     * The status of the same query [load] uses.
     *
     * A test host has no Keychain, so the status there is "not available" rather than success. It
     * must not be `errSecParam` (-50): that status means the query itself is malformed, and a
     * malformed query never stores anything.
     */
    fun probeStatus(): Int = read().status

    private fun read(): Read = memScoped {
        val query = SecQuery()
        try {
            query.put(kSecClass, kSecClassGenericPassword)
            query.putBridged(kSecAttrService, SERVICE)
            query.putBridged(kSecAttrAccount, account)
            query.put(kSecReturnData, kCFBooleanTrue)
            val result = alloc<CFTypeRefVar>()
            val status = SecItemCopyMatching(query.dictionary(), result.ptr)
            val text = if (status == errSecSuccess) {
                (CFBridgingRelease(result.value) as? NSData)?.toText()
            } else {
                null
            }
            Read(status, text)
        } finally {
            query.close()
        }
    }

    private fun write(data: NSData, update: Boolean): Int {
        val query = SecQuery()
        val changes = SecQuery()
        return try {
            query.put(kSecClass, kSecClassGenericPassword)
            query.putBridged(kSecAttrService, SERVICE)
            query.putBridged(kSecAttrAccount, account)
            changes.putBridged(kSecValueData, data)
            changes.put(kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
            if (update) {
                SecItemUpdate(query.dictionary(), changes.dictionary())
            } else {
                query.put(kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
                query.putBridged(kSecValueData, data)
                SecItemAdd(query.dictionary(), null)
            }
        } finally {
            query.close()
            changes.close()
        }
    }

    private fun deleteItem(): Int {
        val query = SecQuery()
        return try {
            query.put(kSecClass, kSecClassGenericPassword)
            query.putBridged(kSecAttrService, SERVICE)
            query.putBridged(kSecAttrAccount, account)
            SecItemDelete(query.dictionary())
        } finally {
            query.close()
        }
    }

    private class Read(val status: Int, val text: String?)

    /**
     * A `CFDictionary` under construction, and the bridged values it owns.
     *
     * [putBridged] hands a Kotlin value to Core Foundation with a +1 retain. The dictionary retains
     * it too, so [close] gives that first reference back.
     */
    private class SecQuery {
        private val dict: CFMutableDictionaryRef? = CFDictionaryCreateMutable(
            kCFAllocatorDefault, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr,
        )
        private val bridged = mutableListOf<COpaquePointer?>()

        fun put(key: COpaquePointer?, value: COpaquePointer?) = CFDictionaryAddValue(dict, key, value)

        fun putBridged(key: COpaquePointer?, value: Any) {
            val retained = CFBridgingRetain(value)
            bridged += retained
            CFDictionaryAddValue(dict, key, retained)
        }

        fun dictionary(): CFDictionaryRef? = dict

        fun close() {
            bridged.forEach { CFRelease(it) }
            bridged.clear()
            CFRelease(dict)
        }
    }

    private fun String.toNSData(): NSData? =
        NSData.create(base64EncodedString = Base64.encode(encodeToByteArray()), options = 0u)

    private fun NSData.toText(): String? = try {
        Base64.decode(base64EncodedStringWithOptions(0u)).decodeToString()
    } catch (_: IllegalArgumentException) {
        null
    }

    private companion object {
        /** Separate from the service the app uses for its own encryption key. */
        const val SERVICE = "app.aaps.plugins.libre3.prefs"
    }
}
