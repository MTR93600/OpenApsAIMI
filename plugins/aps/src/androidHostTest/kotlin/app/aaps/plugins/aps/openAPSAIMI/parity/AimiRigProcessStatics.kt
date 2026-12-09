package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.plugins.aps.openAPSAIMI.AimiUamHandler
import app.aaps.plugins.aps.openAPSAIMI.ISF.CommandedIsf
import app.aaps.plugins.aps.openAPSAIMI.ISF.WorkingIsf
import app.aaps.plugins.aps.openAPSAIMI.IsfSourceTelemetry
import app.aaps.plugins.aps.openAPSAIMI.orchestration.AimiLoopTelemetry
import app.aaps.plugins.aps.openAPSAIMI.physio.thermal.ThermalDataCache
import app.aaps.plugins.aps.openAPSAIMI.physio.thermal.ThermalDataWindowMTR
import app.aaps.plugins.aps.openAPSAIMI.pkpd.IsfTddProvider
import app.aaps.plugins.aps.openAPSAIMI.pkpd.PkpdTickTelemetry
import app.aaps.plugins.aps.openAPSAIMI.pkpd.TrajectoryRuntimeRepository
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * The process-wide values the tick can read or write that have no reset function of their own. The
 * shell of the app sets some of them before a tick (`OpenAPSAIMIPlugin`), the tick sets others.
 *
 * A session of the rig must not see what the session before it left in them: a replay that is
 * helped by a value the recording left behind is not a replay from the capture alone. So
 * `AimiReplayRig` calls [resetToNewProcess] at the start and at the end of every session, and
 * before every engine of a session.
 *
 * The values are set with Java reflection where the production code gives no way to set them. This
 * file changes no production code.
 *
 * Measured on 2026-12-09 on the 60 scenarios, each group of [LEFTOVERS] set at the start of a session:
 * - `AimiUamHandler.confidenceSupplier` (set to 0.9) changed the dose (rate, units, duration,
 *   eventualBG) in 59 scenarios. The app installs it and it reads the preference `AimiUamConfidence`
 *   (default 0.5). Since then the confidence is an argument of the tick (`uamConfidence`): the shell
 *   reads the handler one time before the tick, the tick does not read it, and the rig gives the
 *   confidence of the scenario (`AimiReplayScenario.uamConfidence`). The leftover stays in the list
 *   to hold that a supplier left in the process changes nothing.
 * - `PkpdTickTelemetry.peakGovConsole` adds one line to `consoleLog` of the result.
 * - `IsfSourceTelemetry` and `CommandedIsf` change the decision line record only.
 * - `WorkingIsf`, `IsfTddProvider`, `PkpdTickTelemetry.learning` and the tick counter change nothing:
 *   the tick writes them before it reads them, or does not read them.
 * A capture holds none of these but the ISF of the profile (`AimiReplayArguments.profileStaticIsfMgdl`).
 */
internal object AimiRigProcessStatics {

    /**
     * The fields of `IsfSourceTelemetry` that can change, with no value in a new process. The field
     * `lastSource` is not here: it is never null, `IsfSourceTelemetry.reset` sets it.
     */
    private val ISF_TELEMETRY_FIELDS: Set<String> = setOf(
        "lastDynamicMgdl", "lastAgeMs", "lastCacheKey", "lastCacheGlucoseMgdl", "lastCalcPath", "lastCacheSize",
        "lastProfileStaticMgdl", "lastCommandFloorMultiplier", "lastKalmanFastIsf", "lastIsfAdjEngine", "lastFusedSlowIsf",
        "lastTrustFast", "lastDynamicFactor", "lastTrajectoryMultiplier", "lastPhysioIsfFactor", "lastStressIsfFloorActive",
        "lastStressIsfFloorReason", "lastStressIsfFloorIsfMgdl", "lastStressIsfFloorAwakeRestingBpm",
        "lastProfileRelativeShadowMgdl", "lastProfileRelativeBoundHit",
    )

    private fun setStatic(owner: Class<*>, name: String, value: Any?) {
        val field = owner.getDeclaredField(name)
        field.isAccessible = true
        field.set(null, value)
    }

    private fun getStatic(owner: Class<*>, name: String): Any? {
        val field = owner.getDeclaredField(name)
        field.isAccessible = true
        return field.get(null)
    }

    /** The names of the static fields of [owner] that can change. */
    private fun changeableFields(owner: Class<*>): Set<String> =
        owner.declaredFields.filter { Modifier.isStatic(it.modifiers) && !Modifier.isFinal(it.modifiers) }.map { it.name }.toSet()

    /** Gives every value of this file the value it has in a process that ran no tick and no shell step yet. */
    fun resetToNewProcess() {
        // A field added to `IsfSourceTelemetry` must be added here too. Without this check it would
        // keep its value from one session to the next, and nobody would see it.
        val telemetryFields = changeableFields(IsfSourceTelemetry::class.java)
        check(telemetryFields == ISF_TELEMETRY_FIELDS + "lastSource") {
            "replay rig: the fields of IsfSourceTelemetry changed, bring AimiRigProcessStatics up to date: " +
                ((telemetryFields - ISF_TELEMETRY_FIELDS - "lastSource") + (ISF_TELEMETRY_FIELDS - telemetryFields)).sorted()
        }
        IsfSourceTelemetry.reset()
        for (name in ISF_TELEMETRY_FIELDS) setStatic(IsfSourceTelemetry::class.java, name, null)
        setStatic(CommandedIsf::class.java, "lastPreFloorMgdlPerU", null)
        WorkingIsf.resetLastApplied()
        // 45.0 is the start value of the field `isf` of `IsfTddProvider`.
        IsfTddProvider.set(45.0)
        setStatic(PkpdTickTelemetry::class.java, "kinetics", null)
        PkpdTickTelemetry.learning.clear()
        PkpdTickTelemetry.peakGovConsole.record(null)
        (getStatic(AimiLoopTelemetry::class.java, "tickSeq") as AtomicLong).set(0L)
        (getStatic(AimiLoopTelemetry::class.java, "ring") as MutableCollection<*>).clear()
        ThermalDataCache.update(ThermalDataWindowMTR())
        (getStatic(TrajectoryRuntimeRepository::class.java, "latestRef") as AtomicReference<*>).set(null)
        AimiUamHandler.installPredictor(null)
        AimiUamHandler.installConfidenceSupplier(null)
    }

    /**
     * Each group of values of this file with the code that gives it another value than a new process
     * has, by the name of the group. The thermal window is left out.
     */
    val LEFTOVERS: Map<String, () -> Unit> = linkedMapOf(
        "IsfSourceTelemetry" to {
            IsfSourceTelemetry.record(IsfSourceTelemetry.SOURCE_DYNAMIC_STALE, dynamicMgdl = 321.0, ageMs = 654_321L, cacheKey = 11L, cacheGlucoseMgdl = 22L)
            IsfSourceTelemetry.recordCalcPath("CALC", cacheSize = 77)
            IsfSourceTelemetry.recordProfileStatic(999.0)
            IsfSourceTelemetry.recordCommandFloorMultiplier(0.77)
            IsfSourceTelemetry.recordComponents(
                kalmanFastIsf = 1.0, isfAdjEngine = 2.0, fusedSlowIsf = 3.0, trustFast = 0.4, dynamicFactor = 5.0, trajectoryMultiplier = 6.0,
            )
            IsfSourceTelemetry.recordPhysioFactor(1.11)
            IsfSourceTelemetry.recordStressIsfFloor(active = true, reason = "leftover", flooredIsfMgdl = 88.0, awakeRestingBpm = 66)
            IsfSourceTelemetry.recordProfileRelativeShadow(blendedMgdl = 100.0, profileIsfMgdl = 40.0)
        },
        "CommandedIsf" to { setStatic(CommandedIsf::class.java, "lastPreFloorMgdlPerU", 123.0) },
        // Sets `lastApplied` and `raisedEarly`: the floor of 80 raises the value of 50.
        "WorkingIsf" to { WorkingIsf.finalize(workingIsfMgdlPerU = 50.0, physioIsfFactor = 1.0, stressFloorIsfMgdlPerU = 80.0) },
        "IsfTddProvider" to { IsfTddProvider.set(999.0) },
        "PkpdTickTelemetry.learning" to { PkpdTickTelemetry.learning.record(atMs = 1L, accepted = false, blockedBy = "leftover") },
        "PkpdTickTelemetry.peakGovConsole" to { PkpdTickTelemetry.peakGovConsole.record("PEAK_GOV leftover of another session") },
        "AimiLoopTelemetry.tickSeq" to { (getStatic(AimiLoopTelemetry::class.java, "tickSeq") as AtomicLong).set(5_000L) },
        "AimiUamHandler.confidenceSupplier" to { AimiUamHandler.installConfidenceSupplier { 0.9 } },
        // A model that proposes 1 U on every call. The tick gets its model as an argument, so it must not see this one.
        "AimiUamHandler.predictor" to { AimiUamHandler.installPredictor { _, _, _ -> 1f } },
    )

    /**
     * Gives the values of this file other values than a new process has, as a session that ran
     * before could have left them. Only for a test that shows that a session of the rig does not
     * depend on such leftovers.
     */
    fun fillWithLeftovers() {
        for (fill in LEFTOVERS.values) fill()
    }
}
