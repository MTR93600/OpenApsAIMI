package app.aaps.pump.omnipod.o5ctl.store

import android.content.Context
import app.aaps.pump.omnipod.dashctl.android.store.AndroidSecureFile

/**
 * [O5RegistrationVault] on Android: the certificates of the user in an [AndroidSecureFile] (Keystore
 * key, no backup, never restored onto another phone), the counterpart of
 * `IosKeychainO5RegistrationVault`. A read gives [O5VaultRead.Empty] only when nothing was ever
 * stored; a file that cannot be read or is not UTF-8 gives [O5VaultRead.Unreadable]. Never throws.
 */
class AndroidO5RegistrationVault(context: Context) : O5RegistrationVault {

    private val file = AndroidSecureFile(context, FILE_NAME, KEY_ALIAS)

    override fun read(): O5VaultRead = when (val stored = file.read()) {
        AndroidSecureFile.Read.Empty         -> O5VaultRead.Empty
        is AndroidSecureFile.Read.Unreadable -> O5VaultRead.Unreadable(stored.reason)
        is AndroidSecureFile.Read.Loaded     -> try {
            O5VaultRead.Loaded(stored.bytes.decodeToString(throwOnInvalidSequence = true))
        } catch (e: Exception) {
            O5VaultRead.Unreadable("the stored bytes are not UTF-8: ${e.message}")
        }
    }

    override fun write(value: String): Boolean = file.write(value.encodeToByteArray())

    private companion object {

        const val FILE_NAME = "omnipod5_certificates.bin"
        const val KEY_ALIAS = "app.aaps.pump.omnipod.o5.certificates"
    }
}
