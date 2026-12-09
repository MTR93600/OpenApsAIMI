package app.aaps.plugins.aps.openAPSAIMI.wcycle

import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2
import kotlinx.datetime.LocalDate

class WCycleAdjuster(
    private val prefs: WCyclePreferences,
    private val estimator: WCycleEstimator,
    private val learner: WCycleLearner
) {
    /** The cycle day, the phase and the multipliers on the date [today]. The dose path gives the local date of the tick. */
    fun getInfo(today: LocalDate): WCycleInfo {
        if (!prefs.enabled()) return WCycleInfo(
            enabled = false,
            dayInCycle = 0,
            phase = CyclePhase.UNKNOWN,
            baseBasalMultiplier = 1.0,
            baseSmbMultiplier = 1.0,
            learnedBasalMultiplier = 1.0,
            learnedSmbMultiplier = 1.0,
            basalMultiplier = 1.0,
            smbMultiplier = 1.0,
            icMultiplier = 1.0,
            applied = false,
            reason = ""
        )
        val profile = WCycleProfile(
            prefs.trackingMode(), prefs.contraceptive(), prefs.thyroid(), prefs.verneuil(),
            prefs.startDom(), prefs.avgLen(), prefs.shadow(), prefs.requireConfirm(),
            prefs.clampMin(), prefs.clampMax()
        )
        val (day, phase0) = estimator.estimate(today)
        val (b0, s0) = WCycleDefaults.baseMultipliers(phase0)

        val ampContraceptive = WCycleDefaults.amplitudeScale(profile.contraceptive)
        val ampMode = when (profile.trackingMode) {
            CycleTrackingMode.PERIMENOPAUSE -> 0.8
            CycleTrackingMode.NO_MENSES_LARC -> 0.6
            else -> 1.0
        }
        val amp = ampContraceptive * ampMode
        var basal = 1.0 + (b0 - 1.0) * amp
        var smb   = 1.0 + (s0 - 1.0) * amp
        // Verneuil & Thyroid logic moved to InflammationAdjuster (Decoupling)
        // Luteal dawn boost owned by EndocrineAmplitudeGovernor (production hypo-dampen).

        val baseBasal = basal.coerceIn(profile.clampMin, profile.clampMax)
        val baseSmb = smb.coerceIn(profile.clampMin, profile.clampMax)

        val (bLearn, sLearn) = learner.learnedMultipliers(phase0, profile.clampMin, profile.clampMax)
        basal = (baseBasal * bLearn).coerceIn(profile.clampMin, profile.clampMax)
        smb   = (baseSmb   * sLearn).coerceIn(profile.clampMin, profile.clampMax)

        val apply = !(profile.shadowMode || profile.requireUserConfirm)
        val finalBasal = if (apply) basal else 1.0
        val finalSmb = if (apply) smb else 1.0
        val guardReason = when {
            profile.shadowMode -> "shadow"
            profile.requireUserConfirm -> "confirm"
            else -> "apply"
        }

        // 🔮 FCL 11.0: Deep Endo - IC Multiplier logic
        val ic0 = WCycleDefaults.icMultiplier(phase0)
        var ic = 1.0 + (ic0 - 1.0) * amp
        ic = ic.coerceIn(profile.clampMin, profile.clampMax)
        
        val finalIc = if (apply) ic else 1.0

        val isf0 = WCycleDefaults.isfMultiplier(phase0)
        val isf = WCycleDefaults.clampIsf(1.0 + (isf0 - 1.0) * amp, profile.clampMin, profile.clampMax)
        val finalIsf = if (apply) isf else 1.0

        val reason = "♀️ ${phase0} J${day + 1} | amp=${fmt(amp)} | base=(${fmt(baseBasal)},${fmt(baseSmb)}) ic=${fmt(finalIc)} isf=${fmt(finalIsf)} learn=(${fmt(bLearn)},${fmt(sLearn)}) dawn=gov ${guardReason}"
        return WCycleInfo(
            enabled = true,
            dayInCycle = day,
            phase = phase0,
            baseBasalMultiplier = baseBasal,
            baseSmbMultiplier = baseSmb,
            learnedBasalMultiplier = bLearn,
            learnedSmbMultiplier = sLearn,
            basalMultiplier = finalBasal,
            smbMultiplier = finalSmb,
            icMultiplier = finalIc,
            applied = apply,
            reason = reason,
            isfMultiplier = finalIsf,
        )
    }
    private fun fmt(x: Double) = aimiFmt2(x)
    
    /** Gives one learning step to the cycle learner. @return the state to save, see [WCycleLearner.update]. */
    fun listenerUpdate(phase: CyclePhase, needBasal: Double?, needSmb: Double?): String? =
        learner.update(phase, needBasal, needSmb)
}
