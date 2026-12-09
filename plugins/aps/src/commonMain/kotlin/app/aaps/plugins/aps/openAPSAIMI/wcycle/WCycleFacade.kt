package app.aaps.plugins.aps.openAPSAIMI.wcycle

import kotlinx.datetime.LocalDate

/**
 * What [WCycleFacade.infoAndRow] gives.
 *
 * @property info the cycle info of the day
 * @property csvRow the row of the cycle log for it, see [WCycleCsvLogger.row]
 */
data class WCycleInfoAndRow(val info: WCycleInfo, val csvRow: String)

/**
 * The entry point of the cycle module for the dose path. Every function that needs the cycle day
 * takes the date as `today`: the dose path gives the local date of the tick, and nothing here
 * reads a clock or writes a file.
 */
class WCycleFacade(
    private val adjuster: WCycleAdjuster
) {

    /**
     * The cycle info of [today], and the row of the cycle log for it. Nothing is written here: the
     * tick gives the row back as a record and the shell appends it. So the info never depends on
     * a write to the log.
     *
     * @param contextRow the values of the tick for the row. "ts" is the time of the row.
     */
    fun infoAndRow(today: LocalDate, contextRow: Map<String, Any?>): WCycleInfoAndRow {
        val info = adjuster.getInfo(today)
        val csvRow = WCycleCsvLogger.row(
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
        return WCycleInfoAndRow(info, csvRow)
    }
    /**
     * Gives one learning step to the cycle learner.
     *
     * @return the state of the learner to save, or null when nothing was learned, see
     * [WCycleLearner.update]. The tick gives it back as a record and the shell writes the file.
     */
    fun updateLearning(phase: CyclePhase, needScale: Double): String? {
        // 🔮 FCL 11.0: Active Learning Loop
        // We feed the same ratio to Basal and SMB for now (Simplification V1)
        // In V2 we could differentiate if resistance is Basal-only or Meal-only
        return adjuster.listenerUpdate(phase, needScale, needScale)
    }

    fun getPhase(today: LocalDate): CyclePhase {
        return adjuster.getInfo(today).phase
    }

    fun getIcMultiplier(today: LocalDate): Double {
        return adjuster.getInfo(today).icMultiplier
    }
}
