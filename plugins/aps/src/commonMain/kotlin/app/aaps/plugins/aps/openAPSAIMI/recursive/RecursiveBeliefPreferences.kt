package app.aaps.plugins.aps.openAPSAIMI.recursive

import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.interfaces.Preferences

/**
 * The RBT switches. The tree itself is always built, with its SHADOW_* leaves: the old shadow switch
 * was on by default and was removed on 2026-12-06, keeping that default, because those leaves take
 * part in the belief that [authorityEnabled] acts on.
 */
data class RecursiveBeliefPreferences(
    val authorityEnabled: Boolean,
    val waveletEnabled: Boolean,
    val mealHyperBypassEnabled: Boolean,
    val treeMealRiseFrontLoadEnabled: Boolean,
) {
    companion object {
        fun from(preferences: Preferences): RecursiveBeliefPreferences =
            RecursiveBeliefPreferences(
                authorityEnabled = preferences.get(BooleanKey.OApsAIMIRecursiveBeliefAuthority),
                waveletEnabled = preferences.get(BooleanKey.OApsAIMIRecursiveBeliefWavelet),
                mealHyperBypassEnabled = preferences.get(BooleanKey.OApsAIMIMealHyperBypassEnabled),
                treeMealRiseFrontLoadEnabled = preferences.get(BooleanKey.OApsAIMITreeMealRiseFrontLoad),
            )
    }
}
