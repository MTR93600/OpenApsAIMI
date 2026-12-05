package app.aaps.plugins.aps.openAPSAIMI.wcycle

import kotlinx.datetime.LocalDate

/**
 * The entry point of the cycle module for the dose path. Every function that needs the cycle day
 * takes the date as `today`: the dose path gives the local date of the tick, and nothing here
 * reads a clock.
 */
class WCycleFacade(
    private val adjuster: WCycleAdjuster,
    private val logger: WCycleCsvLogger
) {
    fun infoAndLog(today: LocalDate, contextRow: Map<String, Any?>): WCycleInfo {
        val info = adjuster.getInfo(today)
        val ok = logger.append(
            contextRow + mapOf(
                "phase" to info.phase.name,
                "cycleDay" to info.dayInCycle,
                "basalBase" to info.baseBasalMultiplier,
                "smbBase" to info.baseSmbMultiplier,
                "basalLearn" to info.learnedBasalMultiplier,
                "smbLearn" to info.learnedSmbMultiplier,
                "basalApplied" to info.basalMultiplier,
                "smbApplied" to info.smbMultiplier,
                "ic" to info.icMultiplier,
                // NEW: accepte si le contextRow les fournit (sinon vide)
                "needBasalScale" to contextRow["needBasalScale"],
                "needSmbScale" to contextRow["needSmbScale"],
                "applied" to info.applied,
                "reason" to info.reason
            )
        )
        // A failed CSV write is a logging problem, not a reason to change the dose: the multipliers stay as they are.
        // It used to reset basal and SMB to 1.0 (and not ISF or IC), so a full disk changed the insulin of the tick.
        return if (ok) info else info.copy(reason = info.reason + " | CSV FAIL")
    }
    fun updateLearning(phase: CyclePhase, needScale: Double) {
        // 🔮 FCL 11.0: Active Learning Loop
        // We feed the same ratio to Basal and SMB for now (Simplification V1)
        // In V2 we could differentiate if resistance is Basal-only or Meal-only
        adjuster.listenerUpdate(phase, needScale, needScale)
    }
    
    fun getPhase(today: LocalDate): CyclePhase {
        return adjuster.getInfo(today).phase
    }

    fun getIcMultiplier(today: LocalDate): Double {
        return adjuster.getInfo(today).icMultiplier
    }
}
