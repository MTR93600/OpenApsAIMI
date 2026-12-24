package app.aaps.plugins.aps.openAPSAIMI.learning

import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorageHelper
import app.aaps.plugins.aps.openAPSAIMI.utils.AndroidAimiStorage
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.File
import kotlin.math.abs

/**
 * A bench that runs the REAL outcome label ([BasalMlDatasetParser.parseOutcome]) over a real
 * `basal_adaptive_records.csv`, once per value of the fast-rise limit, and prints what each value
 * does to the label mix.
 *
 * It answers one question: how much of the "more basal" direction does `OUTCOME_FAST_RISE_MGDL`
 * remove from the corpus? It does NOT answer whether a given value is better - a label cannot be
 * judged by how well it fits itself. What the bench gives is the censoring rate measured by the
 * real code, so that an outcome study of the censored rows is done on the right population.
 *
 * It needs two files and does nothing when they are absent, so a normal run and the CI skip it:
 *
 *  - `AIMI_BASAL_CORPUS`  a real `basal_adaptive_records.csv`.
 *  - `AIMI_BASAL_PROFILE` a CSV `timestamp,profileBasalUph,profileIsfMgdl` holding the profile
 *    values of the same period. The app reads these from the profile's time-of-day blocks
 *    (`outcomeProfileOf`), so the bench must be fed the same numbers, not the dosing ISF, which is
 *    a different and much smaller quantity.
 *
 * ```
 * AIMI_BASAL_CORPUS=/path/basal_adaptive_records.csv \
 * AIMI_BASAL_PROFILE=/path/profile_series.csv \
 *   ./gradlew :plugins:aps:testAndroidHostTest --tests '*BasalFastRiseThresholdBench*' --no-daemon
 * ```
 *
 * Both files hold health data. Keep them outside the repository.
 */
class BasalFastRiseThresholdBench {

    @TempDir
    lateinit var tempDir: File

    /** Profile basal and ISF read from a recorded series, nearest point within [NEAR_MS]. */
    private class SeriesProfile(file: File) : BasalMlDatasetParser.OutcomeProfile {

        private val ts: LongArray
        private val basal: DoubleArray
        private val isf: DoubleArray

        init {
            val rows = file.readLines().drop(1).mapNotNull { line ->
                val p = line.split(',')
                if (p.size < 3) return@mapNotNull null
                val t = p[0].toLongOrNull() ?: return@mapNotNull null
                val b = p[1].toDoubleOrNull() ?: return@mapNotNull null
                val s = p[2].toDoubleOrNull() ?: return@mapNotNull null
                Triple(t, b, s)
            }.sortedBy { it.first }
            ts = LongArray(rows.size) { rows[it].first }
            basal = DoubleArray(rows.size) { rows[it].second }
            isf = DoubleArray(rows.size) { rows[it].third }
        }

        private fun nearest(timestampMs: Long): Int? {
            if (ts.isEmpty()) return null
            var lo = 0
            var hi = ts.size
            while (lo < hi) {
                val mid = (lo + hi) / 2
                if (ts[mid] < timestampMs) lo = mid + 1 else hi = mid
            }
            var best: Int? = null
            for (j in intArrayOf(lo - 1, lo)) {
                if (j < 0 || j >= ts.size || abs(ts[j] - timestampMs) > NEAR_MS) continue
                val current = best
                if (current == null || abs(ts[j] - timestampMs) < abs(ts[current] - timestampMs)) best = j
            }
            return best
        }

        override fun basalUph(timestampMs: Long): Double? = nearest(timestampMs)?.let { basal[it] }
        override fun isfMgdl(timestampMs: Long): Double? = nearest(timestampMs)?.let { isf[it] }

        companion object {

            private const val NEAR_MS = 5L * 60_000
        }
    }

    @Test
    fun sweepsTheFastRiseLimitOverARealCorpus() {
        val corpusPath = System.getenv("AIMI_BASAL_CORPUS")
        val profilePath = System.getenv("AIMI_BASAL_PROFILE")
        assumeTrue(corpusPath != null, "set AIMI_BASAL_CORPUS to a real basal_adaptive_records.csv to run this bench")
        assumeTrue(profilePath != null, "set AIMI_BASAL_PROFILE to a timestamp,profileBasalUph,profileIsfMgdl series")

        val corpus = File(corpusPath!!)
        val series = File(profilePath!!)
        assumeTrue(corpus.isFile, "AIMI_BASAL_CORPUS does not name a file: $corpusPath")
        assumeTrue(series.isFile, "AIMI_BASAL_PROFILE does not name a file: $profilePath")

        val csvFile = File(tempDir, "basal_adaptive_records.csv")
        corpus.copyTo(csvFile, overwrite = true)
        val helper = mock<AimiStorageHelper>()
        whenever(helper.getAimiFile("basal_adaptive_records.csv")).thenReturn(csvFile)
        val storage = AndroidAimiStorage(helper)
        val csvPath = storage.file("basal_adaptive_records.csv")
        val profile = SeriesProfile(series)

        println("corpus  : ${corpus.absolutePath} (${csvFile.readLines().size - 1} rows)")
        println("profile : ${series.absolutePath}")
        println()
        println(String.format("%-10s %7s %7s %7s %7s %10s %9s %9s", "limit", "kept", "more", "less", "low", "heldRise", "clampFlip", "noOutcome"))

        for (limit in LIMITS) {
            val data = BasalMlDatasetParser.parseOutcome(storage, csvPath, profile, limit)
            if (data == null) {
                println(String.format("%-10.1f %s", limit, "parseOutcome returned null"))
                continue
            }
            val s = data.stats
            println(
                String.format(
                    "%-10.1f %7d %7d %7d %7d %10d %9d %9d",
                    limit, s.kept, s.more, s.less, s.low, s.heldFastRise, s.clampFlip, s.noOutcome
                )
            )
        }
        println()
        println("'more' is the number of kept rows whose label asks for MORE basal than the tick ran at.")
        println("'heldRise' is the number held at the running scale by a fast rise or by declared carbs.")
    }

    companion object {

        /** 10.0 is what the app uses today; the rest show what each other value would do. */
        private val LIMITS = doubleArrayOf(10.0, 15.0, 20.0, 25.0, 30.0, 1_000.0)
    }
}
