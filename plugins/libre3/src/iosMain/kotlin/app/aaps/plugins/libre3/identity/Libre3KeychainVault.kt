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
import platform.CoreFoundation.kCFBooleanFalse
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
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
import platform.Security.kSecAttrSynchronizable
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

/**
 * One slot as a Keychain generic password, `AfterFirstUnlockThisDeviceOnly`, not synchronizable.
 *
 * The query is a `CFDictionary`. A bridged Kotlin map makes SecItem return `errSecParam` (-50).
 * `SecItemUpdate` replaces the bytes in place.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class Libre3KeychainVault(private val account: String) : Libre3PrefsVault {

    override fun load(): Result<String?> {
        val read = read()
        return when (read.status) {
            errSecSuccess -> Result.success(read.text ?: "")
            errSecItemNotFound -> Result.success(null)
            else -> Result.failure(IllegalStateException("OSStatus ${read.status}"))
        }
    }

    override fun store(text: String): Boolean {
        val data = text.toNSData() ?: return false
        val updated = update(data)
        if (updated == errSecSuccess) return true
        if (updated != errSecItemNotFound) return false
        return add(data) == errSecSuccess
    }

    override fun delete(): Boolean {
        val status = deleteItem()
        return status == errSecSuccess || status == errSecItemNotFound
    }

    /** Same query as [load]. `errSecParam` (-50) means the query itself is malformed. */
    fun probeStatus(): Int = read().status

    private fun read(): Read = memScoped {
        val query = SecQuery()
        try {
            identify(query)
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

    private fun update(data: NSData): Int {
        val query = SecQuery()
        val changes = SecQuery()
        return try {
            identify(query)
            protect(changes)
            changes.putBridged(kSecValueData, data)
            SecItemUpdate(query.dictionary(), changes.dictionary())
        } finally {
            query.close()
            changes.close()
        }
    }

    private fun add(data: NSData): Int {
        val query = SecQuery()
        return try {
            identify(query)
            protect(query)
            query.putBridged(kSecValueData, data)
            SecItemAdd(query.dictionary(), null)
        } finally {
            query.close()
        }
    }

    private fun deleteItem(): Int {
        val query = SecQuery()
        return try {
            identify(query)
            SecItemDelete(query.dictionary())
        } finally {
            query.close()
        }
    }

    private fun identify(query: SecQuery) {
        query.put(kSecClass, kSecClassGenericPassword)
        query.putBridged(kSecAttrService, SERVICE)
        query.putBridged(kSecAttrAccount, account)
    }

    private fun protect(query: SecQuery) {
        query.put(kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
        query.put(kSecAttrSynchronizable, kCFBooleanFalse)
    }

    private class Read(val status: Int, val text: String?)

    /** A `CFDictionary` and the bridged values it owns. [close] releases both. */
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
            bridged.forEach { pointer -> if (pointer != null) CFRelease(pointer) }
            bridged.clear()
            val held = dict
            if (held != null) CFRelease(held)
        }
    }

    private fun String.toNSData(): NSData? =
        NSString.create(string = this).dataUsingEncoding(NSUTF8StringEncoding)

    private fun NSData.toText(): String? =
        NSString.create(data = this, encoding = NSUTF8StringEncoding)?.toString()

    private companion object {
        /** Separate from the service the app uses for its own encryption key. */
        const val SERVICE = "app.aaps.plugins.libre3.prefs"
    }
}
