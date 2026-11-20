// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.bootstrap

/**
 * One stored APS result (one loop run), as the database holds it: the JSON columns are given as
 * they are stored, not decoded (spec 1 section 3.1). The ML plugin fills it from the database;
 * this module never sees the database types.
 *
 * [algorithm] is the stored algorithm name (`AIMI`, `SMB`, `AMA`, `AUTO_ISF`, `UNKNOWN`).
 */
data class StoredApsRun(
    val id: Long,
    val timestamp: Long,
    val utcOffset: Long,
    val algorithm: String,
    val glucoseStatusJson: String?,
    val iobDataJson: String?,
    val profileJson: String?,
    val mealDataJson: String?,
    val autosensDataJson: String?,
    val resultJson: String?,
)

/** For one algorithm: the first and last stored run and how many there are. */
data class StoredApsSpan(val algorithm: String, val firstMs: Long, val lastMs: Long, val count: Int)

/**
 * The hosts the bootstrap imports (spec 6 sections 2.3 and 5.1, step R4), with the reader of each.
 * Runs of other algorithms (AMA, AutoISF) are counted and skipped.
 */
object BootstrapHosts {

    const val AIMI = "AIMI"
    const val OPENAPS_SMB = "OPENAPS_SMB"

    /** The host id of a stored algorithm name, or null when the algorithm is not a V1 host. */
    fun hostIdFor(algorithm: String): String? = when (algorithm) {
        "AIMI" -> AIMI
        "SMB"  -> OPENAPS_SMB
        else   -> null
    }

    /** The JSON reader of [hostId]: one reader per host (spec 6 section 7). */
    fun readerFor(hostId: String): HostRunReader? = when (hostId) {
        AIMI        -> AimiRunReader
        OPENAPS_SMB -> SmbRunReader
        else        -> null
    }

    val ALL: List<String> = listOf(OPENAPS_SMB, AIMI)
}
