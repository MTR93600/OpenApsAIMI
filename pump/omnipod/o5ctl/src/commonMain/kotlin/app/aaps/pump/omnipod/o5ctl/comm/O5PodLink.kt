package app.aaps.pump.omnipod.o5ctl.comm

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.pump.omnipod.dashctl.comm.Id
import app.aaps.pump.omnipod.dashctl.comm.Ids
import app.aaps.pump.omnipod.dashctl.comm.exceptions.PairingException
import app.aaps.pump.omnipod.dashctl.comm.message.MessageChannel
import app.aaps.pump.omnipod.dashctl.comm.pair.CommandSigner
import app.aaps.pump.omnipod.dashctl.comm.session.PodSessionRules
import app.aaps.pump.omnipod.dashctl.driver.DashO5ActivationSteps
import app.aaps.pump.omnipod.dashctl.pod.definition.AlertConfiguration
import app.aaps.pump.omnipod.dashctl.pod.definition.AlertTrigger
import app.aaps.pump.omnipod.dashctl.pod.definition.AlertType
import app.aaps.pump.omnipod.dashctl.pod.definition.BeepRepetitionType
import app.aaps.pump.omnipod.dashctl.pod.definition.BeepType
import app.aaps.pump.omnipod.dashctl.session.DashAlertSettings
import app.aaps.pump.omnipod.dashctl.session.DashPodStateManager
import app.aaps.pump.omnipod.o5ctl.comm.pair.O5CertificateStore
import app.aaps.pump.omnipod.o5ctl.comm.pair.O5LTKExchanger
import app.aaps.pump.omnipod.o5ctl.comm.pair.O5RegistrationData
import app.aaps.pump.omnipod.o5ctl.crypto.P256Crypto
import app.aaps.pump.omnipod.o5ctl.crypto.platformP256Crypto
import app.aaps.pump.omnipod.o5ctl.driver.O5ActivationSteps
import app.aaps.pump.omnipod.o5ctl.pod.command.aid.O5AidSetupChannel
import app.aaps.pump.omnipod.o5ctl.pod.util.buildO5ExpirationAlerts
import kotlin.time.Clock

/**
 * The Omnipod 5 pairing and session rules for the `dashctl` pump ([PodSessionRules]). The rest of the
 * link (scan, connect, HELLO, the O5 packets) is `dashctl` with `PodProfile.OMNIPOD_5`; see [O5Radio].
 *
 * Ported from milos/o5 `O5BleManagerImpl` (`pairNewPod`, `pairNewPodAttempt`, `ids`) and
 * `O5Connection` (`hello`, `createSession`), on `dashctl` `DashPodStateManager` instead of
 * `O5PodStateManager` (Q3 of the plan). The same choices in the same order:
 * - [beforePairingScan]: the stored address of a pod that never got paired is forgotten; the
 *   controller id is the stored one when its certificate is still installed, else a random installed
 *   one ([O5RegistrationData.pickControllerId]); none: [PairingException]. The certificate store is
 *   built at once, so a broken certificate fails before the scan. The pod id is
 *   `DashPodStateManager.o5PodIdForPairing`; the controller id and the pod id are stored
 *   (`startO5Pairing`);
 * - [helloControllerId]: the stored controller id, which during a pairing is the one just picked
 *   (upstream `pairingControllerId ?: podState.controllerId`);
 * - [pair]: [O5LTKExchanger] with `myId` = the controller id and `podId` = the stored pod id, then
 *   `updateFromO5Pairing`; the session starts from `PairResult.msgSeq`;
 * - [sessionIds]: `Ids.forController(controllerId, podId)`;
 * - [commandSigner]: an [O5CertificateStore] for the stored controller id;
 * - [activationSteps]: the AID setup batch and the O5 expiration alerts (milos/o5 `O5PodActivation`);
 * - [usesO5BolusFormat]: every bolus with the O5 bolus info and a pulse every 2 s (milos/o5
 *   `O5PumpPlugin`);
 * - [alertConfigurations]: a changed alert setting sends the O5 expiration alerts and the low
 *   reservoir alert (milos/o5 `O5PumpPlugin.updateAlertConfiguration`).
 *
 * Not ported here (the plugin step decides): the second pairing attempt after 3 s of upstream
 * `pairNewPod`, and "a paired pod that took no command yet is paired again".
 */
class O5PodLink(
    private val aapsLogger: AAPSLogger,
    private val stateManager: DashPodStateManager,
    private val p256: P256Crypto = platformP256Crypto(),
    /** Builds the key exchanger; tests give a pod side. */
    private val newExchanger: (messageIO: MessageChannel, certStore: O5CertificateStore, myId: Id, podId: Id) -> O5LTKExchanger =
        { messageIO, certStore, myId, podId -> O5LTKExchanger(aapsLogger, messageIO, certStore, myId, podId) },
    /** The phone clock (epoch ms): the UTC time of the AID setup. */
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : PodSessionRules {

    override fun beforePairingScan() {
        stateManager.forgetUnpairedBluetoothAddress()?.let {
            aapsLogger.info(LTag.PUMPBTCOMM, "Forgetting saved O5 address $it of an unpaired pod")
        }
        val controllerId = stateManager.o5?.controllerId?.takeIf(O5RegistrationData::contains)
            ?: O5RegistrationData.pickControllerId
        if (controllerId == 0L) {
            throw PairingException("No O5 registration data available")
        }
        // Checks the certificate now (upstream builds the store before the scan).
        O5CertificateStore(aapsLogger, p256, controllerId)
        val podId = stateManager.o5PodIdForPairing(controllerId)
        stateManager.startO5Pairing(controllerId, podId)
        aapsLogger.info(LTag.PUMPBTCOMM, "O5 pairing with controller ${hexId(controllerId)}, pod id ${hexId(podId)}")
    }

    /**
     * The controller id HELLO carries, for `DashBleLink`: the low 32 bits of the stored controller id
     * (upstream `controllerId.toInt()`), or null when none is stored (then the Dash id is sent, with a
     * warning, as upstream).
     */
    override fun helloControllerId(): Int? = stateManager.o5?.controllerId?.toInt()

    /** The O5 activation steps: the AID setup batch on [aidSetup] and the O5 expiration alerts ([O5ActivationSteps]). */
    override fun activationSteps(aidSetup: (payload: ByteArray, expectedResponsePrefix: String) -> ByteArray): DashO5ActivationSteps =
        O5ActivationSteps(O5AidSetupChannel { payload, prefix -> aidSetup(payload, prefix) }, now, aapsLogger)

    /** milos/o5 `O5PumpPlugin` sends every bolus in the O5 format. */
    override val usesO5BolusFormat: Boolean get() = true

    /** milos/o5 `O5PodActivation.initializePod` and `O5BleManagerImpl.pairNewPod`. */
    override val pairsAgainBeforeFirstCommand: Boolean get() = true

    /**
     * milos/o5 `O5PumpPlugin.updateAlertConfiguration`: [buildO5ExpirationAlerts], then the low
     * reservoir alert, in that order and with the same values. A turned off reminder or alarm is passed
     * as null hours, as the activation does (`DashPluginRules.activatePodPart2`). Upstream reads the
     * hours from the preferences inside `buildO5ExpirationAlerts`; here they come from [settings].
     */
    override fun alertConfigurations(settings: DashAlertSettings, expiryMs: Long, nowMs: Long): List<AlertConfiguration> {
        val expiration = settings.expiration
        val lowReservoir = settings.lowReservoir
        return buildO5ExpirationAlerts(
            expiryMs = expiryMs,
            nowMs = nowMs,
            reminderHours = if (expiration.reminderEnabled) expiration.reminderHours.toLong() else null,
            alarmHours = if (expiration.alarmEnabled) expiration.alarmHours.toLong() else null,
            aapsLogger = aapsLogger,
        ) + AlertConfiguration(
            AlertType.LOW_RESERVOIR,
            enabled = lowReservoir.enabled,
            durationInMinutes = 0,
            autoOff = false,
            AlertTrigger.ReservoirVolumeTrigger((lowReservoir.units * 10).toShort()),
            BeepType.FOUR_TIMES_BIP_BEEP,
            BeepRepetitionType.XXX
        )
    }

    override fun pair(messageIO: MessageChannel): Byte {
        val o5 = stateManager.o5 ?: throw PairingException("No O5 pairing was started")
        val podIdLong = o5.podId ?: throw PairingException("No O5 pod id was chosen")
        val certStore = O5CertificateStore(aapsLogger, p256, o5.controllerId)
        val myId = Id.fromLong(certStore.controllerId)
        val podId = Id.fromLong(podIdLong)
        val pairResult = newExchanger(messageIO, certStore, myId, podId).o5NegotiateLTK()
        stateManager.updateFromO5Pairing(certStore.controllerId, podId.toLong(), pairResult.ltk, pairResult.msgSeq.toInt())
        aapsLogger.info(LTag.PUMPBTCOMM, "O5 pod $podId paired")
        return pairResult.msgSeq
    }

    override fun sessionIds(): Ids {
        val o5 = stateManager.o5 ?: throw PairingException("Missing controllerId, activate the O5 pod first")
        val podId = o5.podId ?: throw PairingException("Missing podId, activate the O5 pod first")
        return Ids.forController(Id.fromLong(o5.controllerId), Id.fromLong(podId))
    }

    override fun commandSigner(): CommandSigner {
        val controllerId = stateManager.o5?.controllerId
            ?: throw PairingException("Missing controllerId, cannot establish a signed O5 session")
        return O5CertificateStore(aapsLogger, p256, controllerId)
    }

    private fun hexId(value: Long): String = "0x" + (value and 0xFFFFFFFFL).toString(16).uppercase().padStart(8, '0')
}
