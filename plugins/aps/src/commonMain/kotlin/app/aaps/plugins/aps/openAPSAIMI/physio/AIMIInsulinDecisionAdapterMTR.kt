package app.aaps.plugins.aps.openAPSAIMI.physio

import app.aaps.core.interfaces.concurrent.aapsIoDispatcher

import app.aaps.plugins.aps.openAPSAIMI.aimiWallClockMs
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiHealthContext
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiPhysioSource
import app.aaps.plugins.aps.openAPSAIMI.aimiIsMainThread
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.data.model.TE
import app.aaps.plugins.aps.openAPSAIMI.physio.gate.CosineTrajectoryGate
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.AppScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException

/**
 * 💉 AIMI Insulin Decision Adapter - MTR Implementation
 * 
 * THE CRITICAL SAFETY GATE between physiological analysis and insulin delivery.
 * 
 * This adapter:
 * 1. Reads physiological context from store
 * 2. Applies deterministic rules to convert context → multipliers
 * 3. Enforces HARD SAFETY CAPS (ISF ±15%, Basal +15%, SMB +10%)
 * 4. Validates against recent hypoglycemia
 * 5. Checks current BG before applying any changes
 * 6. NEVER allows multipliers outside safe bounds
 * 
 * CRITICAL RULE: If ANY safety check fails → return NEUTRAL (all 1.0)
 *
 * The rules themselves (points 2 to 6) are the pure function [PhysioMultiplierRules.decide].
 * This class is the shell side: it reads and refreshes the health data, keeps the last decision
 * trace, and gives the AIMI tick its physiology input before the tick ([inputForTick]). The
 * tick does not call this class.
 *
 * @author MTR & Lyra AI - AIMI Physiological Intelligence
 */
@OptIn(ExperimentalAtomicApi::class)
@SingleIn(AppScope::class)
class AIMIInsulinDecisionAdapterMTR @Inject constructor(
    private val repo: AimiHealthContext,
    private val persistenceLayer: PersistenceLayer,
    private val dataRepository: AimiPhysioSource,
    private val contextStore: AIMIPhysioContextStoreMTR,
    private val relevanceGate: CosineTrajectoryGate, // 🌀 Relevance Gate (Trajectory Filter)
    private val preferences: Preferences,
    private val aapsLogger: AAPSLogger
) {
    private val ioScope = CoroutineScope(SupervisorJob() + aapsIoDispatcher)
    private val hypoEventsRef = AtomicReference<List<TE>>(emptyList())
    private val hypoEventsRefreshInFlight = AtomicBoolean(false)
    private val activityRef = AtomicReference(RealTimeActivity(0, 0))
    private val activityRefreshInFlight = AtomicBoolean(false)
    @Volatile
    private var lastDecisionTrace: PhysioDecisionTraceMTR? = null
    
    companion object {
        private const val TAG = "InsulinDecisionAdapter"

        // The safety caps and the glucose and confidence thresholds are in [PhysioMultiplierRules].
        private const val RECENT_HYPO_WINDOW_MS = 2 * 60 * 60 * 1000L // 2 hours
        private const val HYPO_THRESHOLD_MG_DL = 70.0
    }
    
    /** See [AimiHealthContext.nightHeartRateAlert]. */
    fun nightHeartRateAlert(): Boolean = repo.nightHeartRateAlert()

    /**
     * Semantic physio context (sleep/HRV/state) for RBT pattern catalog and meta leaves.
     *
     * Every dosing read of the stored context goes through here, so the sleep and HRV switches are
     * applied here too: a context stored before a switch was turned off is valid for 20 hours and
     * must not keep acting on the reading the person turned off. See [PhysioDataSwitches].
     */
    fun getEffectiveContext(minConfidence: Double = 0.3): PhysioContextMTR =
        PhysioDataSwitches.read(preferences).applyTo(contextStore.getEffectiveContext(minConfidence) ?: PhysioContextMTR.NEUTRAL)

    fun getLastDecisionTrace(): PhysioDecisionTraceMTR? = lastDecisionTrace

    /**
     * Makes [trace] the last decision trace. The tick works on its own copy of the trace, which
     * starts as the trace of [inputForTick] and gets the loop decision of the tick. The caller of
     * the tick gives the copy back here after the tick, so that [getLastDecisionTrace] gives what
     * the tick decided, as when the tick wrote into this class itself.
     */
    fun storeDecisionTrace(trace: PhysioDecisionTraceMTR) {
        lastDecisionTrace = trace
    }

    /**
     * The physiology input of the next `determine_basal` call. Call it just before the tick, on the
     * thread of the tick.
     *
     * It refreshes the health snapshot one time and then copies what the tick needs: the snapshot,
     * the effective context, the steps and heart rate of the last background read, the awake
     * resting heart rate, the "recent hypo note" flag, the status text and the decision trace as
     * it is now. The tick itself refreshes nothing.
     *
     * A failure while the status text is made gives the error line the tick used to log.
     *
     * It does not throw (only a cancellation goes through). Any other failure gives
     * [AimiPhysioInput.failed]: the tick then ends in its safe hold, as it did when it read the
     * snapshot, the context or the activity itself and the read failed.
     */
    fun inputForTick(): AimiPhysioInput =
        try {
            goodInputForTick()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            aapsLogger.error(LTag.APS, "[$TAG] the physiology input of the tick could not be prepared", failed)
            AimiPhysioInput.failed("physiology input: ${failed::class.simpleName ?: "Exception"}: ${failed.message.orEmpty()}")
        }

    private fun goodInputForTick(): AimiPhysioInput {
        ensurePhysioSnapshotRefreshed()
        val snapshot = repo.getLastSnapshot()
        val activity = realTimeActivity()
        val detailLog = try {
            detailedLogString(snapshot)
        } catch (failed: Exception) {
            "❌ Physio Log Error: ${failed.message}"
        }
        // Not measured and failed both mean "stand down" for the reader.
        val awakeRestingBpm = try {
            repo.awakeRestingHeartRateBpm()
        } catch (_: Exception) {
            null
        }
        return AimiPhysioInput(
            snapshot = snapshot,
            context = getEffectiveContext(),
            stepsToday = activity.stepsToday,
            heartRateNow = activity.heartRate,
            awakeRestingHeartRateBpm = awakeRestingBpm,
            recentHypoNote = hasRecentHypoNote(aimiWallClockMs()),
            detailLog = detailLog,
            trace = lastDecisionTrace,
        )
    }

    /**
     * Gets insulin multipliers based on physiological context, for the caller of the tick.
     *
     * This is the shell side: it asks for a recent hypoglycemia, refreshes the health snapshot,
     * and then runs the arithmetic of [PhysioMultiplierRules.decide]. It stores the decision
     * trace of the call and writes its log lines. The AIMI tick does not call this: it runs the
     * same arithmetic on its own input.
     *
     * As before the split, a call that a safety check stops early starts no refresh: with a
     * glucose under the minimum nothing is read, and after a recent hypoglycemia the health
     * snapshot is not refreshed.
     *
     * @param currentBG Current blood glucose (mg/dL)
     * @param currentDelta Current BG delta (mg/dL/5min)
     * @param recentHypoTimestamp Explicit timestamp of last hypo
     * @return PhysioMultipliersMTR (NEUTRAL if any safety check fails)
     */
    fun getMultipliers(
        currentBG: Double,
        currentDelta: Double? = null,
        recentHypoTimestamp: Long? = null,
        iob: Double = 0.0,
        cob: Double = 0.0
    ): PhysioMultipliersMTR {
        val bgTooLow = PhysioMultiplierRules.bgTooLow(currentBG)
        val recentHypo = !bgTooLow && hasRecentHypoglycemia(recentHypoTimestamp)
        // The rules do not read the health data after one of these two checks failed.
        val healthDataNeeded = !bgTooLow && !recentHypo
        if (healthDataNeeded) ensurePhysioSnapshotRefreshed()
        val decision = PhysioMultiplierRules.decide(
            currentBG = currentBG,
            currentDelta = currentDelta,
            iob = iob,
            cob = cob,
            recentHypo = recentHypo,
            // Get current snapshot (still needed for Real-Time Activity Brake)
            snapshot = if (healthDataNeeded) repo.getLastSnapshot() else HealthContextSnapshot.EMPTY,
            // We accept lower confidence (0.3) because we default to 1.0 (Neutral) anyway
            // This ensures availability even during "building baseline" phase
            context = if (healthDataNeeded) getEffectiveContext(0.3) else PhysioContextMTR.NEUTRAL,
            gate = relevanceGate.settings(),
            nowMs = aimiWallClockMs(),
        )
        lastDecisionTrace = decision.trace
        for (line in decision.logLines) {
            if (line.warning) aapsLogger.warn(LTag.APS, line.text) else aapsLogger.info(LTag.APS, line.text)
        }
        return decision.multipliers
    }

    // ═══════════════════════════════════════════════════════════════════════
    // SAFETY VALIDATORS
    // ═══════════════════════════════════════════════════════════════════════
    
    /**
     * Checks for recent hypoglycemia
     * 
     * @param explicitTimestamp Explicitly provided hypo timestamp (optional)
     * @return true if hypo occurred in last 2 hours
     */
    private fun hasRecentHypoglycemia(explicitTimestamp: Long?): Boolean {
        val now = aimiWallClockMs()

        // Check explicit timestamp first
        if (explicitTimestamp != null && (now - explicitTimestamp) < RECENT_HYPO_WINDOW_MS) {
            return true
        }

        return hasRecentHypoNote(now)
    }

    /**
     * True when the last background read of the therapy notes found a note with the word "hypo".
     *
     * The call starts a new background read of the notes of the last two hours before [now] and
     * answers at once from the read before it. So the answer can be one read late.
     */
    private fun hasRecentHypoNote(now: Long): Boolean {
        // Check therapy events for hypo treatments
        try {
            refreshHypoEventsAsync(now)
            val events = hypoEventsRef.load()
            val hypoEvents = events.filter { event ->
                event.note?.contains("hypo", ignoreCase = true) == true ||
                event.note?.contains("hypoglycemia", ignoreCase = true) == true
            }
            
            if (hypoEvents.isNotEmpty()) {
                val latestHypo = hypoEvents.maxByOrNull { it.timestamp }
                val age = (now - (latestHypo?.timestamp ?: 0)) / (60 * 1000)
                aapsLogger.debug(LTag.APS, "[$TAG] Hypo event found ${age} min ago")
                return true
            }
        } catch (e: Exception) {
            aapsLogger.warn(LTag.APS, "[$TAG] Error checking hypo events", e)
        }
        
        return false
    }
    
    // ═══════════════════════════════════════════════════════════════════════
    // REAL-TIME ACTIVITY (Direct Pass-through)
    // ═══════════════════════════════════════════════════════════════════════
    
    private data class RealTimeActivity(
        val stepsToday: Int,
        val heartRate: Int
    )

    /**
     * The steps of today and the last heart rate, from the last background read. The call starts a
     * new background read and answers at once from the read before it, so the answer can be one
     * read late.
     */
    private fun realTimeActivity(): RealTimeActivity {
         refreshActivityAsync()
         return activityRef.load()
    }

    private fun refreshHypoEventsAsync(now: Long) {
        if (!hypoEventsRefreshInFlight.compareAndSet(false, true)) return
        ioScope.launch {
            try {
                hypoEventsRef.store(
                    persistenceLayer.getTherapyEventDataFromTime(
                        now - RECENT_HYPO_WINDOW_MS,
                        TE.Type.NOTE,
                        ascending = false
                    )
                )
            } catch (_: Exception) {
                hypoEventsRef.store(emptyList())
            } finally {
                hypoEventsRefreshInFlight.store(false)
            }
        }
    }

    private fun refreshActivityAsync() {
        if (!activityRefreshInFlight.compareAndSet(false, true)) return
        ioScope.launch {
            try {
                activityRef.store(
                    RealTimeActivity(
                        stepsToday = dataRepository.fetchStepsData(0),
                        heartRate = dataRepository.fetchLastHeartRate()
                    )
                )
            } catch (_: Exception) {
                activityRef.store(RealTimeActivity(0, 0))
            } finally {
                activityRefreshInFlight.store(false)
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // UTILITIES
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * [HealthContextRepository.fetchSnapshot] reads steps/HR via DB on a non-main thread
     * ([UnifiedActivityProviderMTR] skips reads on the UI thread). Uses [runBlocking] on the
     * UI thread only so a brief UI stall is possible; loop/APS should prefer a background thread.
     */
    private fun ensurePhysioSnapshotRefreshed() {
        try {
            if (aimiIsMainThread()) {
                runBlocking(aapsIoDispatcher) { repo.fetchSnapshot() }
            } else {
                repo.fetchSnapshot()
            }
        } catch (_: Exception) {
            // Physio must not fail the loop tick if merge/read throws.
        }
    }
    
    /**
     * Gets current adapter status for debugging
     */
    fun getStatus(): Map<String, String> {
        val snapshot = repo.getLastSnapshot()
        
        return mapOf(
            "source" to snapshot.source,
            "confidence" to "${(snapshot.confidence * 100).toInt()}%",
            "age" to "${(aimiWallClockMs() - snapshot.timestamp) / 1000}s",
            "isValid" to snapshot.isValid.toString()
        )
    }



    /**
     * The status text of [snapshot] for the log of the tick: a summary of the snapshot a person
     * can read. It reads the clock, for the age of the snapshot.
     */
    private fun detailedLogString(snapshot: HealthContextSnapshot): String {
        if (!snapshot.isValid || snapshot.timestamp == 0L) {
            return "🏥 Physio: NO DATA / WAITING | Check Health Connect permissions & Sync"
        }
        
        val ageMin = (aimiWallClockMs() - snapshot.timestamp) / 60000
        val sb = StringBuilder()
        
        // Header
        sb.append("🏥 Physio Status (${ageMin}m ago) | Conf: ${(snapshot.confidence * 100).toInt()}%")
        
        // Activity: 5m reacts faster to recent walking; 15m matches modulation window. ACTIVE if ≥200 steps/5m
        // (a burst = already on the move) or ≥375 steps/15m (sustained). The effort belief drives the protection.
        sb.append(
            "\n🏃 Activity: ${snapshot.stepsLast5m} steps/5m | ${snapshot.stepsLast15m} steps/15m " +
                "(State: ${snapshot.activityState}, ACTIVE if ≥200/5m or ≥375/15m)"
        )
        
        // Heart
        val hrvStr = if (snapshot.hrvRmssd > 0) "${snapshot.hrvRmssd.toInt()}ms" else "--"
        sb.append("\n❤️ Heart: HR ${snapshot.hrNow} | RHR ${snapshot.rhrResting} | HRV $hrvStr")
        sb.append("\n").append(NocturnalHeartRate.statusLine(repo.nocturnalHeartRate(), repo.nightHeartRateAlert()))
        
        // Sleep
        if (snapshot.sleepDebtMinutes > 0) {
             sb.append("\n😴 Sleep Debt: ${snapshot.sleepDebtMinutes} min")
        } else {
             sb.append("\n😴 Sleep: OK")
        }
        
        // BP
        if (snapshot.bpSys > 0) {
            sb.append("\n🩸 BP: ${snapshot.bpSys}/${snapshot.bpDia}")
        }
        
        return sb.toString()
    }
}
