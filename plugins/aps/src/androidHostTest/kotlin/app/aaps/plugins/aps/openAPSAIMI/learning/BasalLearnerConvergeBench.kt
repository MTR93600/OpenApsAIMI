package app.aaps.plugins.aps.openAPSAIMI.learning

import app.aaps.plugins.aps.openAPSAIMI.NoOpAapsLogger
import app.aaps.plugins.aps.openAPSAIMI.tpo.InMemoryAimiStorage
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A bench that runs the REAL [BasalLearner] over a real `basal_adaptive_records.csv` twice: once as
 * the app runs today, once with [BasalLearner.oneSidedConverge] on, and prints what the ceiling of
 * the heuristic (H) channel does.
 *
 * The question it answers: today `converge` pulls a multiplier toward 1.0 by 0.02 on every update,
 * in BOTH directions. Every upward learning step this class can make is smaller than that - short
 * `0.75 + 0.25 x 1.05 = 1.0125`, medium `0.85 + 0.15 x 1.12 = 1.018` - so a value above 1.0 is
 * always pulled straight back to 1.0. The KDoc of `converge` says it was added so that a cut made by
 * `onHypoDetected` would not last for ever, which is a rule about coming back UP from below. Holding
 * the ceiling down is a side effect of applying it both ways.
 *
 * It needs the corpus and does nothing without it, so a normal run and the CI skip it:
 *
 * ```
 * AIMI_BASAL_CORPUS=/path/basal_adaptive_records.csv \
 *   ./gradlew :plugins:aps:testAndroidHostTest --tests '*BasalLearnerConvergeBench*' --no-daemon
 * ```
 *
 * Two limits of this bench, which the numbers must be read against. The corpus holds no TDD, so both
 * runs are fed `tdd7 = tdd30`, which makes the TDD branch of the long-term update neutral; the long
 * channel then moves on its fasting branch only. And the hypo / persistent-hyper events are rebuilt
 * from the glucose series rather than replayed from the app, so their timing is close but not exact.
 * The comparison between the two runs is still fair, because both runs get the same inputs.
 *
 * The corpus holds health data. Keep it outside the repository.
 */
class BasalLearnerConvergeBench {

    private class Sample(val ts: Long, val bg: Double, val delta: Double)

    private fun readCorpus(file: File): List<Sample> {
        val out = mutableListOf<Sample>()
        var previous: Pair<Long, Double>? = null
        file.readLines().drop(1).forEach { line ->
            val p = line.split(',')
            if (p.size < 2) return@forEach
            val ts = p[0].toLongOrNull() ?: return@forEach
            val bg = p[1].toDoubleOrNull() ?: return@forEach
            if (bg < 20.0 || bg > 500.0) return@forEach
            val prev = previous
            val delta = if (prev != null && ts - prev.first in 1L..10L * 60_000) bg - prev.second else 0.0
            out.add(Sample(ts, bg, delta))
            previous = ts to bg
        }
        return out.sortedBy { it.ts }
    }

    /** The `nMult` the app recorded, by time stamp. Absent on the rows written before that column existed. */
    private fun readRecordedNMult(file: File): Map<Long, Double> {
        val lines = file.readLines()
        if (lines.isEmpty()) return emptyMap()
        val header = lines.first().split(',')
        val tsAt = header.indexOf("timestamp")
        val nAt = header.indexOf("nMult")
        if (tsAt < 0 || nAt < 0) return emptyMap()
        val out = HashMap<Long, Double>()
        lines.drop(1).forEach { line ->
            val p = line.split(',')
            if (p.size <= maxOf(tsAt, nAt)) return@forEach
            val ts = p[tsAt].toLongOrNull() ?: return@forEach
            val n = p[nAt].toDoubleOrNull() ?: return@forEach
            out[ts] = n
        }
        return out
    }

    /** Runs the whole corpus through one learner and returns its combined multiplier per sample. */
    private fun run(samples: List<Sample>, oneSided: Boolean, postHypoHours: Double = 3.0): List<Double> {
        val learner = BasalLearner(NoOpAapsLogger, InMemoryAimiStorage())
        learner.oneSidedConverge = oneSided
        learner.postHypoExclusionMs = (postHypoHours * 3_600_000.0).toLong()
        val out = ArrayList<Double>(samples.size)
        var highSince: Long? = null
        samples.forEach { s ->
            // Rebuilt events: a low feeds onHypoDetected, and glucose above 180 for more than an hour
            // feeds onPersistentHyper, which is what DetermineBasalAIMI2 does with the live series.
            if (s.bg < 70.0) {
                learner.onHypoDetected(s.ts)
                highSince = null
            }
            if (s.bg > 180.0) {
                val since = highSince ?: s.ts.also { highSince = it }
                if (s.ts - since > 60L * 60_000) {
                    learner.onPersistentHyper(s.ts)
                    highSince = s.ts
                }
            } else if (s.bg <= 180.0) {
                highSince = null
            }
            val hour = ((s.ts / 3_600_000L) % 24L).toInt()
            learner.process(
                currentBg = s.bg,
                currentDelta = s.delta,
                tdd7Days = 40.0,
                tdd30Days = 40.0,
                isBaselineWindow = hour in 2..6,
                insulinBlocked = false,
                nowMs = s.ts,
            )
            out.add(learner.getMultiplier())
        }
        return out
    }

    private fun describe(tag: String, v: List<Double>) {
        val s = v.sorted()
        fun q(p: Double) = s[(p * (s.size - 1)).roundToInt()]
        val above = v.count { it > 1.001 }
        println(
            String.format(
                "%-14s min %.3f  p05 %.3f  med %.3f  p95 %.3f  max %.3f  mean %.4f   above 1.0: %d (%d%%)",
                tag, s.first(), q(0.05), q(0.5), q(0.95), s.last(), v.average(), above, 100 * above / v.size,
            ),
        )
    }

    @Test
    fun comparesTheTwoSidedAndOneSidedConverge() {
        val path = System.getenv("AIMI_BASAL_CORPUS")
        assumeTrue(path != null, "set AIMI_BASAL_CORPUS to a real basal_adaptive_records.csv to run this bench")
        val corpus = File(path!!)
        assumeTrue(corpus.isFile, "AIMI_BASAL_CORPUS does not name a file: $path")

        val samples = readCorpus(corpus)
        println("corpus  : ${corpus.absolutePath} (${samples.size} usable samples)")
        println()

        val now = run(samples, oneSided = false)
        val fixed = run(samples, oneSided = true)
        describe("today", now)
        describe("one-sided", fixed)

        val diff = now.indices.map { fixed[it] - now[it] }
        val changed = diff.count { abs(it) > 0.001 }
        println()
        println(String.format("samples that change : %d of %d (%d%%)", changed, diff.size, 100 * changed / diff.size))
        println(String.format("mean multiplier     : %.4f -> %.4f  (%+.2f %%)", now.average(), fixed.average(), 100 * (fixed.average() / now.average() - 1)))
        println(String.format("largest rise        : %+.3f", diff.maxOrNull() ?: 0.0))
        println(String.format("largest fall        : %+.3f", diff.minOrNull() ?: 0.0))
        println()

        // H alone is not what reaches the pump: BasalAdaptiveMultiplier.combine(H, N) is, and it keeps
        // the SMALLER channel as soon as either one is under 0.99. So a higher H only shows up where the
        // learned channel N also agrees. N is read from the corpus, where it exists.
        val nMult = readRecordedNMult(corpus)
        val pairs = samples.indices.filter { nMult[samples[it].ts] != null }
        if (pairs.isEmpty()) {
            println("no recorded nMult in this corpus: cannot show the combined effect")
            return
        }
        val combinedNow = pairs.map { BasalAdaptiveMultiplier.combine(now[it], nMult[samples[it].ts]!!) }
        val combinedFixed = pairs.map { BasalAdaptiveMultiplier.combine(fixed[it], nMult[samples[it].ts]!!) }
        println("WHAT ACTUALLY REACHES THE BASAL, combine(H, N), on the ${pairs.size} samples that have a recorded N")
        describe("today", combinedNow)
        describe("one-sided", combinedFixed)
        println()
        println("POST-HYPO EXCLUSION WINDOW, swept on its own (two-sided converge kept as today)")
        doubleArrayOf(3.0, 2.0, 1.0, 0.0).forEach { h ->
            describe(if (h == 3.0) "${h}h (today)" else "${h}h", run(samples, oneSided = false, postHypoHours = h))
        }

        val cDiff = combinedNow.indices.map { combinedFixed[it] - combinedNow[it] }
        println(
            String.format(
                "combined mean : %.4f -> %.4f  (%+.2f %%)   samples changed %d (%d%%)   largest fall %+.3f",
                combinedNow.average(), combinedFixed.average(),
                100 * (combinedFixed.average() / combinedNow.average() - 1),
                cDiff.count { abs(it) > 0.001 }, 100 * cDiff.count { abs(it) > 0.001 } / cDiff.size,
                cDiff.minOrNull() ?: 0.0,
            ),
        )
    }
}
