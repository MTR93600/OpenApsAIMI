package app.aaps.ui.compose.dashboard.essential

import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.interfaces.aps.AimiBoostControl
import app.aaps.core.interfaces.aps.AimiBoostStartResult
import app.aaps.core.interfaces.aps.AimiBoostState
import app.aaps.core.interfaces.aps.AimiBoostUnavailableReason
import app.aaps.core.interfaces.clientcontrol.ActionProgress
import app.aaps.core.interfaces.clientcontrol.ClientControlActionDispatcher
import app.aaps.core.interfaces.clientcontrol.FailureReason
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.nsclient.ProcessedDeviceStatusData
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventNsClientStatusUpdated
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.objects.extensions.ApsResultSource
import app.aaps.ui.UiStrings
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** A short message after a Boost action, shown for a few seconds under the shape. */
sealed interface EssentialMessage {

    data class Started(val minutes: Int) : EssentialMessage

    data class Refused(val reason: AimiBoostUnavailableReason) : EssentialMessage

    data object Cancelled : EssentialMessage
}

/**
 * The Boost side of the Essential skin. It only passes the user's request on: the AIMI plugin checks
 * every guard again and decides ([AimiBoostControl]).
 */
@OptIn(FlowPreview::class)
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Stable
@Inject
class EssentialViewModel(
    private val boostControl: AimiBoostControl,
    private val preferences: Preferences,
    private val activePlugin: ActivePlugin,
    private val config: Config,
    private val processedDeviceStatusData: ProcessedDeviceStatusData,
    private val rxBus: RxBus,
    private val clientControlDispatcher: ClientControlActionDispatcher,
    private val rh: TextResolver,
) : ViewModel() {

    /**
     * Bumps when a client receives a device status, so the home re-reads [loopTargetMgdl].
     * Stays at 0 on a phone that loops: nothing is collected from the bus there.
     */
    private val _deviceStatusTick = MutableStateFlow(0)
    val deviceStatusTick: StateFlow<Int> = _deviceStatusTick.asStateFlow()

    init {
        if (config.AAPSCLIENT) {
            viewModelScope.launch {
                rxBus.toFlow(EventNsClientStatusUpdated::class).debounce(300).collect {
                    _deviceStatusTick.value = _deviceStatusTick.value + 1
                }
            }
        }
    }

    /**
     * The target the loop really used in its last run, in mg/dL, or null when that run is older than
     * [LOOP_TARGET_MAX_AGE_MS] or there is none. It can differ from the profile target: AIMI lowers it on a
     * rise (70 to 90) and a Boost keeps it at 80 at most, without a temp target.
     *
     * On a client the loop never runs. The master's target is read from the device status, with the same
     * 15 minute bound (`ApsResultSource.CLIENT_MAX_AGE_MS`).
     */
    fun loopTargetMgdl(nowMs: Long): Double? {
        if (config.AAPSCLIENT) return ApsResultSource.targetMgdl(config, processedDeviceStatusData, nowMs) { null }
        val result = activePlugin.activeAPS?.lastAPSResult ?: return null
        if (nowMs - result.date > LOOP_TARGET_MAX_AGE_MS) return null
        return result.targetBG.takeIf { it.isFinite() && it > 0.0 }
    }

    /**
     * Whether a Boost can start, and whether one runs.
     *
     * On a follower phone the local AIMI runs no loop, so it always answers [AimiBoostUnavailableReason.NOT_LOOP_PHONE].
     * That is true of this phone and says nothing about the master, which is the phone that would hold the Boost. So
     * the gesture is offered here, and the master decides: it checks every guard again and names its reason, which
     * [startBoost] shows. A Boost that runs on the master reaches this phone with the running configuration.
     */
    val boost: StateFlow<AimiBoostState> =
        if (config.AAPSCLIENT)
            boostControl.state
                .map { if (it.unavailableReason == AimiBoostUnavailableReason.NOT_LOOP_PHONE) it.copy(available = true, unavailableReason = null) else it }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), boostControl.state.value)
        else boostControl.state

    private val _boostPercent = MutableStateFlow(preferences.get(IntKey.OApsAIMIManualBoostPercent))

    /** The strength of the next Boost, in percent. A Boost that runs keeps the strength it started with. */
    val boostPercent: StateFlow<Int> = _boostPercent.asStateFlow()

    /** Moves the strength by [step] percent, kept inside the setting's own range. */
    fun changeBoostPercent(step: Int) {
        val key = IntKey.OApsAIMIManualBoostPercent
        val next = (preferences.get(key) + step).coerceIn(key.min, key.max)
        preferences.put(key, next)
        _boostPercent.value = next
    }

    private val _messages = MutableSharedFlow<EssentialMessage>(extraBufferCapacity = 1)
    val messages: SharedFlow<EssentialMessage> = _messages.asSharedFlow()

    /**
     * Start a Boost on the phone that runs the loop.
     *
     * On a follower phone the request goes to the master over the signed client-control channel: the Boost
     * raises the ceilings the algorithm uses on its next run, so only the loop phone can hold one. The master
     * checks every guard again and answers, and its refusal reason is shown here.
     */
    fun startBoost() {
        viewModelScope.launch {
            val result = clientControlDispatcher.execute(
                ClientControlActionDispatcher.Command.AimiBoost(start = true),
                rh.gs(UiStrings.essential_gauge_boost)
            ) {
                when (val local = boostControl.start()) {
                    is AimiBoostStartResult.Started -> ActionProgress.Applied
                    is AimiBoostStartResult.Refused -> ActionProgress.Rejected(FailureReason.ExecutionFailed, local.reason.name)
                }
            }
            _messages.emit(boostMessage(result))
        }
    }

    fun cancelBoost() {
        viewModelScope.launch {
            val result = clientControlDispatcher.execute(
                ClientControlActionDispatcher.Command.AimiBoost(start = false),
                rh.gs(UiStrings.essential_gauge_cancel)
            ) {
                if (boostControl.cancel()) ActionProgress.Applied
                else ActionProgress.Rejected(FailureReason.ExecutionFailed, null)
            }
            if (result is ActionProgress.Applied) _messages.emit(EssentialMessage.Cancelled)
        }
    }

    /**
     * What to tell the user after a start.
     *
     * A refusal carries the reason by name, from this phone or from the master. A name this phone does not
     * know, or a failure of the channel itself, is reported as "no recent tick": the Boost did not start, and
     * the user is told to try again rather than given a wrong reason.
     */
    private fun boostMessage(result: ActionProgress): EssentialMessage = when {
        result is ActionProgress.Applied   -> EssentialMessage.Started(boost.value.remainingMinutes)
        result is ActionProgress.Rejected  ->
            EssentialMessage.Refused(
                AimiBoostUnavailableReason.entries.firstOrNull { it.name == result.detail } ?: AimiBoostUnavailableReason.NO_RECENT_TICK
            )

        else                               -> EssentialMessage.Refused(AimiBoostUnavailableReason.NO_RECENT_TICK)
    }

    private companion object {

        /** Two missed loop runs: an older target is not shown, it may no longer be the one in use. */
        const val LOOP_TARGET_MAX_AGE_MS = 15L * 60L * 1000L
    }
}
