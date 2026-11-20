// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.AapsCard
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.core.ui.compose.stringResource
import app.aaps.plugins.aimilearning.enrich.SampleContext
import app.aaps.plugins.aimilearning.progress.CoverageLevel
import app.aaps.plugins.aimilearning.progress.LearningStage
import app.aaps.plugins.aimilearning.progress.ProgressCounter
import app.aaps.plugins.ml.MlStrings

@Composable
internal fun MlStatusScreen(
    viewModel: MlStatusViewModel,
    setToolbarConfig: (ToolbarConfig) -> Unit,
    onNavigateBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val title = stringResource(MlStrings.ml_plugin_name)
    val backDesc = stringResource(CoreUiStrings.back)

    LaunchedEffect(Unit) {
        setToolbarConfig(
            ToolbarConfig(
                title = title,
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = backDesc)
                    }
                },
                actions = {}
            )
        )
    }

    MlStatusScreenContent(
        state = state,
        formatDateTime = viewModel.dateUtil::dateAndTimeString,
        formatDate = viewModel.dateUtil::dateString
    )
}

@Composable
internal fun MlStatusScreenContent(
    state: MlStatusUiState,
    formatDateTime: (Long) -> String,
    formatDate: (Long) -> String
) {
    if (state.loading) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(AapsSpacing.medium),
        verticalArrangement = Arrangement.spacedBy(AapsSpacing.medium)
    ) {
        TextCard(
            texts = listOf(if (state.pluginEnabled) MlStrings.ml_status_plugin_on else MlStrings.ml_status_plugin_off)
        )
        if (state.loadFailed) {
            TextCard(texts = listOf(MlStrings.ml_status_load_failed), isError = true)
        }
        // SMB, IOB and shadow are explained before the host cards use them (spec 6, 5 bis.3).
        TitledCard(
            title = MlStrings.ml_words_title,
            texts = listOf(MlStrings.ml_word_smb, MlStrings.ml_word_iob, MlStrings.ml_word_shadow)
        )
        state.hosts.forEach { host ->
            HostCard(host = host, formatDateTime = formatDateTime, formatDate = formatDate)
        }
        TitledCard(
            title = MlStrings.ml_restart_title,
            texts = listOf(MlStrings.ml_restart_text, MlStrings.ml_restart_not_yet)
        )
        TitledCard(
            title = MlStrings.ml_help_title,
            texts = listOf(MlStrings.ml_help_text)
        )
        TitledCard(
            title = MlStrings.ml_about_title,
            texts = listOf(
                MlStrings.ml_about_does,
                MlStrings.ml_about_never,
                MlStrings.ml_about_consent,
                MlStrings.ml_about_stop,
                MlStrings.ml_about_disclaimer
            )
        )
    }
}

@Composable
private fun HostCard(
    host: MlHostCard,
    formatDateTime: (Long) -> String,
    formatDate: (Long) -> String
) {
    val progress = host.progress
    AapsCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(AapsSpacing.extraLarge),
            verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)
        ) {
            Text(
                text = stringResource(host.hostId.hostName()),
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = stringResource(progress.stage.label()),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            if (host.samples == 0) BodyText(stringResource(MlStrings.ml_no_samples))
            else HostDetails(host = host, formatDateTime = formatDateTime, formatDate = formatDate)
        }
    }
}

@Composable
private fun HostDetails(
    host: MlHostCard,
    formatDateTime: (Long) -> String,
    formatDate: (Long) -> String
) {
    val progress = host.progress
    Column(verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
        BodyText(stringResource(if (progress.collectionTargetsMet) MlStrings.ml_targets_met else MlStrings.ml_stage_collecting_text))

        CounterRow(MlStrings.ml_counter_days, progress.collectionDays)
        CounterRow(MlStrings.ml_counter_usable, progress.usableSamples)
        CounterRow(MlStrings.ml_counter_dosed, progress.dosedSamples)
        CounterRow(MlStrings.ml_counter_dosed_outside_meal, progress.dosedOutsideMealSamples)
        SmallText(stringResource(MlStrings.ml_counters_explain))

        if (!progress.collectionTargetsMet) {
            val estimate = progress.nextStageEstimateMs
            BodyText(
                if (estimate != null) stringResource(MlStrings.ml_estimate, formatDate(estimate))
                else stringResource(MlStrings.ml_estimate_none)
            )
        }

        SmallText(stringResource(MlStrings.ml_total_samples, host.samples))
        val first = host.firstSampleMs
        val last = host.lastSampleMs
        if (first != null && last != null) {
            SmallText(stringResource(MlStrings.ml_first_last_sample, formatDateTime(first), formatDateTime(last)))
        }

        Text(
            text = stringResource(MlStrings.ml_coverage_title),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = AapsSpacing.medium)
        )
        host.coverage.forEach { row ->
            BodyText(
                stringResource(
                    MlStrings.ml_coverage_row,
                    stringResource(row.context.label()),
                    stringResource(row.level.label()),
                    row.usableSamples
                )
            )
        }
        SmallText(stringResource(MlStrings.ml_coverage_explain))
    }
}

@Composable
private fun CounterRow(text: TextRef, counter: ProgressCounter) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small)
    ) {
        Text(
            text = stringResource(text, counter.done, counter.needed),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        if (counter.isMet) {
            Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = stringResource(MlStrings.ml_counter_reached),
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun TitledCard(title: TextRef, texts: List<TextRef>) {
    AapsCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(AapsSpacing.extraLarge),
            verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)
        ) {
            Text(text = stringResource(title), style = MaterialTheme.typography.titleSmall)
            texts.forEach { BodyText(stringResource(it)) }
        }
    }
}

@Composable
private fun TextCard(texts: List<TextRef>, isError: Boolean = false) {
    AapsCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(AapsSpacing.extraLarge),
            verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)
        ) {
            texts.forEach {
                Text(
                    text = stringResource(it),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun BodyText(text: String) {
    Text(text = text, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun SmallText(text: String) {
    Text(text = text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun String.hostName(): TextRef = when (this) {
    "AIMI" -> MlStrings.ml_host_aimi
    else   -> MlStrings.ml_host_openaps_smb
}

private fun LearningStage.label(): TextRef = when (this) {
    LearningStage.COLLECTING -> MlStrings.ml_stage_collecting
    LearningStage.SHADOW     -> MlStrings.ml_stage_shadow
    LearningStage.READY      -> MlStrings.ml_stage_ready
    LearningStage.ACTIVE     -> MlStrings.ml_stage_active
}

private fun SampleContext.label(): TextRef = when (this) {
    SampleContext.POST_HYPO        -> MlStrings.ml_context_post_hypo
    SampleContext.MEAL_ANNOUNCED   -> MlStrings.ml_context_meal
    SampleContext.HYPER_CORRECTION -> MlStrings.ml_context_hyper
    SampleContext.UNANNOUNCED_RISE -> MlStrings.ml_context_rise
    SampleContext.NIGHT            -> MlStrings.ml_context_night
    SampleContext.OTHER            -> MlStrings.ml_context_other
}

private fun CoverageLevel.label(): TextRef = when (this) {
    CoverageLevel.COVERED -> MlStrings.ml_coverage_covered
    CoverageLevel.POOR    -> MlStrings.ml_coverage_poor
    CoverageLevel.ABSENT  -> MlStrings.ml_coverage_absent
}
