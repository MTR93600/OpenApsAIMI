package app.aaps.plugins.aps.openAPSAIMI.tpo

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.core.interfaces.concurrent.withLock

import app.aaps.plugins.aps.openAPSAIMI.aimiWallClockMs
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiTpo
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.advisor.AiCoachingService
import app.aaps.plugins.aps.openAPSAIMI.advisor.data.AdvisorHistoryRepository
import app.aaps.plugins.aps.openAPSAIMI.compose.AimiAutonomyMode
import app.aaps.plugins.aps.openAPSAIMI.compose.authorityRank
import app.aaps.plugins.aps.openAPSAIMI.compose.autonomyModeFromAutodrive
import app.aaps.plugins.aps.openAPSAIMI.patient.PatientStateSnapshot
import app.aaps.plugins.aps.openAPSAIMI.safety.CorrectionAggressionGate
import app.aaps.plugins.aps.openAPSAIMI.safety.PostHypoThreshold
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiKeyValueCache
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.AppScope
import kotlin.concurrent.Volatile

@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
class TpoOrchestrator @Inject constructor(
    private val preferences: Preferences,
    private val storage: AimiStorage,
    private val aiCoachingService: AiCoachingService,
    private val aapsLogger: AAPSLogger,
    private val tpoNotifications: TpoNotifications,
    private val keyValueCache: AimiKeyValueCache,
    private val rh: TextResolver,
) : AimiTpo {
    private val persistence = TpoPersistence(storage)
    private val sessionManager = TpoSessionManager(persistence)
    private val llmValidator = TpoLlmValidator(preferences, aiCoachingService, aapsLogger)
    private val scope = CoroutineScope(SupervisorJob() + aapsIoDispatcher)
    private val historyRepo by lazy { AdvisorHistoryRepository(keyValueCache) }

    /**
     * True from a change of the preferences by TPO until the tick asks with [consumePrefsChangedThisTick].
     *
     * A manual Boost started from a screen sets it between two ticks. So the tick capture notes it
     * before each tick, and the replay of a capture sets it again. Nothing else reads or writes it
     * from outside this class.
     */
    @Volatile
    internal var prefsChangedThisTick: Boolean = false

    @Volatile
    private var llmValidationInFlight: Boolean = false

    /**
     * One writer of the session at a time: the loop tick, and the manual Boost started from a screen on
     * another thread.
     */
    private val sessionLock = AapsLock()

    /** What the last tick saw, for the manual Boost guards. Kept even when automatic TPO is off. */
    @Volatile
    internal var lastBoostTick: TpoBoostTick? = null
        private set

    /** How long the current proposal has lasted. A session starts only once it is confirmed. */
    @Volatile
    private var signalStreak = TpoSignalStreak()

    override fun consumePrefsChangedThisTick(): Boolean {
        val changed = prefsChangedThisTick
        prefsChangedThisTick = false
        return changed
    }

    fun currentSession(): TpoSessionDocument? = sessionManager.currentSession()

    /**
     * Start the manual Boost. The caller (`TpoBoostController`) has checked the guards.
     *
     * A protective session that is running ends first and gives its values back, so [buildPlan] reads the
     * user's own values. A Boost that is already running is never started twice.
     *
     * @return the session, or null when a Boost already runs or there is nothing to change
     */
    internal fun startManualBoost(nowMs: Long, buildPlan: () -> TpoApplyPlan): TpoSessionDocument? = sessionLock.withLock {
        val active = sessionManager.currentSession()
        if (active != null && (active.status == TpoSessionStatus.ACTIVE || active.status == TpoSessionStatus.PENDING_LLM)) {
            if (active.packId == TpoPackId.MANUAL_BOOST) return null
            sessionManager.supersedeActiveSession(preferences, historyRepo, nowMs)
            prefsChangedThisTick = true
            notifySessionEnded(TpoEndReason.SUPERSEDED)
            aapsLogger.info(LTag.APS, "TPO ${active.packId.name} replaced by a manual boost")
        }
        val plan = buildPlan()
        if (plan.changes.isEmpty()) return null
        val session = sessionManager.startSession(plan, preferences, nowMs, llmResult = null, historyRepo = historyRepo, ttlMs = TpoBoostPlan.TTL_MS)
        prefsChangedThisTick = true
        notifySessionStarted(session, nowMs)
        aapsLogger.info(LTag.APS, "TPO manual boost started, ${plan.changes.size} keys")
        session
    }

    /** True while a manual Boost runs, so the dosing keeps the target at 80 mg/dL at most. */
    override fun manualBoostActive(nowMs: Long): Boolean {
        val session = sessionManager.currentSession() ?: return false
        return session.packId == TpoPackId.MANUAL_BOOST && session.status == TpoSessionStatus.ACTIVE && session.expiresAtMs > nowMs
    }

    fun revertNow(): Boolean = sessionLock.withLock {
        val changed = sessionManager.revertNow(preferences, historyRepo, aimiWallClockMs())
        if (changed) {
            prefsChangedThisTick = true
            notifySessionEnded(TpoEndReason.MANUAL_REVERT)
        }
        return changed
    }

    override fun onTickStart(nowMs: Long): Boolean = sessionLock.withLock {
        // Always expire/revert active sessions even when TPO master switch is off.
        val changed = sessionManager.expireIfNeeded(nowMs, preferences, historyRepo)
        if (changed) {
            prefsChangedThisTick = true
            notifySessionEnded(TpoEndReason.EXPIRED)
        }
        return changed
    }

    override fun onPatientStateReady(
        patientState: PatientStateSnapshot,
        patientModeName: String,
        patientModeConfidence: Double,
        correctionAggressionDecision: CorrectionAggressionGate.Decision?,
        bgMgdl: Double,
        deltaMgdl5m: Double,
        cobGrams: Double,
        minBgLookback75m: Double,
        declaredMealEpisode: Boolean,
        nowMs: Long,
        pregnancyApplied: Boolean,
    ): Boolean = sessionLock.withLock {
        lastBoostTick = TpoBoostTick(
            nowMs = nowMs,
            bgMgdl = bgMgdl,
            deltaMgdl5m = deltaMgdl5m,
            minBgLookback75m = minBgLookback75m,
            reboundGuardActive = correctionAggressionDecision?.tier == CorrectionAggressionGate.Tier.REBOUND_GUARD,
        )
        // A real low ends a running Boost, whatever the automatic TPO switch says. Nothing else does.
        if (manualBoostActive(nowMs) && TpoBoostEligibility.shouldEndForLow(bgMgdl)) {
            if (sessionManager.revertNow(preferences, historyRepo, nowMs)) {
                prefsChangedThisTick = true
                notifySessionEnded(TpoEndReason.LOW_GLUCOSE)
                aapsLogger.info(LTag.APS, "TPO manual boost ended: glucose $bgMgdl mg/dL")
                return true
            }
        }
        if (!isTpoEnabled()) return false
        if (!autonomyAllowsSession(preferences)) return false

        val input = TpoTickInput(
            nowMs = nowMs,
            bgMgdl = bgMgdl,
            deltaMgdl5m = deltaMgdl5m,
            cobGrams = cobGrams,
            minBgLookback75m = minBgLookback75m,
            mealProb = patientState.mealProb,
            sleepDebtScore = patientState.sleepDebtScore,
            thermalRecoveryBurden = patientState.thermalRecoveryBurden,
            postHypoReboundProb = patientState.postHypoReboundProb,
            patientModeName = patientModeName,
            patientModeConfidence = patientModeConfidence,
            causalDominantName = patientState.causalPosterior.dominant.name,
            causalDominantConfidence = patientState.causalPosterior.dominantConfidence,
            eventMemory = patientState.eventMemory,
            reboundGuardActive = correctionAggressionDecision?.tier == CorrectionAggressionGate.Tier.REBOUND_GUARD,
            dawnEndogenousDrive = patientState.endogenousGlucoseDrive,
            declaredMealEpisode = declaredMealEpisode,
            hypoBelowMgdl = PostHypoThreshold.mgdl(TpoTickInput.DEFAULT_HYPO_BELOW_MGDL, pregnancyApplied),
        )

        val ledger = TpoEpisodeLedger.update(persistence.loadLedger(), input)
        persistence.saveLedger(ledger)

        val active = sessionManager.currentSession()
        val evaluation = TpoTriggerEngine.evaluate(
            input = input,
            ledger = ledger,
            activePackId = active?.takeIf {
                it.status == TpoSessionStatus.ACTIVE || it.status == TpoSessionStatus.PENDING_LLM
            }?.packId,
            lastRevertAtMsByPack = persistence.loadLastRevertAtMsByPack(),
        )
        signalStreak = signalStreak.observe(evaluation.proposal?.packId, nowMs)
        val proposal = evaluation.proposal ?: run {
            if (evaluation.blockedReason != null && evaluation.blockedReason != "no_trigger") {
                aapsLogger.debug(LTag.APS, "TPO blocked: ${evaluation.blockedReason}")
            }
            return false
        }
        if (!signalStreak.isConfirmed(nowMs)) {
            aapsLogger.debug(LTag.APS, "TPO waiting: ${proposal.packId.name} seen for ${(nowMs - signalStreak.firstSeenMs) / 60_000L} min")
            return false
        }

        if (active?.status == TpoSessionStatus.ACTIVE || active?.status == TpoSessionStatus.PENDING_LLM) {
            if (proposal.packId.priority <= active.packId.priority) {
                return false
            }
            sessionManager.supersedeActiveSession(preferences, historyRepo, nowMs)
            notifySessionEnded(TpoEndReason.SUPERSEDED)
        }

        val plan = TpoDeltaBuilder.buildPlan(
            proposal = proposal,
            preferences = preferences,
            hypoLoad = patientState.eventMemory.recentHypoLoad,
            t3cBrittle = preferences.get(BooleanKey.OApsAIMIT3cBrittleMode),
        )
        if (plan.changes.isEmpty()) {
            aapsLogger.debug(LTag.APS, "TPO plan empty for ${proposal.packId.name}")
            return false
        }

        val llmConfirmEnabled = preferences.get(BooleanKey.OApsAIMITpoLlmConfirmEnabled)
        if (!llmConfirmEnabled) {
            val session = sessionManager.startSession(plan, preferences, nowMs, llmResult = null, historyRepo)
            prefsChangedThisTick = true
            notifySessionStarted(session, nowMs)
            aapsLogger.info(LTag.APS, "TPO applied ${proposal.packId.name} algo-only")
            return true
        }

        if (llmValidationInFlight) return false
        sessionManager.savePendingSession(plan, nowMs)
        llmValidationInFlight = true
        scope.launch {
            try {
                val result = llmValidator.validate(proposal, plan, input, ledger)
                val pending = sessionManager.currentSession()
                if (pending?.status != TpoSessionStatus.PENDING_LLM) return@launch
                if (llmValidator.shouldApply(result, llmConfirmEnabled = true)) {
                    if (sessionManager.activatePendingSession(pending, preferences, result, historyRepo)) {
                        prefsChangedThisTick = true
                        // The answer of the LLM comes some time after the tick, on another thread.
                        sessionManager.currentSession()?.let { notifySessionStarted(it, aimiWallClockMs()) }
                    }
                    aapsLogger.info(LTag.APS, "TPO applied ${proposal.packId.name} LLM=${result.verdict}")
                } else {
                    sessionManager.cancelPendingSession(
                        reason = "LLM ${result.verdict}: ${result.rationale}",
                        historyRepo = historyRepo,
                    )
                    aapsLogger.info(LTag.APS, "TPO veto ${proposal.packId.name}: ${result.rationale}")
                }
            } finally {
                llmValidationInFlight = false
            }
        }
        return false
    }

    /**
     * Tells the user a session has started, when there is anything to tell.
     *
     * The two gates used to sit in the Android notification class, which meant an iOS
     * implementation would have had to repeat them and could have got them wrong. They are rules,
     * not platform work, so they belong here:
     *
     * - the user can turn these notifications off with `OApsAIMITpoNotifyOnApply`;
     * - a session that is not yet active (still waiting for the LLM) has nothing to announce. The
     *   caller inside the LLM branch re-reads the session after activating it, so it arrives here
     *   as ACTIVE.
     *
     * @param nowMs the time the notification counts the minutes left from: the time of the caller
     * (the tick, or the screen that started a Boost), so that the tick reads no clock here.
     */
    private fun notifySessionStarted(session: TpoSessionDocument, nowMs: Long) {
        if (!preferences.get(BooleanKey.OApsAIMITpoNotifyOnApply)) return
        if (session.status != TpoSessionStatus.ACTIVE) return
        val notification = TpoNotificationText.sessionStarted(rh, session, nowMs) ?: return
        tpoNotifications.show(notification)
    }

    /**
     * Tells the user the session is over, and clears the "protection active" notification first so
     * the tray does not keep claiming a session that has ended.
     *
     * Behind the same preference as the start notification, so turning them off turns off both.
     */
    private fun notifySessionEnded(reason: TpoEndReason) {
        if (!preferences.get(BooleanKey.OApsAIMITpoNotifyOnApply)) return
        tpoNotifications.cancel(TpoNotificationKind.SESSION_STARTED)
        tpoNotifications.show(TpoNotificationText.sessionEnded(rh, reason))
    }

    private fun isTpoEnabled(): Boolean = preferences.get(BooleanKey.OApsAIMITpoEnabled)

    companion object {

        /**
         * TPO may start a session only when Autodrive has at least the "assisted" authority: the
         * hyper trajectory release, the authoritative switch or the recursive belief authority, each
         * with Autodrive on. It reads the real switches (step S2: the Control Center draft that it
         * read before is gone; the mapping is the same).
         */
        internal fun autonomyAllowsSession(preferences: Preferences): Boolean =
            autonomyModeFromAutodrive(preferences).authorityRank() >= AimiAutonomyMode.AssistedApplication.authorityRank()
    }
}
