package app.aaps.pump.omnipod.o5ctl.driver

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.pump.omnipod.dashctl.driver.DashActivation
import app.aaps.pump.omnipod.dashctl.driver.DashActivationPod
import app.aaps.pump.omnipod.dashctl.driver.DashO5ActivationSteps
import app.aaps.pump.omnipod.dashctl.pod.definition.AlertConfiguration
import app.aaps.pump.omnipod.dashctl.session.DashPodStateManager
import app.aaps.pump.omnipod.o5ctl.pod.command.aid.O5AidSetupChannel
import app.aaps.pump.omnipod.o5ctl.pod.command.aid.O5AidSetupCommands
import app.aaps.pump.omnipod.o5ctl.pod.util.buildO5ExpirationAlerts

/**
 * The Omnipod 5 parts of the activation that `dashctl` does not own: the AID setup batch
 * ([O5AidSetupCommands]) and the O5 expiration alerts ([buildO5ExpirationAlerts]).
 *
 * @param channel where the AID setup commands go: `dashctl` `Session.sendAidSetupCommand` on a pod.
 * @param now the phone clock (epoch ms): the UTC time of the AID setup.
 */
class O5ActivationSteps(
    private val channel: O5AidSetupChannel,
    private val now: () -> Long,
    private val aapsLogger: AAPSLogger,
) : DashO5ActivationSteps {

    override fun sendAidSetup() = O5AidSetupCommands.send(channel, now())

    override fun expirationAlerts(expiryMs: Long, nowMs: Long, reminderHours: Long?, alarmHours: Long?): List<AlertConfiguration> =
        buildO5ExpirationAlerts(expiryMs, nowMs, reminderHours, alarmHours, aapsLogger)
}

/**
 * The activation of an Omnipod 5 pod: milos/o5 `O5PodActivation`, built on [DashActivation] with
 * [O5ActivationSteps]. The order of the commands, the guard of each step on the stored progress and
 * the differences from milos/o5 are described on [DashActivation].
 *
 * The pairing (milos/o5 `pairNewPod`, the first thing `initializePod` does) is not part of it, as for
 * Dash: the pump pairs and sets up the session before part 1.
 *
 * The nonce of the commands is [DashActivation.NONCE], the same value as milos/o5 `O5_FIXED_NONCE`
 * (`pod/definition/O5Protocol.kt`), so that file is not ported.
 *
 * Ported from milos/o5 `pump/omnipod/omnipod5/.../O5PodActivation.kt`.
 */
fun o5Activation(
    state: DashPodStateManager,
    pod: DashActivationPod,
    aidSetup: O5AidSetupChannel,
    logger: AAPSLogger,
    now: () -> Long,
    sleep: suspend (Long) -> Unit,
): DashActivation = DashActivation(state, pod, logger, now, sleep, o5 = O5ActivationSteps(aidSetup, now, logger))
