package app.aaps.plugins.sync.nsclientV3.workers

import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.nsclient.NSClientRepository
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.sync.NsVersion
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.LongNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.objects.workflow.WorkOutcome
import app.aaps.plugins.sync.SyncStrings
import app.aaps.plugins.sync.nsclientV3.NSClientV3Plugin
import dev.zacsweers.metro.Inject

/**
 * Reads the Nightscout server status once and records the outcome on the plugin, so a failure shows
 * up in the client log and in the plugin's own status line rather than only being thrown away.
 *
 * It also checks the version: a Nightscout older than `Config.SUPPORTED_NS_VERSION` gets a notice, which goes
 * away when a newer one answers. The sync goes on: most of it still works, and the user can update Nightscout.
 *
 * The notice is shown at most once a day ([NOTICE_EVERY_MS]). The status is read on every poll, so
 * before that it came back on every read and right after every dismissal, which says nothing new:
 * the version of a server does not change between two reads.
 */
@Inject
class LoadStatusRunner(

    private val aapsLogger: AAPSLogger,
    private val config: Config,
    private val rh: TextResolver,
    private val notificationManager: NotificationManager,
    private val nsClientV3Plugin: NSClientV3Plugin,
    private val nsClientRepository: NSClientRepository,
    private val preferences: Preferences,
    private val dateUtil: DateUtil
) {

    companion object {

        /** How long the "Nightscout is too old" notice waits before it is shown again. */
        const val NOTICE_EVERY_MS = 24L * 60 * 60 * 1000
    }

    suspend fun run(): WorkOutcome {
        val nsAndroidClient = nsClientV3Plugin.nsAndroidClient ?: return WorkOutcome.Failure("AndroidClient is null")

        try {
            val status = nsAndroidClient.getStatus()
            aapsLogger.debug(LTag.NSCLIENT, "STATUS: $status")
            checkVersion(status.version)
        } catch (error: Exception) {
            aapsLogger.error("Error: ", error)
            nsClientRepository.addLog("◄ ERROR", error.message)
            nsClientV3Plugin.lastOperationError = error.message
            nsClientRepository.updateStatus(nsClientV3Plugin.status)
            return WorkOutcome.Failure(error.message ?: "error")
        }
        nsClientV3Plugin.lastOperationError = null
        nsClientRepository.updateStatus(nsClientV3Plugin.status)
        return WorkOutcome.Success
    }

    /** A version text that cannot be read gets no notice: it is not known to be too old. */
    private fun checkVersion(version: String) {
        val number = NsVersion.parse(version)
        if (number != null && number < config.SUPPORTED_NS_VERSION) {
            aapsLogger.warn(LTag.NSCLIENT, "Nightscout $version is older than supported ${NsVersion.text(config.SUPPORTED_NS_VERSION)}")
            // Once a day. The log line above is written on every read, so nothing is lost for support.
            val now = dateUtil.now()
            val shownAt = preferences.get(LongNonKey.NsClientOldVersionNoticeAt)
            // A clock that went back (or a restore) must not hide the notice until it catches up.
            val due = shownAt <= 0L || now < shownAt || now - shownAt >= NOTICE_EVERY_MS
            if (due) {
                preferences.put(LongNonKey.NsClientOldVersionNoticeAt, now)
                notificationManager.post(NotificationId.OLD_NS, rh.gs(SyncStrings.unsupported_ns_version, version, NsVersion.text(config.SUPPORTED_NS_VERSION)))
            }
        } else {
            preferences.put(LongNonKey.NsClientOldVersionNoticeAt, 0L)
            notificationManager.dismiss(NotificationId.OLD_NS)
        }
    }
}
