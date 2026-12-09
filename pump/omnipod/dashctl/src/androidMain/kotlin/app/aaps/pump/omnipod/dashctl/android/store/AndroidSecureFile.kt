package app.aaps.pump.omnipod.dashctl.android.store

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * One secret file of the pod driver on Android, the counterpart of one Keychain item on the iPhone.
 *
 * - The bytes are encrypted with AES-GCM under a key of the Android Keystore ([keyAlias]). The key
 *   never leaves the Keystore and needs no user authentication, so the loop can read it while the
 *   screen is locked (as the Keychain `AfterFirstUnlock` class).
 * - The file is in `noBackupFilesDir`: never in a backup and never restored onto another phone, as the
 *   Keychain `ThisDeviceOnly` class. A pod key restored without its Keystore key could not be read.
 * - [write] never deletes first: it writes a temporary file and renames it over the old one, which is
 *   atomic on Android. A failed write leaves the old file as it was.
 * - [read] tells "nothing stored" ([Read.Empty]) from "something stored that cannot be read"
 *   ([Read.Unreadable]: the Keystore key is gone, or the bytes do not decrypt). The second must never
 *   be taken for the first: it may hold the key of a pod that runs on the body.
 *
 * File: [FORMAT_VERSION] (1 byte), the GCM IV (12 bytes), then the cipher text with its tag.
 */
class AndroidSecureFile(context: Context, fileName: String, private val keyAlias: String) {

    // Resolved at the first read or write, so building the plugin (and the app graph) touches no file.
    private val file by lazy { File(context.noBackupFilesDir, fileName) }
    private val temporary by lazy { File(context.noBackupFilesDir, "$fileName.tmp") }

    sealed interface Read {
        data object Empty : Read
        class Loaded(val bytes: ByteArray) : Read
        data class Unreadable(val reason: String) : Read
    }

    /** Never throws: a file or folder that cannot be reached is [Read.Unreadable], which blocks every pod command. */
    @Synchronized
    fun read(): Read {
        return try {
            if (!file.exists()) return Read.Empty
            val stored = file.readBytes()
            if (stored.size <= 1 + IV_LENGTH || stored[0] != FORMAT_VERSION) return Read.Unreadable("unknown file format")
            val key = existingKey() ?: return Read.Unreadable("the Keystore key $keyAlias is gone")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, stored, 1, IV_LENGTH))
            Read.Loaded(cipher.doFinal(stored, 1 + IV_LENGTH, stored.size - 1 - IV_LENGTH))
        } catch (e: Exception) {
            Read.Unreadable("${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** Stores [bytes] in place of what was there. False when it could not be stored; the old file is then kept. */
    @Synchronized
    fun write(bytes: ByteArray): Boolean = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, existingKey() ?: newKey())
        val iv = cipher.iv
        check(iv.size == IV_LENGTH) { "unexpected IV length ${iv.size}" }
        val sealed = cipher.doFinal(bytes)
        temporary.outputStream().use { out ->
            out.write(byteArrayOf(FORMAT_VERSION))
            out.write(iv)
            out.write(sealed)
            out.fd.sync()
        }
        temporary.renameTo(file)
    } catch (e: Exception) {
        runCatching { temporary.delete() }
        false
    }

    /** Deletes the file. The Keystore key stays, so a later write uses it again. */
    @Synchronized
    fun delete() {
        try {
            file.delete()
            temporary.delete()
        } catch (e: Exception) {
            // Nothing to delete when the folder cannot be reached.
        }
    }

    private fun existingKey(): SecretKey? {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return store.getKey(keyAlias, null) as? SecretKey
    }

    private fun newKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {

        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LENGTH = 12
        const val TAG_BITS = 128
        const val FORMAT_VERSION: Byte = 1
    }
}
