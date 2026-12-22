package app.aaps.plugins.aps.openAPSAIMI.release

import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.interfaces.Preferences

/**
 * Resolved HTR preferences for one tick.
 *
 * The two deviation overrides this class used to carry were removed on 2026-12-22, together with
 * `establishedDevOrAuto` and `deepDevOrAuto`, which nothing called. The tier thresholds now always
 * come from [HyperSeverityClassifier.establishedDevMgdl] and
 * [HyperSeverityClassifier.deepDevMgdl], scaled on the person's own TDD and high-BG band.
 */
data class HyperTrajectoryReleasePreferences(
    val masterEnabled: Boolean,
    val aggressive: Boolean,
) {

    companion object {

        fun from(preferences: Preferences): HyperTrajectoryReleasePreferences =
            HyperTrajectoryReleasePreferences(
                masterEnabled = preferences.get(BooleanKey.OApsAIMIautoDriveActive) &&
                    preferences.get(BooleanKey.OApsAIMIHyperTrajectoryRelease),
                aggressive = preferences.get(BooleanKey.OApsAIMIHyperTrajectoryReleaseAggressive),
            )
    }
}
