package app.aaps.plugins.aps.openAPSAIMI.parity

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Replays a folder of recorded ticks and prints the decision of each one.
 *
 * This is a bench, not a check: it asserts nothing about the numbers. It exists so a real session
 * from a phone can be put back through the same engine and read line by line, which is the only way
 * to tell a rule that refused a dose from a rule that was never asked.
 *
 * **No recorded data lives in this repository.** The folder is named by the environment variable
 * `AIMI_REPLAY_DIR`, and the test does nothing when that variable is absent, which is the case in
 * CI. A capture holds glucose, insulin and pump history, so keep it outside the working tree and do
 * not paste its contents into an issue, a commit message or a report.
 *
 * Use it like this, with the folder that holds `tick-000000.json` and its siblings:
 *
 * ```
 * AIMI_REPLAY_DIR=/path/to/session ./gradlew :plugins:aps:testAndroidHostTest \
 *     --tests "*AimiCaptureFolderReplayTest*" --no-daemon -i
 * ```
 */
class AimiCaptureFolderReplayTest {

    @Test
    fun replayTheFolderAndPrintEveryDecision() {
        val dir = System.getenv("AIMI_REPLAY_DIR")
        assumeTrue("set AIMI_REPLAY_DIR to a folder of tick-*.json to run this bench", dir != null)

        val root = File(dir!!)
        fun ticksIn(d: File): List<File> =
            d.listFiles { f: File -> f.name.startsWith("tick-") && f.name.endsWith(".json") }
                ?.sortedBy { it.name }.orEmpty()
        // A folder of ticks, or a folder of session folders: both are replayed.
        val sessions: List<File> = if (ticksIn(root).isNotEmpty()) listOf(root)
        else root.listFiles { f: File -> f.isDirectory && ticksIn(f).isNotEmpty() }?.sortedBy { it.name }.orEmpty()
        assumeTrue("no tick-*.json under $dir", sessions.isNotEmpty())

        for (session in sessions) replaySession(session, ticksIn(session))
    }

    private fun replaySession(session: File, files: List<File>) {
        val captures = files.map { AimiReplayCapture.decodeFromString(it.readText()) }
        println("REPLAY ${captures.size} ticks from ${session.name}")

        val replayed = try {
            AimiReplayRig.replay(captures)
        } catch (e: Exception) {
            println("REPLAY_SKIP ${session.name} ${e.message?.take(80)}")
            return
        }
        // `units` is the SMB channel alone. A row that shows only it under-counts the insulin of a
        // tick, because the basal channel (`rate` for `duration` minutes) carries the rest, and on a
        // rise it carries most of it. Both channels are printed for that reason.
        println("REPLAY_HEAD tick | bg | delta | uam | smbUam | ml | chain | units | rate | duration")
        replayed.forEachIndexed { index, tick ->
            val r = tick.result as? JsonObject
            fun f(name: String): String = r?.get(name)?.jsonPrimitive?.content ?: "-"
            val reason = f("reason")
            fun grab(p: String): String = Regex(p).find(reason)?.groupValues?.get(1) ?: "-"
            val bg = grab("BG=(\\d+)")
            val dlt = grab("BG=\\d+ .(-?[\\d.,]+)")
            val uam = grab("UAM executed . ([\\d.]+) U")
            val smbUam = grab("SMB \\(UAM\\): ([\\d.]+) U")
            val chain = grab("MEAL_PRIORITY_CHAIN proposed=([\\d.]+)")
            val chainFinal = grab("MEAL_PRIORITY_CHAIN [^|]*final=([\\d.]+)")
            val ml = grab("ML direct trial: ([\\d.]+) U")
            val cancelled = grab("waveFloorCancelled=([\\d.]+)U")
            val binds = grab("binds=([\\d.]+)U/(\\w+)")
            val bindsBy = Regex("binds=[\\d.]+U/(\\w+)").find(reason)?.groupValues?.get(1) ?: "-"
            val wave = grab("Meal absorption (\\w+)")
            println(
                "REPLAY_ROW $index | bg=$bg | d=$dlt | uam=$uam | smbUam=$smbUam | ml=$ml | chain=$chain->$chainFinal | units=${f("units")} | " +
                    "rate=${f("rate")} | duration=${f("duration")} | sensRatio=${f("sensitivityRatio")} | " +
                    "waveFloorCancelled=$cancelled | binds=$binds/$bindsBy | wave=$wave | ${session.name}"
            )
        }
    }
}
