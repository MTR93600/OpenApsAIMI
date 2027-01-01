package app.aaps.plugins.source.libre3.compose

import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.data.model.GV
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.source.CgmSensorState
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.ui.compose.pump.tickerFlow
import app.aaps.plugins.source.libre3.Libre3Manager
import app.aaps.plugins.source.libre3.ble.Libre3LinkState
import app.aaps.plugins.source.libre3.identity.Libre3SensorIdentity
import app.aaps.plugins.source.libre3.nfc.Libre3NfcConsent
import app.aaps.plugins.source.libre3.nfc.Libre3NfcTag
import app.aaps.plugins.source.libre3.ports.Libre3Phone
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Stable
@Inject
class Libre3ViewModel(
    private val manager: Libre3Manager,
    private val profileUtil: ProfileUtil,
    private val dateUtil: DateUtil,
    private val phone: Libre3Phone,
    rh: TextResolver
) : ViewModel() {

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()
    private val _wizard = MutableStateFlow<Libre3WizardState?>(null)

    /** The scan wizard, or null while it is closed. */
    val wizard: StateFlow<Libre3WizardState?> = _wizard.asStateFlow()

    /** What the status screen shows. A ticker moves the warm-up and the times on. */
    val status: StateFlow<Libre3StatusInput> = combine(
        combine(manager.identity, manager.linkState, manager.sensorState, manager.stoppedReason) { identity, link, state, stopped ->
            Quad(identity, link, state, stopped)
        },
        manager.lastReading,
        manager.lastStatus,
        tickerFlow(15_000L)
    ) { quad, reading, _, _ -> inputOf(quad, reading) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), inputOf(Quad(manager.identity.value, manager.linkState.value, manager.sensorState.value, manager.stoppedReason.value), manager.lastReading.value))

    val format: Libre3StatusFormat = Libre3StatusFormat(
        rh = rh,
        glucose = { mgdl -> profileUtil.fromMgdlToStringWithUnits(mgdl) },
        time = { millis -> dateUtil.timeString(millis) },
        dateTime = { millis -> dateUtil.dateAndTimeString(millis) }
    )

    /** Opens the wizard for a new sensor. */
    fun startSensor() {
        _wizard.value = Libre3WizardState()
    }

    /** Opens the wizard for the sensor on the body, that only needs a scan. */
    fun scanSensor() {
        _wizard.value = Libre3WizardState(Libre3WizardStep.READ)
    }

    fun wizardNext() = _wizard.update { it?.next() }

    fun wizardBack() = _wizard.update { it?.back() }

    fun closeWizard() {
        _wizard.value = null
    }

    /** A sensor in the NFC field while the wizard is open. Only its two scan steps take one. */
    fun onWizardTag(tag: Libre3NfcTag) {
        val state = _wizard.value?.takeIf { it.waitsForScan } ?: return
        onTag(tag, state.consent)
    }

    /** Reads the sensor in [tag]. [consent] is set only after the user agreed, and it is good only for that tag. */
    private fun onTag(tag: Libre3NfcTag, consent: Libre3NfcConsent?) {
        // One scan at a time. The check and the set are one step, so two tags that come at the same time do not both scan.
        if (!_scanning.compareAndSet(expect = false, update = true)) return
        _wizard.update { it?.scanStarted() }
        viewModelScope.launch {
            try {
                val outcome = manager.scan(tag, consent)
                _wizard.update { it?.scanDone(outcome) }
            } finally {
                _scanning.value = false
            }
        }
    }

    fun forgetSensor() = manager.forgetSensor()

    private fun inputOf(quad: Quad, reading: GV?) = Libre3StatusInput(
        identity = quad.identity,
        linkState = quad.link,
        sensorState = quad.state,
        stoppedReason = quad.stopped,
        sensorError = manager.hasSensorError(),
        lastReading = reading,
        bluetoothOff = !phone.isBluetoothOn(),
        nowMs = dateUtil.now()
    )

    private data class Quad(
        val identity: Libre3SensorIdentity?,
        val link: Libre3LinkState,
        val state: CgmSensorState,
        val stopped: String?
    )
}
