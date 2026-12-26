package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.interfaces.InterfacesStrings
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.OapsProfileAimi
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2
import app.aaps.plugins.aps.openAPSAIMI.basal.FclMealBasal
import app.aaps.plugins.aps.openAPSAIMI.safety.CorrectionAggressionGate
import app.aaps.plugins.aps.openAPSAIMI.safety.PostHypoDeliveryAuthority

/**
 * Tick members [applyLegacyMealModes] already holds when the reference enters the function.
 * These are not a preference snapshot: each preference is still read through [Preferences]
 * at the line the reference reads it.
 */
internal class LegacyMealTickState(
    val mealTime: Boolean,
    val mealRuntimeMin: Long,
    val bfastTime: Boolean,
    val bfastRuntimeMin: Long,
    val lunchTime: Boolean,
    val lunchRuntimeMin: Long,
    val dinnerTime: Boolean,
    val dinnerRuntimeMin: Long,
    val highCarbTime: Boolean,
    val highCarbRuntimeMin: Long,
    val snackTime: Boolean,
    val snackRuntimeMin: Long,
    val fclTime: Boolean,
    val sportTime: Boolean,
    val fclRuntimeMin: Long,
    val iob: Float,
    val maxIob: Double,
    val bg: Double,
    /** Glucose change over the last 5 min, mg/dL. Used by the FCL stand-down. */
    val delta: Double,
    val hasHypoRecovery: Boolean,
    /**
     * The lowest glucose of the recent lookback, mg/dL, or null when the history cannot answer.
     *
     * [hasHypoRecovery] is a typed note: it is set by the words the person writes, by the preset
     * button or by the LLM, and by nothing else. A real low followed by rescue carbs never sets it,
     * so a prebolus can go out soon after a treated low with `has_hypo_recovery` false, while the
     * same tick carries a measured post-hypo probability near 1.0 that nothing on this path reads.
     *
     * This is that measurement. It is reported on every tick and acts only when
     * [CorrectionAggressionGate.POST_HYPO_MEAL_GUARD_APPLIED] says so, which is where that one
     * decision lives.
     */
    val recentLowMgdl: Double?,
    /** Glucose at or under this in the lookback counts as a recent low. */
    val recentLowThresholdMgdl: Double,
    val postHypo: PostHypoDeliveryAuthority.Decision,
    /**
     * The dose-facing terminal of the tick before, or null when there is none. The meal modes run
     * before the prediction stage of their own tick, so this is the only prediction they can see.
     * See [LegacyPrebolusStandDown].
     */
    val previousTerminal: LegacyPrebolusStandDown.Previous?,
    var lastBolusSmbUnit: Float,
    var lastSmbCapped: Double,
    var lastSmbFinal: Double,
)

/**
 * The legacy meal modes: the prebolus of a declared meal, its carry while it is not confirmed, and
 * the temp basal of the mode.
 *
 * @param nowMs the time of the tick. Every stamp this function writes and every age it tests uses
 * this one time, so a stamp and the age read from it in the next tick are exact tick times.
 * @param dateUtil only to write a time as text in a log line. No clock is read from it.
 * @param tickEffects the list of effects of the tick. The "prebolus not delivered" notification is
 * added to it; this function shows nothing itself.
 * @param latch the prebolus latch of the engine. This function reads and changes it.
 */
internal fun applyLegacyMealModes(
    profile: OapsProfileAimi,
    rT: RT,
    currenttemp: CurrentTemp,
    modeTbrLimit: Double,
    preferences: Preferences,
    nowMs: Long,
    dateUtil: DateUtil,
    texts: TextResolver,
    tickEffects: MutableList<AimiTickEffect.Output>,
    effects: AimiEffectSink,
    smbAction: AimiSmbActionType,
    latestSmb: AimiLatestSmbCached,
    log: MutableList<String>,
    state: LegacyMealTickState,
    latch: LegacyPrebolusLatch,
): RT? {
    fun rbf(key: DoubleKey) = preferences.get(key)

    fun prebolusAlreadyFiredThisActivation(tag: String, runtimeMin: Long): Boolean {
        // After a restart the latch is empty. The time of a first prebolus and the time of a second
        // prebolus are also in the preferences, each under its own key.
        val restoredMs = latch.restoreFirstPrebolusFromStore(tag, preferences, nowMs, runtimeMin)
            ?: latch.restoreSecondPrebolusFromStore(tag, preferences, nowMs, runtimeMin)
        if (restoredMs != null) {
            log.add(
                "♻️ LEGACY prebolus tag=$tag: asked ${(nowMs - restoredMs) / 60_000L} min ago, before the restart of the app " +
                    "(stored time) — latch restored",
            )
        }
        return legacyPrebolusLatchBlocks(latch.firedAt[tag], nowMs, runtimeMin)
    }

    // The tag of the prebolus this tick asked for, or null when it asked for none.
    var firedTag: String? = null

    fun markLegacyMealDecision() {
        recordSmbActionType(smbAction, if ((rT.units ?: 0.0) > 0.0) "smb" else "none")
        val units = rT.units ?: 0.0
        if (units > 0.0) {
            state.lastBolusSmbUnit = units.toFloat()
            state.lastSmbCapped = units
            state.lastSmbFinal = units
            latch.setLastSmbMillis(preferences, nowMs)
            latch.setPendingUnit(preferences, units.toFloat())
            latch.setPendingExpiry(preferences, nowMs + LegacyPrebolusLatch.DELIVERY_TTL_MS)
            latch.setLastLegacyPrebolusMillis(preferences, nowMs)
            latch.lastCarryRetryFireMillis = nowMs
            // A second prebolus also keeps its own time, so a restart inside its window does not give it again.
            if (firedTag?.endsWith(LegacyPrebolusLatch.SECOND_PREBOLUS_TAG_END) == true) {
                latch.storeSecondPrebolusMillis(preferences, nowMs)
            }
        }
    }

    // The glucose is falling hard now and the last prediction that drove a dose ends under the
    // low-glucose-suspend line. Hold, do not cancel: nothing is latched, so the next tick of the
    // window proposes the same prebolus again.
    val prebolusStandsDown = LegacyPrebolusStandDown.held(
        deltaMgdl = state.delta,
        previous = state.previousTerminal,
        nowMs = nowMs,
        lgsThresholdMgdl = (profile.lgsThreshold ?: 0).toDouble(),
    )

    fun setLegacyPrebolusUnits(
        units: Double,
        logTag: String,
        runtimeMin: Long,
        onAllowed: (Double) -> Unit,
    ) {
        if (prebolusStandsDown) {
            log.add(
                "🛡️ PREBOLUS_HELD tag=$logTag: delta=${aimiFmt2(state.delta)} and the terminal of the tick before " +
                    "(${aimiFmt2(state.previousTerminal?.eventualMgdl ?: 0.0)} mg/dL) is under the LGS line — " +
                    "proposed again next tick",
            )
            rT.units = 0.0
            return
        }
        if (prebolusAlreadyFiredThisActivation(logTag, runtimeMin)) {
            log.add("🔒 LEGACY prebolus tag=$logTag déjà délivré cette activation — TBR seul")
            rT.units = 0.0
            return
        }
        if (state.iob > state.maxIob) {
            log.add("🛡️ LEGACY prebolus tag=$logTag: IOB ${aimiFmt2(state.iob)}U > MaxIOB — TBR seul")
            rT.units = 0.0
            return
        }
        if (state.bg <= SEVERE_HYPO_MEAL_OVERRIDE_MGDL && legacyPrebolusBlockedByPostHypo(state.postHypo, log, logTag)) {
            rT.units = 0.0
            return
        }
        if (state.hasHypoRecovery) {
            log.add("🍬 CTX_HYPO_RECOVERY: legacy prebolus suppressed tag=$logTag (was ${aimiFmt2(units)}U)")
            rT.units = 0.0
            return
        }
        val measuredLow = state.recentLowMgdl?.takeIf { it <= state.recentLowThresholdMgdl }
        if (measuredLow != null) {
            log.add(
                "🍬 MEASURED_HYPO_RECOVERY[${if (CorrectionAggressionGate.POST_HYPO_MEAL_GUARD_APPLIED) "applied" else "would"}] tag=$logTag: " +
                    "lowest ${aimiFmt2(measuredLow)} mg/dL in the lookback, prebolus ${aimiFmt2(units)}U",
            )
            if (CorrectionAggressionGate.POST_HYPO_MEAL_GUARD_APPLIED) {
                rT.units = 0.0
                return
            }
        }
        effects.applySmbUnits(rT, units, "LegacyMealModes")
        rT.deliverAt = nowMs
        latch.firedAt[logTag] = nowMs
        firedTag = logTag
        onAllowed(units)
    }

    fun manualMealModeTbr(runtimeMin: Long, logTag: String, overrideSafetyLimits: Boolean) {
        if (runtimeMin < 0 || runtimeMin >= 30) return
        val rateUh = modeTbrLimit.coerceAtLeast(0.05)
        effects.setTempBasal(
            rateUh,
            30,
            profile,
            rT,
            currenttemp,
            overrideSafetyLimits = overrideSafetyLimits,
            forceExact = true,
            adaptiveMultiplier = 1.0,
        )
        log.add("MEAL_TBR_MANUAL[$logTag] rate=${aimiFmt2(rateUh)}U/h dur=30m rt=${runtimeMin}m")
    }

    val fclDeclared = FclMealBasal.declared(
        fclNoteActive = state.fclTime,
        sportNoteActive = state.sportTime,
        tempTargetSet = profile.temptargetSet,
        targetBgMgdl = profile.target_bg,
    )

    checkLegacyPrebolusDeliveryAndAlert(
        rT = rT,
        preferences = preferences,
        nowMs = nowMs,
        dateUtil = dateUtil,
        texts = texts,
        tickEffects = tickEffects,
        latestSmb = latestSmb,
        log = log,
        state = state,
        latch = latch,
    )

    if (latch.pendingUnit(preferences) > 0.0f &&
        nowMs < latch.pendingExpiry(preferences)
    ) {
        val activeModeRuntime = when {
            state.mealTime -> state.mealRuntimeMin
            state.bfastTime -> state.bfastRuntimeMin
            state.lunchTime -> state.lunchRuntimeMin
            state.dinnerTime -> state.dinnerRuntimeMin
            state.highCarbTime -> state.highCarbRuntimeMin
            state.snackTime -> state.snackRuntimeMin
            fclDeclared -> state.fclRuntimeMin
            else -> null
        }
        // The carry belongs to FCL when FCL is the mode the `when` above picked: no other meal mode is on.
        val carryIsFcl = fclDeclared && !state.mealTime && !state.bfastTime && !state.lunchTime &&
            !state.dinnerTime && !state.highCarbTime && !state.snackTime
        val fclCarryStandsDown = carryIsFcl && FclMealBasal.standsDown(state.bg, state.delta)
        if (fclCarryStandsDown) {
            log.add("🛡️ FCL_STAND_DOWN: carry of the FCL prebolus held, bg=${aimiFmt2(state.bg)} delta=${aimiFmt2(state.delta)}")
        }
        if (prebolusStandsDown) {
            log.add(
                "🛡️ PREBOLUS_HELD carry: delta=${aimiFmt2(state.delta)} and the terminal of the tick before " +
                    "(${aimiFmt2(state.previousTerminal?.eventualMgdl ?: 0.0)} mg/dL) is under the LGS line — " +
                    "proposed again next tick",
            )
        }
        if (activeModeRuntime != null && !fclCarryStandsDown && !prebolusStandsDown) {
            manualMealModeTbr(activeModeRuntime, "MAINT_PB1_PRIORITY", overrideSafetyLimits = false)
            if (state.iob > state.maxIob) {
                log.add("🛡️ LEGACY_PB1_PRIORITY_CARRY: IOB ${aimiFmt2(state.iob)}U > MaxIOB — TBR seul")
                rT.units = 0.0
                return rT
            }
            val timeSinceLastCarryRetry = nowMs - latch.lastCarryRetryFireMillis
            val carryOnCooldown = latch.lastCarryRetryFireMillis > 0L &&
                timeSinceLastCarryRetry < LegacyPrebolusLatch.CARRY_RETRY_COOLDOWN_MS
            if (!carryOnCooldown) {
                effects.applySmbUnits(rT, latch.pendingUnit(preferences).toDouble(), "LegacyPrebolus")
                rT.deliverAt = nowMs
                latch.lastCarryRetryFireMillis = nowMs
                log.add(
                    "🍱 LEGACY_PB1_PRIORITY_CARRY: re-propose ${latch.pendingUnit(preferences)}U (non confirmé en base)",
                )
            } else {
                log.add("⏳ LEGACY_PB1_PRIORITY_CARRY: cooldown (retry il y a ${timeSinceLastCarryRetry / 1000}s)")
            }
            return rT
        }
    }

    if (state.mealRuntimeMin in 0..7 && state.mealTime) {
        manualMealModeTbr(state.mealRuntimeMin, "MEAL_P1", overrideSafetyLimits = false)
        setLegacyPrebolusUnits(rbf(DoubleKey.OApsAIMIMealPrebolus), "MEAL_P1", state.mealRuntimeMin) { u ->
            rT.reason.append(texts.gs(ApsStrings.manual_meal_prebolus, u))
            log.add("🍱 LEGACY_MODE_MEAL P1=${aimiFmt2(u)}U")
        }
        markLegacyMealDecision()
        return rT
    }
    if (state.bfastRuntimeMin in 0..7 && state.bfastTime) {
        manualMealModeTbr(state.bfastRuntimeMin, "BF_P1", overrideSafetyLimits = false)
        setLegacyPrebolusUnits(rbf(DoubleKey.OApsAIMIBFPrebolus), "BF_P1", state.bfastRuntimeMin) { u ->
            rT.reason.append(texts.gs(ApsStrings.reason_prebolus_bfast1, u))
            log.add("🍱 LEGACY_MODE_BFAST P1=${aimiFmt2(u)}U")
        }
        markLegacyMealDecision()
        return rT
    }
    if (state.bfastRuntimeMin in 15..29 && state.bfastTime) {
        manualMealModeTbr(state.bfastRuntimeMin, "BF_P2", overrideSafetyLimits = false)
        setLegacyPrebolusUnits(rbf(DoubleKey.OApsAIMIBFPrebolus2), "BF_P2", state.bfastRuntimeMin) { u ->
            rT.reason.append(texts.gs(ApsStrings.reason_prebolus_bfast2, u))
            log.add("🍱 LEGACY_MODE_BFAST P2=${aimiFmt2(u)}U")
        }
        markLegacyMealDecision()
        return rT
    }
    if (state.lunchRuntimeMin in 0..7 && state.lunchTime) {
        manualMealModeTbr(state.lunchRuntimeMin, "LUNCH_P1", overrideSafetyLimits = false)
        setLegacyPrebolusUnits(rbf(DoubleKey.OApsAIMILunchPrebolus), "LUNCH_P1", state.lunchRuntimeMin) { u ->
            rT.reason.append(texts.gs(ApsStrings.reason_prebolus_lunch1, u))
            log.add("🍱 LEGACY_MODE_LUNCH P1=${aimiFmt2(u)}U")
        }
        markLegacyMealDecision()
        return rT
    }
    if (state.lunchRuntimeMin in 15..24 && state.lunchTime) {
        manualMealModeTbr(state.lunchRuntimeMin, "LUNCH_P2", overrideSafetyLimits = false)
        setLegacyPrebolusUnits(rbf(DoubleKey.OApsAIMILunchPrebolus2), "LUNCH_P2", state.lunchRuntimeMin) { u ->
            rT.reason.append(texts.gs(ApsStrings.reason_prebolus_lunch2, u))
            log.add("🍱 LEGACY_MODE_LUNCH P2=${aimiFmt2(u)}U")
        }
        markLegacyMealDecision()
        return rT
    }
    if (state.dinnerRuntimeMin in 0..7 && state.dinnerTime) {
        manualMealModeTbr(state.dinnerRuntimeMin, "DINNER_P1", overrideSafetyLimits = false)
        setLegacyPrebolusUnits(rbf(DoubleKey.OApsAIMIDinnerPrebolus), "DINNER_P1", state.dinnerRuntimeMin) { u ->
            rT.reason.append(texts.gs(ApsStrings.reason_prebolus_dinner1, u))
            log.add("🍱 LEGACY_MODE_DINNER P1=${aimiFmt2(u)}U")
        }
        markLegacyMealDecision()
        return rT
    }
    if (state.dinnerRuntimeMin in 15..24 && state.dinnerTime) {
        manualMealModeTbr(state.dinnerRuntimeMin, "DINNER_P2", overrideSafetyLimits = false)
        setLegacyPrebolusUnits(rbf(DoubleKey.OApsAIMIDinnerPrebolus2), "DINNER_P2", state.dinnerRuntimeMin) { u ->
            rT.reason.append(texts.gs(ApsStrings.reason_prebolus_dinner2, u))
            log.add("🍱 LEGACY_MODE_DINNER P2=${aimiFmt2(u)}U")
        }
        markLegacyMealDecision()
        return rT
    }
    if (state.highCarbRuntimeMin in 0..7 && state.highCarbTime) {
        manualMealModeTbr(state.highCarbRuntimeMin, "HC_P1", overrideSafetyLimits = false)
        setLegacyPrebolusUnits(rbf(DoubleKey.OApsAIMIHighCarbPrebolus), "HC_P1", state.highCarbRuntimeMin) { u ->
            rT.reason.append(texts.gs(ApsStrings.reason_prebolus_highcarb, u))
            log.add("🍱 LEGACY_MODE_HIGHCARB P1=${aimiFmt2(u)}U")
        }
        markLegacyMealDecision()
        return rT
    }
    if (state.highCarbRuntimeMin in 15..23 && state.highCarbTime) {
        manualMealModeTbr(state.highCarbRuntimeMin, "HC_P2", overrideSafetyLimits = false)
        setLegacyPrebolusUnits(rbf(DoubleKey.OApsAIMIHighCarbPrebolus2), "HC_P2", state.highCarbRuntimeMin) { u ->
            rT.reason.append(texts.gs(ApsStrings.reason_prebolus_highcarb, u))
            log.add("🍱 LEGACY_MODE_HIGHCARB P2=${aimiFmt2(u)}U")
        }
        markLegacyMealDecision()
        return rT
    }
    if (state.snackRuntimeMin in 0..7 && state.snackTime) {
        manualMealModeTbr(state.snackRuntimeMin, "SNACK_P1", overrideSafetyLimits = false)
        setLegacyPrebolusUnits(rbf(DoubleKey.OApsAIMISnackPrebolus), "SNACK_P1", state.snackRuntimeMin) { u ->
            rT.reason.append(texts.gs(ApsStrings.reason_prebolus_snack, u))
            log.add("🍱 LEGACY_MODE_SNACK P1=${aimiFmt2(u)}U")
        }
        markLegacyMealDecision()
        return rT
    }
    val fclPrebolusDue = fclDeclared && state.fclRuntimeMin in 0..7 &&
        !prebolusAlreadyFiredThisActivation("FCL_P1", state.fclRuntimeMin)
    // Same stand-down as the FCL basal. Nothing is latched, so the prebolus can still go on a later
    // tick of its 0..7 min window if the fall stops. Past the window the meal is left to SMB.
    if (fclPrebolusDue && FclMealBasal.standsDown(state.bg, state.delta)) {
        log.add("🛡️ FCL_STAND_DOWN: prebolus held, bg=${aimiFmt2(state.bg)} delta=${aimiFmt2(state.delta)} rt=${state.fclRuntimeMin}m")
    }
    if (fclPrebolusDue && !FclMealBasal.standsDown(state.bg, state.delta)) {
        manualMealModeTbr(state.fclRuntimeMin, "FCL_P1", overrideSafetyLimits = false)
        setLegacyPrebolusUnits(rbf(DoubleKey.OApsAIMIautodrivePrebolus), "FCL_P1", state.fclRuntimeMin) { u ->
            rT.reason.append(texts.gs(ApsStrings.fcl_prebolus, u))
            log.add("🍽️ FCL_PREBOLUS P1=${aimiFmt2(u)}U rt=${state.fclRuntimeMin}m")
        }
        markLegacyMealDecision()
        return rT
    }

    val legacyMealMaint = when {
        state.mealTime && state.mealRuntimeMin in 0..29 -> state.mealRuntimeMin to "MEAL_MAINT"
        state.bfastTime && state.bfastRuntimeMin in 0..29 -> state.bfastRuntimeMin to "BF_MAINT"
        state.lunchTime && state.lunchRuntimeMin in 0..29 -> state.lunchRuntimeMin to "LUNCH_MAINT"
        state.dinnerTime && state.dinnerRuntimeMin in 0..29 -> state.dinnerRuntimeMin to "DINNER_MAINT"
        state.highCarbTime && state.highCarbRuntimeMin in 0..29 -> state.highCarbRuntimeMin to "HC_MAINT"
        state.snackTime && state.snackRuntimeMin in 0..29 -> state.snackRuntimeMin to "SNACK_MAINT"
        else -> null
    }
    if (legacyMealMaint != null) {
        manualMealModeTbr(legacyMealMaint.first, legacyMealMaint.second, overrideSafetyLimits = false)
        rT.units = null
        log.add("🍱 LEGACY_MEAL_TBR_MAINT[${legacyMealMaint.second}] rt=${legacyMealMaint.first}m (no prebolus this tick)")
        return rT
    }
    return null
}

private fun legacyPrebolusBlockedByPostHypo(
    postHypo: PostHypoDeliveryAuthority.Decision,
    log: MutableList<String>,
    logTag: String,
): Boolean {
    if (!postHypo.active || !postHypo.suppressMealDelivery) return false
    log.add(PostHypoDeliveryAuthority.formatLogLine(postHypo))
    log.add("${PostHypoDeliveryAuthority.LOG_PREFIX}: legacy_prebolus_blocked tag=$logTag")
    return true
}

private fun checkLegacyPrebolusDeliveryAndAlert(
    rT: RT,
    preferences: Preferences,
    nowMs: Long,
    dateUtil: DateUtil,
    texts: TextResolver,
    tickEffects: MutableList<AimiTickEffect.Output>,
    latestSmb: AimiLatestSmbCached,
    log: MutableList<String>,
    state: LegacyMealTickState,
    latch: LegacyPrebolusLatch,
) {
    val activeModeTags: Pair<Long, List<Pair<String, DoubleKey>>> = when {
        state.mealTime && state.mealRuntimeMin in 0..29 -> state.mealRuntimeMin to listOf(
            "MEAL_P1" to DoubleKey.OApsAIMIMealPrebolus,
        )
        state.bfastTime && state.bfastRuntimeMin in 0..29 -> state.bfastRuntimeMin to listOf(
            "BF_P1" to DoubleKey.OApsAIMIBFPrebolus,
            "BF_P2" to DoubleKey.OApsAIMIBFPrebolus2,
        )
        state.lunchTime && state.lunchRuntimeMin in 0..29 -> state.lunchRuntimeMin to listOf(
            "LUNCH_P1" to DoubleKey.OApsAIMILunchPrebolus,
            "LUNCH_P2" to DoubleKey.OApsAIMILunchPrebolus2,
        )
        state.dinnerTime && state.dinnerRuntimeMin in 0..29 -> state.dinnerRuntimeMin to listOf(
            "DINNER_P1" to DoubleKey.OApsAIMIDinnerPrebolus,
            "DINNER_P2" to DoubleKey.OApsAIMIDinnerPrebolus2,
        )
        state.highCarbTime && state.highCarbRuntimeMin in 0..29 -> state.highCarbRuntimeMin to listOf(
            "HC_P1" to DoubleKey.OApsAIMIHighCarbPrebolus,
            "HC_P2" to DoubleKey.OApsAIMIHighCarbPrebolus2,
        )
        state.snackTime && state.snackRuntimeMin in 0..29 -> state.snackRuntimeMin to listOf(
            "SNACK_P1" to DoubleKey.OApsAIMISnackPrebolus,
        )
        else -> return
    }
    val (runtimeMin, tags) = activeModeTags
    val lastSmbConfirmedMs = latestSmb.latestSmbCached()
    for ((tag, prefKey) in tags) {
        val firedAt = latch.firedAt[tag] ?: continue
        if (legacyPrebolusLatchBlocks(latch.missAlertedAt[tag], nowMs, runtimeMin)) continue
        if (!legacyPrebolusMissedDelivery(firedAt, lastSmbConfirmedMs, nowMs, runtimeMin)) continue
        latch.missAlertedAt[tag] = nowMs
        val requestedU = preferences.get(prefKey)
        val msg = texts.gs(
            ApsStrings.aimi_prebolus_not_delivered,
            tag,
            texts.gs(InterfacesStrings.format_insulin_units, requestedU),
        )
        log.add(
            "⚠️ PREBOLUS_NOT_DELIVERED tag=$tag requested=${aimiFmt2(requestedU)}U " +
                "firedAt=${dateUtil.timeString(firedAt)} lastSmbConfirmed=${lastSmbConfirmedMs?.let { dateUtil.timeString(it) } ?: "none"}",
        )
        rT.reason.append(" | ").append(msg)
        tickEffects += AimiTickNotifications.notify(NotificationId.AUTOMATION_MESSAGE, msg)
    }
}
