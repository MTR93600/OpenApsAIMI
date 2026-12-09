package app.aaps.plugins.aps.openAPSAIMI.keys

import app.aaps.core.keys.interfaces.LongNonPreferenceKey

enum class AimiLongKey(
    override val key: String,
    override val defaultValue: Long,
    override val exportable: Boolean = true
) : LongNonPreferenceKey {

    LastPrebolusTime("oa_aimi_last_prebolus_time_ms", 0L),
    LastLegacyPrebolusTime("oa_aimi_last_legacy_prebolus_time_ms", 0L),

    /** When the last second prebolus of a meal mode (`LUNCH_P2`, ...) was asked for. 0 = never. Only the loop writes it. */
    LastLegacySecondPrebolusTime("oa_aimi_last_legacy_second_prebolus_time_ms", 0L),
    PendingLegacyPrebolusUnitMilli("oa_aimi_pending_legacy_prebolus_unit_milli", 0L),
    PendingLegacyPrebolusExpiry("oa_aimi_pending_legacy_prebolus_expiry_ms", 0L),
    EndometriosisFlareStartedAt("oa_aimi_endo_flare_started_at_ms", 0L)
}
