// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.data.time.systemUtcOffsetAt
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.core.interfaces.aps.ml.MlSmbAdjuster
import app.aaps.core.interfaces.aps.ml.MlSmbAdjustment
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import app.aaps.core.interfaces.aps.ml.MlSmbValue
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.utils.DateUtil
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.datetime.TimeZone

/**
 * What the hosts call (spec 6). In this version it records the tick when [MlPlugin] is on and
 * always answers null: there is no model yet, so the dose is always the host baseline.
 */
@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class MlSmbAdjusterImpl(
    plugin: MlPlugin,
    store: MlSampleStore,
    historySource: MlHistorySource,
    dateUtil: DateUtil,
    aapsLogger: AAPSLogger,
) : MlSmbAdjuster {

    private val capture = MlCapture(
        store = store,
        historySource = historySource,
        scope = CoroutineScope(SupervisorJob() + aapsIoDispatcher),
        isEnabled = { plugin.isEnabled() },
        now = { dateUtil.now() },
        utcOffsetAt = { systemUtcOffsetAt(it) },
        timeZone = { TimeZone.currentSystemDefault() },
        logError = { aapsLogger.error(LTag.APS, it) },
    )

    override fun adjust(request: MlSmbRequest): MlSmbAdjustment? {
        capture.record(request)
        return null
    }

    /**
     * VALUE mode (spec 7 section 2.1). Records the tick exactly like [adjust] and answers null:
     * there is no VALUE model yet, so the host keeps its own value. [MlCapture.record] keeps one
     * sample per tick and host, so a host that calls both functions on one tick gives one sample.
     *
     * When a model is loaded (lot L2b), its input comes from
     * [app.aaps.plugins.aimilearning.inference.AimiUamFeatureVector.prepare], which also applies the
     * steps call rule of spec 7 section 4.1.
     */
    override fun predictValue(request: MlSmbRequest): MlSmbValue? {
        capture.record(request)
        return null
    }

    override fun reportFinal(hostId: String, timestamp: Long, finalSmbU: Double?) =
        capture.recordFinal(hostId, timestamp, finalSmbU)
}
