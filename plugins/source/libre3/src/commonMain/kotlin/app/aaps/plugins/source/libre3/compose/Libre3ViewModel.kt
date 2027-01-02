package app.aaps.plugins.source.libre3.compose

import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.data.model.GV
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.source.CgmSecondSensor
import app.aaps.core.interfaces.source.CgmSensorState
import app.aaps.core.interfaces.source.PromotionRejectReason
import app.aaps.core.interfaces.source.PromotionResult
import app.aaps.core.interfaces.source.SensorSlot
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.ui.compose.pump.tickerFlow
import app.aaps.plugins.source.libre3.di.Libre3EmulatorHost
import app.aaps.plugins.source.libre3.Libre3Manager
import app.aaps.plugins.source.libre3.Libre3Strings
import app.aaps.plugins.source.libre3.ble.Libre3LinkState
import app.aaps.plugins.source.libre3.identity.Libre3SensorIdentity
import app.aaps.plugins.source.libre3.nfc.Libre3NfcConsent
import app.aaps.plugins.source.libre3.nfc.Libre3NfcTag
import app.aaps.plugins.source.libre3.ports.Libre3Phone
import app.aaps.plugins.source.libre3.staging.Libre3SwitchTexts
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
    private val emulatorHost: Libre3EmulatorHost,
    private val rh: TextResolver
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

    /** What the tab of the second sensor shows, or null when there is no second sensor. */
    val secondSensor: StateFlow<Libre3SecondSensorInput?> = combine(manager.stagingIdentity, manager.sensorState, manager.stagingFailed) { identity, state, failed ->
        secondSensorOf(identity, state, failed)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), secondSensorOf(manager.stagingIdentity.value, manager.sensorState.value, manager.stagingFailed.value))

    /** A question to confirm, or what happened: the title and the text of the dialog, or null. */
    data class Dialog(val title: String, val text: String, val confirm: (() -> Unit)?)

    private val _dialog = MutableStateFlow<Dialog?>(null)
    val dialog: StateFlow<Dialog?> = _dialog.asStateFlow()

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

    /** Opens the wizard for a second sensor, that soaks while the sensor in use feeds the loop. */
    fun startSecondSensor() {
        _wizard.value = Libre3WizardState(slot = SensorSlot.STAGING)
    }

    /**
     * Asks the user to confirm the switch to the second sensor, with the texts of its offer: the warning of an early
     * switch too. The switch itself checks the rules again, because time passes until the user confirms.
     */
    fun askSwitch() {
        val offer = manager.switchOffer()
        if (offer == null) {
            val reason = manager.switchRefusal(allowEarly = true) ?: PromotionRejectReason.STAGING_NOT_SETTLED
            _dialog.value = Dialog(rh.gs(Libre3Strings.libre3_tab_second), rh.gs(Libre3SwitchTexts.result(PromotionResult.Rejected(reason))), confirm = null)
            return
        }
        val lines = Libre3SwitchTexts.confirmation(offer, rh)
        _dialog.value = Dialog(title = lines[0].text, text = lines[1].text) {
            viewModelScope.launch {
                val result = manager.promote(allowEarly = offer == CgmSecondSensor.SwitchOffer.EARLY)
                _dialog.value = Dialog(rh.gs(Libre3Strings.libre3_tab_second), rh.gs(Libre3SwitchTexts.result(result)), confirm = null)
            }
        }
    }

    /** Asks the user to confirm that the second sensor is given up. */
    fun askGiveUpSecond() {
        _dialog.value = Dialog(rh.gs(Libre3Strings.libre3_second_give_up), rh.gs(Libre3Strings.libre3_second_give_up_confirm)) {
            manager.forgetStaging()
            _dialog.value = null
        }
    }

    fun closeDialog() {
        _dialog.value = null
    }

    fun wizardNext() = _wizard.update { it?.next() }

    fun wizardBack() = _wizard.update { it?.back() }

    fun closeWizard() {
        _wizard.value = null
    }

    /** A sensor in the NFC field while the wizard is open. Only its two scan steps take one. */
    fun onWizardTag(tag: Libre3NfcTag) {
        val state = _wizard.value?.takeIf { it.waitsForScan } ?: return
        onTag(tag, state.consent, state.slot)
    }

    /** Reads the sensor in [tag] into [slot]. [consent] is set only after the user agreed, and it is good only for that tag. */
    private fun onTag(tag: Libre3NfcTag, consent: Libre3NfcConsent?, slot: SensorSlot) {
        // One scan at a time. The check and the set are one step, so two tags that come at the same time do not both scan.
        if (!_scanning.compareAndSet(expect = false, update = true)) return
        _wizard.update { it?.scanStarted() }
        viewModelScope.launch {
            try {
                val outcome = manager.scan(tag, consent, slot)
                _wizard.update { it?.scanDone(outcome) }
            } finally {
                _scanning.value = false
            }
        }
    }

    fun forgetSensor() = manager.forgetSensor()

    /** True with the `emulate_libre3` option file: the scan steps then have buttons in place of NFC. */
    val emulated: Boolean get() = emulatorHost.emulator != null

    /** Scans the emulated sensor, as a phone held to it would. With [putOnNew] a new sensor is put on the body first. */
    fun scanEmulated(putOnNew: Boolean) {
        val emulator = emulatorHost.emulator ?: return
        if (putOnNew) emulator.newSensor()
        onWizardTag(emulator.tag())
    }

    private fun inputOf(quad: Quad, reading: GV?) = Libre3StatusInput(
        identity = quad.identity,
        linkState = quad.link,
        sensorState = quad.state,
        stoppedReason = quad.stopped,
        sensorError = manager.hasSensorError(),
        lastReading = reading,
        bluetoothOff = !(emulatorHost.emulator?.bluetoothOn ?: phone.isBluetoothOn()),
        nowMs = dateUtil.now(),
        hasSecondSensor = quad.state.secondSensor != null
    )

    private fun secondSensorOf(identity: Libre3SensorIdentity?, state: CgmSensorState, failed: Boolean): Libre3SecondSensorInput? {
        val shown = state.secondSensor ?: return null
        return Libre3SecondSensorInput(identity ?: return null, shown, failed)
    }

    private data class Quad(
        val identity: Libre3SensorIdentity?,
        val link: Libre3LinkState,
        val state: CgmSensorState,
        val stopped: String?
    )
}
