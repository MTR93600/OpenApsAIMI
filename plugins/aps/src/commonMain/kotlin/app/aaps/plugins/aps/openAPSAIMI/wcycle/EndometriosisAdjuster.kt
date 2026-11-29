package app.aaps.plugins.aps.openAPSAIMI.wcycle

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.keys.AimiLongKey

/**
 * AIMI Endometriosis Adjuster (Based on MTR "Basal-First / SMB-Sober" Strategy)
 *
 * Physiopathology Model:
 * 1. Hormonal Suppression (Continuous) -> Steady state inflammation -> Mild Basal Boost (+5%), SMB Neutral.
 * 2. Pain Flare (Acute) -> High Stress/Cortisol -> Ramp up Basal (up to limits), Dampen SMB (prevent stacking).
 *    A flare ends by itself after the flare duration setting (see [EndometriosisFlareClock]).
 * 3. Recovery (NSAID) -> Rapid drop in resistance -> Taper down.
 *
 * Safety:
 * - If BG < 120, disables all aggression.
 * - Caps multipliers to safe limits.
 */
class EndometriosisAdjuster(
    private val preferences: Preferences,
    private val logger: AAPSLogger
) {

    data class EndoFactors(
        val basalMult: Double = 1.0,
        val isfMult: Double = 1.0,
        val smbMult: Double = 1.0,
        val reason: String = ""
    )

    /**
     * The basal, ISF and SMB factors of endometriosis for one tick.
     *
     * @param nowMs the time of the tick. The start and the end of a pain flare are counted from it.
     * This function reads no clock.
     */
    fun calculateFactors(bg: Double, delta: Double, nowMs: Long): EndoFactors {
        if (!preferences.get(BooleanKey.AimiEndometriosisEnable)) {
            return EndoFactors()
        }

        // The switch itself stores and clears the start when it changes, also while endometriosis is
        // off (EndometriosisFlareSwitchWatcher). This only fills a missing start (a flare switched on
        // before this build, or by an import) and clears a left-over one. It runs before the safety
        // returns, so a flare keeps its start time while the BG is low. Only a change is written: this
        // runs on every loop tick.
        val flareOn = preferences.get(BooleanKey.AimiEndometriosisPainFlare)
        val storedStart = preferences.get(AimiLongKey.EndometriosisFlareStartedAt)
        val flareStart = EndometriosisFlareClock.startToStore(flareOn, storedStart, nowMs)
        if (flareStart != storedStart) preferences.put(AimiLongKey.EndometriosisFlareStartedAt, flareStart)
        val flare = EndometriosisFlareClock.status(flareOn, flareStart, preferences.get(IntKey.AimiEndometriosisFlareDuration), nowMs)

        // 1. GLOBAL SAFETY (Hypo protection)
        // If we are touching hypo territory, kill all boosts immediately regardless of inflammation.
        if (bg < 85.0) {
            return EndoFactors(reason = "Endo: Safety Low (BG<85)")
        }

        var basalMult = 1.0
        var smbMult = 1.0
        var isfMult = 1.0
        val reasons = ArrayList<String>()

        // 2. STATIC CONTEXT (Suppression - Chronic)
        // Active as long as safely above hypo (BG > 85) to maintain steady states
        // HARMONIZATION: We now infer suppression from WCycle settings to avoid duplicates.
        val wCyclePrefs = WCyclePreferences(preferences)
        val contraceptive = wCyclePrefs.contraceptive()
        val isSuppressed = when(contraceptive) {
            ContraceptiveType.COC_PILL, 
            ContraceptiveType.POP_PILL, 
            ContraceptiveType.HORMONAL_IUD, 
            ContraceptiveType.IMPLANT, 
            ContraceptiveType.INJECTION, 
            ContraceptiveType.RING, 
            ContraceptiveType.PATCH -> true
            else -> false
        }

        if (isSuppressed) {
            basalMult = 1.05 // +5% basal (Steady state inflammation compensation)
            isfMult = 0.95   // Slightly stronger ISF
            smbMult = 0.95   // Slightly cautious SMB
            reasons.add("Suppression(${contraceptive.name})")
        }

        // 3. DYNAMIC CONTEXT (Pain Flare - Acute)
        // Only active if clearly safe (BG > 110) to avoid crashing a recovery, and only until the
        // flare duration has passed.
        if (flare == EndometriosisFlareClock.Status.Ended) {
            reasons.add("PainFlare(Ended)")
        } else if (flare is EndometriosisFlareClock.Status.Active) {
            if (bg > 110.0) {
                val maxBasalMult = preferences.get(DoubleKey.AimiEndometriosisBasalMult)
                val dampening = preferences.get(DoubleKey.AimiEndometriosisSmbDampen)

                // Apply aggressive factors
                // If suppression was already on, we take the MAX of basal boosts (don't stack excessively)
                basalMult = listOf(basalMult, maxBasalMult.coerceIn(1.0, 1.5)).maxOrNull() ?: 1.0
                
                // SMB is dampened (Safety priority) - Apply the lowest multiplier
                smbMult = listOf(smbMult, dampening.coerceIn(0.0, 1.0)).minOrNull() ?: 1.0
                
                // ISF follows Basal resistance (Stronger = Lower value)
                // We combine the resistance factor
                isfMult = (1.0 / basalMult).coerceIn(0.7, 1.0)
                
                reasons.add("PainFlare")
            } else {
                reasons.add("PainFlare(Paused:BG<110)")
            }
        }

        // 4. Final Safety Clamps (Rapid Drop)
        // If dropping fast, kill SMBs even if flare active
        if (delta < -5.0) {
            smbMult = 0.0
            reasons.add("RapidDrop")
        }

        if (reasons.isEmpty()) {
            return EndoFactors()
        }

        return EndoFactors(
            basalMult = basalMult,
            isfMult = isfMult,
            smbMult = smbMult,
            reason = "Endo:${reasons.joinToString(",")}"
        )
    }
}
