package app.aaps.plugins.source.libre3.compose

import app.aaps.core.interfaces.source.SensorSlot
import app.aaps.plugins.source.libre3.Libre3ScanOutcome
import app.aaps.plugins.source.libre3.nfc.Libre3NfcConsent
import app.aaps.plugins.source.libre3.nfc.Libre3NfcFailure

/** The steps of the scan wizard, in order. */
enum class Libre3WizardStep {

    /** What must be ready before a scan. */
    PREPARE,

    /** The first scan. It only reads the sensor. */
    READ,

    /** The question: start this sensor, or take it from the app that holds it? */
    CONFIRM,

    /** The second scan. It writes to the sensor the user agreed to. */
    WRITE,

    /** The result. */
    DONE
}

/** Why a scan gave no sensor, for the text on the screen. */
enum class Libre3ScanFailure { NOT_ACTIVE, NOT_LIBRE3, SENSOR_REFUSED, READ_FAILED, NOT_STORED, OTHER_SLOT }

/**
 * The scan wizard at one moment. Pure: each function gives the next state.
 *
 * The rule for consent is in `Libre3NfcSession`. This state gives the user's yes only to the [Libre3WizardStep.WRITE]
 * scan, and only for the tag the user was asked about.
 */
data class Libre3WizardState(
    val step: Libre3WizardStep = Libre3WizardStep.PREPARE,
    /** The sensor the user is asked about, or said yes to. */
    val asked: Libre3ScanOutcome.NeedsConsent? = null,
    /** True when the second scan met another sensor than the one the user agreed to. */
    val otherSensor: Boolean = false,
    /** Why the last scan failed. The user can scan again on the same step. */
    val failure: Libre3ScanFailure? = null,
    val result: Libre3ScanOutcome.Stored? = null,
    /** Where the sensor goes: it feeds the loop, or it soaks as the second sensor. */
    val slot: SensorSlot = SensorSlot.PRODUCTION
) {

    val waitsForScan: Boolean get() = step == Libre3WizardStep.READ || step == Libre3WizardStep.WRITE

    /** The user's yes, for the second scan only. */
    val consent: Libre3NfcConsent? get() = asked?.takeIf { step == Libre3WizardStep.WRITE }?.let { Libre3NfcConsent(it.tagId, it.activate) }

    /** To leave now would leave a sensor that is not connected. */
    val askBeforeLeaving: Boolean get() = step == Libre3WizardStep.CONFIRM || step == Libre3WizardStep.WRITE

    fun next(): Libre3WizardState = when (step) {
        Libre3WizardStep.PREPARE -> Libre3WizardState(Libre3WizardStep.READ, slot = slot)
        Libre3WizardStep.CONFIRM -> copy(step = Libre3WizardStep.WRITE, otherSensor = false)
        else                     -> this
    }

    fun back(): Libre3WizardState = when (step) {
        Libre3WizardStep.READ    -> Libre3WizardState(Libre3WizardStep.PREPARE, slot = slot)
        Libre3WizardStep.CONFIRM -> Libre3WizardState(Libre3WizardStep.READ, slot = slot)
        Libre3WizardStep.WRITE   -> copy(step = Libre3WizardStep.CONFIRM, failure = null)
        else                     -> this
    }

    fun scanStarted(): Libre3WizardState = copy(failure = null)

    fun scanDone(outcome: Libre3ScanOutcome): Libre3WizardState = when (outcome) {
        Libre3ScanOutcome.NotActive          -> copy(failure = Libre3ScanFailure.NOT_ACTIVE)
        is Libre3ScanOutcome.Failed          -> copy(failure = failureOf(outcome.failure))

        is Libre3ScanOutcome.NeedsConsent    -> Libre3WizardState(
            step = Libre3WizardStep.CONFIRM,
            asked = outcome,
            otherSensor = step == Libre3WizardStep.WRITE && asked != null && asked.serialNumber != outcome.serialNumber,
            slot = slot
        )

        // A sensor that was written to, but whose pairing data did not reach the disk, cannot be reached by Bluetooth.
        is Libre3ScanOutcome.Stored          ->
            if (outcome.result.readyForBle) copy(step = Libre3WizardStep.DONE, result = outcome, failure = null)
            else copy(failure = Libre3ScanFailure.NOT_STORED)
    }

    private fun failureOf(failure: Libre3NfcFailure): Libre3ScanFailure = when (failure) {
        Libre3NfcFailure.NOT_A_LIBRE3_SENSOR    -> Libre3ScanFailure.NOT_LIBRE3
        Libre3NfcFailure.SENSOR_REFUSED         -> Libre3ScanFailure.SENSOR_REFUSED
        Libre3NfcFailure.LINK_LOST              -> Libre3ScanFailure.READ_FAILED
        Libre3NfcFailure.PHONE_STORAGE_FAILED   -> Libre3ScanFailure.NOT_STORED
        Libre3NfcFailure.SAME_SENSOR_OTHER_SLOT -> Libre3ScanFailure.OTHER_SLOT
    }
}
