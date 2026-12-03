package app.aaps.plugins.aps.openAPSAIMI.wcycle

enum class CyclePhase { MENSTRUATION, FOLLICULAR, OVULATION, LUTEAL, UNKNOWN }
enum class CycleTrackingMode { FIXED_28, CALENDAR_VARIABLE, NO_MENSES_LARC, PERIMENOPAUSE, MENOPAUSE }
enum class ContraceptiveType { NONE, COC_PILL, POP_PILL, HORMONAL_IUD, COPPER_IUD, IMPLANT, INJECTION, RING, PATCH }
enum class ThyroidStatus { EUTHYROID, HYPOTHYROID_TREATED, HASHIMOTO, THYROIDECTOMY }
enum class VerneuilStatus { NONE, QUIESCENT, ACTIVE, FLARE }

data class WCycleProfile(
    val trackingMode: CycleTrackingMode,
    val contraceptive: ContraceptiveType,
    val thyroid: ThyroidStatus,
    val verneuil: VerneuilStatus,
    val startDom: Int?,
    val cycleAvgLength: Int,
    val shadowMode: Boolean,
    val requireUserConfirm: Boolean,
    val clampMin: Double = 0.7,
    val clampMax: Double = 1.3
)

data class WCycleInfo(
    val enabled: Boolean,
    val dayInCycle: Int,
    val phase: CyclePhase,
    val baseBasalMultiplier: Double,
    val baseSmbMultiplier: Double,
    val learnedBasalMultiplier: Double,
    val learnedSmbMultiplier: Double,
    val basalMultiplier: Double,
    val smbMultiplier: Double,
    // 🔮 FCL 11.0: Deep Endo - IC Multiplier
    val icMultiplier: Double,
    val applied: Boolean,
    val reason: String,
    /** Multiplies the ISF (mg/dL per U). Below 1 = more insulin per mg/dL, above 1 = less. 1.0 unless [applied]. */
    val isfMultiplier: Double = 1.0,
)

object WCycleDefaults {
    fun baseMultipliers(phase: CyclePhase): Pair<Double, Double> = when (phase) {
        CyclePhase.MENSTRUATION -> 1.0 - 0.08 to 1.0
        CyclePhase.FOLLICULAR   -> 1.0 to 1.0
        // Neutral: ovulation needs a little less insulin, which the ISF of the phase gives (see isfMultiplier).
        CyclePhase.OVULATION    -> 1.0 to 1.0
        // 🔮 FCL 11.0: Endoc. Update - Progesterone Resistance (Stronger)
        CyclePhase.LUTEAL       -> 1.0 + 0.25 to 1.0 + 0.12
        else                    -> 1.0 to 1.0
    }
    
    // 🔮 FCL 11.0: Deep Endo - Carb Ratio (IC) Multiplier
    // High Progesterone (Luteal) = Slower Gastric Emptying but MUCH higher Post-Prandial Resistance -> Stronger Bolus (Higher IC)
    // High Estrogen (Follicular) = High sensitivity -> Weaker Bolus (Lower IC)
    fun icMultiplier(phase: CyclePhase): Double = when(phase) {
        CyclePhase.LUTEAL       -> 1.15 // +15% Aggression
        CyclePhase.OVULATION    -> 1.0  // Neutral, the ISF of the phase carries ovulation
        CyclePhase.FOLLICULAR   -> 0.95 // -5% (Safety)
        CyclePhase.MENSTRUATION -> 0.95 // -5% (Safety)
        else                    -> 1.0
    }

    /**
     * ISF multiplier per phase. The ISF is in mg/dL per U, so a value below 1 gives more insulin for
     * the same glucose, and a value above 1 gives less.
     *
     * Luteal needs more insulin (lower ISF). Menstruation, follicular and ovulation need a little
     * less (higher ISF). Menstruation is the highest because sensitivity comes back fast at the
     * start of the period, while the TDD (which the ISF of AIMI also follows) is still high from the
     * luteal phase. Every value stays inside [ISF_MIN, ISF_MAX].
     */
    fun isfMultiplier(phase: CyclePhase): Double = when (phase) {
        CyclePhase.LUTEAL       -> 0.85
        CyclePhase.OVULATION    -> 1.05
        CyclePhase.FOLLICULAR   -> 1.08
        CyclePhase.MENSTRUATION -> 1.10
        else                    -> 1.0
    }

    /** Lowest ISF multiplier of the cycle: ISF −15 %. */
    const val ISF_MIN = 0.85

    /** Highest ISF multiplier of the cycle: ISF +15 %. */
    const val ISF_MAX = 1.15

    /** Keeps an ISF multiplier inside the WCycle clamp and inside [ISF_MIN, ISF_MAX]. */
    fun clampIsf(value: Double, clampMin: Double, clampMax: Double): Double =
        value.coerceIn(clampMin, clampMax).coerceIn(ISF_MIN, ISF_MAX)

    fun amplitudeScale(c: ContraceptiveType): Double = when (c) {
        ContraceptiveType.NONE, ContraceptiveType.COPPER_IUD -> 1.0
        ContraceptiveType.HORMONAL_IUD, ContraceptiveType.IMPLANT, ContraceptiveType.INJECTION -> 0.5
        ContraceptiveType.COC_PILL, ContraceptiveType.POP_PILL, ContraceptiveType.RING, ContraceptiveType.PATCH -> 0.4
    }
    fun verneuilBump(v: VerneuilStatus): Pair<Double, Double> = when (v) {
        VerneuilStatus.FLARE  -> 1.10 to 1.07
        VerneuilStatus.ACTIVE -> 1.05 to 1.03
        else                  -> 1.0  to 1.0
    }
}
