package app.aaps.pump.omnipod.o5ctl.store

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.pump.omnipod.o5ctl.comm.pair.O5RegistrationData
import app.aaps.pump.omnipod.o5ctl.comm.pair.O5RegistrationData.O5RegistrationSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Keeps the imported Omnipod 5 credentials across app starts, in an [O5RegistrationVault]. The
 * persistence side of the in-memory [O5RegistrationData] registry.
 *
 * Ported from milos/o5 `pump/omnipod/omnipod5/.../pod/security/SecureO5RegistrationStorage.kt` (itself
 * after OmnipodKit's O5CertificateKeychain.swift, loopandlearn/OmnipodKit). The same functions and
 * the same rules:
 * - [loadAndInstallAll] once at start, before any O5 pairing or connection: every stored entry is
 *   installed in [O5RegistrationData] with its stored source (an unknown source name gives
 *   [O5RegistrationSource.IMPORTED]). A failure is logged and skipped, never thrown;
 * - [persistEntry] after an import: the entry replaces the one with the same controller id, and the
 *   whole list is written again;
 * - [removeEntry]: the stored entry goes; the in-memory registry is not touched (the caller removes it
 *   there too);
 * - only imported entries are meant to be stored (the caller decides, as upstream).
 *
 * Differences:
 * - the list is one JSON text in the vault ([encode], [decode]) instead of a Gson text in a
 *   Keystore-encrypted preference. The field names are upstream's `PersistedEntry` names. The vault
 *   encrypts (see [O5RegistrationVault]);
 * - deliberate difference, fail closed: when the stored text cannot be read now
 *   ([O5VaultRead.Unreadable]), [persistEntry] and [removeEntry] write nothing and return false.
 *   Upstream reads such a text as an empty list and writes over it, so every other stored credential
 *   would be lost. On iOS this can happen while the phone was not unlocked since it started.
 */
class O5RegistrationStore(
    private val logger: AAPSLogger,
    private val vault: O5RegistrationVault,
) {

    /** One stored entry: upstream `PersistedEntry`. */
    data class PersistedEntry(
        val controllerId: Long,
        val privateKeyHex: String,
        val publicKeyHex: String,
        val intermediateCABase64: String,
        val tlsCertificateBase64: String,
        val sourceName: String
    )

    /** See the class KDoc. */
    fun loadAndInstallAll() {
        val text = when (val read = vault.read()) {
            is O5VaultRead.Empty      -> return
            is O5VaultRead.Unreadable -> {
                logger.error(LTag.PUMPCOMM, "Failed to load persisted O5 registration data: ${read.reason}")
                return
            }

            is O5VaultRead.Loaded     -> read.value
        }
        if (text.isEmpty()) return
        try {
            val entries = decode(text)
            for (entry in entries) {
                val data = O5RegistrationData(
                    controllerId = entry.controllerId,
                    privateKeyHex = entry.privateKeyHex,
                    publicKeyHex = entry.publicKeyHex,
                    intermediateCABase64 = entry.intermediateCABase64,
                    tlsCertificateBase64 = entry.tlsCertificateBase64
                )
                val source = O5RegistrationSource.entries.firstOrNull { it.name == entry.sourceName } ?: O5RegistrationSource.IMPORTED
                O5RegistrationData.install(data, source)
            }
            logger.debug(LTag.PUMPCOMM, "Restored ${entries.size} persisted O5 registration entr${if (entries.size == 1) "y" else "ies"}")
        } catch (ex: Exception) {
            logger.error(LTag.PUMPCOMM, "Failed to load/decrypt persisted O5 registration data", ex)
        }
    }

    /** See the class KDoc. True when the vault took the new list. */
    fun persistEntry(data: O5RegistrationData, source: O5RegistrationSource): Boolean {
        val current = storedEntries() ?: return false
        val updated = current.filterNot { it.controllerId == data.controllerId } + PersistedEntry(
            controllerId = data.controllerId,
            privateKeyHex = data.privateKeyHex,
            publicKeyHex = data.publicKeyHex,
            intermediateCABase64 = data.intermediateCABase64,
            tlsCertificateBase64 = data.tlsCertificateBase64,
            sourceName = source.name
        )
        val saved = vault.write(encode(updated))
        if (saved) {
            logger.debug(LTag.PUMPCOMM, "Persisted O5 registration entry for controller ${hexId(data.controllerId)}")
        } else {
            logger.error(LTag.PUMPCOMM, "Failed to encrypt/persist O5 registration data")
        }
        return saved
    }

    /** See the class KDoc. True when the vault took the new list. */
    fun removeEntry(controllerId: Long): Boolean {
        val current = storedEntries() ?: return false
        val saved = vault.write(encode(current.filterNot { it.controllerId == controllerId }))
        if (!saved) logger.error(LTag.PUMPCOMM, "Failed to remove persisted O5 registration entry")
        return saved
    }

    /** The stored list; empty when nothing or a broken text is stored; null when it cannot be read now. */
    private fun storedEntries(): List<PersistedEntry>? = when (val read = vault.read()) {
        is O5VaultRead.Empty      -> emptyList()
        is O5VaultRead.Unreadable -> {
            logger.error(LTag.PUMPCOMM, "The stored O5 registration data cannot be read now (${read.reason}); nothing is written")
            null
        }

        is O5VaultRead.Loaded     -> try {
            if (read.value.isEmpty()) emptyList() else decode(read.value)
        } catch (ex: Exception) {
            // Upstream: a text that cannot be decrypted or parsed counts as an empty list.
            logger.error(LTag.PUMPCOMM, "Failed to decrypt existing O5 registration data before update", ex)
            emptyList()
        }
    }

    private fun hexId(value: Long): String = "0x" + (value and 0xFFFFFFFFL).toString(16).uppercase().padStart(8, '0')

    companion object {

        /** The stored text: a JSON array of objects with the [PersistedEntry] field names. */
        fun encode(entries: List<PersistedEntry>): String = buildJsonArray {
            for (entry in entries) {
                add(buildJsonObject {
                    put("controllerId", entry.controllerId)
                    put("privateKeyHex", entry.privateKeyHex)
                    put("publicKeyHex", entry.publicKeyHex)
                    put("intermediateCABase64", entry.intermediateCABase64)
                    put("tlsCertificateBase64", entry.tlsCertificateBase64)
                    put("sourceName", entry.sourceName)
                })
            }
        }.toString()

        /** Reads [encode]. Throws when the text is not such a list. */
        fun decode(text: String): List<PersistedEntry> {
            val array = Json.parseToJsonElement(text) as? JsonArray ?: throw IllegalArgumentException("not a JSON array")
            return array.map { element ->
                val item = element as? JsonObject ?: throw IllegalArgumentException("not a JSON object")
                fun field(name: String): String =
                    (item[name] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw IllegalArgumentException("missing $name")
                PersistedEntry(
                    controllerId = (item["controllerId"] as? JsonPrimitive)?.longOrNull ?: throw IllegalArgumentException("missing controllerId"),
                    privateKeyHex = field("privateKeyHex"),
                    publicKeyHex = field("publicKeyHex"),
                    intermediateCABase64 = field("intermediateCABase64"),
                    tlsCertificateBase64 = field("tlsCertificateBase64"),
                    sourceName = field("sourceName")
                )
            }
        }
    }
}
