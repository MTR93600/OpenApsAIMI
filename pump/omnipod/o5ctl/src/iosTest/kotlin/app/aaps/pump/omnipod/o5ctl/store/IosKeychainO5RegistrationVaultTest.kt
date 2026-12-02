package app.aaps.pump.omnipod.o5ctl.store

import platform.Security.errSecInteractionNotAllowed
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The read rule of [IosKeychainO5RegistrationVault] ([IosKeychainO5RegistrationVault.readResult]): only
 * "no item" is empty; a locked Keychain, no data or bytes that are not UTF-8 are unreadable, so the
 * store never writes over them. The Keychain itself is not called: a simulator test binary has no
 * Keychain entitlement.
 */
class IosKeychainO5RegistrationVaultTest {

    @Test
    fun noItemIsEmpty() {
        assertEquals(O5VaultRead.Empty, IosKeychainO5RegistrationVault.readResult(errSecItemNotFound, null))
    }

    @Test
    fun storedUtf8TextIsLoaded() {
        val text = """[{"controllerId":1,"sourceName":"IMPORTED"}] é"""
        assertEquals(O5VaultRead.Loaded(text), IosKeychainO5RegistrationVault.readResult(errSecSuccess, text.encodeToByteArray()))
    }

    @Test
    fun aLockedKeychainIsUnreadableNotEmpty() {
        assertIs<O5VaultRead.Unreadable>(IosKeychainO5RegistrationVault.readResult(errSecInteractionNotAllowed, null))
    }

    @Test
    fun successWithoutDataIsUnreadable() {
        assertIs<O5VaultRead.Unreadable>(IosKeychainO5RegistrationVault.readResult(errSecSuccess, null))
    }

    @Test
    fun bytesThatAreNotUtf8AreUnreadable() {
        assertIs<O5VaultRead.Unreadable>(IosKeychainO5RegistrationVault.readResult(errSecSuccess, byteArrayOf(0xC3.toByte(), 0x28)))
    }
}
