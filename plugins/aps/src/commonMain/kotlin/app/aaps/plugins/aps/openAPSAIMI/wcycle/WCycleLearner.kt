package app.aaps.plugins.aps.openAPSAIMI.wcycle

import app.aaps.core.data.json.OrgJsonCompat.optDoubleCompat
import app.aaps.core.data.json.OrgJsonCompat.optJsonArrayCompat
import app.aaps.core.data.json.OrgJsonCompat.optStringCompat
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage
import kotlin.concurrent.Volatile
import kotlin.math.max
import kotlin.math.min
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

class WCycleLearner(
    private val storage: AimiStorage,
    private val alpha: Double = 0.10,
    private val clampMin: Double = 0.70,
    private val clampMax: Double = 1.30
) {
    private val learnedBasal = mutableMapOf<CyclePhase, Double>()
    private val learnedSmb = mutableMapOf<CyclePhase, Double>()
    @Volatile private var initialized = false

    private val learnedFile: AimiPath by lazy { storage.file(STATE_FILE_NAME) }

    init {
        CyclePhase.entries.forEach {
            learnedBasal[it] = 1.0
            learnedSmb[it] = 1.0
        }
    }

    fun initFromDiskIfNeeded() {
        if (initialized) return
        runCatching {
            if (!storage.exists(learnedFile)) { initialized = true; return }
            val txt = storage.readText(learnedFile) ?: run { initialized = true; return }
            val json = Json.parseToJsonElement(txt).jsonObject
            fun loadArr(key: String, target: MutableMap<CyclePhase, Double>) {
                val arr = json.optJsonArrayCompat(key) ?: return
                for (i in 0 until arr.size) {
                    val o = arr[i].jsonObject
                    val ph = runCatching { CyclePhase.valueOf(o.optStringCompat("phase")) }.getOrNull() ?: continue
                    val v = o.optDoubleCompat("v", 1.0).coerceIn(clampMin, clampMax)
                    target[ph] = v
                }
            }
            loadArr("basal", learnedBasal)
            loadArr("smb", learnedSmb)
        }.onFailure { /* ignore */ }
        initialized = true
    }

    /** The state [initFromDiskIfNeeded] reads back, as the text of the state file. */
    private fun stateText(): String {
        fun dump(map: Map<CyclePhase, Double>) = buildJsonArray {
            CyclePhase.entries.forEach { ph ->
                add(
                    buildJsonObject {
                        put("phase", ph.name)
                        put("v", map[ph] ?: 1.0)
                    }
                )
            }
        }
        return buildJsonObject {
            put("basal", dump(learnedBasal))
            put("smb", dump(learnedSmb))
        }.toString()
    }

    /** Writes the state file. Only for [retrainFromCsv], which does not run in a tick. */
    private fun persistToDisk() {
        runCatching {
            storage.createDirectories(storage.directory())
            storage.writeText(learnedFile, stateText())
        }
    }

    /**
     * Learns one step for [phase].
     *
     * @return the state to save: the whole new content of the state file, or null when nothing was
     * learned (the phase is not known). This function writes no file. The caller gives the state to
     * the shell, which writes it.
     */
    fun update(phase: CyclePhase, needBasalScale: Double?, needSmbScale: Double?): String? {
        initFromDiskIfNeeded()
        if (phase == CyclePhase.UNKNOWN) return null
        needBasalScale?.let {
            val prev = learnedBasal[phase] ?: 1.0
            learnedBasal[phase] = clamp(ema(prev, it))
        }
        needSmbScale?.let {
            val prev = learnedSmb[phase] ?: 1.0
            learnedSmb[phase] = clamp(ema(prev, it))
        }
        return stateText()
    }

    fun learnedMultipliers(phase: CyclePhase, clampMin: Double, clampMax: Double): Pair<Double, Double> {
        initFromDiskIfNeeded()
        val b = (learnedBasal[phase] ?: 1.0).coerceIn(clampMin, clampMax)
        val s = (learnedSmb[phase] ?: 1.0).coerceIn(clampMin, clampMax)
        return b to s
    }

    /** Offline: rejoue un apprentissage à partir du CSV wcycle */
    fun retrainFromCsv(csv: AimiPath, maxRows: Int = Int.MAX_VALUE) {
        initFromDiskIfNeeded()
        if (!storage.exists(csv) || !storage.canRead(csv)) return

        val lines = storage.readLines(csv)
        if (lines.isEmpty()) return
        val header = lines.first().split(',').map { it.trim().lowercase() }

        fun idx(vararg names: String): Int? {
            for (n in names) {
                val i = header.indexOf(n.lowercase())
                if (i >= 0) return i
            }
            return null
        }

        val idxPhase = idx("phase") ?: return
        // ces deux colonnes seront ajoutées au CSV dans la section 1.2
        val idxNeedBasal = idx("needbasalscale", "need_basal", "needbasal")
        val idxNeedSmb = idx("needsmbscale", "need_smb", "needsmb")

        lines.drop(1).take(maxRows).forEach { line ->
            val parts = line.split(',')
            fun part(i: Int?) = i?.let { if (it in parts.indices) parts[it].trim() else null }

            val ph = runCatching { CyclePhase.valueOf(part(idxPhase) ?: return@forEach) }.getOrNull() ?: return@forEach
            val nb = part(idxNeedBasal)?.toDoubleOrNull()
            val ns = part(idxNeedSmb)?.toDoubleOrNull()
            update(ph, nb, ns)
        }
        persistToDisk()
    }

    private fun ema(prev: Double, obs: Double) = (1 - alpha) * prev + alpha * obs
    private fun clamp(v: Double) = max(clampMin, min(clampMax, v))

    companion object {

        /** The file that holds the state of this learner. The learner reads it at its first use; the shell writes it. */
        const val STATE_FILE_NAME = "oapsaimi_wcycle_learned.json"
    }
}
