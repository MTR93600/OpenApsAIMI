package app.aaps.plugins.aps.openAPSAIMI.learning

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * A bench over the recorded `hMult` / `nMult` pairs of a real corpus, asking one question:
 * does [BasalAdaptiveMultiplier.combine] treat the two channels the way the data says it should?
 *
 * `combine` takes `min(h, n)` as soon as either channel is under 0.99, and a 0.55/0.45 blend
 * otherwise. That reads as "keep the more careful channel". It is only a careful rule if both
 * channels carry the same kind of information, and they do not: H is a slow TDD and fasting trend,
 * N is an instantaneous state (glucose, acceleration, IOB, duration, physiology).
 *
 * The baseline column calls the REAL `combine`, so the comparison is against what runs, not against
 * a copy of it. The alternatives are written here and exist nowhere else: none of them is proposed,
 * implemented or armed.
 *
 * **What this bench cannot answer.** The low rate it prints for a group of ticks is conditional on
 * the insulin that was actually given on those ticks. A rule that raises the dose there would change
 * that number by an unknown amount. So a low rate under the base rate shows that a veto carries no
 * hypo information; it does NOT show that lifting the veto is safe. Keep the two apart.
 *
 * ```
 * AIMI_BASAL_CORPUS=/path/basal_adaptive_records.csv \
 *   ./gradlew :plugins:aps:testAndroidHostTest --tests '*BasalChannelFusionBench*' --no-daemon
 * ```
 *
 * The corpus holds health data. Keep it outside the repository.
 */
class BasalChannelFusionBench {

    private class Tick(val ts: Long, val bg: Double, val h: Double, val n: Double) {
        var lowAhead: Boolean = false
    }

    private val lookaheadMs = 2L * 60 * 60 * 1000
    private val lowMgdl = 70.0

    private fun read(file: File): Pair<List<Tick>, List<Pair<Long, Double>>> {
        val lines = file.readLines()
        if (lines.isEmpty()) return emptyList<Tick>() to emptyList()
        val head = lines.first().split(',')
        fun at(name: String) = head.indexOf(name)
        val iTs = at("timestamp"); val iBg = at("bg"); val iH = at("hMult"); val iN = at("nMult")
        val series = mutableListOf<Pair<Long, Double>>()
        val ticks = mutableListOf<Tick>()
        lines.drop(1).forEach { line ->
            val p = line.split(',')
            if (p.size <= iBg) return@forEach
            val ts = p[iTs].toLongOrNull() ?: return@forEach
            val bg = p[iBg].toDoubleOrNull() ?: return@forEach
            series.add(ts to bg)
            if (iH < 0 || iN < 0 || p.size <= maxOf(iH, iN)) return@forEach
            val h = p[iH].toDoubleOrNull() ?: return@forEach
            val n = p[iN].toDoubleOrNull() ?: return@forEach
            ticks.add(Tick(ts, bg, h, n))
        }
        series.sortBy { it.first }
        return ticks.sortedBy { it.ts } to series
    }

    /** Marks every tick that is followed by a glucose under [lowMgdl] inside the look-ahead. */
    private fun markOutcomes(ticks: List<Tick>, series: List<Pair<Long, Double>>) {
        val times = series.map { it.first }
        ticks.forEach { t ->
            var i = times.binarySearch(t.ts).let { if (it < 0) -it - 1 else it }
            var low = false
            while (i < series.size && series[i].first <= t.ts + lookaheadMs) {
                if (series[i].second < lowMgdl) { low = true; break }
                i++
            }
            t.lowAhead = low
        }
    }

    private fun blend(h: Double, n: Double) = h * 0.55 + n * 0.45

    /** The real rule, plus three alternatives that exist only here. */
    private val rules: List<Pair<String, (Double, Double) -> Double>> = listOf(
        "combine() reel" to { h, n -> BasalAdaptiveMultiplier.combine(h, n) },
        "veto reserve a N" to { h, n -> if (n < 0.99) minOf(h, n) else maxOf(1.0, blend(h, n)) },
        "veto si les deux" to { h, n -> if (h < 0.99 && n < 0.99) minOf(h, n) else blend(h, n) },
        "melange toujours" to { h, n -> blend(h, n) },
    )

    @Test
    fun comparesTheChannelFusionRulesAgainstTheOutcome() {
        val path = System.getenv("AIMI_BASAL_CORPUS")
        assumeTrue(path != null, "set AIMI_BASAL_CORPUS to a real basal_adaptive_records.csv to run this bench")
        val corpus = File(path!!)
        assumeTrue(corpus.isFile, "AIMI_BASAL_CORPUS does not name a file: $path")

        val (ticks, series) = read(corpus)
        assumeTrue(ticks.isNotEmpty(), "this corpus has no hMult/nMult columns")
        markOutcomes(ticks, series)
        val base = 100.0 * ticks.count { it.lowAhead } / ticks.size
        println("corpus  : ${corpus.absolutePath}")
        println("ticks with both channels : ${ticks.size}   base rate of a low within 2 h : ${"%.1f".format(base)} %")
        println()

        // Are the two channels measuring the same thing at all?
        val mh = ticks.map { it.h }.average()
        val mn = ticks.map { it.n }.average()
        val cov = ticks.sumOf { (it.h - mh) * (it.n - mn) }
        val den = sqrt(ticks.sumOf { (it.h - mh) * (it.h - mh) } * ticks.sumOf { (it.n - mn) * (it.n - mn) })
        println("correlation H,N : ${"%+.3f".format(if (den > 0) cov / den else 0.0)}   (same quantity would be near +1)")
        println("mean H ${"%.4f".format(mh)}   mean N ${"%.4f".format(mn)}")
        println()

        println("WHICH VETO CARRIES HYPO INFORMATION")
        listOf(
            "H is the smaller" to { t: Tick -> t.h < t.n },
            "N is the smaller" to { t: Tick -> t.n < t.h },
        ).forEach { (name, sel) ->
            val s = ticks.filter(sel)
            val r = 100.0 * s.count { it.lowAhead } / s.size
            println("  ${name.padEnd(18)} n=${s.size.toString().padStart(4)}  lows ${"%5.1f".format(r)} %  (${"%.2f".format(r / base)}x base)")
        }
        println()
        println("  the same, inside a glucose band, so the level is not the explanation")
        println("  ${"band".padEnd(10)} ${"n H".padStart(5)} ${"lows H".padStart(8)} ${"n N".padStart(5)} ${"lows N".padStart(8)}")
        listOf(0.0 to 90.0, 90.0 to 120.0, 120.0 to 160.0, 160.0 to 500.0).forEach { (lo, hi) ->
            val hs = ticks.filter { it.h < it.n && it.bg >= lo && it.bg < hi }
            val ns = ticks.filter { it.n < it.h && it.bg >= lo && it.bg < hi }
            fun f(s: List<Tick>) = if (s.isEmpty()) "      -" else "%6.1f %%".format(100.0 * s.count { it.lowAhead } / s.size)
            println("  ${"$lo-$hi".padEnd(10)} ${hs.size.toString().padStart(5)} ${f(hs).padStart(8)} ${ns.size.toString().padStart(5)} ${f(ns).padStart(8)}")
        }
        println()

        val baseline = ticks.map { BasalAdaptiveMultiplier.combine(it.h, it.n) }
        println("WHAT EACH RULE WOULD GIVE")
        println("  ${"rule".padEnd(18)} ${"mean".padStart(7)} ${"p95".padStart(6)} ${"lifted".padStart(7)} ${"lows on lifted".padStart(15)}")
        rules.forEach { (name, fn) ->
            val v = ticks.map { fn(it.h, it.n) }
            val sorted = v.sorted()
            val lifted = ticks.indices.filter { v[it] > baseline[it] + 0.001 }
            val liftedLow = if (lifted.isEmpty()) "-" else
                "%.1f %% (n=%d)".format(100.0 * lifted.count { ticks[it].lowAhead } / lifted.size, lifted.size)
            println(
                "  ${name.padEnd(18)} ${"%7.4f".format(v.average())} ${"%6.2f".format(sorted[(0.95 * (sorted.size - 1)).roundToInt()])}" +
                    " ${"%7d".format(lifted.size)} ${liftedLow.padStart(15)}",
            )
        }
        println()
        println("'lows on lifted' is conditional on the insulin actually given on those ticks.")
        println("It shows whether a veto carries hypo information. It does NOT show that lifting it is safe.")
    }
}
