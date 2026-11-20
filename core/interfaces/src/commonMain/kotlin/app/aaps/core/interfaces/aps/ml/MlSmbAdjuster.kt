package app.aaps.core.interfaces.aps.ml

/**
 * Contract between a loop algorithm (the "host") and the AIMI ML plugin.
 * See docs/aimi-ml-plugin/spec-6-contrat-hote-et-amendements.md, sections 2 and 3.
 *
 * The host calls [MlSmbAdjuster.adjust] once per tick, before its own SMB caps, and
 * [MlSmbAdjuster.reportFinal] at the end of the tick. The plugin implements the interface.
 * Hosts never depend on the plugin module, only on this interface.
 */
interface MlSmbAdjuster {

    /**
     * Returns a bounded adjustment for the SMB of this tick, or null.
     * null means: keep the host baseline. The call never blocks, does no I/O and never throws.
     * It is also how the plugin records the tick, so the host calls it on every tick,
     * with [MlSmbRequest.baselineSmbU] = 0.0 when it does not want an SMB.
     */
    fun adjust(request: MlSmbRequest): MlSmbAdjustment?

    /**
     * End of tick: the final SMB after all host caps. 0.0 when no SMB was given, null when unknown.
     */
    fun reportFinal(hostId: String, timestamp: Long, finalSmbU: Double?)
}

/** The prediction curve that gave eventualBG on this tick (spec 6, section 4.2). */
enum class MlPredCurve { IOB, COB, UAM, ZT, HOST_DEFINED }

/**
 * Everything the host already knows at the tick. Only neutral scalars: no type that belongs to
 * one algorithm. The exact meaning of each field is in spec 6, section 3.2.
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
    /** SMB the host wants before its caps, in U. Deterministic, no ML, no boost (rules A3 to A5). */
    val baselineSmbU: Double,
    val eventualBgMgdl: Double?,
    /** BG at +30 min on the curve that gave eventualBG (spec 6, section 4.2). */
    val predBg30Mgdl: Double?,
    val predCurve: MlPredCurve?,
    val maxIobU: Double?,
    val smbIntervalMin: Int?,
)

/**
 * The result. Already bounded by the plugin. The host still checks
 * |adjustmentU| <= capU before use (rule A7), then applies all its caps unchanged (rule A8).
 */
data class MlSmbAdjustment(
    /** a(t), signed, in U. */
    val adjustmentU: Double,
    /** Cap used on this tick, in U. */
    val capU: Double,
    val modelId: String,
)
