package app.aaps.pump.omnipod.dashctl.comm.session

import app.aaps.pump.omnipod.dashctl.comm.Ids
import app.aaps.pump.omnipod.dashctl.comm.message.MessageChannel
import app.aaps.pump.omnipod.dashctl.comm.pair.CommandSigner
import app.aaps.pump.omnipod.dashctl.driver.DashO5ActivationSteps
import app.aaps.pump.omnipod.dashctl.pod.definition.AlertConfiguration
import app.aaps.pump.omnipod.dashctl.session.DashAlertSettings

/**
 * The pairing and session rules of a pod type that is not Dash. The iOS pump takes one; without one
 * (the default) it is a Dash pump, exactly as before.
 *
 * Omnipod 5 gives `O5PodLink` (`:pump:omnipod:o5ctl`), the part of milos/o5 `O5BleManagerImpl` and
 * `O5Connection` that differs from Dash: the controller id of a certificate, the O5 key exchange, the
 * ids `Ids.forController` and a signer for the insulin commands. It is an interface here so this
 * module does not depend on `:pump:omnipod:o5ctl`.
 *
 * Every function is called by the pump with its command lock held, on its worker thread.
 */
interface PodSessionRules {

    /**
     * Called before the scan for a new pod. Picks what the pairing needs (for O5: the controller id
     * and the pod id) and stores it. Throws when no pairing is possible (for O5: no certificate); the
     * activation then fails with that message and nothing is scanned.
     */
    fun beforePairingScan()

    /**
     * Pairs the new pod on [messageIO] and stores the result in the pod state (the LTK and the ids).
     * Returns the message counter the first session starts with (`PairResult.msgSeq`). Throws on a
     * failure.
     */
    fun pair(messageIO: MessageChannel): Byte

    /** The ids of the session set up and of every command. Throws when the pod is not paired. */
    fun sessionIds(): Ids

    /** The signer of the insulin and deactivate commands, or null for none. */
    fun commandSigner(): CommandSigner?

    /**
     * The controller id HELLO carries (O5: the low 32 bits of the stored controller id), or null for
     * the Dash id. The radio of the pod type reads it when it says HELLO.
     */
    fun helloControllerId(): Int? = null

    /**
     * The steps of the activation that are not Dash (O5: the AID setup batch and the O5 expiration
     * alerts), or null for a Dash activation. [aidSetup] sends one AID setup command on the session
     * of the pump (`Session.sendAidSetupCommand`) and gives back the answer without its prefix.
     */
    fun activationSteps(aidSetup: (payload: ByteArray, expectedResponsePrefix: String) -> ByteArray): DashO5ActivationSteps? = null

    /**
     * True when a bolus uses the Omnipod 5 format, as milos/o5 `O5PumpPlugin` builds it: the O5
     * bolus info (meal 0 U, correction = the bolus) and the fixed pulse interval of
     * [O5_BOLUS_DELAY_BETWEEN_PULSES_EIGHTH_SECONDS]. False: the Dash format with the pulse rate the
     * pod gave at activation.
     */
    val usesO5BolusFormat: Boolean get() = false

    /**
     * True for the pairing rules of milos/o5, in activation part 1:
     * - a pod that is paired but took no command yet is paired again (`O5PodActivation.initializePod`).
     *   On a real pod a pairing ended as done, but its key never gave a session;
     * - a pairing that fails is tried once more after [PAIRING_RETRY_DELAY_MS]
     *   (`O5BleManagerImpl.pairNewPod`).
     *
     * False: Dash, a paired pod is never paired again and a failed pairing is not tried again.
     */
    val pairsAgainBeforeFirstCommand: Boolean get() = false

    /**
     * The alerts a changed alert setting sends to a running pod (`CommandUpdateAlertConfiguration`),
     * or null for the Dash alerts (`DashAlerts.updateAlertConfigurations`). Omnipod 5 gives the O5
     * expiration alerts and the low reservoir alert, as milos/o5 `O5PumpPlugin.updateAlertConfiguration`.
     *
     * @param expiryMs the end of the pod life (epoch ms).
     * @param nowMs the phone clock (epoch ms).
     */
    fun alertConfigurations(settings: DashAlertSettings, expiryMs: Long, nowMs: Long): List<AlertConfiguration>? = null

    companion object {

        /** milos/o5 `O5PumpPlugin.BOLUS_DELAY_BETWEEN_PULSES_EIGHTH_SECONDS`: 2 seconds per pulse. */
        const val O5_BOLUS_DELAY_BETWEEN_PULSES_EIGHTH_SECONDS: Byte = 16

        /** milos/o5 `O5BleManagerImpl.pairNewPod`: the wait before the second pairing try. */
        const val PAIRING_RETRY_DELAY_MS = 3_000L
    }
}
