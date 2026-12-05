package app.aaps.pump.omnipod.o5ctl.store

import app.aaps.pump.omnipod.dashctl.ios.store.KeychainQuery
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.CoreFoundation.CFTypeRefVar
import platform.Foundation.CFBridgingRelease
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
        KeychainQuery.use({ item(); putBoolean(kSecReturnData, true) }) { query ->
            val result = alloc<CFTypeRefVar>()
            val status = SecItemCopyMatching(query, result.ptr)
            val bytes = if (status == errSecSuccess) (CFBridgingRelease(result.value) as? NSData)?.toByteArray() else null
            readResult(status, bytes)
        }
    }

    override fun write(value: String): Boolean {
        val data = value.encodeToByteArray().toNSData()
        val updated = KeychainQuery.use({ item() }) { query ->
            KeychainQuery.use({
                putBridged(kSecValueData, data)
                put(kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
            }) { update -> SecItemUpdate(query, update) }
        }
        if (updated == errSecSuccess) return true
        if (updated != errSecItemNotFound) return false
        return KeychainQuery.use({
            item()
            put(kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
            putBridged(kSecValueData, data)
        }) { attributes -> SecItemAdd(attributes, null) } == errSecSuccess
    }

    /** The service and account of the item, never synced to iCloud. Every query starts with these. */
    private fun KeychainQuery.item() {
        put(kSecClass, kSecClassGenericPassword)
        putBridged(kSecAttrService, service)
        putBridged(kSecAttrAccount, account)
        putBoolean(kSecAttrSynchronizable, false)
    }

    private fun ByteArray.toNSData(): NSData =
        NSData.create(base64EncodedString = Base64.encode(this), options = 0u) ?: NSData()

    private fun NSData.toByteArray(): ByteArray =
        Base64.decode(base64EncodedStringWithOptions(0u))

    internal companion object {

        /** What a Keychain read gave. See the class KDoc. */
        fun readResult(status: Int, bytes: ByteArray?): O5VaultRead = when {
            status == errSecItemNotFound -> O5VaultRead.Empty
            status == KeychainQuery.STATUS_LOCKED -> O5VaultRead.Unreadable("the phone is locked, Keychain read status $status")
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
