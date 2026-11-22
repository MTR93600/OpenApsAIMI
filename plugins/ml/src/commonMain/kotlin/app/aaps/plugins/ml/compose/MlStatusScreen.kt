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
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.AapsCard
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.core.ui.compose.stringResource
import app.aaps.plugins.aimilearning.bootstrap.BootstrapHosts
import app.aaps.plugins.aimilearning.enrich.SampleContext
import app.aaps.plugins.aimilearning.progress.CoverageLevel
import app.aaps.plugins.aimilearning.progress.LearningStage
import app.aaps.plugins.aimilearning.progress.ProgressCounter
import app.aaps.plugins.aimilearning.registry.ModelState
import app.aaps.plugins.ml.MlStrings
import app.aaps.plugins.ml.value.ModelGestureResult

@Composable
internal fun MlStatusScreen(
    viewModel: MlStatusViewModel,
    setToolbarConfig: (ToolbarConfig) -> Unit,
    onNavigateBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val title = stringResource(MlStrings.ml_plugin_name)
    val backDesc = stringResource(CoreUiStrings.back)
    val refreshDesc = stringResource(MlStrings.ml_refresh)

    LaunchedEffect(Unit) {
        setToolbarConfig(
            ToolbarConfig(
                title = title,
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = backDesc)
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::refresh) {
                        Icon(Icons.Default.Refresh, contentDescription = refreshDesc)
                    }
                }
            )
        )
    }

    MlStatusScreenContent(
        state = state,
        formatDateTime = viewModel.dateUtil::dateAndTimeString,
        formatDate = viewModel.dateUtil::dateString,
        onModelAction = viewModel::askModelAction
    )
    state.modelDialog?.let { dialog ->
        ModelDialog(
            dialog = dialog,
            onConfirm = viewModel::confirmModelDialog,
            onDismiss = viewModel::dismissModelDialog
        )
    }
}

@Composable
internal fun MlStatusScreenContent(
    state: MlStatusUiState,
    formatDateTime: (Long) -> String,
    formatDate: (Long) -> String,
    onModelAction: (MlModelAction, MlModelRow) -> Unit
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
        // A refresh runs: the old content stays visible, this bar shows that new values are coming.
        if (state.refreshing) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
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
            HostCard(
                host = host,
                smbTraining = if (host.hostId == BootstrapHosts.OPENAPS_SMB) state.smbTraining else null,
                formatDateTime = formatDateTime,
                formatDate = formatDate
            )
        }
        // The model section of the AIMI host. The "not medical advice" note is in the About card below.
        val model = state.aimiModel
        if (model != null) {
            ModelCard(
                model = model,
                training = state.aimiTraining,
                formatDateTime = formatDateTime,
                gestureRunning = state.gestureRunning,
                notice = state.gestureNotice,
                onModelAction = onModelAction
            )
        }
        else if (state.modelLoadFailed) TextCard(texts = listOf(MlStrings.ml_model_load_failed), isError = true)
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

/** [smbTraining] is the training part of the OpenAPS SMB model, shown at the end of its card; null for the other host. */
@Composable
private fun HostCard(
    host: MlHostCard,
    smbTraining: MlTrainingSection?,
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
                text = stringResource(if (host.liveLoopOnly) MlStrings.ml_live_only_stage else progress.stage.label()),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            when {
                host.liveLoopOnly -> LiveLoopOnlyDetails(host = host, formatDateTime = formatDateTime)
                host.samples == 0 -> BodyText(stringResource(MlStrings.ml_no_samples))
                else              -> HostDetails(host = host, formatDateTime = formatDateTime, formatDate = formatDate)
            }
            if (smbTraining != null) {
                SubTitle(MlStrings.ml_training_title)
                BodyText(stringResource(MlStrings.ml_smb_training_silent))
                TrainingPart(training = smbTraining, texts = TrainingTexts.OPENAPS_SMB, formatDateTime = formatDateTime)
            }
        }
    }
}

/**
 * The card of a host that learns from the live loop only (AIMI). No residual counters and no
 * coverage: they count rows this host never writes. The real progress is the training part of the
 * "AIMI model" card.
 */
@Composable
private fun LiveLoopOnlyDetails(
    host: MlHostCard,
    formatDateTime: (Long) -> String
) {
    Column(verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
        BodyText(stringResource(MlStrings.ml_live_only_text))
        if (host.samples == 0) BodyText(stringResource(MlStrings.ml_no_samples))
        else {
            SmallText(stringResource(MlStrings.ml_total_samples, host.samples))
            val first = host.firstSampleMs
            val last = host.lastSampleMs
            if (first != null && last != null) {
                SmallText(stringResource(MlStrings.ml_first_last_sample, formatDateTime(first), formatDateTime(last)))
            }
        }
        SmallText(stringResource(MlStrings.ml_live_only_see_model))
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
private fun ModelCard(
    model: MlModelSection,
    training: MlTrainingSection?,
    formatDateTime: (Long) -> String,
    gestureRunning: Boolean,
    notice: MlGestureNotice?,
    onModelAction: (MlModelAction, MlModelRow) -> Unit
) {
    AapsCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(AapsSpacing.extraLarge),
            verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)
        ) {
            Text(text = stringResource(MlStrings.ml_model_title), style = MaterialTheme.typography.titleMedium)
            SmallText(stringResource(MlStrings.ml_model_usual_value))

            SubTitle(MlStrings.ml_model_engine_title)
            BodyText(stringResource(if (model.kernelAvailable) MlStrings.ml_model_engine_native else MlStrings.ml_model_engine_unavailable))

            SubTitle(MlStrings.ml_model_switch_title)
            BodyText(stringResource(model.switch.label()))

            SubTitle(MlStrings.ml_model_list_title)
            ModelList(
                registry = model.registry,
                kernelAvailable = model.kernelAvailable,
                gestureRunning = gestureRunning,
                onModelAction = onModelAction
            )
            if (gestureRunning) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                SmallText(stringResource(MlStrings.ml_model_gesture_running))
            }
            if (notice != null) {
                Text(
                    text = stringResource(notice.label()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (notice.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
            }

            if (training != null) {
                SubTitle(MlStrings.ml_training_title)
                TrainingPart(training = training, texts = TrainingTexts.AIMI, formatDateTime = formatDateTime)
            }

            SubTitle(MlStrings.ml_model_runs_title)
            ModelRuns(model)

            SubTitle(MlStrings.ml_model_folder_title)
            val path = model.folderPath
            if (path == null) BodyText(stringResource(MlStrings.ml_model_folder_none))
            else {
                BodyText(stringResource(MlStrings.ml_model_folder_path, path))
                if (model.folderIsFallback) SmallText(stringResource(MlStrings.ml_model_folder_fallback))
            }
        }
    }
}

@Composable
private fun ModelList(
    registry: MlRegistryView,
    kernelAvailable: Boolean,
    gestureRunning: Boolean,
    onModelAction: (MlModelAction, MlModelRow) -> Unit
) {
    when (registry) {
        MlRegistryView.NotReadable -> Text(
            text = stringResource(MlStrings.ml_model_list_not_readable),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error
        )
        MlRegistryView.NoModel     -> BodyText(stringResource(MlStrings.ml_model_list_empty))
        is MlRegistryView.Models   -> {
            val active = registry.activeModelId
            BodyText(
                if (active == null) stringResource(MlStrings.ml_model_none_in_use)
                else when (registry.activeUse) {
                    MlActiveUse.NONE       -> stringResource(MlStrings.ml_model_none_in_use)
                    MlActiveUse.NOT_BOUND  -> stringResource(MlStrings.ml_model_in_use_not_bound, active)
                    MlActiveUse.SWITCH_OFF -> stringResource(MlStrings.ml_model_active_switch_off, active)
                    MlActiveUse.PLUGIN_OFF -> stringResource(MlStrings.ml_model_active_plugin_off, active)
                    MlActiveUse.NO_ENGINE  -> stringResource(MlStrings.ml_model_active_no_engine, active)
                    MlActiveUse.NOT_SERVED -> stringResource(MlStrings.ml_model_active_not_served, active)
                    MlActiveUse.IN_USE     -> stringResource(MlStrings.ml_model_in_use, active)
                }
            )
            registry.rows.forEach { row ->
                BodyText(stringResource(MlStrings.ml_model_row, row.shortId, stringResource(row.state.label())))
                val action = modelAction(row.state)
                if (action != null) {
                    OutlinedButton(
                        onClick = { onModelAction(action, row) },
                        enabled = actionEnabled(action, kernelAvailable, gestureRunning)
                    ) {
                        Text(stringResource(action.label()))
                    }
                }
            }
            if (!kernelAvailable && registry.rows.any { modelAction(it.state) == MlModelAction.TURN_ON }) {
                SmallText(stringResource(MlStrings.ml_model_turn_on_needs_engine))
            }
        }
    }
}

@Composable
private fun ModelRuns(model: MlModelSection) {
    val last = model.lastOutcome
    if (last == null) BodyText(stringResource(MlStrings.ml_model_runs_none))
    else {
        BodyText(stringResource(MlStrings.ml_model_last_run, stringResource(last.kind.label())))
        if (last.kind.groupsCodes) last.codes.forEach { SmallText(it.code) }
    }
    model.outcomes.forEach { row ->
        BodyText(stringResource(MlStrings.ml_model_run_row, stringResource(row.kind.label()), row.count))
        if (row.kind.groupsCodes) row.codes.forEach { SmallText(stringResource(MlStrings.ml_model_run_code, it.code, it.count)) }
    }
    if (model.outcomes.isNotEmpty()) SmallText(stringResource(MlStrings.ml_model_runs_usual))
    SmallText(stringResource(MlStrings.ml_model_runs_reset))
}

/**
 * The texts of the training part that depend on the host: the AIMI model can be offered to the user,
 * the OpenAPS SMB model is never used for a dose in this version.
 */
private enum class TrainingTexts(val held: TextRef, val canStartNow: TextRef, val after: TextRef) {

    AIMI(MlStrings.ml_training_next_held, MlStrings.ml_training_next_now, MlStrings.ml_training_after),
    OPENAPS_SMB(MlStrings.ml_smb_training_next_held, MlStrings.ml_smb_training_next_now, MlStrings.ml_smb_training_after),
}

/** The "Training on this phone" part: the last run, when the next one can start, and what happens after a training. */
@Composable
private fun TrainingPart(training: MlTrainingSection, texts: TrainingTexts, formatDateTime: (Long) -> String) {
    when (val last = training.lastRun) {
        MlLastTraining.Never       -> BodyText(stringResource(MlStrings.ml_training_never))
        is MlLastTraining.NoResult -> {
            BodyText(stringResource(MlStrings.ml_training_last_time, formatDateTime(last.startedAtMs)))
            BodyText(stringResource(MlStrings.ml_training_no_result))
        }
        is MlLastTraining.Done     -> {
            last.startedAtMs?.let { BodyText(stringResource(MlStrings.ml_training_last_time, formatDateTime(it))) }
            BodyText(stringResource(MlStrings.ml_training_last_result, stringResource(last.result.label())))
            last.code?.let { SmallText(it) }
            last.modelShortId?.let { SmallText(stringResource(MlStrings.ml_training_model_id, it)) }
            val samples = last.samples
            val needed = last.samplesNeeded
            if (samples != null) {
                SmallText(
                    if (needed != null) stringResource(MlStrings.ml_training_samples_needed, samples, needed)
                    else stringResource(MlStrings.ml_training_samples, samples)
                )
            }
        }
    }
    BodyText(
        when (val next = training.next) {
            MlTrainingNext.PluginOff       -> stringResource(MlStrings.ml_training_next_plugin_off)
            MlTrainingNext.NoEngine        -> stringResource(MlStrings.ml_training_next_no_engine)
            is MlTrainingNext.HeldUntil    -> stringResource(texts.held, formatDateTime(next.atMs))
            is MlTrainingNext.NotBefore    -> stringResource(MlStrings.ml_training_next_not_before, formatDateTime(next.atMs))
            MlTrainingNext.ListNotReadable -> stringResource(MlStrings.ml_training_next_list_not_readable)
            MlTrainingNext.CanStartNow     -> stringResource(texts.canStartNow)
        }
    )
    SmallText(stringResource(texts.after))
}

/** The confirmation dialog of a model gesture. Long text, so it scrolls; one paragraph per string. */
@Composable
private fun ModelDialog(
    dialog: MlModelDialog,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val title: String
    val paragraphs: List<String>
    val confirm: TextRef
    when (dialog) {
        is MlModelDialog.TurnOn  -> {
            title = stringResource(MlStrings.ml_model_turn_on_title, dialog.shortId)
            paragraphs = dialog.lines.map { line ->
                when (line) {
                    MlTurnOnLine.WHAT_CHANGES       -> stringResource(MlStrings.ml_model_turn_on_what)
                    MlTurnOnLine.REPLACES_ACTIVE    -> stringResource(MlStrings.ml_model_turn_on_replaces, dialog.activeShortId.orEmpty())
                    MlTurnOnLine.SWITCH_OFF         -> stringResource(MlStrings.ml_model_turn_on_switch_off)
                    MlTurnOnLine.PLUGIN_OFF         -> stringResource(MlStrings.ml_model_turn_on_plugin_off)
                    MlTurnOnLine.HOW_TO_UNDO        -> stringResource(MlStrings.ml_model_turn_on_undo)
                    MlTurnOnLine.AUTO_ROLLBACK      -> stringResource(MlStrings.ml_model_turn_on_rollback)
                    MlTurnOnLine.NOT_MEDICAL_ADVICE -> stringResource(MlStrings.ml_model_turn_on_disclaimer)
                }
            }
            confirm = MlStrings.ml_model_turn_on
        }
        is MlModelDialog.TurnOff -> {
            title = stringResource(MlStrings.ml_model_turn_off_title, dialog.shortId)
            paragraphs = listOf(
                stringResource(MlStrings.ml_model_turn_off_what),
                stringResource(MlStrings.ml_model_turn_off_no_way_back)
            )
            confirm = MlStrings.ml_model_turn_off
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = title, modifier = Modifier.semantics { heading() }) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AapsSpacing.medium)
            ) {
                paragraphs.forEach { Text(text = it, style = MaterialTheme.typography.bodyMedium) }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(CoreUiStrings.cancel)) }
        },
        // Only the buttons close it: a tap next to the dialog must not be read as a choice.
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false)
    )
}

@Composable
private fun SubTitle(text: TextRef) {
    Text(
        text = stringResource(text),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(top = AapsSpacing.medium)
    )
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

private fun MlSwitchState.label(): TextRef = when (this) {
    MlSwitchState.OFF           -> MlStrings.ml_model_switch_off
    MlSwitchState.ON            -> MlStrings.ml_model_switch_on
    MlSwitchState.ON_PLUGIN_OFF -> MlStrings.ml_model_switch_on_plugin_off
}

private fun ModelState.label(): TextRef = when (this) {
    ModelState.SHADOW      -> MlStrings.ml_model_state_shadow
    ModelState.READY       -> MlStrings.ml_model_state_ready
    ModelState.ACTIVE      -> MlStrings.ml_model_state_active
    ModelState.RETIRED     -> MlStrings.ml_model_state_retired
    ModelState.REJECTED    -> MlStrings.ml_model_state_rejected
    ModelState.QUARANTINED -> MlStrings.ml_model_state_quarantined
}

private fun MlOutcomeKind.label(): TextRef = when (this) {
    MlOutcomeKind.ANSWERED_ACTIVE  -> MlStrings.ml_outcome_answered_active
    MlOutcomeKind.ANSWERED_SHADOW  -> MlStrings.ml_outcome_answered_shadow
    MlOutcomeKind.SWITCH_OFF       -> MlStrings.ml_outcome_switch_off
    MlOutcomeKind.NO_MODEL         -> MlStrings.ml_outcome_no_model
    MlOutcomeKind.ACTIVE_NOT_BOUND -> MlStrings.ml_outcome_active_not_bound
    MlOutcomeKind.ACTIVE_STALE     -> MlStrings.ml_outcome_active_stale
    MlOutcomeKind.MISSING_INPUT    -> MlStrings.ml_outcome_missing_input
    MlOutcomeKind.PLAN_NOT_VALID   -> MlStrings.ml_outcome_plan_not_valid
    MlOutcomeKind.KERNEL_FAILED    -> MlStrings.ml_outcome_kernel_failed
    MlOutcomeKind.NON_FINITE       -> MlStrings.ml_outcome_non_finite
    MlOutcomeKind.MAX_SMB_UNKNOWN  -> MlStrings.ml_outcome_max_smb_unknown
    MlOutcomeKind.NOT_VALUE_HOST   -> MlStrings.ml_outcome_not_value_host
    MlOutcomeKind.OTHER            -> MlStrings.ml_outcome_other
}

private fun MlTrainingResult.label(): TextRef = when (this) {
    MlTrainingResult.MODEL_ADDED           -> MlStrings.ml_training_result_model_added
    MlTrainingResult.NOT_ENOUGH_DATA       -> MlStrings.ml_training_result_not_enough_data
    MlTrainingResult.KERNEL_FAILED         -> MlStrings.ml_training_result_kernel_failed
    MlTrainingResult.MODEL_NOT_ACCEPTED    -> MlStrings.ml_training_result_model_not_accepted
    MlTrainingResult.REGISTRY_NOT_READABLE -> MlStrings.ml_training_result_registry_not_readable
    MlTrainingResult.REGISTRY_REFUSED      -> MlStrings.ml_training_result_registry_refused
    MlTrainingResult.FILE_NOT_WRITTEN      -> MlStrings.ml_training_result_file_not_written
    MlTrainingResult.DATA_NOT_READ         -> MlStrings.ml_training_result_data_not_read
    MlTrainingResult.NO_SEED               -> MlStrings.ml_training_result_no_seed
    MlTrainingResult.CONFIG_NOT_VALID      -> MlStrings.ml_training_result_config_not_valid
    MlTrainingResult.INTERNAL_ERROR        -> MlStrings.ml_training_result_internal_error
    MlTrainingResult.PLUGIN_TURNED_OFF     -> MlStrings.ml_training_result_plugin_turned_off
    MlTrainingResult.OTHER                 -> MlStrings.ml_outcome_other
}

private fun MlModelAction.label(): TextRef = when (this) {
    MlModelAction.TURN_ON  -> MlStrings.ml_model_turn_on
    MlModelAction.TURN_OFF -> MlStrings.ml_model_turn_off
}

private fun MlGestureNotice.label(): TextRef = when (result) {
    ModelGestureResult.DONE               -> when (action) {
        MlModelAction.TURN_ON  -> MlStrings.ml_model_notice_on_done
        MlModelAction.TURN_OFF -> MlStrings.ml_model_notice_off_done
    }
    ModelGestureResult.LIST_NOT_READABLE  -> MlStrings.ml_model_notice_list_not_readable
    ModelGestureResult.LIST_CHANGED       -> MlStrings.ml_model_notice_list_changed
    ModelGestureResult.FILE_NOT_READABLE  -> MlStrings.ml_model_notice_file_not_readable
    ModelGestureResult.FILE_DAMAGED       -> MlStrings.ml_model_notice_file_damaged
    ModelGestureResult.NO_ENGINE          -> MlStrings.ml_model_notice_no_engine
    ModelGestureResult.ENGINE_REFUSED     -> MlStrings.ml_model_notice_engine_refused
    ModelGestureResult.CHECKS_NOT_PASSED  -> MlStrings.ml_model_notice_checks_not_passed
    ModelGestureResult.TOO_SOON           -> MlStrings.ml_model_notice_too_soon
    ModelGestureResult.NOT_SAVED          -> MlStrings.ml_model_notice_not_saved
    ModelGestureResult.OFF_LIST_NOT_SAVED -> MlStrings.ml_model_notice_off_list_not_saved
}

private fun CoverageLevel.label(): TextRef = when (this) {
    CoverageLevel.COVERED -> MlStrings.ml_coverage_covered
    CoverageLevel.POOR    -> MlStrings.ml_coverage_poor
    CoverageLevel.ABSENT  -> MlStrings.ml_coverage_absent
}
