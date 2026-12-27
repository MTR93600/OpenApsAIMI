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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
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
import app.aaps.plugins.aimilearning.training.TrainRunConstants
import app.aaps.plugins.ml.MlStrings
import app.aaps.plugins.ml.aimi.MlAimiTrial
import app.aaps.plugins.ml.serving.ModelGestureResult
import app.aaps.plugins.ml.training.MlTrainingLogEntry
import kotlinx.datetime.LocalDate

@Composable
internal fun MlStatusScreen(
    viewModel: MlStatusViewModel,
    setToolbarConfig: (ToolbarConfig) -> Unit,
    onNavigateBack: () -> Unit,
    onSettings: (() -> Unit)?
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val title = stringResource(MlStrings.ml_plugin_name)
    val backDesc = stringResource(CoreUiStrings.back)
    val refreshDesc = stringResource(MlStrings.ml_refresh)
    val settingsDesc = stringResource(CoreUiStrings.nav_plugin_preferences)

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
                    // The switches named in the texts of this screen are in the plugin settings.
                    if (onSettings != null) {
                        IconButton(onClick = onSettings) {
                            Icon(Icons.Default.Settings, contentDescription = settingsDesc)
                        }
                    }
                }
            )
        )
    }

    MlStatusScreenContent(
        state = state,
        formatDateTime = viewModel.dateUtil::dateAndTimeString,
        formatDate = viewModel.dateUtil::dateString,
        onModelAction = viewModel::askModelAction,
        onTrainNow = viewModel::trainNow,
        smbImport = { MlImportSection(controller = viewModel.historyImport, pluginEnabled = state.pluginEnabled) }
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
    onModelAction: (MlModelHost, MlModelAction, MlModelRow) -> Unit,
    onTrainNow: (MlModelHost) -> Unit = {},
    smbImport: @Composable () -> Unit = {}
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
                formatDateTime = formatDateTime,
                formatDate = formatDate,
                importPart = if (host.hostId == BootstrapHosts.OPENAPS_SMB) smbImport else null
            )
        }
        state.captureHealth?.let { CaptureHealthCard(card = it, formatDateTime = formatDateTime) }
        // The model sections of the two hosts. The "not medical advice" note is also in the About card below.
        val smbModel = state.smbModel
        if (smbModel != null) {
            ModelCard(
                model = smbModel,
                training = state.smbTraining,
                formatDateTime = formatDateTime,
                gestureRunning = state.gestureRunning,
                notice = state.gestureNotice?.takeIf { it.host == MlModelHost.OPENAPS_SMB },
                onModelAction = onModelAction,
                trainNow = TrainNowPart(state.trainNowRunning, state.trainNowNotice?.takeIf { it.host == MlModelHost.OPENAPS_SMB }, onTrainNow)
            )
        }
        else if (state.smbModelLoadFailed) TextCard(texts = listOf(MlStrings.ml_smb_model_load_failed), isError = true)
        val model = state.aimiModel
        if (model != null) {
            ModelCard(
                model = model,
                training = state.aimiTraining,
                formatDateTime = formatDateTime,
                gestureRunning = state.gestureRunning,
                notice = state.gestureNotice?.takeIf { it.host == MlModelHost.AIMI },
                onModelAction = onModelAction,
                trainNow = TrainNowPart(state.trainNowRunning, state.trainNowNotice?.takeIf { it.host == MlModelHost.AIMI }, onTrainNow)
            )
        }
        else if (state.modelLoadFailed) TextCard(texts = listOf(MlStrings.ml_model_load_failed), isError = true)
        TrainingLogCard(entries = state.trainingLog, formatDateTime = formatDateTime)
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

/** [importPart] is the history import, shown at the end of the OpenAPS SMB card only ([MlImportSection]). */
@Composable
private fun HostCard(
    host: MlHostCard,
    formatDateTime: (Long) -> String,
    formatDate: (Long) -> String,
    importPart: (@Composable () -> Unit)?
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
                host.samples == 0 -> NoSamplesText(host)
                else              -> HostDetails(host = host, formatDateTime = formatDateTime, formatDate = formatDate)
            }
            importPart?.invoke()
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
        if (host.samples == 0) NoSamplesText(host)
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

/** No resolved row yet: says when rows are saved but still wait for the BG 30 minutes later. */
@Composable
private fun NoSamplesText(host: MlHostCard) {
    if (host.pendingSamples > 0) BodyText(stringResource(MlStrings.ml_pending_waiting, host.pendingSamples))
    else BodyText(stringResource(MlStrings.ml_no_samples))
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

/**
 * The texts of a model card that depend on the host: AIMI can replace its usual value with the value
 * of the model, OpenAPS SMB can get a small change to its usual SMB.
 */
private enum class ModelTexts(
    val title: TextRef,
    val usualValue: TextRef,
    val engineUnavailable: TextRef,
    val switchTitle: TextRef,
    val switchOff: TextRef,
    val switchOn: TextRef,
    val switchOnPluginOff: TextRef,
    val listNotReadable: TextRef,
    val listEmpty: TextRef,
    val stateActive: TextRef,
    val inUse: TextRef,
    val inUseNotBound: TextRef,
    val activeSwitchOff: TextRef,
    val activePluginOff: TextRef,
    val activeNoEngine: TextRef,
    val activeNotServed: TextRef,
    val noneInUse: TextRef,
    /** The sentences for a direct trial. Null for a host that has no trial. */
    val directTrial: TextRef?,
    val directTrialNoRun: TextRef?,
    val directTrialSilent: TextRef?,
    /** Every setting is right, but the model did not answer the last loop run. */
    val notAnswering: TextRef,
    val runsTitle: TextRef,
    val runsNone: TextRef,
    val runsUsual: TextRef,
    val answeredActive: TextRef,
    val turnOnWhat: TextRef,
    val turnOnSwitchOff: TextRef,
    val turnOnUndo: TextRef,
    val turnOnRollback: TextRef,
    val turnOffWhat: TextRef,
    val noticeOffDone: TextRef,
    val noticeOffListNotSaved: TextRef,
    val training: TrainingTexts,
) {

    AIMI(
        title = MlStrings.ml_model_title,
        usualValue = MlStrings.ml_model_usual_value,
        engineUnavailable = MlStrings.ml_model_engine_unavailable,
        switchTitle = MlStrings.ml_model_switch_title,
        switchOff = MlStrings.ml_model_switch_off,
        switchOn = MlStrings.ml_model_switch_on,
        switchOnPluginOff = MlStrings.ml_model_switch_on_plugin_off,
        listNotReadable = MlStrings.ml_model_list_not_readable,
        listEmpty = MlStrings.ml_model_list_empty,
        stateActive = MlStrings.ml_model_state_active,
        inUse = MlStrings.ml_model_in_use,
        inUseNotBound = MlStrings.ml_model_in_use_not_bound,
        activeSwitchOff = MlStrings.ml_model_active_switch_off,
        activePluginOff = MlStrings.ml_model_active_plugin_off,
        activeNoEngine = MlStrings.ml_model_active_no_engine,
        activeNotServed = MlStrings.ml_model_active_not_served,
        noneInUse = MlStrings.ml_model_none_in_use,
        directTrial = MlStrings.ml_model_direct_trial,
        directTrialNoRun = MlStrings.ml_model_direct_trial_no_run,
        directTrialSilent = MlStrings.ml_model_direct_trial_silent,
        notAnswering = MlStrings.ml_model_not_answering,
        runsTitle = MlStrings.ml_model_runs_title,
        runsNone = MlStrings.ml_model_runs_none,
        runsUsual = MlStrings.ml_model_runs_usual,
        answeredActive = MlStrings.ml_outcome_answered_active,
        turnOnWhat = MlStrings.ml_model_turn_on_what,
        turnOnSwitchOff = MlStrings.ml_model_turn_on_switch_off,
        turnOnUndo = MlStrings.ml_model_turn_on_undo,
        turnOnRollback = MlStrings.ml_model_turn_on_rollback,
        turnOffWhat = MlStrings.ml_model_turn_off_what,
        noticeOffDone = MlStrings.ml_model_notice_off_done,
        noticeOffListNotSaved = MlStrings.ml_model_notice_off_list_not_saved,
        training = TrainingTexts.AIMI,
    ),
    OPENAPS_SMB(
        title = MlStrings.ml_smb_model_title,
        usualValue = MlStrings.ml_smb_model_usual_value,
        engineUnavailable = MlStrings.ml_smb_model_engine_unavailable,
        switchTitle = MlStrings.ml_smb_model_switch_title,
        switchOff = MlStrings.ml_smb_model_switch_off,
        switchOn = MlStrings.ml_smb_model_switch_on,
        switchOnPluginOff = MlStrings.ml_smb_model_switch_on_plugin_off,
        listNotReadable = MlStrings.ml_smb_model_list_not_readable,
        listEmpty = MlStrings.ml_smb_model_list_empty,
        stateActive = MlStrings.ml_smb_model_state_active,
        inUse = MlStrings.ml_smb_model_in_use,
        inUseNotBound = MlStrings.ml_smb_model_in_use_not_bound,
        activeSwitchOff = MlStrings.ml_smb_model_active_switch_off,
        activePluginOff = MlStrings.ml_smb_model_active_plugin_off,
        activeNoEngine = MlStrings.ml_smb_model_active_no_engine,
        activeNotServed = MlStrings.ml_smb_model_active_not_served,
        noneInUse = MlStrings.ml_smb_model_none_in_use,
        // The OpenAPS SMB path has no direct trial: MlResidualPath never asks one.
        directTrial = null,
        directTrialNoRun = null,
        directTrialSilent = null,
        notAnswering = MlStrings.ml_smb_model_not_answering,
        runsTitle = MlStrings.ml_smb_model_runs_title,
        runsNone = MlStrings.ml_smb_model_runs_none,
        runsUsual = MlStrings.ml_smb_model_runs_usual,
        answeredActive = MlStrings.ml_smb_outcome_answered_active,
        turnOnWhat = MlStrings.ml_smb_model_turn_on_what,
        turnOnSwitchOff = MlStrings.ml_smb_model_turn_on_switch_off,
        turnOnUndo = MlStrings.ml_smb_model_turn_on_undo,
        turnOnRollback = MlStrings.ml_smb_model_turn_on_rollback,
        turnOffWhat = MlStrings.ml_smb_model_turn_off_what,
        noticeOffDone = MlStrings.ml_smb_model_notice_off_done,
        noticeOffListNotSaved = MlStrings.ml_smb_model_notice_off_list_not_saved,
        training = TrainingTexts.OPENAPS_SMB,
    ),
}

private fun MlModelHost.texts(): ModelTexts = when (this) {
    MlModelHost.AIMI        -> ModelTexts.AIMI
    MlModelHost.OPENAPS_SMB -> ModelTexts.OPENAPS_SMB
}

@Composable
private fun ModelCard(
    model: MlModelSection,
    training: MlTrainingSection?,
    formatDateTime: (Long) -> String,
    gestureRunning: Boolean,
    notice: MlGestureNotice?,
    onModelAction: (MlModelHost, MlModelAction, MlModelRow) -> Unit,
    trainNow: TrainNowPart
) {
    val texts = model.host.texts()
    AapsCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(AapsSpacing.extraLarge),
            verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)
        ) {
            Text(text = stringResource(texts.title), style = MaterialTheme.typography.titleMedium)
            SmallText(stringResource(texts.usualValue))

            SubTitle(MlStrings.ml_model_engine_title)
            BodyText(stringResource(if (model.kernelAvailable) MlStrings.ml_model_engine_native else texts.engineUnavailable))

            SubTitle(texts.switchTitle)
            BodyText(stringResource(model.switch.label(texts)))

            SubTitle(MlStrings.ml_model_list_title)
            ModelList(
                section = model,
                texts = texts,
                gestureRunning = gestureRunning,
                onModelAction = { action, row -> onModelAction(model.host, action, row) }
            )
            model.trial?.takeIf { it.allowed }?.let { trial -> TrialPart(trial, formatDateTime) }
            if (gestureRunning) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                SmallText(stringResource(MlStrings.ml_model_gesture_running))
            }
            if (notice != null) {
                Text(
                    text = stringResource(notice.label(texts)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (notice.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
            }

            if (training != null) {
                SubTitle(MlStrings.ml_training_title)
                TrainingPart(training = training, texts = texts.training, formatDateTime = formatDateTime)
                TrainNowButton(host = model.host, part = trainNow)
            }

            SubTitle(texts.runsTitle)
            ModelRuns(model, texts)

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
    section: MlModelSection,
    texts: ModelTexts,
    gestureRunning: Boolean,
    onModelAction: (MlModelAction, MlModelRow) -> Unit
) {
    val registry = section.registry
    val kernelAvailable = section.kernelAvailable
    when (registry) {
        MlRegistryView.NotReadable -> Text(
            text = stringResource(texts.listNotReadable),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error
        )
        MlRegistryView.NoModel     -> BodyText(stringResource(texts.listEmpty))
        is MlRegistryView.Models   -> {
            // `activeUse` already carries the whole decision, trial included, so there is no
            // second test on `activeModelId` here: it is null exactly when the branch is NONE.
            val active = registry.activeModelId.orEmpty()
            BodyText(
                when (registry.activeUse) {
                    MlActiveUse.DIRECT_TRIAL        -> trialText(texts.directTrial, texts, registry)
                    MlActiveUse.DIRECT_TRIAL_NO_RUN -> trialText(texts.directTrialNoRun, texts, registry)
                    MlActiveUse.DIRECT_TRIAL_SILENT -> trialText(texts.directTrialSilent, texts, registry)
                    MlActiveUse.NONE                -> stringResource(texts.noneInUse)
                    MlActiveUse.NOT_BOUND           -> stringResource(texts.inUseNotBound, active)
                    MlActiveUse.SWITCH_OFF          -> stringResource(texts.activeSwitchOff, active)
                    MlActiveUse.PLUGIN_OFF          -> stringResource(texts.activePluginOff, active)
                    MlActiveUse.NO_ENGINE           -> stringResource(texts.activeNoEngine, active)
                    MlActiveUse.NOT_SERVED          -> stringResource(texts.activeNotServed, active)
                    MlActiveUse.NOT_ANSWERING       -> stringResource(texts.notAnswering, active)
                    MlActiveUse.IN_USE              -> stringResource(texts.inUse, active)
                }
            )
            registry.rows.forEach { row ->
                // The row of the trial model must not read its registry state: that state is SHADOW
                // or READY and says "its value is not used", which is the opposite of what a trial
                // does.
                val state = when {
                    row.onTrial && registry.activeUse == MlActiveUse.DIRECT_TRIAL -> MlStrings.ml_model_state_direct_trial
                    row.onTrial                                                   -> MlStrings.ml_model_state_direct_trial_silent
                    else                                                          -> row.state.label(texts)
                }
                BodyText(stringResource(MlStrings.ml_model_row, row.shortId, stringResource(state)))
                val action = rowAction(row, section)
                if (action != null) {
                    OutlinedButton(
                        onClick = { onModelAction(action, row) },
                        enabled = actionEnabled(action, kernelAvailable, gestureRunning)
                    ) {
                        Text(stringResource(action.label()))
                    }
                }
            }
            if (!kernelAvailable && registry.rows.any { rowAction(it, section).let { a -> a == MlModelAction.TURN_ON || a == MlModelAction.USE_NOW } }) {
                SmallText(stringResource(MlStrings.ml_model_turn_on_needs_engine))
            }
        }
    }
}

/** Spec 7 D7-19: the direct trial of AIMI: what runs, the automatic stops and the per-day errors. */
@Composable
private fun TrialPart(trial: MlTrialView, formatDateTime: (Long) -> String) {
    SubTitle(MlStrings.aimi_ml_aimi_direct_trial_title)
    val start = trial.startMs
    if (trial.shortId != null && start != null) BodyText(stringResource(MlStrings.ml_trial_running, trial.shortId, formatDateTime(start)))
    else BodyText(stringResource(MlStrings.ml_trial_none))
    SmallText(stringResource(MlStrings.ml_trial_stops, trial.stops.toInt()))
    val stopMs = trial.lastStopMs
    val reason = trial.lastStopReason
    if (stopMs != null && reason != null) SmallText(stringResource(MlStrings.ml_trial_last_stop, formatDateTime(stopMs), stringResource(reason)))
    trial.vetoEvents?.let { SmallText(stringResource(MlStrings.ml_trial_veto_events, it)) }
    trial.daily.forEach { day ->
        SmallText(
            stringResource(
                MlStrings.ml_trial_day_error,
                LocalDate.fromEpochDays(day.day.toInt()).toString(),
                MlAimiTrial.fmt2(day.modelMaeU),
                MlAimiTrial.fmt2(day.referenceMaeU),
                day.ticks,
            )
        )
    }
}

@Composable
private fun ModelRuns(model: MlModelSection, texts: ModelTexts) {
    val last = model.lastOutcome
    if (last == null) BodyText(stringResource(texts.runsNone))
    else {
        BodyText(stringResource(MlStrings.ml_model_last_run, stringResource(last.kind.label(texts))))
        if (last.kind.groupsCodes) last.codes.forEach { SmallText(it.code) }
    }
    model.outcomes.forEach { row ->
        BodyText(stringResource(MlStrings.ml_model_run_row, stringResource(row.kind.label(texts)), row.count))
        if (row.kind.groupsCodes) row.codes.forEach { SmallText(stringResource(MlStrings.ml_model_run_code, it.code, it.count)) }
    }
    if (model.outcomes.isNotEmpty()) SmallText(stringResource(texts.runsUsual))
    SmallText(stringResource(MlStrings.ml_model_runs_reset))
}

/**
 * The texts of the training part that depend on the host: which loop runs the training waits for,
 * and what the model is compared with before it is offered to the user. The hold is the same for
 * both hosts.
 */
private enum class TrainingTexts(val held: TextRef, val canStartNow: TextRef, val after: TextRef) {

    AIMI(MlStrings.ml_training_next_held, MlStrings.ml_training_next_now, MlStrings.ml_training_after),
    OPENAPS_SMB(MlStrings.ml_training_next_held, MlStrings.ml_smb_training_next_now, MlStrings.ml_smb_training_after),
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
            // The number the engine decided on, before every number that passed its own minimum.
            if (last.keptRows != null && last.keptNeeded != null) {
                BodyText(stringResource(MlStrings.ml_training_kept, last.keptRows, last.keptNeeded))
            }
            // One cause, in words. The whole list stays below, for support.
            last.mainReason?.let { BodyText(stringResource(it.label())) }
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
            last.split?.let { split ->
                val tooLittle = last.result == MlTrainingResult.NOT_ENOUGH_DATA
                SmallText(
                    if (tooLittle) stringResource(
                        MlStrings.ml_training_split,
                        split.trainRows, TrainRunConstants.MIN_TRAIN_ROWS,
                        split.validationRows, TrainRunConstants.MIN_VALIDATION_ROWS,
                        split.heldoutRows,
                    )
                    else stringResource(MlStrings.ml_training_corpus, split.trainRows, split.validationRows, split.heldoutRows)
                )
                if (tooLittle) SmallText(stringResource(MlStrings.ml_training_split_why))
                SmallText(stringResource(MlStrings.ml_training_profiles, split.regimeCount, split.currentRegimeRows))
                split.currentRegimeSinceMs?.let { since ->
                    SmallText(stringResource(MlStrings.ml_training_profile_change, formatDateTime(since), split.oldRegimeTrainRows))
                    if (split.oldRegimeLeftOutRows > 0) SmallText(stringResource(MlStrings.ml_training_profile_change_not_used, split.oldRegimeLeftOutRows))
                }
                split.readyAtMs?.let { BodyText(stringResource(MlStrings.ml_training_ready_around, formatDateTime(it))) }
            }
            last.leftOut?.let { SmallText(stringResource(MlStrings.ml_training_left_out, it)) }
            last.kernelLine?.let { SmallText(it) }
        }
    }
    BodyText(
        when (val next = training.next) {
            MlTrainingNext.PluginOff       -> stringResource(MlStrings.ml_training_next_plugin_off)
            MlTrainingNext.NoEngine        -> stringResource(MlStrings.ml_training_next_no_engine)
            is MlTrainingNext.HeldUntil    -> stringResource(texts.held, formatDateTime(next.atMs))
            is MlTrainingNext.NotBefore    -> stringResource(MlStrings.ml_training_next_not_before, formatDateTime(next.atMs))
            MlTrainingNext.TrialRunning    -> stringResource(MlStrings.ml_training_next_trial)
            MlTrainingNext.ListNotReadable -> stringResource(MlStrings.ml_training_next_list_not_readable)
            MlTrainingNext.CanStartNow     -> stringResource(texts.canStartNow)
        }
    )
    SmallText(stringResource(texts.after))
}

/** The state of the "Train now" button of one card: which host runs, what the last run of this card gave, the action. */
private class TrainNowPart(val running: MlModelHost?, val notice: MlTrainNowNotice?, val onTrainNow: (MlModelHost) -> Unit)

/** The "Train now" button of [host], what it does, and what the last press gave. */
@Composable
private fun TrainNowButton(host: MlModelHost, part: TrainNowPart) {
    OutlinedButton(onClick = { part.onTrainNow(host) }, enabled = part.running == null) {
        Text(stringResource(MlStrings.ml_train_now))
    }
    SmallText(stringResource(MlStrings.ml_train_now_info))
    if (part.running == host) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        SmallText(stringResource(MlStrings.ml_train_now_running))
    }
    part.notice?.let { notice ->
        Text(
            text = stringResource(notice.result.label()),
            style = MaterialTheme.typography.bodyMedium,
            color = if (notice.result.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
        )
    }
}

private fun MlTrainNowResult.label(): TextRef = when (this) {
    MlTrainNowResult.RAN             -> MlStrings.ml_train_now_done
    MlTrainNowResult.PLUGIN_OFF      -> MlStrings.ml_train_now_skipped_plugin_off
    MlTrainNowResult.NO_ENGINE       -> MlStrings.ml_train_now_skipped_no_engine
    MlTrainNowResult.HELD            -> MlStrings.ml_train_now_skipped_held
    MlTrainNowResult.ALREADY_RUNNING -> MlStrings.ml_train_now_skipped_running
    MlTrainNowResult.TRIAL_RUNNING   -> MlStrings.ml_train_now_skipped_trial
}

/** The training log of both hosts, newest first. The text can be selected, so the user can copy it for support. */
@Composable
private fun TrainingLogCard(entries: List<MlTrainingLogEntry>, formatDateTime: (Long) -> String) {
    AapsCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(AapsSpacing.extraLarge),
            verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)
        ) {
            Text(
                text = stringResource(MlStrings.ml_training_log_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() }
            )
            SmallText(stringResource(MlStrings.ml_training_log_info))
            if (entries.isEmpty()) BodyText(stringResource(MlStrings.ml_training_log_empty))
            else SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
                    entries.forEach { entry ->
                        SmallText(stringResource(MlStrings.ml_training_log_row, formatDateTime(entry.atMs), entry.host, entry.text))
                    }
                }
            }
        }
    }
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
    val texts = dialog.host.texts()
    when (dialog) {
        is MlModelDialog.TurnOn  -> {
            title = stringResource(MlStrings.ml_model_turn_on_title, dialog.shortId)
            paragraphs = dialog.lines.map { line ->
                when (line) {
                    MlTurnOnLine.WHAT_CHANGES       -> stringResource(texts.turnOnWhat)
                    MlTurnOnLine.SMB_LIMITS         -> stringResource(MlStrings.ml_smb_model_turn_on_limits)
                    MlTurnOnLine.SMB_NEVER_CREATES  -> stringResource(MlStrings.ml_smb_model_turn_on_never_creates)
                    MlTurnOnLine.SMB_HOST_LIMITS    -> stringResource(MlStrings.ml_smb_model_turn_on_host_limits)
                    MlTurnOnLine.REPLACES_ACTIVE    -> stringResource(MlStrings.ml_model_turn_on_replaces, dialog.activeShortId.orEmpty())
                    MlTurnOnLine.SWITCH_OFF         -> stringResource(texts.turnOnSwitchOff)
                    MlTurnOnLine.PLUGIN_OFF         -> stringResource(MlStrings.ml_model_turn_on_plugin_off)
                    MlTurnOnLine.HOW_TO_UNDO        -> stringResource(texts.turnOnUndo)
                    MlTurnOnLine.AUTO_ROLLBACK      -> stringResource(texts.turnOnRollback)
                    MlTurnOnLine.NOT_MEDICAL_ADVICE -> stringResource(MlStrings.ml_model_turn_on_disclaimer)
                }
            }
            confirm = MlStrings.ml_model_turn_on
        }
        is MlModelDialog.TurnOff -> {
            title = stringResource(MlStrings.ml_model_turn_off_title, dialog.shortId)
            paragraphs = listOf(
                stringResource(texts.turnOffWhat),
                stringResource(MlStrings.ml_model_turn_off_no_way_back)
            )
            confirm = MlStrings.ml_model_turn_off
        }
        is MlModelDialog.UseNow -> {
            title = stringResource(MlStrings.ml_trial_warning_title)
            paragraphs = listOf(stringResource(MlStrings.ml_trial_warning_text))
            confirm = MlStrings.ml_trial_confirm
        }
        is MlModelDialog.StopTrial -> {
            title = stringResource(MlStrings.ml_trial_turn_off)
            paragraphs = listOf(stringResource(MlStrings.ml_trial_stop_text))
            confirm = MlStrings.ml_trial_turn_off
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

private fun MlSwitchState.label(texts: ModelTexts): TextRef = when (this) {
    MlSwitchState.OFF           -> texts.switchOff
    MlSwitchState.ON            -> texts.switchOn
    MlSwitchState.ON_PLUGIN_OFF -> texts.switchOnPluginOff
}

/**
 * One of the three trial sentences, with the short id of the model on trial.
 *
 * The fallback is dead by construction - only the AIMI host is ever given a trial, and only that
 * host has these texts - and is there so a host without them renders its ordinary sentence rather
 * than nothing.
 */
@Composable
private fun trialText(text: TextRef?, texts: ModelTexts, registry: MlRegistryView.Models): String =
    if (text != null) stringResource(text, registry.trialModelId.orEmpty()) else stringResource(texts.noneInUse)

private fun ModelState.label(texts: ModelTexts): TextRef = when (this) {
    ModelState.SHADOW      -> MlStrings.ml_model_state_shadow
    ModelState.READY       -> MlStrings.ml_model_state_ready
    ModelState.ACTIVE      -> texts.stateActive
    ModelState.RETIRED     -> MlStrings.ml_model_state_retired
    ModelState.REJECTED    -> MlStrings.ml_model_state_rejected
    ModelState.QUARANTINED -> MlStrings.ml_model_state_quarantined
}

private fun MlOutcomeKind.label(texts: ModelTexts): TextRef = when (this) {
    MlOutcomeKind.ANSWERED_TRIAL   -> MlStrings.ml_outcome_answered_trial
    MlOutcomeKind.ANSWERED_ACTIVE  -> texts.answeredActive
    MlOutcomeKind.TRIAL_NOT_LOADED -> MlStrings.ml_outcome_trial_not_loaded
    MlOutcomeKind.ANSWERED_SHADOW  -> MlStrings.ml_outcome_answered_shadow
    MlOutcomeKind.SWITCH_OFF       -> MlStrings.ml_outcome_switch_off
    MlOutcomeKind.NO_MODEL         -> MlStrings.ml_outcome_no_model
    MlOutcomeKind.ACTIVE_NOT_BOUND -> MlStrings.ml_outcome_active_not_bound
    MlOutcomeKind.ACTIVE_STALE     -> MlStrings.ml_outcome_active_stale
    MlOutcomeKind.MISSING_INPUT    -> MlStrings.ml_outcome_missing_input
    MlOutcomeKind.KERNEL_FAILED    -> MlStrings.ml_outcome_kernel_failed
    MlOutcomeKind.NON_FINITE       -> MlStrings.ml_outcome_non_finite
    MlOutcomeKind.MAX_SMB_UNKNOWN  -> MlStrings.ml_outcome_max_smb_unknown
    MlOutcomeKind.NOT_VALUE_HOST   -> MlStrings.ml_outcome_not_value_host
    MlOutcomeKind.NO_HOST_SMB      -> MlStrings.ml_outcome_no_host_smb
    MlOutcomeKind.CONTEXT_OFF      -> MlStrings.ml_outcome_context_off
    MlOutcomeKind.OTHER            -> MlStrings.ml_outcome_other
}

private fun MlTrainingResult.label(): TextRef = when (this) {
    MlTrainingResult.MODEL_ADDED           -> MlStrings.ml_training_result_model_added
    MlTrainingResult.NOT_ENOUGH_DATA       -> MlStrings.ml_training_result_not_enough_data
    MlTrainingResult.KERNEL_FAILED         -> MlStrings.ml_training_result_kernel_failed
    MlTrainingResult.NO_BETTER_MODEL       -> MlStrings.ml_training_result_no_better_model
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

/**
 * One plain sentence per reason rows were left out. Exhaustive on purpose: a reason added to a
 * corpus builder must get a sentence here before it can reach a person.
 */
private fun MlLeftOutReason.label(): TextRef = when (this) {
    MlLeftOutReason.NoBaseline         -> MlStrings.ml_left_out_no_baseline
    MlLeftOutReason.NoOutcome          -> MlStrings.ml_left_out_no_outcome
    MlLeftOutReason.NoPrediction       -> MlStrings.ml_left_out_no_prediction
    MlLeftOutReason.WindowDisturbed    -> MlStrings.ml_left_out_window_disturbed
    MlLeftOutReason.Pending            -> MlStrings.ml_left_out_pending
    MlLeftOutReason.NoIsf              -> MlStrings.ml_left_out_no_isf
    MlLeftOutReason.LabelNotComputable -> MlStrings.ml_left_out_no_isf
    MlLeftOutReason.LoopNotClosed      -> MlStrings.ml_left_out_loop_not_closed
    MlLeftOutReason.SensorWarmup       -> MlStrings.ml_left_out_sensor_warmup
    MlLeftOutReason.CgmGap             -> MlStrings.ml_left_out_cgm_gap
    MlLeftOutReason.TddNotReliable     -> MlStrings.ml_left_out_tdd_not_reliable
    MlLeftOutReason.OutOfRange         -> MlStrings.ml_left_out_out_of_range
    MlLeftOutReason.OtherEngine        -> MlStrings.ml_left_out_other_engine
    MlLeftOutReason.OtherSchema        -> MlStrings.ml_left_out_other_schema
    MlLeftOutReason.ImportedTwin       -> MlStrings.ml_left_out_imported_twin
    MlLeftOutReason.NoRegime           -> MlStrings.ml_left_out_no_regime
    is MlLeftOutReason.Other           -> MlStrings.ml_outcome_other
}

private fun MlModelAction.label(): TextRef = when (this) {
    MlModelAction.TURN_ON    -> MlStrings.ml_model_turn_on
    MlModelAction.TURN_OFF   -> MlStrings.ml_model_turn_off
    MlModelAction.USE_NOW    -> MlStrings.ml_trial_use_now
    MlModelAction.STOP_TRIAL -> MlStrings.ml_trial_turn_off
}

private fun MlGestureNotice.label(texts: ModelTexts): TextRef = when (result) {
    ModelGestureResult.DONE               -> when (action) {
        MlModelAction.TURN_ON    -> MlStrings.ml_model_notice_on_done
        MlModelAction.TURN_OFF   -> texts.noticeOffDone
        MlModelAction.USE_NOW    -> MlStrings.ml_trial_notice_started
        MlModelAction.STOP_TRIAL -> MlStrings.ml_trial_notice_stopped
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
    ModelGestureResult.OFF_LIST_NOT_SAVED -> texts.noticeOffListNotSaved
    ModelGestureResult.BASELINE_MISSING   -> MlStrings.ml_trial_baseline_missing
}

private fun CoverageLevel.label(): TextRef = when (this) {
    CoverageLevel.COVERED -> MlStrings.ml_coverage_covered
    CoverageLevel.POOR    -> MlStrings.ml_coverage_poor
    CoverageLevel.ABSENT  -> MlStrings.ml_coverage_absent
}
