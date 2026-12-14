package app.aaps.core.interfaces.aps.ml

/**
 * Contract between a loop algorithm (the "host") and the AIMI ML plugin.
 * See docs/aimi-ml-plugin/spec-6-contrat-hote-et-amendements.md, sections 2 and 3, and
 * docs/aimi-ml-plugin/spec-7-modele-valeur-aimi.md, section 2 (the VALUE mode).
 *
 * Two modes share this contract (spec 7 section 2):
 * - RESIDUAL (OpenAPS SMB): the host calls [MlSmbAdjuster.adjust] once per tick, before its own
 *   SMB caps, and gets a small bounded adjustment.
 * - VALUE (AIMI): the host calls [MlSmbAdjuster.predictValue] once per tick and gets a full SMB
 *   that replaces the output of its own model.
 *
 * In both modes the host calls [MlSmbAdjuster.reportFinal] at the end of the tick. The plugin
 * implements the interface. Hosts never depend on the plugin module, only on this interface.
 */
interface MlSmbAdjuster {

    /**
     * RESIDUAL mode. Returns a bounded adjustment for the SMB of this tick, or null.
     * null means: keep the host baseline. The call never blocks, does no I/O and never throws.
     * It is also how the plugin records the tick, so the host calls it on every tick,
     * with [MlSmbRequest.baselineSmbU] = 0.0 when it does not want an SMB.
     */
    fun adjust(request: MlSmbRequest): MlSmbAdjustment?

    /**
     * VALUE mode (spec 7 section 2.1). Returns a full SMB for this tick, in U, or null.
     * null, or an answer in state [MlValueState.SHADOW], means: the host keeps its own value
     * (today the output of `modelUAM.tflite`). The call never blocks, does no I/O and never throws.
     * Like [adjust], it records the tick: the plugin keeps one sample per tick and host, even when
     * a host calls both functions on the same tick.
     */
    fun predictValue(request: MlSmbRequest): MlSmbValue?

    /**
     * End of tick: the final SMB after all host caps. 0.0 when no SMB was given, null when unknown.
     */
    fun reportFinal(hostId: String, timestamp: Long, finalSmbU: Double?)

    /**
     * Spec 7 D7-19. Middle of the tick: the SMB the host would propose WITHOUT any plugin model, in U,
     * before its own guards (AIMI: the TFLite value refined by `neuralnetwork5`). It is the reference of
     * every comparison of the direct trial. null when unknown. The default does nothing.
     */
    fun reportReference(hostId: String, timestamp: Long, referenceSmbU: Double?) {}
}

/** The prediction curve that gave eventualBG on this tick (spec 6, section 4.2). */
enum class MlPredCurve { IOB, COB, UAM, ZT, HOST_DEFINED }

/**
 * Kind of the last meal signal (spec 7 section 5). Stored as text in the sample table: never rename
 * a value.
 * - [CARBS]: carbs above 0 g were entered. An entry of 0 g is never a meal signal. Known gap (spec 7
 *   section 8): the hosts read `MealData.lastCarbTime`, which a negative entry also sets.
 * - [MEAL_MODE]: a manual AIMI meal mode (bfast, lunch, dinner, highcarb, meal, snack).
 * - [UAM_DETECTED]: AIMI detected a meal that was not announced.
 */
enum class MlMealSignal { CARBS, MEAL_MODE, UAM_DETECTED }

/**
 * Which head the host asks for (spec 7 section 2). Stored as text in the sample table: never rename
 * a value. OpenAPS SMB uses [RESIDUAL], AIMI uses [VALUE].
 */
enum class MlHeadMode { RESIDUAL, VALUE }

/** State of a VALUE answer (spec 7 section 2.2). Only [ACTIVE] may be used by the host. */
enum class MlValueState { SHADOW, ACTIVE }

/**
 * Everything the host already knows at the tick. Only neutral scalars: no type that belongs to
 * one algorithm. The exact meaning of each field is in spec 6, section 3.2, and spec 7.
 * A value that is not finite (NaN, infinity) must be sent as null.
 */
data class MlSmbRequest(
    /** Stable ASCII id of the host, at most 16 characters (rule A1). */
    val hostId: String,
    /** Raised by the host each time the definition of its baseline changes (rule A2). */
    val hostBaselineVersion: Int,
    /** Tick time, epoch ms, the same as the APSResult of the tick. */
    val timestamp: Long,
    val bgMgdl: Double,
    /**
     * Time of the CGM reading behind [bgMgdl], epoch ms. It can be older than [timestamp] (a loop
     * run may reuse a reading a few minutes old). The +30 min outcome is matched on this time.
     */
    val bgTimestamp: Long,
    /** Deltas in mg/dL per 5 minutes. */
    val deltaMgdl5m: Double?,
    val shortAvgDeltaMgdl5m: Double?,
    val longAvgDeltaMgdl5m: Double?,
    /** null means unknown, never 0. */
    val iobU: Double?,
    /** null means unknown, never 0. */
    val cobG: Double?,
    /** Effective target of the tick, temporary target included. */
    val targetBgMgdl: Double?,
    /** ISF really used for the dose of this tick (dynamic ISF if active, else profile ISF). */
    val sensUsedMgdlPerU: Double?,
    val sensitivityRatio: Double?,
    val profileIsfMgdlPerU: Double?,
    val profileIcGPerU: Double?,
    val profileBasalUPerH: Double?,
    /** End of insulin action of the effective profile, in hours. Not OapsProfile.dia ("AMA only"). */
    val insulinEndHours: Double?,
    /**
     * RESIDUAL mode: SMB the host wants before its caps, in U. Deterministic, no ML, no boost
     * (rules A3 to A5). VALUE mode: the value the plugin would replace (AIMI: the TFLite output).
     */
    val baselineSmbU: Double,
    val eventualBgMgdl: Double?,
    /** BG at +30 min on the curve that gave eventualBG (spec 6, section 4.2). */
    val predBg30Mgdl: Double?,
    val predCurve: MlPredCurve?,
    val maxIobU: Double?,
    val smbIntervalMin: Int?,
    /**
     * Steps over the last 5, 10, 15, 30, 60 and 180 minutes (spec 7 section 4), from the watch or
     * else the phone. null means unknown, never 0 steps. A measured 0 is sent as 0 with
     * [stepsAvailable] = true.
     */
    val steps5m: Int? = null,
    val steps10m: Int? = null,
    val steps15m: Int? = null,
    val steps30m: Int? = null,
    val steps60m: Int? = null,
    val steps180m: Int? = null,
    /** True only when a source of steps really gave the values above. */
    val stepsAvailable: Boolean = false,
    /** Kind of the last meal signal of the last [MlSmbRequest.MEAL_SIGNAL_WINDOW_MIN] minutes, or null when there was none. */
    val mealSignal: MlMealSignal? = null,
    /** Name of the AIMI meal mode for [MlMealSignal.MEAL_MODE] (for example "lunch"), else null. ASCII. */
    val mealSignalTag: String? = null,
    /**
     * Minutes from the last meal signal to the tick (spec 7 section 5).
     * - 0 to [MlSmbRequest.MEAL_SIGNAL_WINDOW_MIN] - 1: a meal signal of kind [mealSignal] is that old.
     * - [MlSmbRequest.MEAL_SIGNAL_WINDOW_MIN]: the host looked and found no meal signal in the window.
     * - null: unknown, the host did not look (or could not). Never read as "no meal".
     */
    val mealSignalAgeMin: Int? = null,
    val headMode: MlHeadMode = MlHeadMode.RESIDUAL,
    /**
     * maxSMB of the tick, in U: the cap the host applies to a VALUE answer (spec 7 section 2.1,
     * point 3). The VALUE label (spec 7, decision D7-3) is bounded by it. null means unknown,
     * never 0. A host that has no such cap sends null.
     */
    val maxSmbU: Double? = null,
) {

    companion object {

        /** A meal signal covers the 120 minutes after it (spec 7 section 5). */
        const val MEAL_SIGNAL_WINDOW_MIN = 120
    }
}

/**
 * The result of the RESIDUAL mode. Already bounded by the plugin. The host still checks
 * |adjustmentU| <= capU before use (rule A7), then applies all its caps unchanged (rule A8).
 */
data class MlSmbAdjustment(
    /** a(t), signed, in U. */
    val adjustmentU: Double,
    /** Cap used on this tick, in U. */
    val capU: Double,
    val modelId: String,
)

/**
 * The result of the VALUE mode (spec 7 section 2). The host uses [valueU] only when [state] is
 * [MlValueState.ACTIVE] and the value is finite and >= 0, then as `min(valueU, maxSMB)`, upstream
 * of all its guards and caps (decision D7-7).
 */
data class MlSmbValue(
    /** Full SMB proposed for the tick, in U. */
    val valueU: Double,
    val modelId: String,
    val state: MlValueState,
    /**
     * Spec 7 D7-19: true when the value comes from the direct trial the user turned on. The host then
     * uses it in place of its own model AND of its own refinement step (AIMI: `neuralnetwork5`); every
     * guard after that stays. False for every other answer.
     */
    val direct: Boolean = false,
)
