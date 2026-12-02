package app.aaps.pump.omnipod.o5ctl.store

/**
 * Where the imported Omnipod 5 credentials are kept, as one text: the platform part of
 * [O5RegistrationStore]. The text holds private key material, so a vault must keep it encrypted at
 * rest, only on this device, and never in a backup or an export.
 *
 * Platforms:
 * - iOS: `IosKeychainO5RegistrationVault`, one Keychain item, `AfterFirstUnlockThisDeviceOnly`, never
 *   synced to iCloud (like the Dash pod state in `DashKeychainStateStore`);
 * - Android: not written yet. It comes with the Android `BleCentral` (owner decision Q1 = B). The model
 *   is upstream milos/o5: the text AES-GCM encrypted with a key of the Android Keystore
 *   (`AndroidKeystoreAesCipher`) and stored in a preference that is never exported
 *   (`O5StringNonPreferenceKey.RegistrationData`). Until then no Android code can import a certificate.
 */
interface O5RegistrationVault {

    /** The stored text. Never throws. */
    fun read(): O5VaultRead

    /** Replaces the stored text. False when the platform refused it. Never throws. */
    fun write(value: String): Boolean
}

/** Result of [O5RegistrationVault.read]. */
sealed class O5VaultRead {

    /** Nothing was ever stored. */
    object Empty : O5VaultRead()

    data class Loaded(val value: String) : O5VaultRead()

    /**
     * Something is stored but cannot be read now (on iOS for example the phone was not unlocked since
     * it started). Not the same as [Empty]: nothing may be written over it.
     */
    data class Unreadable(val reason: String) : O5VaultRead()
}
