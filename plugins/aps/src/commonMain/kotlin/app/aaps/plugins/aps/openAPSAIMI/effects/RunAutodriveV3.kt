package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.data.model.SourceSensor
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.OapsProfileAimi
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.AimiMealAdvisorState
import app.aaps.plugins.aps.openAPSAIMI.AutodriveBasalPolicy
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt0
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt1
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2
import app.aaps.plugins.aps.openAPSAIMI.autodrive.AutodriveEngine
import app.aaps.plugins.aps.openAPSAIMI.autodrive.models.AutoDriveState
import app.aaps.plugins.aps.openAPSAIMI.autodrive.safety.UndeclaredEvidenceCap
import app.aaps.plugins.aps.openAPSAIMI.orchestration.AimiTickContext
import app.aaps.plugins.aps.openAPSAIMI.patient.PatientRefreshSource
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioMultipliersMTR
import app.aaps.plugins.aps.openAPSAIMI.pkpd.PkPdRuntime
import app.aaps.plugins.aps.openAPSAIMI.prediction.minPredictedAcrossCurves
import app.aaps.plugins.aps.openAPSAIMI.quality.SmbBindingTrace
import app.aaps.plugins.aps.openAPSAIMI.recursive.MealChannelHint
import app.aaps.plugins.aps.openAPSAIMI.release.HyperTrajectoryMpcFeedForward
import app.aaps.plugins.aps.openAPSAIMI.safety.PostHypoDeliveryAuthority
import kotlin.math.abs
import kotlin.math.min

internal const val AUTODRIVE_POST_HYPO_MIN_BG_LOOKBACK_MINUTES = 75

internal data class AutodriveV3BranchResult(
    /** V3 or HTR delivered any pump command (TBR and/or SMB) this tick. */
    val appliedAction: Boolean,
    val skipLegacySmbBlender: Boolean,
)

/** Members the branch reads. Writes go through [AimiAutodriveTickWrites] at the assignment line. */
internal class AutodriveV3TickState(
    val mealTime: Boolean,
    val bfastTime: Boolean,
    val lunchTime: Boolean,
    val dinnerTime: Boolean,
    val highCarbTime: Boolean,
    val snackTime: Boolean,
    val fclTime: Boolean,
    val anticipTime: Boolean,
    val variableSensitivity: Float,
    val hourOfDay: Int,
    val exerciseInsulinLockoutActive: Boolean,
    val adaptiveMult: Double,
    val maxIob: Double,
    val iob: Float,
    /**
     * Read live, not captured: TPO can rewrite MaxSMB and MaxSMBHB in the middle of this branch
     * (`DecidePhysioLatent`), and dev_OAPSAIMI read the field after that rewrite. A copy taken when
     * this state object was built kept the old ceiling for the MPC and the floor on those ticks.
     */
    val maxSmb: () -> Double,
    val maxSmbHb: () -> Double,
    /**
     * Read live, not captured: [AimiPatientStateRefresh] can change the patient mode in the middle of
     * this branch, and the authority is then evaluated again on the new mode. A snapshot taken when
     * this state object was built would cap the SMB on a mode the tick no longer ends with.
     */
    val postHypo: () -> PostHypoDeliveryAuthority.Decision,
    /**
     * Read live: the meal-absorption belief of this tick, after the branch refreshed the phase.
     * Null when no phase was computed.
     */
    val mealAbsorptionBelief: () -> Double?,
    val mealChannelHint: MealChannelHint?,
    val basePhysioMultipliers: PhysioMultipliersMTR,
    val eventualBg: Double,
    val targetBg: Float,
    val delta: Float,
    val smbBindingDraft: SmbBindingTrace.Draft,
)

/**
 * The Autodrive V3 branch of the tick.
 *
 * @param nowMs the time of the tick. The age of the meal advisor estimate and the refresh of the
 * physiological phase and of the patient state use it. This function reads no clock.
 */
internal fun runAutodriveV3MultiVariableBranch(
    ctx: AimiTickContext,
    profile: OapsProfileAimi,
    rT: RT,
    bg: Double,
    combinedDelta: Float,
    shortAvgDeltaAdj: Float,
    hypoThresholdMgdl: Double,
    pkpdRuntime: PkPdRuntime?,
    preferences: Preferences,
    mealAdvisor: AimiMealAdvisorState,
    nowMs: Long,
    consoleLog: MutableList<String>,
    gater: AimiAutodriveGater,
    riseConfirmationSource: AimiRiseConfirmation,
    estimatedRa: AimiEstimatedRa,
    debug: AimiAutodriveDebug,
    engine: AutodriveEngine,
    physio: AimiPhysioTick,
    effects: AimiEffectSink,
    state: AutodriveV3TickState,
    writes: AimiAutodriveTickWrites,
    uam: AimiUamConfidence,
    fcl: AimiFclDeclared,
    minBg: AimiMinBgLookback,
    postHypoRecovery: AimiPostHypoRecovery,
    tdd24h: AimiTdd24h,
    phase: AimiPhysiologicalPhase,
    mealSafety: AimiMealSafety,
    absorption: AimiMealAbsorption,
    latent: AimiPhysioLatentUpdate,
    hyper: AimiHyperSeverity,
    htrTerminals: AimiHtrTerminals,
    basalCap: AimiBasalCap,
    riseFloor: AimiAggressiveRiseFloor,
    riseNote: AimiRiseFloorNote,
    patient: AimiPatientStateRefresh,
    terminal: AimiDoseTerminal,
    rbt: AimiRbtLive,
    smbDelivery: AimiV3SmbDelivery,
    raObserve: AimiRaObservation,
    htrExport: AimiHtrExport,
    decisionLog: AimiDecisionLog,
): AutodriveV3BranchResult {
    if (!preferences.get(BooleanKey.OApsAIMIautoDriveActive)) {
        raObserve.observeRaIfNotAlreadyRun(ctx, combinedDelta, shortAvgDeltaAdj, pkpdRuntime, false, "autodrive_off")
        return AutodriveV3BranchResult(
            appliedAction = false,
            skipLegacySmbBlender = false,
        )
    }
    writes.setRaNetDeltas(combinedDelta, shortAvgDeltaAdj)
    var v3AppliedAction = false
    var skipLegacySmbBlender = false
    var smbDraft = state.smbBindingDraft
    val recentEstimateCarbs = mealAdvisor.estimatedCarbsG
    val recentEstimateTime = mealAdvisor.estimatedAtMs
    val estimateAgeMinutes = if (recentEstimateTime > 0L) {
        (nowMs - recentEstimateTime) / 60000.0
    } else {
        Double.MAX_VALUE
    }
    val hasRecentMealEstimate = recentEstimateCarbs > 10.0 && estimateAgeMinutes in 0.0..45.0

    val riseConfirmation = riseConfirmationSource.evaluate()
    val gate = gater.shouldEngageV3(
        riseConfirmation = riseConfirmation,
        bg = ctx.glucoseStatus.glucose,
        combinedDelta = combinedDelta.toDouble(),
        cob = ctx.mealData.mealCOB,
        uamConfidence = uam.confidenceOrZero(),
        explicitMealMode = state.mealTime || state.bfastTime || state.lunchTime || state.dinnerTime ||
            state.highCarbTime || state.snackTime || fcl.fclDeclaredThisTick(profile),
        hasRecentMealEstimate = hasRecentMealEstimate,
        minBgLookback75m = minBg.minBgInLastMinutes(AUTODRIVE_POST_HYPO_MIN_BG_LOOKBACK_MINUTES),
        estimatedRa = estimatedRa.getLastRa(),
        mealChannelHint = state.mealChannelHint,
    )

    // `AutoDriveState.createSafe` turns any input it cannot use into a made-up state (bg 100, IOB 0,
    // maxIOB 3, maxSMB 1), and the controller would then dose on it, ignoring the real IOB and the
    // user's limits (audit 2026-11-20). So V3 is not engaged on such a tick: checked here, before
    // anything records it as engaged, and the rest of AIMI decides as on any tick without V3.
    val v3NotANumber = if (gate.engage) {
        autodriveV3InputsNotANumber(
            "bg" to ctx.glucoseStatus.glucose,
            "velocity" to shortAvgDeltaAdj.toDouble(),
            "iob" to (ctx.iobDataArray.firstOrNull()?.iob ?: 0.0),
            "cob" to ctx.mealData.mealCOB,
            "si" to (pkpdRuntime?.fusedIsf ?: state.variableSensitivity.toDouble()),
            "ra" to estimatedRa.getLastRa(),
            "maxIob" to state.maxIob,
            "maxSmb" to state.maxSmb(),
            "maxSmbHb" to state.maxSmbHb(),
        )
    } else {
        emptyList()
    }
    val engage = gate.engage && v3NotANumber.isEmpty()
    if (v3NotANumber.isNotEmpty()) {
        consoleLog.add("🚫 AUTODRIVE_V3 not engaged, input not a number: ${v3NotANumber.joinToString()}")
    }
    writes.noteAutodriveGate(
        engaged = engage,
        kindName = gate.kind.name,
        reason = if (v3NotANumber.isEmpty()) gate.reason else "v3_input_not_a_number: ${v3NotANumber.joinToString()}",
    )
    writes.noteRiseConfirmation(riseConfirmation)

    if (!engage) {
        raObserve.observeRaIfNotAlreadyRun(
            ctx, combinedDelta, shortAvgDeltaAdj, pkpdRuntime, hasRecentMealEstimate,
            if (v3NotANumber.isEmpty()) "gate_disengaged" else "v3_input_not_a_number",
        )
    }

    if (engage) {
        writes.setAutodriveEngaged()
        debug.debug("🚦 [AUTODRIVE V3] ${gate.reason} - Engaging Control Loop...")

        val snapshot = physio.getLatestSnapshot()
        val canonicalSI = if (pkpdRuntime != null) {
            pkpdRuntime.fusedIsf / 10000.0
        } else {
            state.variableSensitivity.toDouble() / 10000.0
        }

        val autodriveMealSignals = state.mealTime || state.bfastTime || state.lunchTime || state.dinnerTime ||
            state.highCarbTime || state.snackTime || ctx.mealData.mealCOB >= 0.1 || hasRecentMealEstimate
        val applyHypoRecoveryRaDampening = postHypoRecovery.postHypoRecoveryActive() && !autodriveMealSignals

        val tdd24hForHtr = tdd24h.resolveTdd24hForExport()
            ?: (profile.max_daily_basal * 24.0).coerceAtLeast(1.0)
        val isNightAutodrive = state.hourOfDay >= 23 || state.hourOfDay < 6
        val phaseOutput = phase.refreshPhysiologicalPhase(
            rT = rT,
            combinedDelta = combinedDelta,
            stepsLast15m = snapshot.stepsLast15m,
            heartRateBpm = snapshot.hrNow,
            restingHeartRateBpm = snapshot.rhrResting,
            basePhysioMultipliers = state.basePhysioMultipliers,
        )
        val autodriveMealContext = mealSafety.buildMealSafetyContext(
            isExplicitAdvisorRun = false,
            iobData = ctx.iobDataArray.firstOrNull() ?: IobTotal(ctx.currentTime),
        )
        absorption.refreshMealAbsorptionPhase(
            combinedDelta = combinedDelta,
            stepsLast15m = snapshot.stepsLast15m,
            heartRateBpm = snapshot.hrNow,
            restingHeartRateBpm = snapshot.rhrResting,
            mealContext = autodriveMealContext,
            lastBolusTimeMs = ctx.iobDataArray.firstOrNull()?.lastBolusTime?.takeIf { it > 0L },
            nowMs = nowMs,
        )
        val physioLatentState = latent.updatePhysioLatentState(
            snapshot = snapshot,
            sourceSensor = ctx.glucoseStatus.sourceSensor,
        )
        val physioPolicy = phaseOutput?.policy
        val htrClassification = hyper.classifyHyperSeverityForTick(
            rT = rT,
            combinedDelta = combinedDelta,
            tdd24hU = tdd24hForHtr,
        )
        val (_, bestTerminalForMpc) = htrTerminals.resolveHtrScenarioTerminals(rT)
        val mpcHints = HyperTrajectoryMpcFeedForward.hintsFromClassification(
            classification = htrClassification,
            bgMgdl = bg,
            bestTerminalMgdl = bestTerminalForMpc,
            isNight = isNightAutodrive,
            exerciseLockout = state.exerciseInsulinLockoutActive,
        )
        val estimatedRaForMpc = HyperTrajectoryMpcFeedForward.blendEstimatedRa(
            baseRa = estimatedRa.getLastRa(),
            hints = mpcHints,
        )
        val htrRaFloor = mpcHints.estimatedRaFloorMgdlPerMin.takeIf { it > 0.0 }
        writes.setLastHtrRaFloorMgdlPerMin(htrRaFloor)

        // The inputs were checked before V3 was recorded as engaged (see above). Only the Ra blended
        // with the HTR hints is new here; if that is not a number, V3 stops before it doses.
        val notANumber = autodriveV3InputsNotANumber("si" to canonicalSI, "raBlend" to estimatedRaForMpc)
        if (notANumber.isNotEmpty()) {
            consoleLog.add("🚫 AUTODRIVE_V3 skipped this tick, input not a number: ${notANumber.joinToString()}")
            writes.noteAutodriveGate(engaged = false, kindName = gate.kind.name, reason = "v3_input_not_a_number: ${notANumber.joinToString()}")
            raObserve.observeRaIfNotAlreadyRun(
                ctx, combinedDelta, shortAvgDeltaAdj, pkpdRuntime, hasRecentMealEstimate, "v3_input_not_a_number",
            )
            return AutodriveV3BranchResult(appliedAction = false, skipLegacySmbBlender = false)
        }

        val adState = AutoDriveState.createSafe(
            bg = ctx.glucoseStatus.glucose,
            bgVelocity = (shortAvgDeltaAdj.toDouble() / 5.0),
            iob = ctx.iobDataArray.firstOrNull()?.iob ?: 0.0,
            cob = ctx.mealData.mealCOB,
            estimatedSI = canonicalSI,
            estimatedRa = estimatedRaForMpc,
            patientWeightKg = preferences.get(DoubleKey.OApsAIMIweight),
            physiologicalStressMask = physioLatentState.toAttentionMask(),
            isNight = isNightAutodrive,
            hour = state.hourOfDay,
            steps = snapshot.stepsLast15m,
            hr = snapshot.hrNow,
            rhr = snapshot.rhrResting,
            sourceSensor = ctx.glucoseStatus.sourceSensor,
            maxIOB = state.maxIob,
            maxSMB = state.maxSmb(),
            highBgMaxSMB = state.maxSmbHb(),
            combinedDelta = combinedDelta.toDouble(),
            uamConfidence = uam.confidenceOrZero(),
            applyHypoRecoveryRaDampening = applyHypoRecoveryRaDampening,
            htrTierOrdinal = mpcHints.tierOrdinal,
            htrProjectedDevMgdl = mpcHints.projectedDevMgdl,
            htrProjectionLeadMgdl = mpcHints.projectionLeadMgdl,
            physioExtendedDawnGuard = physioPolicy?.extendedDawnGuard == true,
        )

        if (physioLatentState.isActive()) {
            consoleLog.add("🧠 ATTN_MASK: ${physioLatentState.toAttentionDebugString()}")
            consoleLog.add("🧠 LATENT: ${physioLatentState.toDebugString()}")
        }

        if (physioPolicy != null && physioPolicy.capsHtrRelease()) {
            consoleLog.add(
                "🌅 PHYSIO_RISK: ${physioPolicy.phase.name} conf=${aimiFmt2(phaseOutput?.confidence)} " +
                    "${physioPolicy.reason}",
            )
        }

        if (adState.sourceSensor == SourceSensor.DEXCOM_G6_NATIVE) {
            consoleLog.add("🤖 SENSOR_AWARE: G6 Detected -> Engaging Lead Compensator (UKF +50% Vel).")
        } else if (adState.sourceSensor == SourceSensor.DEXCOM_ONEPLUS_NATIVE) {
            consoleLog.add("🤖 SENSOR_AWARE: One+ Detected -> Fast Sensor, Real-Time Maths Engaged (no G6 lead).")
        } else if (adState.sourceSensor == SourceSensor.DEXCOM_G7_NATIVE) {
            consoleLog.add("🤖 SENSOR_AWARE: G7 Detected -> Fast Sensor, Real-Time Maths Engaged.")
        } else if (adState.sourceSensor == SourceSensor.LIBRE_3_NATIVE) {
            consoleLog.add("🤖 SENSOR_AWARE: Libre 3 native Detected -> Fast Sensor, Real-Time Maths Engaged (no G6 lead).")
        }

        engine.setShadowMode(false)
        engine.setIsActive(true)

        val adCommand = engine.tick(
            currentState = adState,
            profileBasal = profile.current_basal,
            profileIsf = profile.sens,
            lgsThreshold = min(90.0, hypoThresholdMgdl),
            hour = state.hourOfDay,
            steps = snapshot.stepsLast15m,
            hr = snapshot.hrNow,
            rhr = snapshot.rhrResting,
            currentEpochMs = ctx.currentTime,
            mpcRaFloorMgdlPerMin = mpcHints.estimatedRaFloorMgdlPerMin,
            tickId = ctx.currentTime,
            observationId = raObservationId(ctx),
            engaged = true,
            profileIsfIsDynamic = true,
        )

        htrExport.markHtrRaFloorForExport(htrRaFloor, estimatedRaForMpc)

        val v3CommandSafe = adCommand != null && adCommand.isSafe
        val evidenceLimits = UndeclaredEvidenceCap.limits(
            undeclared = !autodriveMealSignals && !state.fclTime && !state.anticipTime &&
                !autodriveMealContext.declaredMealIntent,
            bgMgdl = bg,
            belief = state.mealAbsorptionBelief(),
            riseLevel = riseConfirmation?.level,
        )
        writes.setEvidenceLimits(evidenceLimits)
        if (evidenceLimits.active) {
            consoleLog.add(
                "🧪 UNDECLARED_EVIDENCE_CAP: belief=${aimiFmt2(state.mealAbsorptionBelief() ?: 0.0)} " +
                    "basal<=${aimiFmt1(evidenceLimits.basalFactor)}x smb<=${aimiFmt2(evidenceLimits.smbCapU)}U"
            )
        }
        if (v3CommandSafe) {
            val v3TbrRate = adCommand!!.temporaryBasalRate
            if (v3TbrRate != null && v3TbrRate >= 0.0) {
                val v3AdaptiveMult = AutodriveBasalPolicy.adaptiveMultiplierForDirectTbr(
                    requestedRateUph = v3TbrRate,
                    bgMgdl = bg,
                    targetBgMgdl = ctx.profile.target_bg.toDouble(),
                    profileMaxBasalUph = profile.max_basal.toDouble(),
                    learnedAdaptiveMultiplier = state.adaptiveMult,
                )
                if (v3AdaptiveMult > state.adaptiveMult + 0.001) {
                    consoleLog.add(
                        "🚀 AUTODRIVE_V3_CAP_KEEP: adaptive ${aimiFmt2(state.adaptiveMult)}x -> " +
                            "${aimiFmt2(v3AdaptiveMult)}x at BG=${aimiFmt0(bg)}",
                    )
                }
                val cappedV3Tbr = UndeclaredEvidenceCap.capBasal(
                    requestedUph = basalCap.capBasalRateForCorrectionAggression(
                        requestedRateUph = v3TbrRate,
                        profileBasalUph = profile.current_basal,
                        source = "AUTODRIVE_V3_DIRECT",
                    ),
                    profileBasalUph = profile.current_basal,
                    limits = evidenceLimits,
                )
                effects.setTempBasal(
                    cappedV3Tbr,
                    30,
                    profile,
                    rT,
                    ctx.currentTemp,
                    overrideSafetyLimits = true,
                    forceExact = false,
                    adaptiveMultiplier = v3AdaptiveMult,
                    mealContext = autodriveMealContext,
                )
                // setTempBasal applies more multipliers after the cap, so the ceiling is enforced on the final rate.
                rT.rate?.let { finalRate ->
                    val limited = UndeclaredEvidenceCap.capBasal(finalRate, profile.current_basal, evidenceLimits)
                    if (limited < finalRate - 1e-6) rT.rate = limited
                }
            }
        } else {
            consoleLog.add("🧘 [AUTODRIVE V3] Command not safe — HTR may still lift SMB (${adCommand?.reason ?: "null"})")
            debug.debug("🛑 [AUTODRIVE V3] Unsafe or null command")
        }

        val v3SmbModel = if (v3CommandSafe) adCommand!!.scheduledMicroBolus ?: 0.0 else 0.0
        val iobHeadroomForFloor = (state.maxIob - state.iob).coerceAtLeast(0.0)
        val smbCeilingForFloor = state.maxSmb().coerceAtLeast(0.0)
        val v3SmbFloor = if (v3CommandSafe) {
            riseFloor.aggressiveRiseSmbFloorU(bg, combinedDelta, shortAvgDeltaAdj)
                .coerceAtMost(minOf(smbCeilingForFloor, iobHeadroomForFloor))
        } else {
            0.0
        }
        val v3SmbRaw = UndeclaredEvidenceCap.capSmb(maxOf(v3SmbModel, v3SmbFloor), evidenceLimits)
        riseNote.noteRiseFloorContribution(v3SmbRaw - v3SmbModel)
        val smallPrebolusPref = preferences.get(DoubleKey.OApsAIMIautodrivesmallPrebolus)
        val largePrebolusPref = preferences.get(DoubleKey.OApsAIMIautodrivePrebolus)
        val v3FloorTier = when {
            v3SmbFloor <= 0.0 -> "OFF"
            combinedDelta >= 5.0f && shortAvgDeltaAdj >= 3.0f -> "LARGE"
            else -> "SMALL"
        }
        smbDraft = smbDraft.copy(
            originOwner = "AutodriveV3",
            modelOutputU = v3SmbModel,
            mpcOutputU = v3SmbModel,
            mpcRequestedU = engine.lastMpcRawSmbU.takeIf { it.isFinite() },
            tier = v3FloorTier,
            smallPrebolusPrefU = smallPrebolusPref,
            largePrebolusPrefU = largePrebolusPref,
            autodriveFloorU = v3SmbFloor,
            maxSmbU = state.maxSmb(),
            maxSmbHighBgU = state.maxSmbHb(),
            iobHeadroomU = iobHeadroomForFloor,
        ).appendStage(
            name = "AUTODRIVE_FLOOR",
            beforeU = v3SmbModel,
            afterU = v3SmbRaw,
            referenceU = v3SmbFloor,
            phase = "AUTODRIVE_PRE_TERMINAL",
            kind = "FLOOR",
        )
        writes.setSmbBindingDraft(smbDraft)
        if (v3SmbFloor > v3SmbModel + 1e-6) {
            consoleLog.add(
                "🚀 AUTODRIVE_AGGR_SMB_FLOOR: model=${aimiFmt2(v3SmbModel)} → " +
                    "floor=${aimiFmt2(v3SmbFloor)} U",
            )
        }
        // V3 refreshed meal/physio after the tick-level pre_rbt publish - rebuild MealCertainty
        // and re-publish gated terminals so RBT stacking + deliver see post-refresh evidence.
        // Done BEFORE the post-hypo cap: the patient mode can change here, and the cap must use the
        // mode this tick exports (field report 2026-10-17: 1,713 of 3,446 ticks exported as
        // POST_HYPO_RECOVERY had an authority that had seen another mode). The refresh re-evaluates
        // the authority itself when the mode changes.
        patient.refreshPatientStateRuntime(
            nowMs = nowMs,
            healthSnapshot = snapshot,
            sourceSensor = ctx.glucoseStatus.sourceSensor,
            refreshSource = PatientRefreshSource.PHYSIO_SIGNAL,
        )
        val v3Smb = state.postHypo().capSmbU(v3SmbRaw)
        writes.setPostHypoSmbBeforeCapU(v3SmbRaw)
        writes.setPostHypoSmbAfterCapU(v3Smb)
        smbDraft = smbDraft.appendStage(
            name = "POST_HYPO_CAP",
            beforeU = v3SmbRaw,
            afterU = v3Smb,
            phase = "AUTODRIVE_PRE_TERMINAL",
            kind = "CAP",
        )
        writes.setSmbBindingDraft(smbDraft)
        if (v3Smb < v3SmbRaw - 1e-6) {
            consoleLog.add(
                "${PostHypoDeliveryAuthority.LOG_PREFIX}: v3_smb " +
                    "${aimiFmt2(v3SmbRaw)}→${aimiFmt2(v3Smb)} U",
            )
        }
        val cbfShieldDeltaU = adCommand?.scheduledMicroBolus?.takeIf { !v3CommandSafe && it > 0.01 }
        val preV3Eventual =
            state.eventualBg.takeIf { it.isFinite() && it > 1.0 }
                ?: rT.eventualBG?.takeIf { it.isFinite() && it > 1.0 }
                ?: bg
        val preV3MinPred = minPredictedAcrossCurves(rT.predBGs) ?: preV3Eventual
        terminal.publishDoseTerminalAuthorityAndSnapshot(
            rT = rT,
            profile = profile,
            mealData = ctx.mealData,
            pkpdEventualMgdl = preV3Eventual,
            pkpdPredTerminalMgdl = preV3MinPred,
            targetBgMgdl = state.targetBg.toDouble(),
            stageTag = "pre_v3_rbt",
        )
        val rbtCommit = rbt.resolveAndWireRbtLiveTick(
            ctx = ctx,
            profile = profile,
            rT = rT,
            combinedDelta = combinedDelta,
            tdd24hU = tdd24hForHtr,
            v3SmbU = v3Smb,
            stepsLast15m = snapshot.stepsLast15m,
            heartRateBpm = snapshot.hrNow,
            autodriveGateOpen = v3CommandSafe,
            mpcFeedForwardRa = estimatedRaForMpc,
            cbfShieldDeltaU = cbfShieldDeltaU,
        )
        smbDelivery.deliverV3SmbFromRbt(
            ctx = ctx,
            profile = profile,
            rT = rT,
            hypoThresholdMgdl = hypoThresholdMgdl,
            v3CommandSafe = v3CommandSafe,
            adCommandReason = adCommand?.reason,
            rbtCommit = rbtCommit,
        )
        val effectiveHtr = rbtCommit?.effectiveHtr

        val effectiveSmbUnits = rT.units ?: 0.0
        val effectiveTbr = rT.rate ?: profile.current_basal
        val effectiveDuration = rT.duration ?: 0
        val v3SmbDelivered = effectiveSmbUnits > 0.01
        val v3TbrDelivered =
            effectiveDuration > 0 && abs(effectiveTbr - profile.current_basal) > 0.01
        if (v3CommandSafe) {
            v3AppliedAction = v3SmbDelivered || v3TbrDelivered
            val v3TbrRate = adCommand!!.temporaryBasalRate
            consoleLog.add("🚀 ${gate.reason} intent=$v3Smb actual=$effectiveSmbUnits tbr=$v3TbrRate")
            decisionLog.logDecisionFinal("AUTODRIVE_V3", rT, bg, state.delta)
        } else if (effectiveHtr?.active == true && v3SmbDelivered) {
            v3AppliedAction = true
            consoleLog.add("🚀 HTR-only SMB after unsafe V3: actual=$effectiveSmbUnits U")
            decisionLog.logDecisionFinal("AUTODRIVE_V3+HTR", rT, bg, state.delta)
        }
        if (v3SmbDelivered && preferences.get(BooleanKey.OApsAIMIautoDriveAuthoritative)) {
            skipLegacySmbBlender = true
            consoleLog.add("AUTODRIVE_V3_AUTHORITATIVE: Legacy MPC/PI blender will be skipped this tick")
        }
    }
    return AutodriveV3BranchResult(
        appliedAction = v3AppliedAction,
        skipLegacySmbBlender = skipLegacySmbBlender,
    )
}

private fun raObservationId(ctx: AimiTickContext): Long =
    ctx.glucoseStatus.date.takeIf { it > 0L } ?: ctx.currentTime

/**
 * The names of the Autodrive V3 inputs that are not finite numbers, empty when all are usable.
 *
 * A NaN or an infinity would fail the checks of `AutoDriveState`, and `createSafe` would then hand
 * the controller a made-up state instead.
 */
internal fun autodriveV3InputsNotANumber(vararg inputs: Pair<String, Double>): List<String> =
    inputs.filter { (_, value) -> !value.isFinite() }.map { (name, _) -> name }
