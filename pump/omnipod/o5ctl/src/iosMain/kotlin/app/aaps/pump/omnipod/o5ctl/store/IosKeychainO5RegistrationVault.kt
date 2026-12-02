package app.aaps.pump.omnipod.o5ctl.store

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFTypeRefVar
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.base64EncodedStringWithOptions
import platform.Foundation.create
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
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
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * [O5RegistrationVault] in the iOS Keychain: one generic password item, the text in UTF-8.
 *
 * The item holds private keys, so it is stored `AfterFirstUnlockThisDeviceOnly` and not synchronizable:
 * never in iCloud, never restored onto another phone, readable after the first unlock so a pairing
 * started from the background still works. The same rules as the Dash pod state
 * (`DashKeychainStateStore`), and the same write: update in place, add only when there is no item, never
 * delete first.
 *
 * A read gives [O5VaultRead.Empty] only for `errSecItemNotFound`; any other status, no data, or bytes
 * that are not UTF-8 give [O5VaultRead.Unreadable] ([readResult], tested in iosTest).
 *
 * The iOS side of what upstream (milos/o5) does on Android with `AndroidKeystoreAesCipher` and a
 * preference.
 */
@OptIn(ExperimentalForeignApi::class, ExperimentalEncodingApi::class, BetaInteropApi::class)
class IosKeychainO5RegistrationVault(
    private val service: String = "app.aaps.pump.omnipod.o5",
    private val account: String = "registration-data",
) : O5RegistrationVault {

    override fun read(): O5VaultRead = memScoped {
        val query = itemQuery() + (kSecReturnData to true)
        val result = alloc<CFTypeRefVar>()
        val status = SecItemCopyMatching(query.toCFDictionary(), result.ptr)
        val bytes = if (status == errSecSuccess) (CFBridgingRelease(result.value) as? NSData)?.toByteArray() else null
        readResult(status, bytes)
    }

    override fun write(value: String): Boolean {
        val data = value.encodeToByteArray().toNSData()
        val update = mapOf<Any?, Any?>(
            kSecValueData to data,
            kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        )
        val updated = SecItemUpdate(itemQuery().toCFDictionary(), update.toCFDictionary())
        if (updated == errSecSuccess) return true
        if (updated != errSecItemNotFound) return false
        val attributes = itemQuery() + mapOf<Any?, Any?>(
            kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
            kSecValueData to data,
        )
        return SecItemAdd(attributes.toCFDictionary(), null) == errSecSuccess
    }

    private fun itemQuery(): Map<Any?, Any?> = mapOf(
        kSecClass to kSecClassGenericPassword,
        kSecAttrService to service,
        kSecAttrAccount to account,
        kSecAttrSynchronizable to false,
    )

    private fun Map<Any?, Any?>.toCFDictionary(): CFDictionaryRef? =
        CFBridgingRetain(this) as? CFDictionaryRef

    private fun ByteArray.toNSData(): NSData =
        NSData.create(base64EncodedString = Base64.encode(this), options = 0u) ?: NSData()

    private fun NSData.toByteArray(): ByteArray =
        Base64.decode(base64EncodedStringWithOptions(0u))

    internal companion object {

        /** What a Keychain read gave. See the class KDoc. */
        fun readResult(status: Int, bytes: ByteArray?): O5VaultRead = when {
            status == errSecItemNotFound -> O5VaultRead.Empty
            status != errSecSuccess      -> O5VaultRead.Unreadable("Keychain read status $status")
            bytes == null                -> O5VaultRead.Unreadable("Keychain read gave no data")
            else                         -> try {
                O5VaultRead.Loaded(bytes.decodeToString(throwOnInvalidSequence = true))
            } catch (e: Exception) {
                O5VaultRead.Unreadable("the stored bytes are not UTF-8: ${e.message}")
            }
        }
    }
}
