package app.aaps.plugins.aps.openAPSAIMI.pkpd

/**
 * Trial option `OApsAIMIPkpdFclMealMomentum` (off by default, to remove if it does not help).
 *
 * During an FCL meal the prediction curve gets no meal size: FCL logs no carbs, so `cobG` is 0, and
 * the meal only reaches the curve as a small modulation. The hybrid curve then treats the meal as a
 * momentum that fades by 15 % every 5 minutes (38 % left after 30 min), while the FCL insulin acts for
 * hours. On one phone (2026-12, FCL ticks, IOB median 7.6 U) the momentum really kept about 100 % of
 * its value after 30 min, and the curve fell to the 39 mg/dL floor on 11 % of the FCL ticks.
 *
 * When the option is on and an FCL meal was declared less than [WINDOW_MIN] minutes ago, the hybrid
 * momentum decays by [DECAY] per 5-minute step instead (83 % left after 30 min). Only the hybrid curve
 * changes; the IOB, COB, UAM and ZT curves stay as they are.
 *
 * Effect on dosing: the hybrid curve gives the eventual BG, so during an FCL meal the eventual BG is
 * higher and AIMI may give more insulin than without the option.
 */
object FclMealMomentum {

    /** Decay of the hybrid momentum per 5-minute step during an FCL meal. */
    const val DECAY: Double = 0.97

    /** How long after the FCL note the slower decay is used. */
    const val WINDOW_MIN: Long = 120L

    /** The note keyword of an FCL meal (`Therapy.DECLARED_MEAL_KEYWORDS`). */
    const val KEYWORD: String = "fcl"

    /**
     * The hybrid momentum decay to use, or null for the usual one. [enabled] is only read when an FCL
     * meal is in its window, so a tick with no FCL meal does not read the option at all.
     */
    fun hybridDecay(keyword: String?, ageMin: Long?, enabled: () -> Boolean): Double? {
        if (keyword != KEYWORD || ageMin == null || ageMin !in 0L until WINDOW_MIN) return null
        return if (enabled()) DECAY else null
    }
}
