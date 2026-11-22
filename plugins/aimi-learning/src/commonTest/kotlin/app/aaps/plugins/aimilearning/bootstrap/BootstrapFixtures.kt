// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.bootstrap

import app.aaps.plugins.aimilearning.history.BasalBlock
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.aimilearning.history.ProfileEntry
import app.aaps.plugins.aimilearning.history.TreatmentHistory

/** Small hand-written runs. Every number is made up for the tests; nothing comes from a real person. */
internal object BootstrapFixtures {

    const val MINUTE = 60_000L
    const val HOUR = 60 * MINUTE
    const val DAY = 24 * HOUR

    /** 2026-11-21 12:00 UTC, a Saturday. */
    const val TICK = 1_795_219_200_000L + 12 * HOUR

    /** 13 points, +30 min (index 6) is 136. */
    const val IOB_CURVE = "[120,122,124,126,130,133,136,138,140,141,142,143,144]"
    const val COB_CURVE = "[120,124,128,132,137,142,147,152,156,160,165,170,180]"
    const val UAM_CURVE = "[120,123,126,129,132,135,139,142,145,148,150,152,170]"

    /** The reason of a run that reached the SMB block of DetermineBasalSMB with insulinReq 0.6. */
    const val SMB_BLOCK_REASON = "COB: 8, Dev: 9; insulinReq 0.6. Microbolusing 0.3U. "

    /** A field is left out when its argument is null, as the production writer does with a null value. */
    fun smbResult(
        eventual: String = "144.0",
        predBGs: String = """{"IOB":$IOB_CURVE}""",
        units: String? = "0.3",
        dynIsf: Boolean = false,
        reason: String? = SMB_BLOCK_REASON,
        insulinReq: String? = "0.6",
        consoleError: String? = "[]",
        extra: String = "",
    ): String {
        val unitsField = units?.let { ""","units":$it""" } ?: ""
        val reasonField = reason?.let { ""","reason":"$it"""" } ?: ""
        val insulinReqField = insulinReq?.let { ""","insulinReq":$it""" } ?: ""
        val consoleErrorField = consoleError?.let { ""","consoleError":$it""" } ?: ""
        return """{"algorithm":"SMB","runningDynamicIsf":$dynIsf,"bg":120.0,"eventualBG":$eventual,"targetBG":100.0,""" +
            """"sensitivityRatio":1.25$reasonField$insulinReqField$consoleErrorField,"predBGs":$predBGs,"IOB":1.5,"COB":10.0$unitsField$extra}"""
    }

    const val SMB_STATUS = """{"glucose":120.0,"delta":2.0,"shortAvgDelta":1.5,"longAvgDelta":1.0,"date":${TICK - MINUTE}}"""
    const val SMB_PROFILE = """{"dia":5.0,"max_iob":6.0,"target_bg":100.0,"carb_ratio":10.0,"sens":50.0,"SMBInterval":3,"current_basal":1.0,"variable_sens":45.0,"insulinDivisor":75,"TDD":40.0}"""

    fun run(
        algorithm: String = "SMB",
        result: String? = smbResult(),
        status: String? = SMB_STATUS,
        profile: String? = SMB_PROFILE,
        iob: String? = """[{"iob":1.2}]""",
        meal: String? = """{"mealCOB":8.0}""",
        autosens: String? = """{"ratio":1.25}""",
        timestamp: Long = TICK,
        id: Long = 1L,
    ) = StoredApsRun(
        id = id, timestamp = timestamp, utcOffset = 0L, algorithm = algorithm, glucoseStatusJson = status, iobDataJson = iob,
        profileJson = profile, mealDataJson = meal, autosensDataJson = autosens, resultJson = result,
    )

    /** A reading every 5 min from 1 h before to 50 min after the tick, rising 1 mg/dL per 5 min, and a profile with a DIA of 5 h. */
    fun history(readings: List<GlucoseEntry> = (-12..10).map { GlucoseEntry(TICK + it * 5 * MINUTE, 120.0 + it) }) = TreatmentHistory(
        profiles = listOf(ProfileEntry(TICK - 30 * DAY, 0L, listOf(BasalBlock(DAY, 1.0)), insulinEndHours = 5.0)),
        glucose = readings,
    )
}
