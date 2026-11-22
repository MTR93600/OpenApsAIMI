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
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.ml.kernel.platformAimiMlKernel
import app.aaps.plugins.ml.keys.MlBooleanKey
import app.aaps.plugins.ml.value.MlModelFolder
import app.aaps.plugins.ml.value.MlValueModelHolder
import app.aaps.plugins.ml.value.MlValuePath
import app.aaps.plugins.ml.value.MlValueStatus
import app.aaps.plugins.ml.value.MlValueTickContext
import app.aaps.plugins.ml.value.PreferenceActiveModelBinding
import app.aaps.plugins.ml.value.platformModelFileStore
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.datetime.TimeZone

/**
 * What the hosts call (spec 6 and 7). It records the tick when [MlPlugin] is on.
 * - [adjust] (RESIDUAL, OpenAPS SMB) always answers null: there is no RESIDUAL model yet.
 * - [predictValue] (VALUE, AIMI) answers with the registry model when the switch
 *   `aimi_ml_aimi_inference` is on ([MlValuePath]); else null, and AIMI keeps its TFLite value.
 */
@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class MlSmbAdjusterImpl(
    private val plugin: MlPlugin,
    store: MlSampleStore,
    historySource: MlHistorySource,
    private val dateUtil: DateUtil,
    aapsLogger: AAPSLogger,
    private val preferences: Preferences,
    private val modelFolder: MlModelFolder,
) : MlSmbAdjuster {

    private val scope = CoroutineScope(SupervisorJob() + aapsIoDispatcher)

    private val capture = MlCapture(
        store = store,
        historySource = historySource,
        scope = scope,
        isEnabled = { plugin.isEnabled() },
        now = { dateUtil.now() },
        utcOffsetAt = { systemUtcOffsetAt(it) },
        timeZone = { TimeZone.currentSystemDefault() },
        logError = { aapsLogger.error(LTag.APS, it) },
    )

    /**
     * The VALUE path of AIMI. The model file store and the kernel are made here, not injected: their
     * types live in `:plugins:aimi-learning` and in this module, which the app graph does not see.
     * Both are made on the worker, at the first load ([modelFolder] may touch the disk).
     */
    private val holder = MlValueModelHolder(
        store = { platformModelFileStore(modelFolder.location()) },
        kernel = { platformAimiMlKernel() },
        binding = PreferenceActiveModelBinding(preferences),
        history = historySource,
        scope = scope,
        now = { dateUtil.now() },
        log = { aapsLogger.debug(LTag.APS, it) },
        logError = { aapsLogger.error(LTag.APS, it) },
    )

    private val valuePath = MlValuePath(
        holder = holder,
        context = MlValueTickContext(
            historySource = historySource,
            scope = scope,
            timeZone = { TimeZone.currentSystemDefault() },
            logError = { aapsLogger.error(LTag.APS, it) },
        ),
        isInferenceOn = { plugin.isAimiInferenceOn() },
        timeZone = { TimeZone.currentSystemDefault() },
        log = { aapsLogger.debug(LTag.APS, it) },
    )

    override fun adjust(request: MlSmbRequest): MlSmbAdjustment? {
        capture.record(request)
        return null
    }

    /**
     * VALUE mode (spec 7 section 2.1). Asks [MlValuePath] for the answer of the tick (memory only),
     * then records the tick with what decided its dose. [MlCapture.record] keeps one sample per tick
     * and host, so a host that calls both functions on one tick gives one sample. Never throws.
     */
    override fun predictValue(request: MlSmbRequest): MlSmbValue? {
        val answer = runCatching { valuePath.answer(request, dateUtil.now()) }.getOrNull()
        capture.record(request, answer?.decision ?: MlTickDecision.BASELINE)
        return answer?.value
    }

    /**
     * The state of the AIMI VALUE path for the status screen. Read only. It may touch the disk (the
     * model folder, the registry file) and load the native library: call it off the main thread,
     * never from the tick.
     */
    internal fun readValueStatus(): MlValueStatus = MlValueStatus(
        kernelAvailable = holder.kernelAvailable(),
        pluginOn = plugin.isEnabled(),
        switchOn = preferences.get(MlBooleanKey.AimiInference),
        registry = holder.readForStatus(dateUtil.now()),
        outcomeCounts = valuePath.outcomeCounts(),
        lastOutcome = valuePath.lastOutcome(),
        folder = modelFolder.location(),
    )

    override fun reportFinal(hostId: String, timestamp: Long, finalSmbU: Double?) =
        capture.recordFinal(hostId, timestamp, finalSmbU)
}
