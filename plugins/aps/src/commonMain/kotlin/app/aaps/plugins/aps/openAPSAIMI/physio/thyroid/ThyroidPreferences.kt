package app.aaps.plugins.aps.openAPSAIMI.physio.thyroid

import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.interfaces.Preferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Provides access to AIMI Hyperthyroidism (Basedow) preferences and emits updates via StateFlow.
 *
 * @param createdAtMs the time of the caller, kept as the stamp of the first inputs. This class reads no clock.
 */
class ThyroidPreferences(private val prefs: Preferences, createdAtMs: Long) {

    private val _inputsFlow = MutableStateFlow(getCurrentInputs(createdAtMs))
    val inputsFlow: StateFlow<ThyroidInputs> = _inputsFlow.asStateFlow()

    fun isEnabled(): Boolean = prefs.get(BooleanKey.OApsAIMIThyroidEnabled)
    
    fun getMode(): ThyroidEstimationMode = enumValue(prefs.get(StringKey.OApsAIMIThyroidMode), ThyroidEstimationMode.MANUAL)
    
    fun getManualStatus(): ThyroidStatus = enumValue(prefs.get(StringKey.OApsAIMIThyroidManualStatus), ThyroidStatus.EUTHYROID)
    
    fun getTreatmentPhase(): ThyroidTreatmentPhase = enumValue(prefs.get(StringKey.OApsAIMIThyroidTreatmentPhase), ThyroidTreatmentPhase.NONE)
    
    fun getGuardLevel(): NormalizingGuardLevel = enumValue(prefs.get(StringKey.OApsAIMIThyroidGuardLevel), NormalizingGuardLevel.HIGH)

    fun isDebugLoggingEnabled(): Boolean = prefs.get(BooleanKey.OApsAIMIThyroidLogVerbosity)

    /** Reads the preferences again. [nowMs] is the time of the caller, kept as the stamp of the new inputs. */
    fun update(nowMs: Long) {
        _inputsFlow.value = getCurrentInputs(nowMs)
    }

    private fun getCurrentInputs(nowMs: Long): ThyroidInputs {
        return ThyroidInputs(
            timestampMs = nowMs,
            isEnabled = isEnabled(),
            userMode = getMode(),
            manualStatus = getManualStatus(),
            treatmentPhase = getTreatmentPhase(),
            guardLevel = getGuardLevel()
        )
    }

    private inline fun <reified T : Enum<T>> enumValue(name: String, default: T): T {
        val raw = name.ifBlank { default.name }
        return enumValues<T>().firstOrNull { it.name == raw } ?: default
    }
}
