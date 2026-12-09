package app.aaps.pump.omnipod.dashctl.android.store

import android.content.Context
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.pump.omnipod.dashctl.history.DashPodHistoryStore
import app.aaps.pump.omnipod.dashctl.session.DashPodState
import app.aaps.pump.omnipod.dashctl.session.DashPodStateCodec
import app.aaps.pump.omnipod.dashctl.session.DashPodStateRead
import app.aaps.pump.omnipod.dashctl.session.DashPodStateStore
import java.io.File

/**
 * [DashPodStateStore] on Android: the same bytes as the iPhone Keychain item ([DashPodStateCodec]) in an
 * [AndroidSecureFile]. A read that fails is never "no pod", and a failed save is said, as
 * `DashKeychainStateStore`.
 */
class AndroidDashStateStore(
    context: Context,
    fileName: String,
    keyAlias: String,
    private val aapsLogger: AAPSLogger,
) : DashPodStateStore {

    private val file = AndroidSecureFile(context, fileName, keyAlias)

    override fun load(): DashPodState? = (read() as? DashPodStateRead.Loaded)?.state

    override fun read(): DashPodStateRead {
        val result = when (val stored = file.read()) {
            AndroidSecureFile.Read.Empty          -> DashPodStateRead.Empty
            is AndroidSecureFile.Read.Unreadable  -> DashPodStateRead.Unreadable(stored.reason)
            is AndroidSecureFile.Read.Loaded      -> try {
                DashPodStateRead.Loaded(DashPodStateCodec.decode(stored.bytes))
            } catch (e: Exception) {
                DashPodStateRead.Unreadable("the stored pod state does not decode: ${e.message}")
            }
        }
        if (result is DashPodStateRead.Unreadable) {
            aapsLogger.error(LTag.PUMP, "Pod state cannot be read: ${result.reason}. Nothing is sent to the pod and the file is kept.")
        }
        return result
    }

    override fun save(state: DashPodState) {
        saveChecked(state)
    }

    override fun saveChecked(state: DashPodState): Boolean {
        val stored = file.write(DashPodStateCodec.encode(state))
        if (!stored) aapsLogger.error(LTag.PUMP, "Pod state could not be stored")
        return stored
    }

    override fun clear() {
        file.delete()
    }
}

/**
 * [DashPodHistoryStore] on Android: one plain file (the history holds no secret), written atomically.
 * The counterpart of the user defaults key of the iPhone. Errors never reach the caller.
 */
class AndroidDashHistoryStore(context: Context, fileName: String) : DashPodHistoryStore {

    // Resolved at the first load or save, so building the plugin touches no file.
    private val file by lazy { File(context.noBackupFilesDir, fileName) }
    private val temporary by lazy { File(context.noBackupFilesDir, "$fileName.tmp") }

    @Synchronized
    override fun load(): ByteArray? = try {
        if (file.exists()) file.readBytes() else null
    } catch (e: Exception) {
        null
    }

    @Synchronized
    override fun save(bytes: ByteArray) {
        try {
            temporary.writeBytes(bytes)
            temporary.renameTo(file)
        } catch (e: Exception) {
            runCatching { temporary.delete() }
        }
    }
}
