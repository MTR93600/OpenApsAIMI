package app.aaps.plugins.source.libre3.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.AapsCard
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.StatusLevel
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.core.ui.compose.pump.KeepScreenOnEffect
import app.aaps.core.ui.compose.pump.WizardButton
import app.aaps.core.ui.compose.pump.WizardScreen
import app.aaps.core.ui.compose.pump.WizardStepLayout
import app.aaps.core.ui.compose.pump.rememberBluetoothEnableRequest
import app.aaps.core.ui.compose.statusLevelToColor
import app.aaps.core.ui.compose.stringResource
import app.aaps.plugins.source.libre3.Libre3Strings
import app.aaps.plugins.source.libre3.nfc.Libre3NfcTag
import app.aaps.plugins.source.libre3.nfc.Libre3NfcUids
import app.aaps.plugins.source.libre3.ports.Libre3Phone

/** What the phone has ready for a scan. */
private data class PhoneState(val hasNfc: Boolean, val nfcOn: Boolean, val bluetoothAllowed: Boolean, val bluetoothOn: Boolean) {

    val all: Boolean get() = nfcOn && bluetoothAllowed && bluetoothOn
}

/** What the buttons of the wizard do. */
internal class Libre3WizardActions(
    val onNext: () -> Unit,
    val onBack: () -> Unit,
    val onClose: () -> Unit,
    val onTag: (Libre3NfcTag) -> Unit,
    /** Scans the emulated sensor, or null with a real one. True puts a new sensor on first. */
    val onScanEmulated: ((putOnNew: Boolean) -> Unit)? = null
)

/**
 * The wizard that starts a sensor or takes one over, in the frame of the pump wizards ([WizardScreen]) as the other CGM
 * drivers. What it does is in [Libre3WizardState].
 */
@Composable
internal fun Libre3ScanWizard(
    state: Libre3WizardState,
    scanning: Boolean,
    phone: Libre3Phone,
    actions: Libre3WizardActions,
    setToolbarConfig: (ToolbarConfig) -> Unit
) {
    val emulated = actions.onScanEmulated != null
    val read = { readPhoneState(phone, emulated) }
    var ready by remember { mutableStateOf(read()) }
    // The user can come back from the phone's settings, where NFC or Bluetooth was turned on.
    LifecycleResumeEffect(Unit) {
        ready = read()
        onPauseOrDispose { }
    }
    // On for the whole wizard, also on the steps that take no scan: a phone that still touches the sensor would else get
    // the tag again from Android, as a new scan. It also keeps the sensor from the Libre app.
    if (!emulated && ready.nfcOn) phone.NfcReader(actions.onTag)

    WizardScreen(
        currentStep = state.step,
        totalSteps = Libre3WizardStep.entries.size,
        currentStepIndex = state.step.ordinal,
        canGoBack = !scanning,
        onBack = actions.onClose,
        cancelDialogTitle = stringResource(Libre3Strings.libre3_start),
        cancelDialogText = stringResource(Libre3Strings.libre3_wizard_leave),
        askBeforeLeaving = state.askBeforeLeaving,
        title = stringResource(Libre3Strings.libre3_start),
        setToolbarConfig = setToolbarConfig
    ) { step, onCancel ->
        when (step) {
            Libre3WizardStep.PREPARE -> PrepareStep(ready, phone, onChanged = { ready = read() }, onNext = actions.onNext, onCancel = onCancel)
            Libre3WizardStep.READ    -> ScanStep(state, scanning, ready, phone, Libre3Strings.libre3_wizard_read_title, Libre3Strings.libre3_wizard_read_text, actions)
            Libre3WizardStep.CONFIRM -> ConfirmStep(state, scanning, actions)
            Libre3WizardStep.WRITE   -> ScanStep(state, scanning, ready, phone, Libre3Strings.libre3_wizard_write_title, Libre3Strings.libre3_wizard_write_text, actions)
            Libre3WizardStep.DONE    -> DoneStep(state, onClose = actions.onClose)
        }
    }
}

private fun readPhoneState(phone: Libre3Phone, emulated: Boolean): PhoneState {
    if (emulated) return PhoneState(hasNfc = true, nfcOn = true, bluetoothAllowed = true, bluetoothOn = true)
    val nfcOn = phone.isNfcOn()
    return PhoneState(hasNfc = nfcOn != null, nfcOn = nfcOn == true, bluetoothAllowed = phone.isBluetoothAllowed(), bluetoothOn = phone.isBluetoothOn())
}

@Composable
private fun PrepareStep(ready: PhoneState, phone: Libre3Phone, onChanged: () -> Unit, onNext: () -> Unit, onCancel: () -> Unit) {
    val turnBluetoothOn = rememberBluetoothEnableRequest { onChanged() }
    val requestPermission = phone.rememberPermissionRequest(onChanged)
    WizardStepLayout(
        primaryButton = WizardButton(stringResource(CoreUiStrings.next), onNext, enabled = ready.all),
        secondaryButton = WizardButton(stringResource(CoreUiStrings.cancel), onCancel)
    ) {
        StepTitle(Libre3Strings.libre3_wizard_prepare_title)
        Body(stringResource(Libre3Strings.libre3_wizard_prepare_text))
        Body(stringResource(Libre3Strings.libre3_only_one_app))
        NfcRequirement(ready, phone::openNfcSettings)
        when {
            // Android lets an app ask for Bluetooth only with the permission.
            !ready.bluetoothAllowed -> Missing(Libre3Strings.libre3_wizard_permission, Libre3Strings.libre3_wizard_allow, requestPermission)
            !ready.bluetoothOn      -> Missing(Libre3Strings.libre3_state_bluetooth_off, Libre3Strings.libre3_wizard_turn_on, turnBluetoothOn)
            else                    -> Ready(stringResource(Libre3Strings.libre3_wizard_bluetooth_on))
        }
    }
}

@Composable
private fun NfcRequirement(ready: PhoneState, onOpenSettings: () -> Unit) {
    when {
        !ready.hasNfc -> Missing(Libre3Strings.libre3_nfc_missing, null, null)
        !ready.nfcOn  -> Missing(Libre3Strings.libre3_nfc_off, Libre3Strings.libre3_open_nfc_settings, onOpenSettings)
        else          -> Ready(stringResource(Libre3Strings.libre3_wizard_nfc_on))
    }
}

/** Both scans. The first one only reads, the second one has the user's yes. A failed scan stays here with its reason. */
@Composable
private fun ScanStep(
    state: Libre3WizardState,
    scanning: Boolean,
    ready: PhoneState,
    phone: Libre3Phone,
    title: TextRef,
    text: TextRef,
    actions: Libre3WizardActions
) {
    KeepScreenOnEffect()
    WizardStepLayout(secondaryButton = WizardButton(stringResource(CoreUiStrings.back), actions.onBack, enabled = !scanning)) {
        StepTitle(title)
        state.asked?.takeIf { state.step == Libre3WizardStep.WRITE }?.let { SerialCard(it.serialNumber) }
        Body(stringResource(text))
        if (!ready.nfcOn) NfcRequirement(ready, phone::openNfcSettings)
        else if (scanning) Busy(stringResource(Libre3Strings.libre3_scan_reading))
        else Body(stringResource(Libre3Strings.libre3_scan_hold))
        state.failure?.let { Problem(stringResource(failureText(it))) }
        actions.onScanEmulated?.let { scan ->
            Body(stringResource(Libre3Strings.libre3_emulated_scan_text))
            Button(onClick = { scan(false) }, enabled = !scanning, modifier = Modifier.fillMaxWidth()) { Text(stringResource(Libre3Strings.libre3_scan)) }
            // The second scan is for the sensor the user agreed to.
            if (state.step == Libre3WizardStep.READ)
                OutlinedButton(onClick = { scan(true) }, enabled = !scanning, modifier = Modifier.fillMaxWidth()) { Text(stringResource(Libre3Strings.libre3_emulated_scan_new)) }
        }
    }
}

/** The last look before something changes on the sensor. */
@Composable
private fun ConfirmStep(state: Libre3WizardState, scanning: Boolean, actions: Libre3WizardActions) {
    val asked = state.asked ?: return
    WizardStepLayout(
        primaryButton = WizardButton(stringResource(CoreUiStrings.next), actions.onNext, enabled = !scanning),
        secondaryButton = WizardButton(stringResource(CoreUiStrings.back), actions.onBack, enabled = !scanning)
    ) {
        StepTitle(if (asked.activate) Libre3Strings.libre3_consent_activate_title else Libre3Strings.libre3_consent_take_over_title)
        if (state.otherSensor) Warning(stringResource(Libre3Strings.libre3_wizard_other_sensor))
        SerialCard(asked.serialNumber)
        Body(stringResource(if (asked.activate) Libre3Strings.libre3_consent_activate else Libre3Strings.libre3_consent_take_over))
        if (!asked.activate) Warning(stringResource(Libre3Strings.libre3_consent_other_apps))
        Body(stringResource(Libre3Strings.libre3_consent_nothing_yet))
    }
}

@Composable
private fun DoneStep(state: Libre3WizardState, onClose: () -> Unit) {
    val result = state.result?.result ?: return
    WizardStepLayout(primaryButton = WizardButton(stringResource(CoreUiStrings.finish), onClose)) {
        StepTitle(Libre3Strings.libre3_scan_ok_title)
        Ready(stringResource(Libre3Strings.libre3_scan_ok, result.identity.serialNumber))
        if (result.commandUsed == Libre3NfcUids.CMD_ACTIVATE) Ready(stringResource(Libre3Strings.libre3_scan_started, result.identity.warmupMinutes))
    }
}

private fun failureText(failure: Libre3ScanFailure): TextRef = when (failure) {
    Libre3ScanFailure.NOT_ACTIVE     -> Libre3Strings.libre3_scan_failed_not_active
    Libre3ScanFailure.NOT_LIBRE3     -> Libre3Strings.libre3_scan_failed_not_libre3
    Libre3ScanFailure.SENSOR_REFUSED -> Libre3Strings.libre3_scan_failed_refused
    Libre3ScanFailure.READ_FAILED    -> Libre3Strings.libre3_scan_failed_read
    Libre3ScanFailure.NOT_STORED     -> Libre3Strings.libre3_scan_failed_not_stored
    Libre3ScanFailure.OTHER_SLOT     -> Libre3Strings.libre3_scan_failed_other_slot
}

@Composable
private fun SerialCard(serial: String) {
    AapsCard(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.padding(AapsSpacing.extraLarge), horizontalArrangement = Arrangement.spacedBy(AapsSpacing.medium)) {
            Text(stringResource(Libre3Strings.libre3_row_serial), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(serial, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun StepTitle(text: TextRef) = Text(stringResource(text), style = MaterialTheme.typography.titleLarge)

@Composable
private fun Body(text: String) = Text(text, style = MaterialTheme.typography.bodyLarge)

@Composable
private fun Problem(text: String) = Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)

@Composable
private fun Ready(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(AapsSpacing.medium), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = statusLevelToColor(StatusLevel.NORMAL))
        Body(text)
    }
}

@Composable
private fun Warning(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(AapsSpacing.medium)) {
        Icon(Icons.Filled.Warning, contentDescription = stringResource(CoreUiStrings.warning), tint = statusLevelToColor(StatusLevel.WARNING))
        Body(text)
    }
}

/** Something the phone needs first, with the button that fixes it. */
@Composable
private fun Missing(text: TextRef, button: TextRef?, onClick: (() -> Unit)?) {
    AapsCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.extraLarge), verticalArrangement = Arrangement.spacedBy(AapsSpacing.medium)) {
            Warning(stringResource(text))
            if (button != null && onClick != null) Button(onClick = onClick) { Text(stringResource(button)) }
        }
    }
}

@Composable
private fun Busy(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(AapsSpacing.large), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(modifier = Modifier.size(AapsSpacing.xxLarge))
        Body(text)
    }
}
