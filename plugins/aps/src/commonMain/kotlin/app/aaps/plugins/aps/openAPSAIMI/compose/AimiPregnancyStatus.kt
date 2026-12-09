package app.aaps.plugins.aps.openAPSAIMI.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import app.aaps.core.interfaces.InterfacesStrings
import app.aaps.core.interfaces.dashboard.AimiGlassDashboardData
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.compose.AapsFilledCard
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.core.ui.compose.stringResource
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.advisor.gestation.GestationalAutopilot
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2
import app.aaps.plugins.aps.openAPSAIMI.effects.gestationCapLimitFactor
import app.aaps.plugins.aps.openAPSAIMI.keys.AimiStringKey
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import kotlin.time.Clock

/** What the pregnancy mode does now, as the loop works it out. Shown on the Essentials page. */
internal data class AimiPregnancyStatus(
    val kind: Kind,
    /** The due date as typed, for the message about a wrong date. */
    val dueDateText: String = "",
    val week: Int = 0,
    val daysUntilDue: Int = 0,
    /** The gestation factor: basal ×, ISF and carb ratio ÷. */
    val factor: Double = 1.0,
    /** The limits the loop uses with the factor, U. */
    val maxSmbU: Double = 0.0,
    val maxSmbHighBgU: Double = 0.0,
    val maxIobU: Double = 0.0,
    /** Total daily insulin before the pregnancy, U/day. 0 = not set. */
    val tddBeforePregnancy: Double = 0.0,
) {
    enum class Kind {
        /** No due date: not applied. */
        NO_DATE,

        /** The date is not YYYY-MM-DD: not applied. */
        BAD_DATE,

        /** The date is more than 280 days away: not applied. */
        TOO_FAR,

        /** More than 14 days past the due date: stopped by itself. */
        STOPPED,

        /** Applied. */
        ACTIVE,

        /** Applied, past the due date. */
        PAST_DUE,
    }

    val applied: Boolean get() = kind == Kind.ACTIVE || kind == Kind.PAST_DUE
}

/**
 * The pregnancy status for [today], with the same rules as the loop (`applyGestationalAutopilot` and
 * the tick clock): same date reading, same curve, same stop after term, same factor on the limits.
 * Pure, so a test can hold it.
 */
internal fun aimiPregnancyStatus(
    dueDateText: String,
    tddBeforePregnancy: Double,
    maxSmbPref: Double,
    maxSmbHighBgPref: Double,
    maxIobPref: Double,
    today: LocalDate,
): AimiPregnancyStatus {
    val text = dueDateText.trim()
    if (text.isEmpty()) return AimiPregnancyStatus(AimiPregnancyStatus.Kind.NO_DATE)
    val dueDate = runCatching { LocalDate.parse(text) }.getOrNull()
        ?: return AimiPregnancyStatus(AimiPregnancyStatus.Kind.BAD_DATE, dueDateText = text)
    val state = GestationalAutopilot().calculateState(dueDate, today)
    val kind = when (state.status) {
        GestationalAutopilot.Status.ACTIVE -> AimiPregnancyStatus.Kind.ACTIVE
        GestationalAutopilot.Status.ACTIVE_PAST_DUE_DATE -> AimiPregnancyStatus.Kind.PAST_DUE
        GestationalAutopilot.Status.STOPPED_POST_TERM -> AimiPregnancyStatus.Kind.STOPPED
        GestationalAutopilot.Status.DATE_TOO_FAR -> AimiPregnancyStatus.Kind.TOO_FAR
    }
    val cap = if (state.applied) gestationCapLimitFactor(state.resistanceFactor) else 1.0
    return AimiPregnancyStatus(
        kind = kind,
        dueDateText = text,
        week = state.gestationalWeek.toInt(),
        daysUntilDue = state.daysUntilDue,
        factor = state.resistanceFactor,
        maxSmbU = maxSmbPref * cap,
        maxSmbHighBgU = maxSmbHighBgPref * cap,
        maxIobU = maxIobPref * cap,
        tddBeforePregnancy = tddBeforePregnancy,
    )
}

/**
 * What the home screen shows about the pregnancy mode. Null when the switch is off, or when AIMI is
 * not the active algorithm: the loop then applies nothing. When the switch is on but the mode is not
 * applied (no date, wrong date, stopped after term), it is still sent, with `applied` false, so the
 * screen can say it.
 */
internal fun AimiPregnancyStatus.toDashboard(modeOn: Boolean, aimiActive: Boolean): AimiGlassDashboardData.Pregnancy? =
    if (!modeOn || !aimiActive) null
    else AimiGlassDashboardData.Pregnancy(
        applied = applied,
        week = if (applied) week else 0,
        factor = if (applied) factor else 1.0,
    )

/** [toDashboard] with the same settings the Essentials card reads, for [today]. */
internal fun aimiPregnancyDashboard(preferences: Preferences, aimiActive: Boolean, today: LocalDate): AimiGlassDashboardData.Pregnancy? {
    val modeOn = preferences.get(BooleanKey.OApsAIMIpregnancy)
    if (!modeOn || !aimiActive) return null
    return aimiPregnancyStatus(
        dueDateText = preferences.get(AimiStringKey.PregnancyDueDateString),
        tddBeforePregnancy = preferences.get(DoubleKey.OApsAIMIPregnancyPreTdd),
        maxSmbPref = preferences.get(DoubleKey.OApsAIMIMaxSMB),
        maxSmbHighBgPref = preferences.get(DoubleKey.OApsAIMIHighBGMaxSMB),
        maxIobPref = preferences.get(DoubleKey.ApsSmbMaxIob),
        today = today,
    ).toDashboard(modeOn = true, aimiActive = true)
}

/**
 * The pregnancy card of the Essentials page: the week, the factor, the target and the limits the
 * loop applies now, or why the mode is not applied. Read only. It takes the place of the
 * "Pregnancy" line of the old AIMI Control Center.
 */
@Composable
internal fun AimiPregnancyStatusCard(preferences: Preferences) {
    val dueDate by remember { preferences.observe(AimiStringKey.PregnancyDueDateString) }.collectAsState()
    val preTdd by remember { preferences.observe(DoubleKey.OApsAIMIPregnancyPreTdd) }.collectAsState()
    val maxSmb by remember { preferences.observe(DoubleKey.OApsAIMIMaxSMB) }.collectAsState()
    val maxSmbHb by remember { preferences.observe(DoubleKey.OApsAIMIHighBGMaxSMB) }.collectAsState()
    val maxIob by remember { preferences.observe(DoubleKey.ApsSmbMaxIob) }.collectAsState()
    val today = remember { Clock.System.todayIn(TimeZone.currentSystemDefault()) }
    val status = aimiPregnancyStatus(dueDate, preTdd, maxSmb, maxSmbHb, maxIob, today)
    val profileUtil = LocalProfileUtil.current
    val textColor = AapsTheme.glass?.text1 ?: MaterialTheme.colorScheme.onSurfaceVariant

    AapsFilledCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(AapsSpacing.medium),
        classicColors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(
            modifier = Modifier.padding(AapsSpacing.large),
            verticalArrangement = Arrangement.spacedBy(AapsSpacing.small),
        ) {
            Text(
                text = stringResource(ApsStrings.aimi_pregnancy_card_title),
                style = MaterialTheme.typography.titleMedium,
                color = textColor,
            )
            val lines = buildList {
                when (status.kind) {
                    AimiPregnancyStatus.Kind.NO_DATE -> add(stringResource(ApsStrings.aimi_pregnancy_card_no_date))
                    AimiPregnancyStatus.Kind.BAD_DATE -> add(stringResource(ApsStrings.aimi_pregnancy_card_bad_date, status.dueDateText))
                    AimiPregnancyStatus.Kind.TOO_FAR -> add(stringResource(ApsStrings.aimi_pregnancy_card_too_far))
                    AimiPregnancyStatus.Kind.STOPPED -> add(stringResource(ApsStrings.aimi_pregnancy_card_stopped))
                    AimiPregnancyStatus.Kind.ACTIVE -> add(stringResource(ApsStrings.aimi_pregnancy_card_week, status.week, status.daysUntilDue))
                    AimiPregnancyStatus.Kind.PAST_DUE -> add(stringResource(ApsStrings.aimi_pregnancy_card_past_due, -status.daysUntilDue))
                }
                if (status.applied) {
                    add(stringResource(ApsStrings.aimi_pregnancy_card_factor, aimiFmt2(status.factor)))
                    add(
                        stringResource(
                            ApsStrings.aimi_pregnancy_card_target,
                            profileUtil.fromMgdlToStringWithUnits(GestationalAutopilot.TARGET_CEILING_MGDL),
                        )
                    )
                    add(
                        stringResource(
                            ApsStrings.aimi_pregnancy_card_limits,
                            stringResource(InterfacesStrings.format_insulin_units, status.maxSmbU),
                            stringResource(InterfacesStrings.format_insulin_units, status.maxSmbHighBgU),
                            stringResource(InterfacesStrings.format_insulin_units, status.maxIobU),
                        )
                    )
                    add(stringResource(ApsStrings.aimi_pregnancy_card_max_basal))
                    add(
                        if (status.tddBeforePregnancy > 0.0) {
                            stringResource(ApsStrings.aimi_pregnancy_card_pre_tdd, status.tddBeforePregnancy)
                        } else stringResource(ApsStrings.aimi_pregnancy_card_no_pre_tdd)
                    )
                }
                add(stringResource(ApsStrings.aimi_pregnancy_card_care_team))
            }
            lines.forEach { line ->
                Text(text = line, style = MaterialTheme.typography.bodyMedium, color = textColor)
            }
        }
    }
}
